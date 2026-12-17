"""Structured errors. Every failure a client sees has the same shape:

    {"error": {"code": "...", "message": "...", "retryable": bool, "next_step": "..." | null}}

Messages are written for the person using the app and never carry a key,
a stack trace or a provider's raw reply.
"""

from __future__ import annotations

from dataclasses import dataclass

from freefall.providers.base import ProviderError, blip_delay, next_step


@dataclass
class ApiError(Exception):
    code: str
    message: str
    status: int = 400
    retryable: bool = False
    next_step: str | None = None

    def body(self) -> dict:
        return {
            "error": {
                "code": self.code,
                "message": self.message,
                "retryable": self.retryable,
                "next_step": self.next_step,
            }
        }


def from_provider(exc: BaseException) -> ApiError:
    """Map a model failure to a client error using the brain's own advice."""
    status = getattr(exc, "status", None) if isinstance(exc, ProviderError) else None
    advice = next_step(exc)
    retryable = blip_delay(exc) is not None
    text = str(exc).lower()
    if status in (401, 403) or "api key" in text:
        # The key is the server operator's, not the phone user's: say so.
        return ApiError(
            "provider_auth",
            "The AI provider rejected the server's credentials.",
            502,
            False,
            "Ask the server operator to check the provider API key.",
        )
    if status == 429:
        return ApiError("provider_rate_limited", "The AI provider is busy right now.", 503, True, advice)
    if status == 404:
        return ApiError(
            "provider_model_unavailable",
            "This model is not available from the provider.",
            502,
            False,
            "Pick another model in Settings.",
        )
    # Any 5xx is the provider's own trouble, including Anthropic's 529 "overloaded",
    # which the brain does not count as a blip.
    if retryable or (status is not None and 500 <= status < 600):
        return ApiError("provider_unavailable", "The AI provider could not be reached.", 503, True,
                        advice or "Try again in a minute or pick another model.")
    return ApiError("provider_error", "The AI provider returned an error.", 502, False, advice)
