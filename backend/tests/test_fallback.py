"""Model fallback: when it happens, when it must not, and what the client is told."""

from __future__ import annotations

import pytest
from fastapi.testclient import TestClient
from freefall.config import Config

from conftest import TestRegistry, read_events
from freefall_mobile_api.app import create_app
from freefall_mobile_api.providers import ModelRegistry
from freefall_mobile_api.settings import Settings

# Offered order = fallback order: 503 is asked first, 529 fails the same way, test:ok answers.
MODELS = ("test:prefail:503", "test:prefail:529", "test:ok", "test:fail:429", "test:ok2", "dev:echo")


@pytest.fixture
def client(tmp_path):
    settings = Settings(db_path=tmp_path / "db.sqlite3", default_model="test:prefail:503", allowed_models=MODELS)
    registry = TestRegistry(settings.all_models, settings.default_model, Config())
    with TestClient(create_app(settings, registry)) as c:
        yield c


def chat(client, **body):
    with client.stream("POST", "/v1/chat", json={"message": "hello", **body}) as r:
        assert r.status_code == 200, r.read()
        return read_events(r)


def test_backup_model_answers_when_the_chosen_one_fails_first(client):
    events = chat(client, allow_fallback=True)
    assert [n for n, _ in events] == ["task", "fallback", "fallback", "delta", "delta", "done"]
    task, fb1, fb2, done = events[0][1], events[1][1], events[2][1], events[-1][1]
    assert task["model"] == "test:prefail:503"
    assert (fb1["from_model"], fb1["to_model"], fb1["code"]) == ("test:prefail:503", "test:prefail:529",
                                                                "provider_unavailable")
    assert (fb2["from_model"], fb2["to_model"]) == ("test:prefail:503", "test:ok")
    assert done["model"] == "test:ok" and done["usage"] == {"input_tokens": 10, "output_tokens": 2}
    assert "".join(d["text"] for n, d in events if n == "delta") == "Backup answer."
    conv = client.get(f"/v1/conversations/{task['conversation_id']}").json()
    reply = conv["messages"][1]
    assert (reply["status"], reply["model"], reply["fallback_from"]) == ("complete", "test:ok", "test:prefail:503")
    assert reply["model_label"] == "ok" and reply["fallback_from_label"] == "prefail:503"


def test_at_most_max_fallbacks_are_tried(tmp_path):
    settings = Settings(db_path=tmp_path / "db.sqlite3", default_model="test:prefail:503",
                        allowed_models=MODELS, max_fallbacks=1)
    registry = TestRegistry(settings.all_models, settings.default_model, Config(), max_fallbacks=1)
    with TestClient(create_app(settings, registry)) as c:
        events = chat(c, allow_fallback=True)
    assert [n for n, _ in events] == ["task", "fallback", "error"]
    assert events[-1][1]["code"] == "no_model_available"


def test_no_fallback_unless_the_client_asks(client):
    events = chat(client)
    assert [n for n, _ in events] == ["task", "error"]
    assert events[-1][1]["code"] == "provider_unavailable"


def test_never_switches_after_text_was_written(client):
    events = chat(client, model="test:fail:429", allow_fallback=True)
    assert [n for n, _ in events][-1] == "error" and "fallback" not in [n for n, _ in events]
    assert events[-1][1]["code"] == "provider_rate_limited"  # the real reason, not "no model available"


def test_all_models_failing_is_one_clear_error(tmp_path):
    settings = Settings(db_path=tmp_path / "db.sqlite3", default_model="test:prefail:503",
                        allowed_models=("test:prefail:503", "test:prefail:502"))
    registry = TestRegistry(settings.all_models, settings.default_model, Config())
    with TestClient(create_app(settings, registry)) as c:
        events = chat(c, allow_fallback=True)
    assert [n for n, _ in events] == ["task", "fallback", "error"]
    assert events[-1][1]["code"] == "no_model_available" and events[-1][1]["retryable"] is True


