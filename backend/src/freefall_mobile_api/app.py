"""HTTP API (v1).

Routes
  GET    /v1/health                      public liveness + version
  GET    /v1/me                          who the server thinks you are
  GET    /v1/models                      models this server offers
  GET    /v1/conversations[?q=]          your conversations, newest first
  POST   /v1/conversations               create one
  GET    /v1/conversations/{id}          one conversation with its messages
  PATCH  /v1/conversations/{id}          rename
  DELETE /v1/conversations/{id}          delete with its messages
  POST   /v1/chat                        send a message; Server-Sent Events reply
  POST   /v1/tasks/{task_id}/cancel      stop a reply that is being written

/v1/chat events (each `event: <name>` + `data: <json>`):
  task       {task_id, conversation_id, user_message_id, assistant_message_id, model}
  delta      {text}
  done       {message_id, usage: {input_tokens, output_tokens}, truncated}
  error      {code, message, retryable, next_step}
  cancelled  {message_id}
Exactly one of done / error / cancelled ends the stream.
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

from . import __version__
from .auth import Principal, principal
from .errors import ApiError, from_provider
from .providers import ModelRegistry
from .settings import Settings
from .store import Store

log = logging.getLogger("freefall_mobile_api")

MAX_STREAMS_PER_USER = 3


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


def create_app(settings: Settings | None = None, registry: ModelRegistry | None = None) -> FastAPI:
    settings = settings or Settings.from_env()
    settings.check()

    @asynccontextmanager
    async def lifespan(app: FastAPI):
        app.state.store = Store(settings.db_path)
        log.info("Freefall Mobile API %s env=%s default_model=%s", __version__, settings.env, settings.default_model)
        try:
            yield
        finally:
            await app.state.tasks.cancel_all()
            app.state.store.close()

    app = FastAPI(title="Freefall Mobile API", version=__version__, lifespan=lifespan,
                  docs_url="/docs" if settings.env == "development" else None, redoc_url=None,
                  openapi_url="/openapi.json" if settings.env == "development" else None)
    app.state.settings = settings
    app.state.registry = registry or ModelRegistry(settings.all_models, settings.default_model)
    app.state.tasks = Tasks()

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
        return {"models": request.app.state.registry.describe()}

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
        return {**conv.dict(), "messages": [m.dict() for m in msgs]}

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
        model = request.app.state.registry.create(body.model)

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
        reply = await asyncio.to_thread(s.add_message, p.user_id, conv.id, "assistant", "", "streaming", model.spec)
        task_id = uuid.uuid4().hex
        queue: asyncio.Queue[bytes | None] = asyncio.Queue()

        async def generate() -> None:
            parts: list[str] = []
            try:
                async for delta in model.stream(prompt, settings.max_tokens):
                    parts.append(delta)
                    await queue.put(sse("delta", {"text": delta}))
                u = model.usage()
                await asyncio.to_thread(s.finish_message, p.user_id, reply.id, "".join(parts), "complete",
                                        u.input_tokens, u.output_tokens)
                await queue.put(sse("done", {
                    "message_id": reply.id,
                    "usage": {"input_tokens": u.input_tokens, "output_tokens": u.output_tokens},
                    "truncated": u.truncated,
                }))
            except asyncio.CancelledError:
                await asyncio.to_thread(s.finish_message, p.user_id, reply.id, "".join(parts), "cancelled")
                await queue.put(sse("cancelled", {"message_id": reply.id}))
                log.info("task %s cancelled after %d chars", task_id, sum(map(len, parts)))
            except Exception as exc:  # provider and network failures end the stream with an error event
                err = from_provider(exc)
                log.warning("task %s failed: %s (%s)", task_id, err.code, redact(str(exc))[:300])
                await asyncio.to_thread(s.finish_message, p.user_id, reply.id, "".join(parts), "error")
                await queue.put(sse("error", err.body()["error"]))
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
                    "model": model.spec,
                })
                while (item := await queue.get()) is not None:
                    yield item
            finally:
                if not task.done():  # the client went away: stop paying for tokens nobody reads
                    task.cancel()

        return StreamingResponse(events(), media_type="text/event-stream",
                                 headers={"Cache-Control": "no-cache", "X-Accel-Buffering": "no"})

    return app
