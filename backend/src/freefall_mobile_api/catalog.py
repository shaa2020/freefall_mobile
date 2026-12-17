"""Which providers and models the mobile API knows how to describe.

Model specs are the Freefall brain's own "vendor:model" strings; this module
only adds what a phone screen needs (a readable name, the provider's name,
whether the model runs on the server's own machine) and the list of vendors
the mobile API accepts at all.
"""

from __future__ import annotations

from dataclasses import dataclass

from freefall.config import ConfigError, split_spec


@dataclass(frozen=True)
class ProviderInfo:
    id: str
    name: str
    # Runs on the server's own machine (or its local network): the
    # conversation does not go to a third-party company.
    local: bool
    # Which Config.api_key() vendor supplies the key; None = no key needed.
    key_vendor: str | None
    # Lists its models at GET {base_url}/models (used for health checks).
    lists_models: bool = True


PROVIDERS: dict[str, ProviderInfo] = {
    "anthropic": ProviderInfo("anthropic", "Anthropic", False, "anthropic"),
    "openai": ProviderInfo("openai", "OpenAI", False, "openai"),
    "gemini": ProviderInfo("gemini", "Google Gemini", False, "gemini"),
    "openrouter": ProviderInfo("openrouter", "OpenRouter", False, "openrouter"),
    "deepseek": ProviderInfo("deepseek", "DeepSeek", False, "deepseek"),
    "vercel": ProviderInfo("vercel", "Vercel AI Gateway", False, "vercel"),
    "ollama": ProviderInfo("ollama", "Ollama", True, None),
    "lmstudio": ProviderInfo("lmstudio", "LM Studio", True, None),
    "vllm": ProviderInfo("vllm", "vLLM", True, None),
    "openai-compatible": ProviderInfo("openai-compatible", "OpenAI-compatible server", True, None),
    "dev": ProviderInfo("dev", "Development", True, None, lists_models=False),
}

# Spellings the brain accepts for the same vendor.
ALIASES = {"claude": "anthropic", "google": "gemini"}

# Vendors whose servers can be found on this machine and their models listed.
LOCAL_DISCOVERY = ("ollama", "lmstudio")

# Offered when FFM_ALLOWED_MODELS is not set. A model whose provider has no
# key on the server is listed as "needs setup" and never called.
DEFAULT_MODELS: tuple[str, ...] = (
    "anthropic:claude-opus-5-5",
    "anthropic:claude-sonnet-5-5",
    "anthropic:claude-haiku-5-5",
    "openai:gpt-6-astra",
    "openai:gpt-6-luna",
    "gemini:gemini-3.1-pro-preview",
    "gemini:gemini-3.1-flash-lite",
    "openrouter:anthropic/claude-haiku-5.5",
    "openrouter:google/gemini-3.1-flash-lite",
    "dev:echo",
)

LABELS: dict[str, str] = {
    "anthropic:claude-opus-5-5": "Claude Opus 5.5",
    "anthropic:claude-sonnet-5-5": "Claude Sonnet 5.5",
    "anthropic:claude-haiku-5-5": "Claude Haiku 5.5",
    "openai:gpt-6-astra": "GPT-6 Astra",
    "openai:gpt-6-luna": "GPT-6 Luna",
    "gemini:gemini-3.1-pro-preview": "Gemini 3.1 Pro (preview)",
    "gemini:gemini-3.1-flash-lite": "Gemini 3.1 Flash-Lite",
    "openrouter:anthropic/claude-haiku-5.5": "Claude Haiku 5.5",
    "openrouter:google/gemini-3.1-flash-lite": "Gemini 3.1 Flash-Lite",
    "dev:echo": "Echo (development)",
}


def split(spec: str) -> tuple[str, str]:
    """("anthropic", "claude-opus-5-5") with aliases resolved; ("", "") if malformed."""
    try:
        vendor, model = split_spec(spec)
    except ConfigError:
        return "", ""
    return ALIASES.get(vendor, vendor), model


def provider(spec: str) -> ProviderInfo | None:
    return PROVIDERS.get(split(spec)[0])


def is_local(spec: str) -> bool:
    p = provider(spec)
    return bool(p and p.local)


def label(spec: str | None) -> str | None:
    if not spec:
        return None
    if spec in LABELS:
        return LABELS[spec]
    vendor, model = split(spec)
    return model or spec


def provider_name(spec: str) -> str:
    p = provider(spec)
    return p.name if p else (split(spec)[0] or "Unknown")


def known_vendor(spec: str) -> bool:
    vendor, model = split(spec)
    return vendor in PROVIDERS and bool(model)
