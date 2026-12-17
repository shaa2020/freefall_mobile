"""Every provider path, end to end, against local stand-ins for the vendors' APIs.

The mobile API -> FreefallModel -> the brain's own adapter (OpenAI Responses,
Gemini, OpenRouter, Ollama/LM Studio chat completions) -> this test server.
The same server answers the health checks (GET .../models), so this also
proves which header carries each key and that local models are discovered.
"""

from __future__ import annotations

import json
import socket
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlsplit

import pytest
from fastapi.testclient import TestClient
from freefall.config import Config

from conftest import read_events
from freefall_mobile_api.app import create_app
from freefall_mobile_api.health import HealthMonitor
from freefall_mobile_api.providers import ModelRegistry
from freefall_mobile_api.settings import Settings

KEYS = {
    "ANTHROPIC_API_KEY": "sk-ant-test-0000000000000000000000",
    "OPENAI_API_KEY": "sk-openai-test-00000000000000000000",
    "GEMINI_API_KEY": "gemini-test-0000000000000000000000",
    "OPENROUTER_API_KEY": "sk-or-test-000000000000000000000000",
}
SEEN: list[dict] = []
REJECT_KEYS: set[str] = set()

MODEL_LISTS = {
    "/anthropic/v1/models": {"data": [{"id": "claude-opus-5-5"}, {"id": "claude-haiku-5-5"}]},
    "/openai/v1/models": {"data": [{"id": "gpt-6-luna"}, {"id": "gpt-6-astra"}]},
    "/gemini/v1beta/models": {"models": [{"name": "models/gemini-3.1-flash-lite"}]},
    "/openrouter/api/v1/models": {"data": [{"id": "anthropic/claude-haiku-5.5"}]},
    "/ollama/v1/models": {"data": [{"id": "llama3.2:latest"}, {"id": "nomic-embed-text:latest"}]},
}


def chunks_openai_chat(words: list[str]) -> list[dict]:
    out = [{"choices": [{"delta": {"content": w}}]} for w in words]
    out.append({"choices": [{"delta": {}, "finish_reason": "stop"}]})
    out.append({"choices": [], "usage": {"prompt_tokens": 11, "completion_tokens": len(words)}})
    return out


