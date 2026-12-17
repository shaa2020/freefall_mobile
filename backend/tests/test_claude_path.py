"""The real Claude path, end to end, against a local stand-in for the Messages API.

The mobile API -> FreefallModel -> freefall.providers.anthropic (httpx, SSE) ->
this test server. Proves the brain's adapter is wired correctly: the key goes
in x-api-key and never to the client, deltas stream through, usage is stored.
"""

from __future__ import annotations

import json
import socket
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

from fastapi.testclient import TestClient
from freefall.config import Config

from conftest import read_events
from freefall_mobile_api.app import create_app
from freefall_mobile_api.providers import ModelRegistry
from freefall_mobile_api.settings import Settings

SEEN: list[dict] = []


class FakeAnthropic(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def do_POST(self):
        body = json.loads(self.rfile.read(int(self.headers["content-length"])))
        SEEN.append({"path": self.path, "key": self.headers.get("x-api-key"), "body": body})
        self.send_response(200)
        self.send_header("content-type", "text/event-stream")
        self.end_headers()
        events = [
            {"type": "message_start", "message": {"usage": {"input_tokens": 42}}},
            {"type": "content_block_delta", "delta": {"type": "text_delta", "text": "Hello "}},
            {"type": "content_block_delta", "delta": {"type": "text_delta", "text": "from Claude."}},
            {"type": "message_delta", "delta": {"stop_reason": "end_turn"}, "usage": {"output_tokens": 5}},
            {"type": "message_stop"},
        ]
        for ev in events:
            self.wfile.write(f"event: {ev['type']}\ndata: {json.dumps(ev)}\n\n".encode())
            self.wfile.flush()


def test_chat_through_the_freefall_anthropic_adapter(tmp_path, monkeypatch):
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        port = s.getsockname()[1]
    server = ThreadingHTTPServer(("127.0.0.1", port), FakeAnthropic)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    time.sleep(0.05)
    try:
        monkeypatch.setenv("ANTHROPIC_API_KEY", "sk-ant-test-0000000000000000000000")
        config = Config()
        config.base_urls["anthropic"] = f"http://127.0.0.1:{port}/v1"
        settings = Settings(db_path=tmp_path / "db.sqlite3", default_model="anthropic:claude-opus-5-5",
                            allowed_models=("anthropic:claude-opus-5-5",))
        app = create_app(settings, ModelRegistry(settings.all_models, settings.default_model, config))
        with TestClient(app) as client:
            with client.stream("POST", "/v1/chat", json={"message": "Hi Claude"}) as r:
                events = read_events(r)
            assert [n for n, _ in events] == ["task", "delta", "delta", "done"]
            assert "".join(d["text"] for n, d in events if n == "delta") == "Hello from Claude."
            assert events[-1][1]["usage"] == {"input_tokens": 42, "output_tokens": 5}
            sent = SEEN[-1]
            assert sent["path"] == "/v1/messages" and sent["key"].startswith("sk-ant-test")
            assert sent["body"]["model"] == "claude-opus-5-5" and sent["body"]["stream"] is True
            assert sent["body"]["messages"][-1]["content"][0]["text"] == "Hi Claude"
            assert "Freefall" in sent["body"]["system"]
            conv = client.get(f"/v1/conversations/{events[0][1]['conversation_id']}").json()
            assert conv["messages"][1]["input_tokens"] == 42
            assert "sk-ant" not in json.dumps(conv)
    finally:
        server.shutdown()
