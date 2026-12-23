from __future__ import annotations

import sys
from pathlib import Path

import pytest

ROOT = Path(__file__).resolve().parents[1]
if str(ROOT) not in sys.path:
    sys.path.insert(0, str(ROOT))

from jarvis.ai.http import HttpResult  # noqa: E402


class FakeHttp:
    """Records every request; responses are scripted per host substring."""

    def __init__(self):
        self.calls: list[tuple[str, dict, dict]] = []
        self.responses: dict[str, list] = {}

    def script(self, url_part: str, *results):
        self.responses.setdefault(url_part, []).extend(results)

    async def post_json(self, url, payload, headers, timeout_s):
        self.calls.append((url, payload, headers))
        for part, queue in self.responses.items():
            if part in url and queue:
                item = queue.pop(0)
                if isinstance(item, Exception):
                    raise item
                return item
        return HttpResult(500, {"error": "unscripted"})


class FakeClock:
    def __init__(self, start: float = 1_766_000_000.0):
        self.now = start

    def __call__(self) -> float:
        return self.now

    def advance(self, seconds: float) -> None:
        self.now += seconds


@pytest.fixture
def fake_http():
    return FakeHttp()


@pytest.fixture
def clock():
    return FakeClock()
