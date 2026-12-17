"""Settings, read from the environment (FFM_*) once at startup.

Secrets never live here as defaults and never go to a client: provider keys
stay in the environment the Freefall brain's Config reads them from
(ANTHROPIC_API_KEY, OPENAI_API_KEY, ...), and API tokens are compared, never
logged.
"""

from __future__ import annotations

import os
from dataclasses import dataclass, field
from pathlib import Path

from . import catalog

ENVIRONMENTS = ("development", "staging", "production")


class SettingsError(ValueError):
    """The environment asks for something unsafe or malformed."""


def _split(value: str) -> list[str]:
    return [p.strip() for p in value.split(",") if p.strip()]


def _parse_tokens(value: str) -> dict[str, str]:
    """`user_id:token,user_id:token` -> {token: user_id}."""
    tokens: dict[str, str] = {}
    for entry in _split(value):
        user, sep, token = entry.partition(":")
        user, token = user.strip(), token.strip()
        if not sep or not user or not token:
            raise SettingsError("FFM_API_TOKENS entries must look like user_id:token")
        if len(token) < 32:
            raise SettingsError(f"the API token for {user!r} is shorter than 32 characters")
        tokens[token] = user
    return tokens


@dataclass(frozen=True)
class Settings:
    env: str = "development"
    db_path: Path = Path("data/freefall-mobile.sqlite3")
    default_model: str = "anthropic:claude-opus-5-5"
    # Models a client may pick. The default model is always allowed.
    allowed_models: tuple[str, ...] = catalog.DEFAULT_MODELS
    # Fallback: the order to try other models in when a client allows it
    # (empty: the order models are offered in), and how many to try at most.
    fallback_models: tuple[str, ...] = ()
    max_fallbacks: int = 2
    # Local model servers whose installed models are offered automatically.
    local_providers: tuple[str, ...] = ()
    # Seconds between provider checks (model lists, no tokens). 0: never.
    health_interval_s: float = 0
    max_tokens: int = 16000
    max_message_chars: int = 32000
    history_messages: int = 40
    # token -> user id. Empty in development means the single local dev user.
    api_tokens: dict[str, str] = field(default_factory=dict, repr=False)
    log_level: str = "INFO"
    system_prompt: str = (
        "You are Freefall, a helpful, honest assistant running in the Freefall Mobile app. "
        "Answer clearly and concisely. Format with short paragraphs and Markdown lists where they help. "
        "If you are unsure, say so. You cannot yet act on the user's phone: if asked to, say what you "
        "would do and that phone actions are not available in this version."
    )

    @property
    def dev_auth(self) -> bool:
        """Anonymous requests act as the local dev user (development only)."""
        return self.env == "development" and not self.api_tokens

    def check(self) -> None:
        if self.env not in ENVIRONMENTS:
            raise SettingsError(f"FFM_ENV must be one of {', '.join(ENVIRONMENTS)}")
        if self.env != "development" and not self.api_tokens:
            raise SettingsError(f"{self.env} needs FFM_API_TOKENS: anonymous access is development only")
        if self.env == "production" and "dev:echo" in self.all_models:
            raise SettingsError("dev:echo is a development model and cannot be offered in production")
        if self.max_fallbacks < 0 or self.health_interval_s < 0:
            raise SettingsError("FFM_MAX_FALLBACKS and FFM_HEALTH_INTERVAL_S cannot be negative")
        unknown = [v for v in self.local_providers if v not in catalog.LOCAL_DISCOVERY]
        if unknown:
            raise SettingsError(f"FFM_LOCAL_PROVIDERS can only name {', '.join(catalog.LOCAL_DISCOVERY)}")
        if self.max_tokens < 1 or self.max_message_chars < 1 or self.history_messages < 1:
            raise SettingsError("FFM_MAX_TOKENS, FFM_MAX_MESSAGE_CHARS and FFM_HISTORY_MESSAGES must be positive")

    @property
    def all_models(self) -> tuple[str, ...]:
        models = list(self.allowed_models)
        if self.default_model not in models:
            models.insert(0, self.default_model)
        return tuple(models)

    @classmethod
    def from_env(cls, environ: dict[str, str] | None = None) -> Settings:
        e = os.environ if environ is None else environ
        base = cls()
        env = e.get("FFM_ENV", base.env).strip().lower()
        allowed = tuple(_split(e["FFM_ALLOWED_MODELS"])) if e.get("FFM_ALLOWED_MODELS") else base.allowed_models
        if env == "production" and not e.get("FFM_ALLOWED_MODELS"):
            allowed = tuple(m for m in allowed if not m.startswith("dev:"))
        default_model = e.get("FFM_DEFAULT_MODEL", base.default_model).strip()
        for spec in (default_model, *allowed, *_split(e.get("FFM_FALLBACK_MODELS", ""))):
            if not catalog.known_vendor(spec):
                raise SettingsError(f"unknown model provider in {spec!r}; known: {', '.join(sorted(catalog.PROVIDERS))}")
        # Ollama and LM Studio on this machine are looked for in development only, unless asked.
        local_default = ",".join(catalog.LOCAL_DISCOVERY) if env == "development" else ""
        try:
            settings = cls(
                env=env,
                db_path=Path(e.get("FFM_DB_PATH", str(base.db_path))),
                default_model=default_model,
                allowed_models=allowed,
                max_tokens=int(e.get("FFM_MAX_TOKENS", base.max_tokens)),
                max_message_chars=int(e.get("FFM_MAX_MESSAGE_CHARS", base.max_message_chars)),
                history_messages=int(e.get("FFM_HISTORY_MESSAGES", base.history_messages)),
                api_tokens=_parse_tokens(e.get("FFM_API_TOKENS", "")),
                log_level=e.get("FFM_LOG_LEVEL", base.log_level).upper(),
                fallback_models=tuple(_split(e.get("FFM_FALLBACK_MODELS", ""))),
                max_fallbacks=int(e.get("FFM_MAX_FALLBACKS", base.max_fallbacks)),
                local_providers=tuple(v.lower() for v in _split(e.get("FFM_LOCAL_PROVIDERS", local_default))),
                health_interval_s=float(e.get("FFM_HEALTH_INTERVAL_S", 300)),
            )
        except ValueError as exc:
            if isinstance(exc, SettingsError):
                raise
            raise SettingsError(f"invalid number in FFM_* settings: {exc}") from None
        settings.check()
        return settings
