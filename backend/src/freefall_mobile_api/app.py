"""HTTP API (v1).

Routes
  GET    /v1/health                      public liveness + version
  GET    /v1/me                          who the server thinks you are
  GET    /v1/models                      models this server offers, with their status
  GET    /v1/providers                   providers in use and their last check
  POST   /v1/providers/check             check them again now (at most every 15 s)
  GET    /v1/conversations[?q=]          your conversations, newest first
  POST   /v1/conversations               create one
  GET    /v1/conversations/{id}          one conversation with its messages
  PATCH  /v1/conversations/{id}          rename
  DELETE /v1/conversations/{id}          delete with its messages
  POST   /v1/chat                        send a message; Server-Sent Events reply
  POST   /v1/tasks/{task_id}/cancel      stop a reply that is being written

/v1/chat events (each `event: <name>` + `data: <json>`):
  task       {task_id, conversation_id, user_message_id, assistant_message_id, model, model_label}
  fallback   {from_model, from_label, to_model, to_label, code, message}
             the model asked for failed before writing anything; another one answers
  delta      {text}
  done       {message_id, model, model_label, usage: {input_tokens, output_tokens}, truncated}
  error      {code, message, retryable, next_step}
  cancelled  {message_id}
Exactly one of done / error / cancelled ends the stream.

Fallback happens only when the request says `allow_fallback: true`, and only
before the first piece of text: a reply is never stitched from two models.
"""

from __future__ import annotations

import asyncio
import json
import logging
import time
import uuid
from collections import defaultdict
from contextlib import asynccontextmanager
from dataclasses import dataclass

from fastapi import Depends, FastAPI, Request
from fastapi.exceptions import RequestValidationError
from fastapi.responses import JSONResponse, StreamingResponse
from freefall.providers.base import Message
from freefall.redact import redact
from pydantic import BaseModel, Field

from . import __version__, catalog
from .auth import Principal, principal
from .errors import ApiError, from_provider
from .health import HealthMonitor
from .providers import ModelRegistry
from .settings import Settings
from .store import Store

log = logging.getLogger("freefall_mobile_api")

MAX_STREAMS_PER_USER = 3
CHECK_THROTTLE_S = 15.0
LOCAL_CHECK_S = 30.0
# Failures another model may well not have. Not: a bad request, a refusal, a cut-off reply.
FALLBACK_CODES = frozenset({
    "provider_unavailable", "provider_rate_limited", "provider_model_unavailable",
    "provider_auth", "provider_not_configured", "model_invalid",
})


class RedactFilter(logging.Filter):
    """Scrub configured keys and token shapes from every log record."""

    def filter(self, record: logging.LogRecord) -> bool:
        record.msg = redact(record.getMessage())
        record.args = ()
        return True


def configure_logging(level: str) -> None:
    root = logging.getLogger()
    if not any(isinstance(f, RedactFilter) for h in root.handlers for f in h.filters):
        handler = logging.StreamHandler()
        handler.setFormatter(logging.Formatter("%(asctime)s %(levelname)s %(name)s %(message)s"))
        handler.addFilter(RedactFilter())
        root.addHandler(handler)
    root.setLevel(level)


# -- request bodies -------------------------------------------------------
class NewConversation(BaseModel):
    title: str | None = Field(None, max_length=200)


class Rename(BaseModel):
    title: str = Field(..., min_length=1, max_length=200)


class ChatRequest(BaseModel):
    message: str = Field(..., min_length=1)
    conversation_id: str | None = Field(None, max_length=64)
    model: str | None = Field(None, max_length=200)
    # Let another model answer if this one fails before writing anything.
    # Off unless asked: it can send the conversation to a different company.
    allow_fallback: bool = False


# -- running replies ------------------------------------------------------
@dataclass
class Running:
    user_id: str
    task: asyncio.Task


class Tasks:
    def __init__(self) -> None:
        self._running: dict[str, Running] = {}
        self._per_user: dict[str, int] = defaultdict(int)

    def active(self, user_id: str) -> int:
        return self._per_user[user_id]

    def add(self, task_id: str, user_id: str, task: asyncio.Task) -> None:
        self._running[task_id] = Running(user_id, task)
        self._per_user[user_id] += 1

    def remove(self, task_id: str) -> None:
        r = self._running.pop(task_id, None)
        if r is not None:
            self._per_user[r.user_id] -= 1

    def cancel(self, task_id: str, user_id: str) -> bool:
        r = self._running.get(task_id)
        if r is None or r.user_id != user_id:  # another user's task is "not found"
            return False
        r.task.cancel()
        return True

    async def cancel_all(self) -> None:
        tasks = [r.task for r in self._running.values()]
        for t in tasks:
            t.cancel()
        await asyncio.gather(*tasks, return_exceptions=True)


