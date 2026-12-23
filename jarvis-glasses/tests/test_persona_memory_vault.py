"""Sprint 3/4 PC-side additions: Memory Vault listing, confirmed forget-by-id, and the British English persona."""

import asyncio

import pytest

from jarvis.agent import CHAT_SYSTEM_EN_GB, CHAT_SYSTEM_HE, Agent, chat_system, is_serious
from jarvis.ai import ChatRequest
from jarvis.desktop import DesktopController, FakePlatform
from jarvis.memory import MemoryStore
from jarvis.security import ConfirmationGate
from jarvis.vision import ImagePipeline


class RecordingRouter:
    """Test double: records the request and answers with a fixed text (no provider, no network)."""

    def __init__(self):
        self.requests: list[ChatRequest] = []

    async def generate(self, req):
        self.requests.append(req)

        class R:
            text, provider, model = "Very good, sir.", "test", "test"
        return R()


@pytest.fixture
def agent(tmp_path):
    mem = MemoryStore(tmp_path / "memory.sqlite3")
    a = Agent(RecordingRouter(), mem, ImagePipeline(None), DesktopController(FakePlatform()), ConfirmationGate(ttl_s=2))
    yield a
    mem.close()


def session(agent, sent):
    async def send(m):
        sent.append(m)
    return agent.session("phone", send)


async def test_memory_list_is_silent_and_newest_first(agent):
    a = agent.memory.remember("The passport is in the top drawer")
    b = agent.memory.remember("Parking: level 2, near the east lift")
    agent.memory.forget(a)
    res = await agent.handle(session(agent, []), {"type": "command", "name": "memory.list", "args": {"limit": 10}})
    assert res["type"] == "reply" and res["silent"] is True and res["speech"] == ""
    items = res["data"]["items"]
    assert [i["id"] for i in items] == [b]          # forgotten items are not listed
    assert set(items[0]) == {"id", "kind", "text", "created"}
    assert res["data"]["total"] == 1


async def test_memory_forget_by_id_requires_confirmation(agent):
    sent = []
    s = session(agent, sent)
    item = agent.memory.remember("Coffee: short, no sugar")
    task = asyncio.create_task(agent.handle(s, {"type": "command", "name": "memory.forget", "args": {"id": item}}))
    for _ in range(50):
        if sent:
            break
        await asyncio.sleep(0.01)
    assert sent and sent[0]["type"] == "confirm_request" and sent[0]["risk"] == "DESTRUCTIVE"
    assert agent.memory.get(item) is not None       # nothing is deleted before the answer
    agent.gate.resolve(sent[0]["confirmation_id"], False, "phone")
    res = await task
    assert res["type"] == "error"
    assert agent.memory.get(item) is not None
    missing = await agent.handle(s, {"type": "command", "name": "memory.forget", "args": {"id": 9999}})
    assert missing["type"] == "error" and missing["error"]["code"] == "MEMORY_NOT_FOUND"


async def test_reply_language_selects_the_persona(agent):
    s = session(agent, [])
    await agent.handle(s, {"type": "utterance", "text": "ספר לי בדיחה", "reply_lang": "en-GB"})
    await agent.handle(s, {"type": "utterance", "text": "ספר לי בדיחה", "reply_lang": "he"})
    await agent.handle(s, {"type": "utterance", "text": "ספר לי בדיחה"})   # no reply_lang: the session keeps "he"
    other = agent.session("old-phone", s.send)
    await agent.handle(other, {"type": "utterance", "text": "ספר לי בדיחה"})  # never asked: British English default
    first, second, third, fourth = agent.router.requests
    assert first.system.startswith(CHAT_SYSTEM_EN_GB) and "Mr. Kerbis" in first.system
    assert second.system == CHAT_SYSTEM_HE and third.system == CHAT_SYSTEM_HE
    assert fourth.system.startswith(CHAT_SYSTEM_EN_GB)


def test_persona_rules():
    assert "British English" in CHAT_SYSTEM_EN_GB
    assert "Never say that something was done" in CHAT_SYSTEM_EN_GB
    assert "no humour" in chat_system("I have chest pain", "en-GB")
    assert "no humour" in chat_system("אבא שלי בבית חולים", "en-GB")
    assert "no humour" not in chat_system("tell me a joke about printers", "en-GB")
    assert chat_system("anything", "he") == CHAT_SYSTEM_HE
    assert chat_system("anything", "").startswith(CHAT_SYSTEM_EN_GB)  # British English by default


@pytest.mark.parametrize("text,serious", [
    ("call an ambulance", True), ("אני צריך רופא דחוף", True), ("my grandmother died", True),
    ("I'm writing a painting app", False), ("what's the deadline for the report", False), ("פתח את כרום", False),
])
def test_is_serious(text, serious):
    assert is_serious(text) is serious
