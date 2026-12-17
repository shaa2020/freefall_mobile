"""Authentication boundary.

Every route that touches user data depends on `principal`, and every store
query is scoped by `Principal.user_id`. The server decides who the caller is;
the mobile app never does.

Today: static bearer tokens (FFM_API_TOKENS) or, in development with no
tokens configured, a single local dev user. Phase 9 replaces `resolve` with
real accounts and sessions without touching the routes.
"""

from __future__ import annotations

import hmac
from dataclasses import dataclass

from fastapi import Request

from .errors import ApiError
from .settings import Settings

DEV_USER = "dev-user"


@dataclass(frozen=True)
class Principal:
    user_id: str


def resolve(settings: Settings, authorization: str | None) -> Principal:
    if authorization:
        scheme, _, token = authorization.partition(" ")
        if scheme.lower() != "bearer" or not token.strip():
            raise ApiError("unauthorized", "Sign-in is required.", 401)
        token = token.strip()
        user: str | None = None
        # Compare against every token so timing does not reveal a prefix match.
        for known, uid in settings.api_tokens.items():
            if hmac.compare_digest(known.encode(), token.encode()):
                user = uid
        if user is not None:
            return Principal(user)
        if not settings.dev_auth:
            raise ApiError("unauthorized", "Your access token was not accepted.", 401, next_step="Check the token in Settings.")
    if settings.dev_auth:
        return Principal(DEV_USER)
    raise ApiError("unauthorized", "Sign-in is required.", 401, next_step="Add your access token in Settings.")


def principal(request: Request) -> Principal:
    return resolve(request.app.state.settings, request.headers.get("authorization"))
