"""Provider health.

Two sources, both cheap:

- Active checks: GET {base_url}/models for each provider in use. Listing
  models costs no tokens. It shows whether the server's key is accepted,
  whether each offered model exists, and which models a local server
  (Ollama, LM Studio) has installed. The request carries the provider key
  in the provider's own header, to the provider's own address (the brain's
  Config, with its refusal of credentials or cleartext to another host).
- Passive: every chat records whether the model answered. A model that just
  failed is "degraded" for a short while, and fallback skips it.

Statuses, for a model:
  ready           the provider answered the last check and lists the model
  unknown         a key is set, not checked yet (treated as usable)
  degraded        answered checks, but a recent reply failed
  not_configured  the server has no key for this provider
  key_rejected    the provider refused the server's key
  unreachable     the provider (or the local server) could not be reached
  not_found       the provider does not list this model
"""

from __future__ import annotations

import time
from dataclasses import dataclass, field
from urllib.parse import urlsplit

import httpx
from freefall.config import Config, _is_loopback
from freefall.redact import redact

from . import catalog

USABLE = ("ready", "unknown", "degraded")
DEGRADED_FOR_S = 60.0
CHECK_TIMEOUT = httpx.Timeout(10.0)
MAX_LIST_BYTES = 8 * 1024 * 1024
# Words in model ids that are not chat models (Ollama and LM Studio list them too).
NOT_CHAT = ("embed", "embedding", "whisper", "tts", "rerank")

MESSAGES = {
    "not_configured": "The server has no API key for {provider}.",
    "key_rejected": "{provider} refused the server's API key.",
    "unreachable": "The server cannot reach {provider}.",
    "not_found": "{provider} does not list this model.",
    "degraded": "This model failed a moment ago.",
    "misconfigured": "The server's address for {provider} is not allowed.",
}


@dataclass
class ProviderState:
    status: str  # ready | unknown | not_configured | key_rejected | unreachable | misconfigured
    checked_at: float | None = None
    models: frozenset[str] | None = None  # ids the provider listed
    detail: str | None = None  # for logs only


@dataclass
class ModelStatus:
    status: str
    message: str | None = None

    @property
    def usable(self) -> bool:
        return self.status in USABLE


@dataclass
class HealthMonitor:
    config: Config = field(default_factory=Config)
    transport: httpx.AsyncBaseTransport | None = None
    clock: object = time.monotonic
    providers: dict[str, ProviderState] = field(default_factory=dict)
    _failures: dict[str, tuple[float, str]] = field(default_factory=dict)

    # -- passive ------------------------------------------------------------
    def record_success(self, spec: str) -> None:
        self._failures.pop(spec, None)
        state = self.providers.get(catalog.split(spec)[0])
        if state is not None and state.status != "ready":
            state.status = "ready"  # it answered, whatever the last check said

    def record_failure(self, spec: str, code: str) -> None:
        self._failures[spec] = (self.clock() + DEGRADED_FOR_S, code)
        if code == "provider_auth":  # the key is the provider's, so every model of it is affected
            vendor = catalog.split(spec)[0]
            old = self.providers.get(vendor)
            self.providers[vendor] = ProviderState("key_rejected", time.time(), old.models if old else None)

    # -- status ---------------------------------------------------------------
    def model_status(self, spec: str) -> ModelStatus:
        """Status of a model whose key is set (the registry checks keys first)."""
        vendor, model = catalog.split(spec)
        info = catalog.PROVIDERS.get(vendor)
        name = info.name if info else vendor
        if vendor == "dev":
            return ModelStatus("ready")
        state = self.providers.get(vendor)
        if state is not None and state.status not in ("ready", "unknown"):
            return self._status(state.status, name)
        if state is not None and state.models is not None and not listed(model, state.models):
            return self._status("not_found", name)
        failure = self._failures.get(spec)
        if failure and failure[0] > self.clock():
            return self._status("degraded", name)
        return ModelStatus("ready" if state is not None and state.status == "ready" else "unknown")

    @staticmethod
    def _status(status: str, provider: str) -> ModelStatus:
        return ModelStatus(status, MESSAGES.get(status, "").format(provider=provider) or None)

    # -- active -------------------------------------------------------------
    async def check(self, vendor: str) -> ProviderState:
        state = await self._probe(vendor)
        state.checked_at = time.time()
        self.providers[vendor] = state
        return state

    async def _probe(self, vendor: str) -> ProviderState:
        info = catalog.PROVIDERS.get(vendor)
        if info is None or not info.lists_models:
            return ProviderState("ready")
        key = self.config.api_key(info.key_vendor) if info.key_vendor else None
        if info.key_vendor and not key:
            return ProviderState("not_configured")
        if info.key_vendor is None and vendor in self.config.key_envs:
            key = self.config.api_key(vendor)  # optional key of a local gateway (OLLAMA_API_KEY)
        try:
            base = self.config.base_url(vendor)
        except ValueError as exc:
            return ProviderState("misconfigured", detail=str(exc))
        if not base:
            return ProviderState("misconfigured", detail="no base URL")
        url, params, headers = request_for(vendor, base, key)
        loopback = _is_loopback(urlsplit(base).hostname)
        try:
            async with httpx.AsyncClient(timeout=CHECK_TIMEOUT, transport=self.transport,
                                         trust_env=not loopback, follow_redirects=False) as client:
                resp = await client.get(url, params=params, headers=headers)
        except httpx.HTTPError as exc:
            return ProviderState("unreachable", detail=type(exc).__name__)
        if resp.status_code in (401, 403):
            return ProviderState("key_rejected", detail=f"HTTP {resp.status_code}")
        if not resp.is_success:
            return ProviderState("unreachable", detail=f"HTTP {resp.status_code}")
        if len(resp.content) > MAX_LIST_BYTES:
            return ProviderState("ready", detail="model list too large to read")
        try:
            ids = parse_models(vendor, resp.json())
        except (ValueError, TypeError, AttributeError) as exc:
            return ProviderState("ready", detail=redact(f"unreadable model list: {exc}")[:200])
        return ProviderState("ready", models=frozenset(ids))

    def discovered(self, vendors: tuple[str, ...]) -> list[str]:
        """Chat models the local servers listed at their last check."""
        found: list[str] = []
        for vendor in vendors:
            state = self.providers.get(vendor)
            if state is None or state.status != "ready" or not state.models:
                continue
            for model_id in sorted(state.models):
                if not any(word in model_id.lower() for word in NOT_CHAT):
                    found.append(f"{vendor}:{model_id}")
        return found


def request_for(vendor: str, base: str, key: str | None) -> tuple[str, dict, dict]:
    url = f"{base}/models"
    if vendor == "anthropic":
        return url, {"limit": 1000}, {"x-api-key": key or "", "anthropic-version": "2023-06-01"}
    if vendor == "gemini":
        return url, {"pageSize": 1000}, {"x-goog-api-key": key or ""}
    return url, {}, ({"authorization": f"Bearer {key}"} if key else {})


def parse_models(vendor: str, body: dict) -> list[str]:
    if vendor == "gemini":
        return [str(m["name"]).removeprefix("models/") for m in body.get("models", []) if m.get("name")]
    return [str(m["id"]) for m in body.get("data", []) if m.get("id")]


def listed(model: str, ids: frozenset[str]) -> bool:
    # Ollama lists "llama3.2:latest" for a model pulled as "llama3.2".
    return model in ids or f"{model}:latest" in ids