def test_a_failed_model_is_degraded_and_skipped_next_time(client):
    chat(client, allow_fallback=True)
    models = {m["id"]: m for m in client.get("/v1/models").json()["models"]}
    assert models["test:prefail:503"]["status"] == "degraded"
    assert models["test:prefail:503"]["available"] is True  # still selectable, just not a backup
    events = chat(client, model="test:ok", allow_fallback=True)
    assert events[-1][0] == "done"


# -- plan(): the rules, on real provider specs ----------------------------------
SPECS = (
    "anthropic:claude-opus-5-5",
    "anthropic:claude-haiku-5-5",
    "openai:gpt-6-luna",
    "gemini:gemini-3.1-flash-lite",
    "ollama:llama3.2",
    "lmstudio:qwen3-8b",
    "dev:echo",
)


@pytest.fixture
def registry(monkeypatch):
    for name in ("ANTHROPIC_API_KEY", "CLAUDE_API_KEY", "OPENAI_API_KEY", "GEMINI_API_KEY", "GOOGLE_API_KEY"):
        monkeypatch.delenv(name, raising=False)
    monkeypatch.setenv("ANTHROPIC_API_KEY", "sk-ant-test-000000000000000000000")
    monkeypatch.setenv("OPENAI_API_KEY", "sk-test-000000000000000000000000")
    return ModelRegistry(SPECS, "anthropic:claude-opus-5-5", Config(), max_fallbacks=2)


def test_plan_without_fallback_is_just_the_chosen_model(registry):
    assert registry.plan(None, False) == ["anthropic:claude-opus-5-5"]


def test_plan_skips_providers_without_a_key_and_development_models(registry):
    plan = registry.plan("anthropic:claude-opus-5-5", True)
    assert plan == ["anthropic:claude-opus-5-5", "anthropic:claude-haiku-5-5", "openai:gpt-6-luna"]
    assert "gemini:gemini-3.1-flash-lite" not in plan and "dev:echo" not in plan


def test_a_local_model_never_falls_back_to_the_cloud(registry):
    assert registry.plan("ollama:llama3.2", True) == ["ollama:llama3.2", "lmstudio:qwen3-8b"]


def test_the_operator_order_is_followed(registry):
    registry.fallback_order = ("openai:gpt-6-luna", "ollama:llama3.2")
    assert registry.plan("anthropic:claude-opus-5-5", True) == [
        "anthropic:claude-opus-5-5", "openai:gpt-6-luna", "ollama:llama3.2"]


def test_a_rejected_key_takes_the_whole_provider_out_of_fallback(registry):
    registry.health.record_failure("anthropic:claude-opus-5-5", "provider_auth")
    plan = registry.plan("anthropic:claude-opus-5-5", True)
    assert "anthropic:claude-haiku-5-5" not in plan and plan[1] == "openai:gpt-6-luna"
    status = {m["id"]: m for m in registry.describe()}["anthropic:claude-haiku-5-5"]
    assert status["status"] == "key_rejected" and status["available"] is False


def test_a_model_without_a_key_and_no_backup_is_refused_before_streaming(registry):
    from freefall_mobile_api.errors import ApiError

    with pytest.raises(ApiError) as exc:
        registry.plan("gemini:gemini-3.1-flash-lite", False)
    assert exc.value.code == "provider_not_configured" and exc.value.status == 503
    # With fallback allowed, a model without a key hands over to one with a key.
    assert registry.plan("gemini:gemini-3.1-flash-lite", True)[1] == "anthropic:claude-opus-5-5"


def test_describe_gives_the_phone_what_it_shows(registry):
    m = {x["id"]: x for x in registry.describe()}
    opus = m["anthropic:claude-opus-5-5"]
    assert (opus["label"], opus["provider"], opus["provider_name"], opus["local"], opus["default"],
            opus["available"], opus["status"]) == (
        "Claude Opus 5.5", "anthropic", "Anthropic", False, True, True, "unknown")
    gemini = m["gemini:gemini-3.1-flash-lite"]
    assert gemini["status"] == "not_configured" and gemini["available"] is False
    assert "Google Gemini" in gemini["status_message"]
    assert m["ollama:llama3.2"]["local"] is True and m["ollama:llama3.2"]["provider_name"] == "Ollama"
