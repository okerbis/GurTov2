"""PC voice (Kokoro bm_george): sentence streaming, caching, cancellation and the speak/speech protocol.

The real model is exercised by ``test_kokoro_real_model`` only when the model files are present
(``JARVIS_KOKORO_DIR``); every other test uses a deterministic fake engine.
"""

from __future__ import annotations

import asyncio
import base64
import os
from pathlib import Path

import aiohttp
import pytest
from aiohttp import web

from jarvis.config import Config, default_ai_config
from jarvis.desktop import FakePlatform
from jarvis.persona import is_stock, stock_phrases
from jarvis.runtime import build_runtime
from jarvis.security.pairing import issue_token_offline
from jarvis.security.tls import server_ssl_context
from jarvis.voice.kokoro_tts import MODEL_FILES, KokoroEngine, can_speak, prepare_text
from jarvis.voice.speech_out import FRAME_BYTES, PcmCache, SpeechService, split_sentences


class FakeEngine:
    name, voice, sample_rate, variant, lang, speed = "fake", "bm_george", 24000, "test", "en-gb", 1.0

    def __init__(self, delay: float = 0.0, fail_on: str = ""):
        self.calls: list[str] = []
        self.delay = delay
        self.fail_on = fail_on

    def ready(self) -> bool:
        return True

    def missing(self) -> list[str]:
        return []

    def synthesize(self, text: str) -> bytes:
        import time

        self.calls.append(text)
        if self.fail_on and self.fail_on in text:
            raise RuntimeError("boom")
        if self.delay:
            time.sleep(self.delay)
        return b"\x01\x00" * (240 * len(text))  # 10 ms of audio per character


def collector():
    sent: list[dict] = []

    async def send(m):
        sent.append(m)
    return sent, send


# --- text handling ---------------------------------------------------------------------------------
def test_split_sentences_short_first_chunk_and_merged_rest():
    text = ("Good evening, sir, I have checked every calendar you own, twice, and the news is mixed at best. "
            "Yes. Indeed. Your ten o'clock moved to eleven, and the dentist called about Thursday.")
    parts = split_sentences(text)
    assert len(parts[0]) <= 90 and parts[0].endswith(",")       # quick start, broken at a clause
    assert all(len(p) <= 220 for p in parts)
    assert "Yes. Indeed." in " ".join(parts) and not any(p in ("Yes.", "Indeed.") for p in parts[1:])
    assert " ".join(parts).replace("  ", " ") == text


def test_can_speak_refuses_hebrew_and_prepares_names():
    assert can_speak("Launching Chrome, sir.")
    assert not can_speak("You told me: המפתחות במגירה")
    assert not can_speak("   ")
    assert prepare_text("JARVIS here, Mr. Kerbis: 50% done & **ready**") == \
        "Jarvis here, Mister Kerbis: 50 per cent done and ready"


def test_pcm_cache_is_bounded_and_keeps_stock_on_disk(tmp_path):
    cache = PcmCache(memory_bytes=10, directory=tmp_path)
    cache.put("a", b"12345")
    cache.put("b", b"67890", disk=True)
    cache.put("c", b"abcde")              # evicts "a" from memory
    assert cache.get("a") is None and cache.get("c") == b"abcde"
    fresh = PcmCache(memory_bytes=10, directory=tmp_path)  # a new process still has the stock phrase
    assert fresh.get("b") == b"67890" and fresh.get("c") is None


# --- streaming -------------------------------------------------------------------------------------
async def test_speak_streams_frames_in_order_and_ends(tmp_path):
    engine = FakeEngine()
    svc = SpeechService(engine, tmp_path, stock=is_stock)
    sent, send = collector()
    text = "Launching Chrome, sir. " + "It may take a moment because Windows is updating something enormous. " * 6
    end = await svc.speak("r1", text, send)
    frames = [m for m in sent if m["type"] == "speech"]
    assert end["ok"] and sent[-1] is end and end["chunks"] == len(frames)
    assert [f["seq"] for f in frames] == list(range(len(frames)))
    assert all(len(base64.b64decode(f["data_b64"])) <= FRAME_BYTES for f in frames)
    assert frames[0]["text"] == "Launching Chrome, sir." and frames[0]["rate"] == 24000
    assert {f["format"] for f in frames} == {"pcm_s16le"} and all(f["in_reply_to"] == "r1" for f in frames)
    assert end["first_ms"] is not None and end["first_ms"] <= end["total_ms"]