class FakeVendors(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def _key(self) -> str | None:
        auth = self.headers.get("authorization", "")
        return (self.headers.get("x-api-key") or self.headers.get("x-goog-api-key")
                or (auth[7:] if auth.lower().startswith("bearer ") else None))

    def _record(self, body=None):
        parts = urlsplit(self.path)
        SEEN.append({"method": self.command, "path": parts.path, "query": parse_qs(parts.query),
                     "headers": dict(self.headers), "body": body})

    def _json(self, status: int, obj: dict):
        data = json.dumps(obj).encode()
        self.send_response(status)
        self.send_header("content-type", "application/json")
        self.send_header("content-length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def do_GET(self):
        self._record()
        path = urlsplit(self.path).path
        if self._key() in REJECT_KEYS:
            return self._json(401, {"error": {"message": "invalid key"}})
        if path in MODEL_LISTS:
            return self._json(200, MODEL_LISTS[path])
        self._json(404, {"error": {"message": "no such path"}})

    def do_POST(self):
        body = json.loads(self.rfile.read(int(self.headers["content-length"])))
        self._record(body)
        path = urlsplit(self.path).path
        if self._key() in REJECT_KEYS:
            return self._json(401, {"error": {"message": "invalid key"}})
        if path == "/openai/v1/responses":
            events = [{"type": "response.output_text.delta", "delta": w} for w in ("Hi ", "from ", "OpenAI.")]
            events.append({"type": "response.completed",
                           "response": {"usage": {"input_tokens": 21, "output_tokens": 3}}})
        elif path.startswith("/gemini/v1beta/models/") and path.endswith(":streamGenerateContent"):
            events = [{"candidates": [{"content": {"parts": [{"text": w}]}}]} for w in ("Hi ", "from ", "Gemini.")]
            events.append({"candidates": [{"content": {"parts": []}, "finishReason": "STOP"}],
                           "usageMetadata": {"promptTokenCount": 31, "candidatesTokenCount": 3}})
        elif path in ("/openrouter/api/v1/chat/completions", "/ollama/v1/chat/completions"):
            who = "OpenRouter." if path.startswith("/openrouter") else "Ollama."
            events = chunks_openai_chat(["Hi ", "from ", who])
        else:
            return self._json(404, {"error": {"message": "no such path"}})
        self.send_response(200)
        self.send_header("content-type", "text/event-stream")
        self.end_headers()
        for ev in events:
            self.wfile.write(f"data: {json.dumps(ev)}\n\n".encode())
            self.wfile.flush()
        if not path.startswith("/gemini"):
            self.wfile.write(b"data: [DONE]\n\n")


@pytest.fixture(scope="module")
def vendor_base():
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        port = s.getsockname()[1]
    server = ThreadingHTTPServer(("127.0.0.1", port), FakeVendors)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    time.sleep(0.05)
    yield f"http://127.0.0.1:{port}"
    server.shutdown()


MODELS = (
    "anthropic:claude-opus-5-5",
    "openai:gpt-6-luna",
    "gemini:gemini-3.1-flash-lite",
    "openrouter:anthropic/claude-haiku-5.5",
    "openai:gpt-9-does-not-exist",
)


@pytest.fixture
def api(tmp_path, monkeypatch, vendor_base):
    for name, value in KEYS.items():
        monkeypatch.setenv(name, value)
    for name in ("FREEFALL_OLLAMA_BASE_URL", "FREEFALL_OPENAI_BASE_URL", "OLLAMA_API_KEY"):
        monkeypatch.delenv(name, raising=False)
    REJECT_KEYS.clear()
    SEEN.clear()
    config = Config()
    config.base_urls.update({
        "anthropic": f"{vendor_base}/anthropic/v1",
        "openai": f"{vendor_base}/openai/v1",
        "gemini": f"{vendor_base}/gemini/v1beta",
        "openrouter": f"{vendor_base}/openrouter/api/v1",
        "ollama": f"{vendor_base}/ollama/v1",
        "lmstudio": "http://127.0.0.1:9/v1",  # nothing listens on the discard port
    })
    settings = Settings(db_path=tmp_path / "db.sqlite3", default_model=MODELS[0], allowed_models=MODELS)
    registry = ModelRegistry(settings.all_models, settings.default_model, config,
                             local_discovery=("ollama", "lmstudio"), health=HealthMonitor(config))
    with TestClient(create_app(settings, registry)) as client:
        yield client


def chat(client, **body) -> list[tuple[str, dict]]:
    with client.stream("POST", "/v1/chat", json={"message": "Hello", **body}) as r:
        assert r.status_code == 200, r.read()
        return read_events(r)


def text_of(events) -> str:
    return "".join(d["text"] for n, d in events if n == "delta")


@pytest.mark.parametrize("model,reply,usage,path,key_header", [
    ("openai:gpt-6-luna", "Hi from OpenAI.", (21, 3), "/openai/v1/responses", "authorization"),
    ("gemini:gemini-3.1-flash-lite", "Hi from Gemini.", (31, 3),
     "/gemini/v1beta/models/gemini-3.1-flash-lite:streamGenerateContent", "x-goog-api-key"),
    ("openrouter:anthropic/claude-haiku-5.5", "Hi from OpenRouter.", (11, 3),
     "/openrouter/api/v1/chat/completions", "authorization"),
])
def test_cloud_provider_paths(api, model, reply, usage, path, key_header):
    events = chat(api, model=model)
    assert [n for n, _ in events][-1] == "done", events
    assert text_of(events) == reply
    done = events[-1][1]
    assert done["model"] == model and (done["usage"]["input_tokens"], done["usage"]["output_tokens"]) == usage
    sent = [r for r in SEEN if r["path"] == path][-1]
    headers = {k.lower(): v for k, v in sent["headers"].items()}
    assert key_header in headers and "test" in headers[key_header]
    assert "Hello" in json.dumps(sent["body"]) and "Freefall" in json.dumps(sent["body"])
    assert all("test-0000" not in str(r["query"]) for r in SEEN)  # keys never in a URL
    conv = api.get(f"/v1/conversations/{events[0][1]['conversation_id']}").json()
    assert "test-0000" not in json.dumps(conv) and conv["messages"][1]["model"] == model


def test_health_check_lists_models_with_each_vendors_key_header(api):
    body = api.post("/v1/providers/check").json()
    providers = {p["id"]: p for p in body["providers"]}
    assert providers["anthropic"]["status"] == "ready" and providers["anthropic"]["models_listed"] == 2
    assert providers["gemini"]["status"] == "ready"
    assert providers["lmstudio"]["status"] == "unreachable" and providers["lmstudio"]["local"] is True
    gets = {r["path"]: {k.lower(): v for k, v in r["headers"].items()} for r in SEEN if r["method"] == "GET"}
    assert gets["/anthropic/v1/models"]["x-api-key"] == KEYS["ANTHROPIC_API_KEY"]
    assert gets["/anthropic/v1/models"]["anthropic-version"]
    assert gets["/gemini/v1beta/models"]["x-goog-api-key"] == KEYS["GEMINI_API_KEY"]
    assert gets["/openai/v1/models"]["authorization"] == "Bearer " + KEYS["OPENAI_API_KEY"]
    assert "authorization" not in gets["/ollama/v1/models"]  # no key goes to a local server unasked
    assert "test-0000" not in json.dumps(body)

    models = {m["id"]: m for m in body["models"]}
    assert models["anthropic:claude-opus-5-5"]["status"] == "ready"
    assert models["openai:gpt-9-does-not-exist"]["status"] == "not_found"
    assert models["openai:gpt-9-does-not-exist"]["available"] is False


def test_local_models_are_discovered_and_answer(api):
    api.post("/v1/providers/check")
    models = {m["id"]: m for m in api.get("/v1/models").json()["models"]}
    assert "ollama:llama3.2:latest" in models  # what Ollama listed
    assert not any("embed" in m for m in models)  # embedding models are not chat models
    assert models["ollama:llama3.2:latest"]["local"] is True
    events = chat(api, model="ollama:llama3.2:latest")
    assert text_of(events) == "Hi from Ollama." and events[-1][1]["model"] == "ollama:llama3.2:latest"
    sent = [r for r in SEEN if r["path"] == "/ollama/v1/chat/completions"][-1]
    assert sent["body"]["model"] == "llama3.2:latest"


def test_rejected_key_is_reported_and_fallback_moves_on(api):
    REJECT_KEYS.add(KEYS["ANTHROPIC_API_KEY"])
    events = chat(api, allow_fallback=True)  # default: Claude, whose key is now refused
    names = [n for n, _ in events]
    assert names[:2] == ["task", "fallback"] and names[-1] == "done"
    fb = events[1][1]
    assert fb["code"] == "provider_auth" and fb["to_model"] == "openai:gpt-6-luna"
    assert text_of(events) == "Hi from OpenAI."
    models = {m["id"]: m for m in api.get("/v1/models").json()["models"]}
    assert models["anthropic:claude-opus-5-5"]["status"] == "key_rejected"
    assert "refused" in models["anthropic:claude-opus-5-5"]["status_message"]


def test_check_is_throttled(api):
    api.post("/v1/providers/check")
    first = len([r for r in SEEN if r["method"] == "GET"])
    api.post("/v1/providers/check")
    assert len([r for r in SEEN if r["method"] == "GET"]) == first
