from __future__ import annotations

import threading
import time

import pytest

from conftest import ALICE, BOB, auth, make_client, read_events
from freefall_mobile_api.settings import Settings, SettingsError


def chat(client, message, headers=None, **extra):
    with client.stream("POST", "/v1/chat", json={"message": message, **extra}, headers=headers or {}) as r:
        assert r.status_code == 200, r.read()
        assert r.headers["content-type"].startswith("text/event-stream")
        return read_events(r)


def test_health_is_public_and_reports_version(client):
    r = client.get("/v1/health")
    assert r.status_code == 200
    body = r.json()
    assert body["status"] == "ok" and body["api_version"] == 1 and body["default_model"] == "dev:echo"
    assert body["default_model_available"] is True
    assert r.headers["x-request-id"]


def test_chat_streams_and_persists(client):
    events = chat(client, "Hello there")
    names = [e[0] for e in events]
    assert names[0] == "task" and names[-1] == "done" and "delta" in names
    task = events[0][1]
    text = "".join(d["text"] for n, d in events if n == "delta")
    assert "You said: Hello there" in text
    conv = client.get(f"/v1/conversations/{task['conversation_id']}").json()
    assert conv["title"] == "Hello there"
    assert [(m["role"], m["status"]) for m in conv["messages"]] == [("user", "complete"), ("assistant", "complete")]
    assert conv["messages"][1]["content"] == text
    assert conv["messages"][1]["id"] == task["assistant_message_id"]
    assert events[-1][1]["usage"]["output_tokens"] > 0


def test_conversation_continues_with_history(client):
    first = chat(client, "one")[0][1]["conversation_id"]
    events = chat(client, "two", conversation_id=first)
    text = "".join(d["text"] for n, d in events if n == "delta")
    assert "message 2 in this conversation" in text
    assert len(client.get(f"/v1/conversations/{first}").json()["messages"]) == 4


def test_conversation_crud_and_search(client):
    c = client.post("/v1/conversations", json={"title": "Trip to Lisbon"}).json()
    chat(client, "pack a raincoat", conversation_id=c["id"])
    chat(client, "unrelated")
    assert [x["id"] for x in client.get("/v1/conversations", params={"q": "raincoat"}).json()["conversations"]] == [c["id"]]
    assert client.patch(f"/v1/conversations/{c['id']}", json={"title": "Lisbon"}).json()["title"] == "Lisbon"
    assert client.delete(f"/v1/conversations/{c['id']}").status_code == 204
    assert client.get(f"/v1/conversations/{c['id']}").status_code == 404
    assert len(client.get("/v1/conversations").json()["conversations"]) == 1


def test_search_wildcards_are_literal(client):
    chat(client, "100% sure")
    chat(client, "plain")
    assert len(client.get("/v1/conversations", params={"q": "%"}).json()["conversations"]) == 1


def test_validation_errors_are_structured(client):
    r = client.post("/v1/chat", json={"message": ""})
    assert r.status_code == 422 and r.json()["error"]["code"] == "invalid_request"
    r = client.post("/v1/chat", json={"message": "   "})
    assert r.status_code == 422
    r = client.post("/v1/chat", json={"message": "x" * 40000})
    assert r.status_code == 413 and r.json()["error"]["code"] == "message_too_long"
    r = client.post("/v1/chat", json={"message": "hi", "model": "openai:not-offered"})
    assert r.status_code == 400 and r.json()["error"]["code"] == "model_not_allowed"
    r = client.post("/v1/chat", json={"message": "hi", "conversation_id": "nope"})
    assert r.status_code == 404 and r.json()["error"]["code"] == "not_found"