def sse(event: str, data: dict) -> bytes:
    return f"event: {event}\ndata: {json.dumps(data, ensure_ascii=False)}\n\n".encode()


def message_view(m) -> dict:
    return {**m.dict(), "model_label": catalog.label(m.model), "fallback_from_label": catalog.label(m.fallback_from)}


async def check_providers(registry: ModelRegistry, vendors: list[str]) -> None:
    results = await asyncio.gather(*(registry.health.check(v) for v in vendors), return_exceptions=True)
    for vendor, r in zip(vendors, results):
        if isinstance(r, BaseException):
            log.warning("provider check %s failed: %s", vendor, type(r).__name__)
        else:
            log.info("provider %s: %s%s", vendor, r.status, f" ({r.detail})" if r.detail else "")


async def health_loop(registry: ModelRegistry, interval_s: float) -> None:
    """Check every provider now and every `interval_s`; local servers more often, so a
    model pulled into Ollama shows up without restarting the API."""
    local = [v for v in registry.vendors_in_use() if catalog.PROVIDERS[v].local]
    tick = min(interval_s, LOCAL_CHECK_S) if local else interval_s
    last_full = float("-inf")
    while True:
        now = time.monotonic()
        if now - last_full >= interval_s:
            await check_providers(registry, registry.vendors_in_use())
            last_full = now
        elif local:
            await check_providers(registry, local)
        await asyncio.sleep(tick)