async def test_common_phrases_come_from_the_cache(tmp_path):
    engine = FakeEngine()
    svc = SpeechService(engine, tmp_path, stock=is_stock)
    sent, send = collector()
    await svc.speak("a", "Cancelled, sir.", send)
    await svc.speak("b", "Cancelled, sir.", send)
    assert engine.calls == ["Cancelled, sir."]
    restarted = SpeechService(FakeEngine(), tmp_path, stock=is_stock)  # stock phrases survive a restart
    await restarted.speak("c", "Cancelled, sir.", send)
    assert restarted.engine.calls == []


async def test_personal_text_is_never_cached(tmp_path):
    engine = FakeEngine()
    svc = SpeechService(engine, tmp_path, stock=lambda s: True)
    _, send = collector()
    await svc.speak("a", "New message from Dana.", send, personal=True)
    await svc.speak("b", "New message from Dana.", send, personal=True)
    assert engine.calls == ["New message from Dana."] * 2
    assert not list(tmp_path.rglob("*.pcm"))


async def test_unavailable_engine_and_hebrew_tell_the_phone_to_fall_back(tmp_path):
    sent, send = collector()
    end = await SpeechService(None).speak("a", "Hello, sir.", send)
    assert end == sent[-1] and not end["ok"] and end["code"] == "TTS_UNAVAILABLE"
    end = await SpeechService(FakeEngine()).speak("b", "השעה שלוש", send)
    assert not end["ok"] and end["code"] == "TTS_LANGUAGE" and not [m for m in sent if m["type"] == "speech"]
    missing = SpeechService(KokoroEngine(tmp_path / "none")).features()
    assert missing["available"] is False and "kokoro-v1.0" in missing["reason"]


async def test_engine_failure_mid_reply_is_reported(tmp_path):
    sent, send = collector()
    end = await SpeechService(FakeEngine(fail_on="explode")).speak(
        "a", "First sentence is fine, sir. This one will explode.", send)
    assert not end["ok"] and end["code"] == "TTS_FAILED" and end["chunks"] >= 1


async def test_warm_up_pre_synthesises_stock_phrases_once(tmp_path):
    engine = FakeEngine()
    svc = SpeechService(engine, tmp_path, stock=is_stock)
    await svc.warm_up(["Noted, sir.", "Cancelled, sir.", "השעה שלוש"])  # Hebrew is skipped
    assert sorted(engine.calls) == ["Cancelled, sir.", "Noted, sir."]
    await SpeechService(engine, tmp_path, stock=is_stock).warm_up(["Noted, sir.", "Cancelled, sir."])
    assert len(engine.calls) == 2


def test_stock_phrases_have_no_slots_or_hebrew():
    phrases = stock_phrases()
    assert len(phrases) > 40
    assert all("{" not in p and can_speak(p) for p in phrases)
    assert is_stock("Cancelled, sir.") and not is_stock("Launching Chrome, sir.")


# --- protocol over the real server ------------------------------------------------------------------
@pytest.fixture
async def voice_stack(tmp_path):
    cfg = Config(data_dir=tmp_path, ai=default_ai_config())
    rt = build_runtime(cfg, platform=FakePlatform())
    rt.server.speech = SpeechService(FakeEngine(delay=0.05), tmp_path / "tts", stock=is_stock)
    runner = web.AppRunner(rt.server.make_app())
    await runner.setup()
    site = web.TCPSite(runner, "127.0.0.1", 0, ssl_context=server_ssl_context(rt.cert_path, rt.key_path))
    await site.start()
    rt.port = site._server.sockets[0].getsockname()[1]
    _, rt.token = issue_token_offline(rt.registry, "phone")
    yield rt
    await runner.cleanup()
    rt.agent.memory.close()


