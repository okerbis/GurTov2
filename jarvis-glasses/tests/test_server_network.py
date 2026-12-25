"""Secure communication, pairing, permission boundaries, disconnection and reconnection."""

from __future__ import annotations

import asyncio
import base64
import json

import aiohttp
import pytest

from jarvis.persona import PHRASES
from aiohttp import web

from jarvis.ai.http import HttpResult
from jarvis.config import Config, default_ai_config
from jarvis.desktop import FakePlatform
from jarvis.glasses import synth_scene
from jarvis.runtime import build_runtime
from jarvis.security import ConfirmationGate, DeviceRegistry, Risk, risk_of
from jarvis.security.pairing import issue_token_offline, qr_payload
from jarvis.security.tls import server_ssl_context
from jarvis.server.client import ReconnectingClient, backoff_delays


class Ollama:
    def __init__(self):
        self.calls = 0

    async def post_json(self, url, payload, headers, timeout_s):
        self.calls += 1
        return HttpResult(200, {"message": {"content": "תשובה מקומית"}})


@pytest.fixture
async def stack(tmp_path):
    cfg = Config(data_dir=tmp_path, ai=default_ai_config())
    cfg.policy.confirmation_ttl_s = 2
    platform = FakePlatform()
    rt = build_runtime(cfg, platform=platform, http=Ollama())
    runner = web.AppRunner(rt.server.make_app())
    await runner.setup()
    site = web.TCPSite(runner, "127.0.0.1", 0, ssl_context=server_ssl_context(rt.cert_path, rt.key_path))
    await site.start()
    port = site._server.sockets[0].getsockname()[1]
    rt.port = port
    rt.platform = platform
    yield rt
    await runner.cleanup()
    rt.agent.memory.close()


def url(rt, path="/ws"):
    return f"{'wss' if path == '/ws' else 'https'}://127.0.0.1:{rt.port}{path}"


async def connected_client(rt, token, on_message=None, fingerprint=None):
    c = ReconnectingClient(url(rt), token, fingerprint or rt.fingerprint, on_message, base_delay=0.05, max_delay=0.2)
    task = asyncio.create_task(c.run())
    await asyncio.wait_for(c.connected.wait(), 5)
    return c, task


# --- pairing ------------------------------------------------------------------------------------------

async def test_pairing_flow_over_pinned_tls(stack):
    code = stack.registry.new_pairing_code().code
    async with aiohttp.ClientSession() as s:
        fp = aiohttp.Fingerprint(bytes.fromhex(stack.fingerprint))
        async with s.post(url(stack, "/api/pair"), json={"code": "WRONG123", "device_name": "x"}, ssl=fp) as r:
            assert r.status == 403
            assert (await r.json())["error"]["code"] == "PAIRING_FAILED"
        async with s.post(url(stack, "/api/pair"), json={"code": code.lower(), "device_name": "Z Flip 5"},
                          ssl=fp) as r:
            assert r.status == 200
            body = await r.json()
        # single use
        async with s.post(url(stack, "/api/pair"), json={"code": code, "device_name": "x"}, ssl=fp) as r:
            assert r.status == 403
    client, task = await connected_client(stack, body["token"])
    res = await client.request({"type": "utterance", "text": "מה המצב"})
    assert res["type"] == "reply"
    await client.stop()
    task.cancel()


async def test_wrong_certificate_fingerprint_is_rejected(stack):
    _, token = issue_token_offline(stack.registry, "p")
    bad = "00" * 32
    c = ReconnectingClient(url(stack), token, bad, base_delay=0.01, max_delay=0.02)
    task = asyncio.create_task(c.run())
    await asyncio.sleep(0.5)
    assert c.connect_count == 0
    assert any("Fingerprint" in e or "ClientConnector" in e or "ServerFingerprint" in e for e in c.errors), c.errors
    await c.stop()
    task.cancel()


async def test_unauthenticated_and_revoked_tokens_are_refused(stack):
    device, token = issue_token_offline(stack.registry, "p")
    fp = aiohttp.Fingerprint(bytes.fromhex(stack.fingerprint))
    async with aiohttp.ClientSession() as s:
        with pytest.raises(aiohttp.WSServerHandshakeError) as ei:
            await s.ws_connect(url(stack), headers={"Authorization": "Bearer nope"}, ssl=fp)
        assert ei.value.status == 401
        async with s.post(url(stack, "/v1/chat/completions"), json={}, ssl=fp) as r:
            assert r.status == 401
    stack.registry.revoke(device.device_id)
    c = ReconnectingClient(url(stack), token, stack.fingerprint, base_delay=0.01)
    await asyncio.wait_for(c.run(), 5)  # 401 stops the loop: re-pairing required
    assert c.errors == ["handshake:401"]