def create_app(settings: Settings | None = None, registry: ModelRegistry | None = None) -> FastAPI:
    settings = settings or Settings.from_env()
    settings.check()

    @asynccontextmanager
    async def lifespan(app: FastAPI):
        app.state.store = Store(settings.db_path)
        log.info("Freefall Mobile API %s env=%s default_model=%s", __version__, settings.env, settings.default_model)
        checker = None
        if settings.health_interval_s > 0:
            checker = asyncio.create_task(health_loop(app.state.registry, settings.health_interval_s))
        try:
            yield
        finally:
            if checker is not None:
                checker.cancel()
                await asyncio.gather(checker, return_exceptions=True)
            await app.state.tasks.cancel_all()
            app.state.store.close()

    app = FastAPI(title="Freefall Mobile API", version=__version__, lifespan=lifespan,
                  docs_url="/docs" if settings.env == "development" else None, redoc_url=None,
                  openapi_url="/openapi.json" if settings.env == "development" else None)
    app.state.settings = settings
    app.state.registry = registry or ModelRegistry(
        settings.all_models,
        settings.default_model,
        fallback_order=settings.fallback_models,
        max_fallbacks=settings.max_fallbacks,
        local_discovery=settings.local_providers,
        health=HealthMonitor(),
    )
    app.state.tasks = Tasks()
    app.state.last_check = float("-inf")

    # -- middleware and error handlers ------------------------------------
    @app.middleware("http")
    async def request_log(request: Request, call_next):
        rid = request.headers.get("x-request-id", "")[:64] or uuid.uuid4().hex[:16]
        start = time.monotonic()
        response = await call_next(request)
        response.headers["x-request-id"] = rid
        log.info("%s %s %s %.0fms rid=%s", request.method, request.url.path, response.status_code,
                 (time.monotonic() - start) * 1000, rid)
        return response

    @app.exception_handler(ApiError)
    async def api_error(_: Request, exc: ApiError):
        return JSONResponse(exc.body(), status_code=exc.status)

    @app.exception_handler(RequestValidationError)
    async def validation_error(_: Request, exc: RequestValidationError):
        fields = sorted({".".join(str(p) for p in e.get("loc", ())[1:]) or "body" for e in exc.errors()})
        err = ApiError("invalid_request", "The request is not valid: " + ", ".join(fields), 422)
        return JSONResponse(err.body(), status_code=422)

    @app.exception_handler(Exception)
    async def internal_error(_: Request, exc: Exception):
        log.exception("unhandled error: %s", type(exc).__name__)
        err = ApiError("internal_error", "Something went wrong on the server.", 500, True, "Try again.")
        return JSONResponse(err.body(), status_code=500)

    def store(request: Request) -> Store:
        return request.app.state.store

    # -- routes ------------------------------------------------------------
    @app.get("/v1/health")
    async def health(request: Request):
        reg: ModelRegistry = request.app.state.registry
        default = next((m for m in reg.describe() if m["default"]), None)
        return {
            "status": "ok",
            "version": __version__,
            "api_version": 1,
            "env": settings.env,
            "default_model": reg.default,
            "default_model_available": bool(default and default["available"]),
        }

    @app.get("/v1/me")
    async def me(p: Principal = Depends(principal)):
        return {"user_id": p.user_id}

    @app.get("/v1/models")
    async def models(request: Request, _: Principal = Depends(principal)):
        reg: ModelRegistry = request.app.state.registry
        return {
            "models": reg.describe(),
            "fallback": {"max": reg.max_fallbacks, "order": list(reg.fallback_order) or None},
        }

    def provider_view(reg: ModelRegistry, vendor: str) -> dict:
        info = catalog.PROVIDERS[vendor]
        state = reg.health.providers.get(vendor)
        configured = info.key_vendor is None or bool(reg.config.api_key(info.key_vendor))
        status = state.status if state else ("unknown" if configured else "not_configured")
        return {
            "id": vendor,
            "name": info.name,
            "local": info.local,
            "configured": configured,
            "status": status,
            "checked_at": state.checked_at if state else None,
            "models_listed": len(state.models) if state and state.models is not None else None,
        }

    @app.get("/v1/providers")
    async def providers(request: Request, _: Principal = Depends(principal)):
        reg: ModelRegistry = request.app.state.registry
        return {"providers": [provider_view(reg, v) for v in reg.vendors_in_use()]}

    @app.post("/v1/providers/check")
    async def check_now(request: Request, _: Principal = Depends(principal)):
        reg: ModelRegistry = request.app.state.registry
        now = time.monotonic()
        if now - request.app.state.last_check >= CHECK_THROTTLE_S:  # one shared check, whoever asks
            request.app.state.last_check = now
            await check_providers(reg, reg.vendors_in_use())
        return {"providers": [provider_view(reg, v) for v in reg.vendors_in_use()], "models": reg.describe()}

    @app.get("/v1/conversations")
    async def list_conversations(request: Request, q: str | None = None, limit: int = 50,
                                 p: Principal = Depends(principal)):
        convs = await asyncio.to_thread(store(request).list_conversations, p.user_id, limit, (q or "").strip()[:200])
        return {"conversations": [c.dict() for c in convs]}

    @app.post("/v1/conversations", status_code=201)
    async def create_conversation(request: Request, body: NewConversation, p: Principal = Depends(principal)):
        conv = await asyncio.to_thread(store(request).create_conversation, p.user_id, body.title or "New conversation")
        return conv.dict()

    @app.get("/v1/conversations/{conversation_id}")
    async def get_conversation(request: Request, conversation_id: str, p: Principal = Depends(principal)):
        s = store(request)
        conv = await asyncio.to_thread(s.get_conversation, p.user_id, conversation_id)
        if conv is None:
            raise ApiError("not_found", "This conversation does not exist.", 404)
        msgs = await asyncio.to_thread(s.messages, p.user_id, conversation_id)
        return {**conv.dict(), "messages": [message_view(m) for m in msgs]}

    @app.patch("/v1/conversations/{conversation_id}")
    async def rename_conversation(request: Request, conversation_id: str, body: Rename,
                                  p: Principal = Depends(principal)):
        conv = await asyncio.to_thread(store(request).rename_conversation, p.user_id, conversation_id, body.title)
        if conv is None:
            raise ApiError("not_found", "This conversation does not exist.", 404)
        return conv.dict()

    @app.delete("/v1/conversations/{conversation_id}", status_code=204)
    async def delete_conversation(request: Request, conversation_id: str, p: Principal = Depends(principal)):
        if not await asyncio.to_thread(store(request).delete_conversation, p.user_id, conversation_id):
            raise ApiError("not_found", "This conversation does not exist.", 404)
        return None

    @app.post("/v1/tasks/{task_id}/cancel", status_code=202)
    async def cancel_task(request: Request, task_id: str, p: Principal = Depends(principal)):
        if not request.app.state.tasks.cancel(task_id, p.user_id):
            raise ApiError("not_found", "This reply is not running.", 404)
        return {"task_id": task_id, "status": "cancelling"}

    @app.post("/v1/chat")
    async def chat(request: Request, body: ChatRequest, p: Principal = Depends(principal)):
        s = store(request)
        tasks: Tasks = request.app.state.tasks
        text = body.message.strip()
        if not text:
            raise ApiError("invalid_request", "The message is empty.", 422)
        if len(text) > settings.max_message_chars:
            raise ApiError("message_too_long", f"Messages are limited to {settings.max_message_chars} characters.", 413)
        if tasks.active(p.user_id) >= MAX_STREAMS_PER_USER:
            raise ApiError("too_many_streams", "Too many replies are being written at once.", 429, True,
                           "Wait for a reply to finish, or stop one.")
        registry: ModelRegistry = request.app.state.registry
        plan = registry.plan(body.model, body.allow_fallback)

        if body.conversation_id:
            conv = await asyncio.to_thread(s.get_conversation, p.user_id, body.conversation_id)
            if conv is None:
                raise ApiError("not_found", "This conversation does not exist.", 404)
        else:
            conv = await asyncio.to_thread(s.create_conversation, p.user_id, text)

        history = await asyncio.to_thread(s.messages, p.user_id, conv.id, settings.history_messages)
        prompt = [Message("system", settings.system_prompt)]
        prompt += [Message(m.role, m.content) for m in history if m.status == "complete" and m.content.strip()]
        prompt.append(Message("user", text))

        user_msg = await asyncio.to_thread(s.add_message, p.user_id, conv.id, "user", text)
        reply = await asyncio.to_thread(s.add_message, p.user_id, conv.id, "assistant", "", "streaming", plan[0])
        task_id = uuid.uuid4().hex
        queue: asyncio.Queue[bytes | None] = asyncio.Queue()

        async def generate() -> None:
            parts: list[str] = []
            spec = plan[0]
            failed_first: str | None = None  # set once a backup model is answering
            try:
                for i, spec in enumerate(plan):
                    last = i == len(plan) - 1
                    if i > 0:
                        if not registry.status(spec).usable:  # e.g. the same provider just refused its key
                            if last:
                                raise err
                            continue
                        failed_first = plan[0]
                        await queue.put(sse("fallback", {
                            "from_model": plan[0], "from_label": catalog.label(plan[0]),
                            "to_model": spec, "to_label": catalog.label(spec),
                            "code": err.code, "message": err.message,
                        }))
                    try:
                        model = registry.create(spec)
                        async for delta in model.stream(prompt, settings.max_tokens):
                            parts.append(delta)
                            await queue.put(sse("delta", {"text": delta}))
                    except asyncio.CancelledError:
                        raise
                    except Exception as exc:  # provider and network failures
                        err = exc if isinstance(exc, ApiError) else from_provider(exc)
                        registry.health.record_failure(spec, err.code)
                        log.warning("task %s: %s failed: %s (%s)", task_id, spec, err.code, redact(str(exc))[:300])
                        if parts or last or err.code not in FALLBACK_CODES:
                            raise err from None
                        continue
                    registry.health.record_success(spec)
                    break
                u = model.usage()
                await asyncio.to_thread(s.finish_message, p.user_id, reply.id, "".join(parts), "complete",
                                        u.input_tokens, u.output_tokens, spec, failed_first)
                await queue.put(sse("done", {
                    "message_id": reply.id,
                    "model": spec,
                    "model_label": catalog.label(spec),
                    "usage": {"input_tokens": u.input_tokens, "output_tokens": u.output_tokens},
                    "truncated": u.truncated,
                }))
            except asyncio.CancelledError:
                await asyncio.to_thread(s.finish_message, p.user_id, reply.id, "".join(parts), "cancelled",
                                        None, None, spec, failed_first)
                await queue.put(sse("cancelled", {"message_id": reply.id}))
                log.info("task %s cancelled after %d chars", task_id, sum(map(len, parts)))
            except Exception as exc:
                final = exc if isinstance(exc, ApiError) else None
                if final is None:
                    log.exception("task %s: unexpected error: %s", task_id, type(exc).__name__)
                    final = ApiError("internal_error", "Something went wrong on the server.", 500, True, "Try again.")
                elif not parts and (failed_first is not None or (len(plan) > 1 and final.code in FALLBACK_CODES)):
                    final = ApiError("no_model_available", "No model could answer right now.", 503, True,
                                     "Try again in a minute, or pick another model in Settings.")
                await asyncio.to_thread(s.finish_message, p.user_id, reply.id, "".join(parts), "error",
                                        None, None, spec, failed_first)
                await queue.put(sse("error", final.body()["error"]))
            finally:
                tasks.remove(task_id)
                await queue.put(None)

        task = asyncio.create_task(generate(), name=f"chat-{task_id}")
        tasks.add(task_id, p.user_id, task)

        async def events():
            try:
                yield sse("task", {
                    "task_id": task_id,
                    "conversation_id": conv.id,
                    "user_message_id": user_msg.id,
                    "assistant_message_id": reply.id,
                    "model": plan[0],
                    "model_label": catalog.label(plan[0]),
                })
                while (item := await queue.get()) is not None:
                    yield item
            finally:
                if not task.done():  # the client went away: stop paying for tokens nobody reads
                    task.cancel()

        return StreamingResponse(events(), media_type="text/event-stream",
                                 headers={"Cache-Control": "no-cache", "X-Accel-Buffering": "no"})

    return app