async def _ws(rt):
    session = aiohttp.ClientSession()
    ws = await session.ws_connect(f"wss://127.0.0.1:{rt.port}/ws", headers={"Authorization": f"Bearer {rt.token}"},
                                  ssl=aiohttp.Fingerprint(bytes.fromhex(rt.fingerprint)))
    return session, ws


async def _until(ws, pred, limit=200):
    seen = []
    for _ in range(limit):
        m = await asyncio.wait_for(ws.receive_json(), 5)
        seen.append(m)
        if pred(m):
            return seen
    raise AssertionError("condition not met")


async def test_welcome_advertises_the_pc_voice_and_speak_streams(voice_stack):
    session, ws = await _ws(voice_stack)
    try:
        welcome = await ws.receive_json()
        assert welcome["type"] == "welcome" and welcome["features"]["speech"]["available"] is True
        assert welcome["features"]["speech"]["voice"] == "bm_george"
        await ws.send_json({"v": 1, "type": "speak", "id": "s1", "text": "Screenshot taken, sir. Anything else?"})
        seen = await _until(ws, lambda m: m["type"] == "speech_end")
        assert seen[-1]["ok"] and seen[-1]["in_reply_to"] == "s1"
        assert [m["sentence"] for m in seen if m["type"] == "speech"][0] == 0
    finally:
        await ws.close()
        await session.close()


async def test_newer_speak_replaces_the_older_one(voice_stack):
    session, ws = await _ws(voice_stack)
    try:
        await ws.receive_json()
        long_text = " ".join(f"Sentence number {i} of a rather long answer, sir." for i in range(30))
        await ws.send_json({"v": 1, "type": "speak", "id": "old", "text": long_text})
        await _until(ws, lambda m: m["type"] == "speech" and m["in_reply_to"] == "old")
        await ws.send_json({"v": 1, "type": "speak", "id": "new", "text": "Cancelled, sir."})
        seen = await _until(ws, lambda m: m["type"] == "speech_end" and m["in_reply_to"] == "new")
        ends = [m for m in seen if m["type"] == "speech_end"]
        assert [e["in_reply_to"] for e in ends] == ["new"]   # the old stream stopped without a speech_end
        old_after_new = [m for m in seen[seen.index(next(m for m in seen if m.get("in_reply_to") == "new")):]
                         if m.get("in_reply_to") == "old"]
        assert len(old_after_new) <= 1  # at most the frame that was already being sent
    finally:
        await ws.close()
        await session.close()


async def test_speak_cancel_stops_the_stream(voice_stack):
    session, ws = await _ws(voice_stack)
    try:
        await ws.receive_json()
        await ws.send_json({"v": 1, "type": "speak", "id": "s", "text": " ".join(["A long sentence, sir."] * 40)})
        await _until(ws, lambda m: m["type"] == "speech")
        await ws.send_json({"v": 1, "type": "speak_cancel", "id": "c", "target": "s"})
        await ws.send_json({"v": 1, "type": "ping", "id": "p"})
        seen = await _until(ws, lambda m: m["type"] == "pong")
        assert not [m for m in seen if m["type"] == "speech_end"]
        await asyncio.sleep(0.1)
        assert all(c.speech_task.done() for c in voice_stack.server.connections.values())
    finally:
        await ws.close()
        await session.close()


# --- the real model (only where the files exist) -----------------------------------------------------
@pytest.mark.skipif(not os.environ.get("JARVIS_KOKORO_DIR"), reason="set JARVIS_KOKORO_DIR to the Kokoro model folder")
def test_kokoro_real_model():
    directory = Path(os.environ["JARVIS_KOKORO_DIR"])
    variant = next(v for v, (f, _, _) in MODEL_FILES.items() if (directory / f).exists())
    engine = KokoroEngine(directory, variant)
    assert engine.load().available, engine.status.reason
    pcm = engine.synthesize("Good evening, Mr. Kerbis.")
    seconds = len(pcm) / 2 / 24000
    assert 0.8 < seconds < 4.0
    import numpy as np

    rms = float(np.sqrt((np.frombuffer(pcm, dtype="<i2").astype(float) ** 2).mean()))
    assert rms > 300  # not silence