def test_pairing_code_attempt_limit_and_expiry(tmp_path):
    now = [1000.0]
    reg = DeviceRegistry(tmp_path / "d.json", clock=lambda: now[0], ttl_s=60)
    code = reg.new_pairing_code().code
    for _ in range(5):
        with pytest.raises(Exception):
            reg.pair("AAAAAAAA", "x")
    with pytest.raises(Exception):
        reg.pair(code, "x")  # locked after 5 wrong attempts
    code = reg.new_pairing_code().code
    now[0] += 61
    with pytest.raises(Exception):
        reg.pair(code, "x")


def test_tokens_are_stored_hashed(tmp_path):
    reg = DeviceRegistry(tmp_path / "d.json")
    _, token = issue_token_offline(reg, "p")
    assert token not in (tmp_path / "d.json").read_text()
    assert reg.authenticate(token)


def test_qr_payload_is_compact_json():
    p = json.loads(qr_payload(["192.168.1.5"], 8765, "ab" * 32, "ABCD2345", "PC"))
    assert p == {"v": 1, "h": ["192.168.1.5"], "p": 8765, "fp": "ab" * 32, "c": "ABCD2345", "n": "PC"}


# --- permission boundaries ------------------------------------------------------------------------------

def test_risk_classification():
    assert risk_of("media.key") is Risk.SAFE
    assert risk_of("desktop.open_app") is Risk.SENSITIVE
    assert risk_of("window.close") is Risk.DESTRUCTIVE
    assert risk_of("display.show") is Risk.EXTERNAL
    assert risk_of("glasses.firmware") is Risk.FORBIDDEN
    assert risk_of("never.heard.of.it") is Risk.SENSITIVE


async def test_auto_approve_cannot_bypass_destructive_or_external():
    gate = ConfirmationGate(ttl_s=1, auto_approve=["desktop.open_app", "window.close", "display.show"])
    asked = []

    async def ask(m):
        asked.append(m["action"])

    await gate.authorize("desktop.open_app", "x", {}, "d", ask)
    for action in ("window.close", "display.show"):
        with pytest.raises(Exception) as ei:
            await gate.authorize(action, "x", {}, "d", ask)
        assert ei.value.code == "CONFIRMATION_EXPIRED"
    assert asked == ["window.close", "display.show"]


async def test_forbidden_and_denied_actions_never_ask():
    gate = ConfirmationGate(deny=["desktop.input"])
    asked = []

    async def ask(m):
        asked.append(m)

    for action in ("glasses.firmware", "billing.enable", "desktop.input"):
        with pytest.raises(Exception) as ei:
            await gate.authorize(action, "x", {}, "d", ask)
        assert ei.value.code == "PERMISSION_DENIED"
    assert asked == []
    assert all(e["decision"] == "denied" for e in gate.audit)


async def test_rejected_confirmation_blocks_action(stack):
    _, token = issue_token_offline(stack.registry, "p")

    async def on_message(msg):
        if msg.get("type") == "confirm_request":
            await client.send({"type": "confirm_response", "confirmation_id": msg["confirmation_id"],
                               "approved": False})

    client, task = await connected_client(stack, token, on_message)
    res = await client.request({"type": "utterance", "text": "פתח כרום"})
    assert res["type"] == "error" and res["error"]["code"] == "CONFIRMATION_REJECTED"
    assert not any(c[0] == "launch" for c in stack.platform.calls)
    await client.stop()
    task.cancel()


async def test_unanswered_confirmation_expires(stack):
    _, token = issue_token_offline(stack.registry, "p")
    client, task = await connected_client(stack, token)
    res = await client.request({"type": "command", "name": "window.close", "args": {"handle": 101}}, timeout=10)
    assert res["error"]["code"] == "CONFIRMATION_EXPIRED"
    assert not any(c[0] == "close_window" for c in stack.platform.calls)
    await client.stop()
    task.cancel()


async def test_voice_yes_confirms_single_pending_action(stack):
    _, token = issue_token_offline(stack.registry, "p")

    async def on_message(msg):
        if msg.get("type") == "confirm_request":
            await client.send({"type": "utterance", "text": "כן"})

    client, task = await connected_client(stack, token, on_message)
    res = await client.request({"type": "utterance", "text": "פתח כרום"})
    assert res["type"] == "reply"
    assert ("launch", "chrome", ()) in stack.platform.calls
    await client.stop()
    task.cancel()


