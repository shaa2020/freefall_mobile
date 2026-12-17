"""Chat providers.

`ChatModel` is the mobile API's provider interface. Real models are the Freefall
brain's own adapters (`freefall.providers.get_provider`): the same "vendor:model"
specs, the same key handling (keys from the server environment, never from a
client), the same error redaction. `dev:echo` is a local, keyless model for
development and tests; it is refused in production.
"""

from __future__ import annotations

import asyncio
from dataclasses import dataclass
from typing import AsyncIterator, Protocol

from freefall.config import Config, ConfigError
from freefall.providers import get_provider
from freefall.providers.base import Message
from freefall.redact import redact

from . import catalog
from .errors import ApiError
from .health import HealthMonitor, ModelStatus


@dataclass
class Usage:
    input_tokens: int | None = None
    output_tokens: int | None = None
    truncated: bool = False


class ChatModel(Protocol):
    spec: str

    def stream(self, messages: list[Message], max_tokens: int) -> AsyncIterator[str]: ...

    def usage(self) -> Usage: ...


class FreefallModel:
    """Adapter over a Freefall brain provider."""

    def __init__(self, spec: str, config: Config):
        self.spec = spec
        self._provider = get_provider(spec, config)

    async def stream(self, messages: list[Message], max_tokens: int) -> AsyncIterator[str]:
        async for delta in self._provider.stream(messages, max_tokens=max_tokens):
            if delta:
                yield str(delta)

    def usage(self) -> Usage:
        t = getattr(self._provider, "timing", None)
        if t is None:
            return Usage()
        return Usage(t.input_tokens, t.output_tokens, bool(getattr(t, "truncated", False)))


class EchoModel:
    """Keyless development model: streams a short reply word by word."""

    spec = "dev:echo"

    def __init__(self, delay_s: float = 0.03):
        self.delay_s = delay_s
        self._usage = Usage()

    async def stream(self, messages: list[Message], max_tokens: int) -> AsyncIterator[str]:
        last = next((m.content for m in reversed(messages) if m.role == "user"), "")
        turns = sum(1 for m in messages if m.role == "user")
        reply = (
            f"Echo from the Freefall development server (message {turns} in this conversation). "
            f"You said: {last}"
        )
        words = reply.split(" ")
        for i, word in enumerate(words):
            await asyncio.sleep(self.delay_s)
            yield word if i == 0 else " " + word
        self._usage = Usage(sum(len(m.content.split()) for m in messages), len(words))

    def usage(self) -> Usage:
        return self._usage


def has_credentials(spec: str, config: Config) -> bool:
    """True when the server can call this model (a key is set, or none is needed)."""
    info = catalog.provider(spec)
    if info is None:
        return False
    return info.key_vendor is None or bool(config.api_key(info.key_vendor))


class ModelRegistry:
    """The models this server offers, their health, and which to try in what order.

    Fallback rules (`plan`):
    - only when the client asks for it (`allow_fallback`);
    - never from a model on the server's own machine to a cloud provider: a
      person who picked a local model picked it to keep the conversation local;
    - never to a development model;
    - only to models that look usable now (key set, not just failed);
    - at most `max_fallbacks` alternatives, in `fallback_order` (default: the
      order models are offered in).
    """

    def __init__(
        self,
        allowed: tuple[str, ...],
        default: str,
        config: Config | None = None,
        *,
        fallback_order: tuple[str, ...] = (),
        max_fallbacks: int = 2,
        local_discovery: tuple[str, ...] = (),
        health: HealthMonitor | None = None,
    ):
        self.allowed = allowed
        self.default = default
        self.config = config or Config()
        self.fallback_order = fallback_order
        self.max_fallbacks = max_fallbacks
        self.local_discovery = local_discovery
        self.health = health or HealthMonitor(self.config)

    # -- what is offered ------------------------------------------------------
    def models(self) -> list[str]:
        """Configured models, then models found on local servers (Ollama, LM Studio)."""
        seen = list(self.allowed)
        for spec in self.health.discovered(self.local_discovery):
            if spec not in seen:
                seen.append(spec)
        return seen

    def configured(self, spec: str) -> bool:
        return has_credentials(spec, self.config)

    def status(self, spec: str) -> ModelStatus:
        if not self.configured(spec):
            info = catalog.provider(spec)
            return ModelStatus("not_configured",
                               f"The server has no API key for {info.name if info else 'this provider'}.")
        return self.health.model_status(spec)

    def describe(self) -> list[dict]:
        out = []
        for spec in self.models():
            st = self.status(spec)
            out.append({
                "id": spec,
                "label": catalog.label(spec),
                "provider": catalog.split(spec)[0],
                "provider_name": catalog.provider_name(spec),
                "local": catalog.is_local(spec),
                "default": spec == self.default,
                "available": st.usable,
                "status": st.status,
                "status_message": st.message,
            })
        return out

    def vendors_in_use(self) -> list[str]:
        vendors = {catalog.split(s)[0] for s in self.allowed} | set(self.local_discovery)
        return sorted(v for v in vendors if v in catalog.PROVIDERS and v != "dev")

    # -- what to try ------------------------------------------------------------
    def plan(self, requested: str | None, allow_fallback: bool) -> list[str]:
        """[chosen model, fallback 1, ...]. Raises for a model this server does not offer."""
        chosen = (requested or self.default).strip()
        if chosen not in self.models():
            raise ApiError("model_not_allowed", "This model is not offered by this server.", 400,
                           next_step="Pick one of the models listed in Settings.")
        plan = [chosen]
        if allow_fallback and not chosen.startswith("dev:"):
            local_only = catalog.is_local(chosen)
            for spec in self.fallback_order or tuple(self.models()):
                if len(plan) > self.max_fallbacks:
                    break
                if spec in plan or spec.startswith("dev:") or spec not in self.models():
                    continue
                if local_only and not catalog.is_local(spec):
                    continue
                if self.status(spec).status in ("ready", "unknown"):
                    plan.append(spec)
        if len(plan) == 1 and not self.configured(chosen):
            raise not_configured()
        return plan

    def create(self, spec: str | None) -> ChatModel:
        spec = (spec or self.default).strip()
        if spec not in self.models():
            raise ApiError("model_not_allowed", "This model is not offered by this server.", 400,
                           next_step="Pick one of the models listed in Settings.")
        if spec == "dev:echo":
            return EchoModel()
        if not self.configured(spec):
            raise not_configured()
        try:
            return FreefallModel(spec, self.config)
        except (ConfigError, ValueError) as exc:
            raise ApiError("model_invalid", f"This model cannot be used: {redact(str(exc))[:200]}", 400) from None


def not_configured() -> ApiError:
    return ApiError(
        "provider_not_configured",
        "The server has no credentials for this model's provider.",
        503,
        next_step="Pick another model, or ask the server operator to add the provider key.",
    )