def test_model_without_key_is_refused_before_streaming(client, monkeypatch):
    for name in ("ANTHROPIC_API_KEY", "CLAUDE_API_KEY"):
        monkeypatch.delenv(name, raising=False)
    r = client.post("/v1/chat", json={"message": "hi", "model": "anthropic:claude-opus-5-5"})
    assert r.status_code == 503 and r.json()["error"]["code"] == "provider_not_configured"
    models = {m["id"]: m for m in client.get("/v1/models").json()["models"]}
    assert models["anthropic:claude-opus-5-5"]["available"] is False
    assert models["dev:echo"]["default"] is True


@pytest.mark.parametrize("status, code, retryable", [(429, "provider_rate_limited", True), (401, "provider_auth", False)])
def test_provider_errors_end_the_stream_with_an_error_event(client, status, code, retryable):
    events = chat(client, "hi", model=f"test:fail:{status}")
    name, err = events[-1]
    assert name == "error" and err["code"] == code and err["retryable"] is retryable
    conv = client.get(f"/v1/conversations/{events[0][1]['conversation_id']}").json()
    assert conv["messages"][1]["status"] == "error" and conv["messages"][1]["content"] == "partial "


def test_failed_reply_is_left_out_of_the_next_prompt(client):
    conv = chat(client, "first", model="test:fail:429")[0][1]["conversation_id"]
    text = "".join(d["text"] for n, d in chat(client, "second", conversation_id=conv) if n == "delta")
    assert "message 2" in text  # the errored assistant turn is not replayed


def test_cancel_stops_the_reply_and_keeps_the_partial_text(client):
    result: dict = {}

    def run():
        with client.stream("POST", "/v1/chat", json={"message": "long", "model": "test:slow"}) as r:
            result["events"] = read_events(r)

    t = threading.Thread(target=run)
    t.start()
    task_id = None
    for _ in range(100):
        time.sleep(0.05)
        running = client.app.state.tasks._running
        if running:
            task_id = next(iter(running))
            break
    assert task_id
    time.sleep(0.1)
    r = client.post(f"/v1/tasks/{task_id}/cancel")
    assert r.status_code == 202
    t.join(10)
    events = result["events"]
    assert events[-1][0] == "cancelled"
    conv = client.get(f"/v1/conversations/{events[0][1]['conversation_id']}").json()
    reply = conv["messages"][1]
    assert reply["status"] == "cancelled" and reply["content"].startswith("w0 ")
    assert client.post(f"/v1/tasks/{task_id}/cancel").status_code == 404


def test_tenant_isolation(multi_user):
    c = multi_user
    conv = chat(c, "alice's secret", headers=auth(ALICE))[0][1]["conversation_id"]
    assert c.get("/v1/me", headers=auth(ALICE)).json() == {"user_id": "alice"}
    assert c.get("/v1/conversations", headers=auth(BOB)).json()["conversations"] == []
    assert c.get(f"/v1/conversations/{conv}", headers=auth(BOB)).status_code == 404
    assert c.get("/v1/conversations", headers=auth(BOB), params={"q": "secret"}).json()["conversations"] == []
    assert c.delete(f"/v1/conversations/{conv}", headers=auth(BOB)).status_code == 404
    assert c.patch(f"/v1/conversations/{conv}", json={"title": "x"}, headers=auth(BOB)).status_code == 404
    r = c.post("/v1/chat", json={"message": "hi", "conversation_id": conv}, headers=auth(BOB))
    assert r.status_code == 404
    assert len(c.get(f"/v1/conversations/{conv}", headers=auth(ALICE)).json()["messages"]) == 2


def test_tokens_are_required_when_configured(multi_user):
    c = multi_user
    assert c.get("/v1/conversations").status_code == 401
    r = c.get("/v1/conversations", headers=auth("x" * 40))
    assert r.status_code == 401 and r.json()["error"]["code"] == "unauthorized"
    assert c.get("/v1/conversations", headers={"Authorization": "Basic abc"}).status_code == 401
    assert c.get("/v1/health").status_code == 200