async def test_one_device_cannot_confirm_another_devices_action(stack):
    _, t1 = issue_token_offline(stack.registry, "phone")
    _, t2 = issue_token_offline(stack.registry, "intruder")
    requests = []

    async def on1(msg):
        if msg.get("type") == "confirm_request":
            requests.append(msg)

    c1, k1 = await connected_client(stack, t1, on1)
    c2, k2 = await connected_client(stack, t2)
    pending = asyncio.create_task(c1.request({"type": "utterance", "text": "פתח כרום"}))
    while not requests:
        await asyncio.sleep(0.01)
    res = await c2.request({"type": "utterance", "text": "כן"})
    assert res["data"]["resolved"] is False
    result = await pending
    assert result["error"]["code"] == "CONFIRMATION_EXPIRED"
    for c, k in ((c1, k1), (c2, k2)):
        await c.stop()
        k.cancel()


# --- network disconnection & reconnection ---------------------------------------------------------------

def test_backoff_is_bounded_and_jittered():
    import random

    delays = backoff_delays(0.5, 30, random.Random(1))
    values = [next(delays) for _ in range(12)]
    assert all(0 <= v <= 30 for v in values)
    assert max(values[:3]) <= 2.0


async def test_reconnects_after_drop_and_keeps_session_state(stack):
    _, token = issue_token_offline(stack.registry, "p")
    client, task = await connected_client(stack, token)
    jpeg = synth_scene([(195, 176, 145)])
    await client.request({"type": "image", "purpose": "save", "label": "מכנסיים",
                          "jpeg_b64": base64.b64encode(jpeg).decode()})
    await client.drop_connection()
    await asyncio.sleep(0.05)
    await asyncio.wait_for(client.connected.wait(), 5)
    assert client.connect_count >= 2
    res = await client.request({"type": "image", "purpose": "match",
                                "jpeg_b64": base64.b64encode(synth_scene([(25, 30, 70)])).decode()})
    assert "Trousers" in res["speech"]  # garment saved before the drop is still there
    await client.stop()
    task.cancel()


async def test_resent_message_is_executed_exactly_once(stack):
    _, token = issue_token_offline(stack.registry, "p")
    client, task = await connected_client(stack, token)
    msg = {"type": "utterance", "text": "תזכור שהחנייה בקומה מינוס 2", "id": "fixed-id-1"}
    first = await client.request(msg)
    second = await client.request(msg)  # e.g. resent after a reconnect
    assert first == second
    assert stack.agent.memory.stats() == {"fact": 1}
    await client.stop()
    task.cancel()


async def test_messages_sent_while_offline_are_delivered_after_reconnect(stack):
    _, token = issue_token_offline(stack.registry, "p")
    client, task = await connected_client(stack, token)
    await client.drop_connection()
    msg_id = await client.send({"type": "utterance", "text": "תזכור שהמטריה באוטו"})
    await asyncio.wait_for(client.connected.wait(), 5)
    for _ in range(100):
        if msg_id in client.replies:
            break
        await asyncio.sleep(0.02)
    assert client.replies[msg_id]["speech"] in PHRASES["memory.saved"]["en"] + PHRASES["memory.saved"]["wit"]
    assert stack.agent.memory.stats() == {"fact": 1}
    await client.stop()
    task.cancel()


async def test_server_restart_is_survived(tmp_path):
    cfg = Config(data_dir=tmp_path, ai=default_ai_config())
    rt = build_runtime(cfg, platform=FakePlatform(), http=Ollama())
    _, token = issue_token_offline(rt.registry, "p")

    async def start(port=0):
        runner = web.AppRunner(rt.server.make_app())
        await runner.setup()
        site = web.TCPSite(runner, "127.0.0.1", port, ssl_context=server_ssl_context(rt.cert_path, rt.key_path))
        await site.start()
        return runner, site._server.sockets[0].getsockname()[1]

    runner, port = await start()
    c = ReconnectingClient(f"wss://127.0.0.1:{port}/ws", token, rt.fingerprint, base_delay=0.05, max_delay=0.2)
    task = asyncio.create_task(c.run())
    await asyncio.wait_for(c.connected.wait(), 5)
    await runner.cleanup()
    await asyncio.sleep(0.3)
    assert not c.connected.is_set()
    runner, _ = await start(port)
    await asyncio.wait_for(c.connected.wait(), 5)
    res = await c.request({"type": "utterance", "text": "מה המצב"})
    assert res["type"] == "reply"
    await c.stop()
    task.cancel()
    await runner.cleanup()
    rt.agent.memory.close()


