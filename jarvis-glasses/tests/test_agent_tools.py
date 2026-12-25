"""Offline release tests for the audited Daily branch. No live providers or user data."""
import asyncio
import json
import sqlite3

import pytest

from jarvis.agent import Agent
from jarvis.desktop import DesktopController, FakePlatform
from jarvis.memory import MemoryStore
from jarvis.security import ConfirmationGate
from jarvis.server.app import Connection, JarvisServer, ReplyCache
from jarvis.vision import ImagePipeline


@pytest.fixture
def agent(tmp_path):
    a = Agent(None, MemoryStore(tmp_path / "notes.db"), ImagePipeline(None),
              DesktopController(FakePlatform()), ConfirmationGate(ttl_s=1))
    a.plan_settle_s = 0
    yield a
    a.memory.close()


def phone(agent, sent, approve=True):
    async def send(msg):
        sent.append(msg)
        if msg.get("type") == "confirm_request":
            agent.gate.resolve(msg["confirmation_id"], approve, "phone")
    return agent.session("phone", send)


@pytest.mark.parametrize("path", ["forget", "forget_voice", "purge"])
async def test_noop_delete_is_honest(agent, monkeypatch, path):
    item = agent.memory.remember("milk")
    monkeypatch.setattr(agent.memory, "forget", lambda i: False)  # already gone while waiting for approval
    session = phone(agent, [])
    if path == "forget_voice":
        res = await agent.utterance(session, "forget milk")
    else:
        res = await agent.command(session, "memory." + path, {"id": item})
    assert res["data"].get("changed") is False and "id" not in res["data"]
    assert res["speech"] == agent.p(session).say("memory.nothing_to_forget")


def test_image_second_writer_returns_single_row(agent, monkeypatch):
    store = agent.memory
    remember = store.remember
    def race(*args, **kwargs):
        remember(*args, **kwargs)  # commit another insert between SELECT and INSERT
        return remember(*args, **kwargs)
    monkeypatch.setattr(store, "remember", race)
    result = store.add_image(b"test image", "synthetic")
    assert result == store.add_image(b"test image", "synthetic")
    assert len(store.recent()) == 1
    def fail(*args, **kwargs):
        raise sqlite3.IntegrityError("unrelated")
    monkeypatch.setattr(store, "remember", fail)
    with pytest.raises(sqlite3.IntegrityError):
        store.add_image(b"other", "synthetic")


async def test_full_cache_keeps_live_work(agent):
    conn = Connection("phone")
    conn.cache = ReplyCache(1)
    conn.cache.in_progress.add("live")
    srv = JarvisServer(agent, None)
    s = agent.session("phone", conn.send)
    raw = lambda mid: json.dumps({"type": "utterance", "id": mid, "text": "status"})
    await srv._on_text(conn, s, raw("live"))
    await srv._on_text(conn, s, raw("new"))
    assert conn.cache.in_progress == {"live"}
    assert conn.outbox[-1]["error"]["code"] == "SERVER_BUSY"
    assert not srv._tasks
    await srv._on_text(conn, s, '{"type":"ping"}')
    assert conn.outbox[-1]["type"] == "pong"


async def test_only_boolean_from_requesting_device(agent):
    conn = Connection("phone")
    srv = JarvisServer(agent, None)
    s = agent.session("phone", conn.send)
    task = asyncio.create_task(agent.gate.authorize("memory.purge", "test", {}, "phone", conn.send))
    await asyncio.sleep(0)
    cid = conn.outbox[0]["confirmation_id"]
    try:
        assert not agent.gate.resolve(cid, True, "other")
        assert not agent.gate.resolve(cid, 1, "phone")
        assert not (await agent.command(s, "confirm", {"confirmation_id": cid, "approved": "false"}))["data"]["resolved"]
        await srv._on_text(conn, s, json.dumps({"type":"confirm_response", "confirmation_id":cid, "approved":"false"}))
        assert not conn.outbox[-1]["resolved"]
        assert agent.gate.resolve(cid, True, "phone")
        await task
    finally:
        task.cancel()
        await asyncio.gather(task, return_exceptions=True)


@pytest.mark.parametrize("text,expected", [
    ("הבאתי חלב", "chat"), ("next week", "chat"), ("what is this app?", "chat"),
    ("מה זה טיימר", "chat"), ("readme file", "chat"), ("תעצור את הטיימר", "chat"),
    ("תצלם את המסך", "desktop.screenshot"), ("תצלם", "glasses.capture"),
    ("תצלם תמונה", "glasses.capture"), ("מה זה?", "vision.describe"),
    ("show me how a camera works", "chat"), ("turn it up", "media.volume_up"),
    ("next song", "media.next"), ("stop timer", "chat"),
])
def test_command_near_misses(text, expected):
    from jarvis.intents import parse
    assert parse(text).name == expected


def test_catalogue_dispatch_and_model_surface():
    from jarvis.tools import TOOLS, PLAN_ACTIONS, RULES, NEEDS_PHOTO
    from jarvis.security import Risk
    from jarvis.planner import PLANNER_SYSTEM
    assert {n for n,_ in RULES} == {t.name for t in TOOLS.values() if t.voice or t.photo}
    for name, spec in TOOLS.items():
        for attr in [spec.voice, spec.command]:
            if attr:
                assert asyncio.iscoroutinefunction(getattr(Agent, attr))
        assert spec.risk != Risk.FORBIDDEN
        assert (name in NEEDS_PHOTO) == spec.photo
        assert (name in PLAN_ACTIONS) == spec.plannable
        if spec.plannable:
            assert spec.voice and spec.risk <= Risk.SENSITIVE and spec.describe() in PLANNER_SYSTEM
    assert not ({"confirm", "claude.ask", "memory.purge", "display.show", "message.intent"} & PLAN_ACTIONS.keys())


@pytest.mark.parametrize("item", [
    {"action": [], "args": {}}, {"action": "window.move", "args":{"screen":True}},
    {"action":"media.next", "args":False}, {"action":"desktop.open_app", "args":{"app":"   "}},
])
def test_bad_model_step_rejects_entire_plan(item):
    from jarvis.planner import parse_plan
    assert not parse_plan(json.dumps({"steps":[{"action":"media.next"}, item]}))