def test_settings_refuse_unsafe_environments():
    with pytest.raises(SettingsError):
        Settings.from_env({"FFM_ENV": "production"})  # no tokens
    with pytest.raises(SettingsError):
        Settings.from_env({"FFM_ENV": "staging", "FFM_API_TOKENS": "alice:short"})
    with pytest.raises(SettingsError):
        Settings.from_env({"FFM_ENV": "production", "FFM_API_TOKENS": f"alice:{ALICE}", "FFM_ALLOWED_MODELS": "dev:echo"})
    prod = Settings.from_env({"FFM_ENV": "production", "FFM_API_TOKENS": f"alice:{ALICE}"})
    assert "dev:echo" not in prod.all_models and not prod.dev_auth
    assert Settings.from_env({}).dev_auth


def test_docs_are_hidden_outside_development(tmp_path):
    with make_client(tmp_path, env="staging", api_tokens={ALICE: "alice"}) as c:
        assert c.get("/docs").status_code == 404
        assert c.get("/openapi.json").status_code == 404


def test_concurrent_stream_limit(client):
    client.app.state.tasks._per_user["dev-user"] = 3
    r = client.post("/v1/chat", json={"message": "hi"})
    assert r.status_code == 429 and r.json()["error"]["code"] == "too_many_streams"


def test_model_settings_from_the_environment():
    s = Settings.from_env({"FFM_DB_PATH": ":memory:"})
    assert "openai:gpt-6-luna" in s.allowed_models and "dev:echo" in s.allowed_models
    assert s.local_providers == ("ollama", "lmstudio")  # looked for on this machine in development
    s = Settings.from_env({"FFM_ENV": "production", "FFM_API_TOKENS": "u:" + "t" * 40})
    assert s.local_providers == () and not any(m.startswith("dev:") for m in s.all_models)
    s = Settings.from_env({"FFM_LOCAL_PROVIDERS": "", "FFM_FALLBACK_MODELS": "openai:gpt-6-luna",
                           "FFM_MAX_FALLBACKS": "1"})
    assert s.local_providers == () and s.fallback_models == ("openai:gpt-6-luna",) and s.max_fallbacks == 1
    with pytest.raises(SettingsError, match="unknown model provider"):
        Settings.from_env({"FFM_ALLOWED_MODELS": "chatgpt:gpt-6"})
    with pytest.raises(SettingsError, match="unknown model provider"):
        Settings.from_env({"FFM_FALLBACK_MODELS": "nope:model"})
    with pytest.raises(SettingsError, match="FFM_LOCAL_PROVIDERS"):
        Settings.from_env({"FFM_LOCAL_PROVIDERS": "vllm"})


def test_database_from_an_earlier_version_is_upgraded(tmp_path):
    import sqlite3

    from freefall_mobile_api.store import Store

    path = tmp_path / "old.sqlite3"
    db = sqlite3.connect(path)
    db.executescript("""
    CREATE TABLE conversations (id TEXT PRIMARY KEY, user_id TEXT NOT NULL, title TEXT NOT NULL,
      created_at REAL NOT NULL, updated_at REAL NOT NULL);
    CREATE TABLE messages (id TEXT PRIMARY KEY, conversation_id TEXT NOT NULL, user_id TEXT NOT NULL,
      role TEXT NOT NULL, content TEXT NOT NULL, status TEXT NOT NULL, model TEXT,
      input_tokens INTEGER, output_tokens INTEGER, created_at REAL NOT NULL);
    INSERT INTO conversations VALUES ('c1', 'u', 'Old', 1, 1);
    INSERT INTO messages VALUES ('m1', 'c1', 'u', 'assistant', 'old reply', 'complete', 'dev:echo', 1, 1, 1);
    """)
    db.close()
    store = Store(path)
    [old] = store.messages("u", "c1")
    assert old.content == "old reply" and old.fallback_from is None
    store.finish_message("u", "m1", "new", "complete", 1, 2, "test:ok", "test:prefail:503")
    [new] = store.messages("u", "c1")
    assert (new.model, new.fallback_from) == ("test:ok", "test:prefail:503")
    store.close()