async def test_newer_connection_replaces_older_one(stack):
    _, token = issue_token_offline(stack.registry, "p")
    c1, k1 = await connected_client(stack, token)
    c2, k2 = await connected_client(stack, token)
    res = await c2.request({"type": "ping"})
    assert res["type"] == "pong"
    for c, k in ((c1, k1), (c2, k2)):
        await c.stop()
        k.cancel()


# --- protocol robustness & bridge ------------------------------------------------------------------------

async def test_bad_messages_get_actionable_errors(stack):
    _, token = issue_token_offline(stack.registry, "p")
    client, task = await connected_client(stack, token)
    res = await client.request({"type": "image", "purpose": "identify", "jpeg_b64": base64.b64encode(b"xx").decode()})
    assert res["error"]["code"] == "IMG_INVALID" and res["error"]["action"]
    res = await client.request({"type": "teleport"})
    assert res["error"]["code"] == "PROTO_UNKNOWN_TYPE"
    await client.stop()
    task.cancel()


async def test_openai_compatible_bridge_routes_through_zero_cost_router(stack):
    _, token = issue_token_offline(stack.registry, "cyanbridge")
    fp = aiohttp.Fingerprint(bytes.fromhex(stack.fingerprint))
    img = "data:image/jpeg;base64," + base64.b64encode(synth_scene([(200, 30, 30)])).decode()
    body = {"model": "jarvis", "messages": [{"role": "user", "content": [
        {"type": "text", "text": "מה זה?"}, {"type": "image_url", "image_url": {"url": img}}]}]}
    async with aiohttp.ClientSession() as s:
        async with s.post(url(stack, "/v1/chat/completions"), json=body, ssl=fp,
                          headers={"Authorization": f"Bearer {token}"}) as r:
            assert r.status == 200
            data = await r.json()
    assert data["choices"][0]["message"]["content"] == "תשובה מקומית"
    assert data["model"] == "gemma3:4b"


async def test_health_endpoint_leaks_nothing_sensitive(stack):
    async with aiohttp.ClientSession() as s:
        async with s.get(url(stack, "/api/health"), ssl=aiohttp.Fingerprint(bytes.fromhex(stack.fingerprint))) as r:
            body = await r.json()
    assert set(body) == {"ok", "service", "version"}


async def test_durable_reminder_roundtrip_as_data(stack):
    _, token = issue_token_offline(stack.registry, "phone")
    packets = asyncio.Queue()

    async def observe(msg):
        if "task_id" in msg:
            await packets.put(msg)

    client, runner = await connected_client(stack, token, observe)
    try:
        sent = await client.request({"type": "utterance", "text": "תזכיר לי בעוד 1 שניות פתח כרום ואז תשתיק"})
        assert sent["data"]["state"] == "pending"
        result = await asyncio.wait_for(packets.get(), 5)
        assert result["type"] == "reply" and "פתח כרום ואז תשתיק" in result["speech"]
        assert result["task_id"] == sent["data"]["task_id"]
        assert not any(c[0] in ("launch", "media") for c in stack.platform.calls)
        assert not (await client.request({"type": "command", "name":"task.list"}))["data"]["items"]
        assert not any(s.history for s in stack.agent.sessions.values())
    finally:
        await client.stop()
        runner.cancel()


async def test_delayed_launch_requires_fresh_explicit_decision(stack):
    _, token = issue_token_offline(stack.registry, "phone")
    stack.agent.gate.auto_approve.add("desktop.open_app")
    seen = []
    finished = asyncio.Event()

    async def observe(msg):
        if msg.get("type") == "confirm_request":
            seen.append(msg["action"])
            await client.send({"type":"confirm_response","confirmation_id":msg["confirmation_id"],"approved":False})
        if "task_id" in msg:
            finished.set()

    client, runner = await connected_client(stack, token, observe)
    try:
        res = await client.request({"type":"utterance", "text":"open chrome in 1 second"})
        assert res["data"]["state"] == "pending" and not seen
        await asyncio.wait_for(finished.wait(), 5)
        assert seen == ["desktop.open_app"]
        assert not any(c[0] == "launch" for c in stack.platform.calls)
    finally:
        await client.stop()
        runner.cancel()
