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

from freefall.config import Config, ConfigError, split_spec
from freefall.providers import get_provider
from freefall.providers.base import Message

from .errors import ApiError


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


def vendor_of(spec: str) -> str:
    try:
        return split_spec(spec)[0]
    except ConfigError:
        return ""


def has_credentials(spec: str, config: Config) -> bool:
    """True when the server can call this model (a key is set, or none is needed)."""
    vendor = vendor_of(spec)
    if vendor in ("dev", "fake", "ollama", "lmstudio", "vllm", "openai-compatible"):
        return True
    alias = {"claude": "anthropic", "google": "gemini"}.get(vendor, vendor)
    return bool(config.api_key(alias))


class ModelRegistry:
    def __init__(self, allowed: tuple[str, ...], default: str, config: Config | None = None):
        self.allowed = allowed
        self.default = default
        self.config = config or Config()

    def describe(self) -> list[dict]:
        return [
            {"id": spec, "default": spec == self.default, "available": has_credentials(spec, self.config)}
            for spec in self.allowed
        ]

    def create(self, spec: str | None) -> ChatModel:
        spec = (spec or self.default).strip()
        if spec not in self.allowed:
            raise ApiError("model_not_allowed", "This model is not offered by this server.", 400,
                           next_step="Pick one of the models listed in Settings.")
        if spec == "dev:echo":
            return EchoModel()
        if not has_credentials(spec, self.config):
            raise ApiError(
                "provider_not_configured",
                "The server has no credentials for this model's provider.",
                503,
                next_step="Pick another model, or ask the server operator to add the provider key.",
            )
        try:
            return FreefallModel(spec, self.config)
        except (ConfigError, ValueError) as exc:
            raise ApiError("model_invalid", f"This model cannot be used: {exc}", 400) from None
