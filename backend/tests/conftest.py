from __future__ import annotations

import asyncio
import json
from typing import AsyncIterator

import pytest
from fastapi.testclient import TestClient
from freefall.config import Config
from freefall.providers.base import Message, ProviderError

from freefall_mobile_api.app import create_app
from freefall_mobile_api.providers import EchoModel, ModelRegistry, Usage
from freefall_mobile_api.settings import Settings

ALICE = "a" * 40
BOB = "b" * 40


class SlowModel:
    spec = "test:slow"

    def __init__(self):
        self.started = asyncio.Event()

    async def stream(self, messages: list[Message], max_tokens: int) -> AsyncIterator[str]:
        for i in range(200):
            yield f"w{i} "
            await asyncio.sleep(0.02)

    def usage(self) -> Usage:
        return Usage()


class FailingModel:
    spec = "test:fail"

    def __init__(self, status: int):
        self.status = status

    async def stream(self, messages, max_tokens) -> AsyncIterator[str]:
        yield "partial "
        raise ProviderError(f"HTTP {self.status} from host: busy", status=self.status)

    def usage(self) -> Usage:
        return Usage()


class PreFailModel:
    """Fails before writing anything, like an overloaded or unreachable provider."""

    def __init__(self, spec: str, status: int):
        self.spec = spec
        self.status = status

    async def stream(self, messages, max_tokens) -> AsyncIterator[str]:
        raise ProviderError(f"HTTP {self.status} from host: down", status=self.status)
        yield  # pragma: no cover

    def usage(self) -> Usage:
        return Usage()


class OkModel:
    def __init__(self, spec: str):
        self.spec = spec

    async def stream(self, messages, max_tokens) -> AsyncIterator[str]:
        for word in ("Backup", " answer."):
            yield word

    def usage(self) -> Usage:
        return Usage(10, 2)


class TestRegistry(ModelRegistry):
    __test__ = False  # a helper, not a test class

    def configured(self, spec):
        return spec.startswith("test:") or super().configured(spec)

    def create(self, spec):
        spec = spec or self.default
        if spec == "test:slow":
            return SlowModel()
        if spec.startswith("test:fail"):
            return FailingModel(int(spec.rsplit(":", 1)[1]))
        if spec.startswith("test:prefail"):
            return PreFailModel(spec, int(spec.rsplit(":", 1)[1]))
        if spec.startswith("test:ok"):
            return OkModel(spec)
        if spec == "dev:echo":
            return EchoModel(delay_s=0)
        return super().create(spec)


MODELS = ("dev:echo", "test:slow", "test:fail:429", "test:fail:401", "anthropic:claude-opus-5-5")


def make_client(tmp_path, **overrides) -> TestClient:
    settings = Settings(db_path=tmp_path / "db.sqlite3", default_model="dev:echo", allowed_models=MODELS, **overrides)
    registry = TestRegistry(settings.all_models, settings.default_model, Config())
    return TestClient(create_app(settings, registry))


@pytest.fixture
def client(tmp_path):
    with make_client(tmp_path) as c:
        yield c


@pytest.fixture
def multi_user(tmp_path):
    with make_client(tmp_path, api_tokens={ALICE: "alice", BOB: "bob"}) as c:
        yield c


def read_events(response) -> list[tuple[str, dict]]:
    events, name = [], None
    for line in response.iter_lines():
        if line.startswith("event: "):
            name = line[7:]
        elif line.startswith("data: "):
            events.append((name, json.loads(line[6:])))
    return events


def auth(token: str) -> dict:
    return {"Authorization": f"Bearer {token}"}
