"""Streams synthesised speech from the PC to the phone, sentence by sentence.

Protocol (additive to WebSocket protocol v1, see ARCHITECTURE.md):

* phone → PC ``{"type": "speak", "id": I, "text": T, "personal": bool}``. A new ``speak`` from the same device
  cancels the one still streaming, so two replies can never talk over each other.
* phone → PC ``{"type": "speak_cancel", "id": J, "target": I}``.
* PC → phone ``{"type": "speech", "in_reply_to": I, "seq": n, "sentence": k, "text": first-frame-only,
  "rate": 24000, "format": "pcm_s16le", "data_b64": ...}``: at most two seconds of audio per message.
* PC → phone ``{"type": "speech_end", "in_reply_to": I, "ok": bool, "code": ..., "chunks": n}``. ``ok`` false
  tells the phone to use its fallback voice (or stay silent, as the user chose).

Speech messages are never queued for a disconnected phone: stale audio is worse than none.

Caching: every sentence lives in a small in-memory LRU for the session; sentences from the persona's stock
phrases (no names, numbers or user content) are also kept on disk, pre-synthesised at start-up, so the most
common answers start instantly. Sentences from requests marked ``personal`` are never cached.
"""

from __future__ import annotations

import asyncio
import base64
import hashlib
import logging
import re
import time
from collections import OrderedDict
from pathlib import Path
from typing import Any, Awaitable, Callable, Iterable

from .kokoro_tts import Synth, can_speak

log = logging.getLogger(__name__)

FRAME_BYTES = 24000 * 2 * 2  # two seconds of 24 kHz 16-bit mono
MAX_TEXT = 2000
_SENTENCE = re.compile(r"(?<=[.!?…])[\"')\]]?\s+(?=\S)|\n+")
_CLAUSE = re.compile(r"(?<=[,;:—])\s+")

Send = Callable[[dict[str, Any]], Awaitable[None]]


def split_sentences(text: str, first_max: int = 90, max_len: int = 220) -> list[str]:
    """Sentences for streaming: a short first chunk (quick start), later ones merged for natural prosody."""
    parts = [p.strip() for p in _SENTENCE.split(text.strip()) if p and p.strip()]
    out: list[str] = []
    for p in parts:
        limit = first_max if not out else max_len
        while len(p) > limit:  # break long sentences at a clause boundary, else a space
            cut = max((m.end() for m in _CLAUSE.finditer(p, 0, limit)), default=0) or p.rfind(" ", 0, limit)
            if cut <= 0:
                break
            out.append(p[:cut].strip())
            p = p[cut:].strip()
            limit = max_len
        if p:
            if len(out) > 1 and len(out[-1]) + len(p) < 60:  # avoid choppy one-word chunks after the first
                out[-1] = f"{out[-1]} {p}"
            else:
                out.append(p)
    return out


class PcmCache:
    """Byte-bounded LRU in memory, plus an optional directory for stock phrases."""

    def __init__(self, memory_bytes: int, directory: Path | None = None):
        self.memory_bytes = memory_bytes
        self.directory = directory
        self._items: OrderedDict[str, bytes] = OrderedDict()
        self._size = 0
        self.hits = 0
        self.misses = 0

    def get(self, key: str) -> bytes | None:
        pcm = self._items.get(key)
        if pcm is not None:
            self._items.move_to_end(key)
            self.hits += 1
            return pcm
        if self.directory is not None:
            path = self.directory / f"{key}.pcm"
            if path.exists():
                pcm = path.read_bytes()
                self._remember(key, pcm)
                self.hits += 1
                return pcm
        self.misses += 1
        return None

    def has_on_disk(self, key: str) -> bool:
        return self.directory is not None and (self.directory / f"{key}.pcm").exists()

    def put(self, key: str, pcm: bytes, disk: bool = False) -> None:
        self._remember(key, pcm)
        if disk and self.directory is not None:
            self.directory.mkdir(parents=True, exist_ok=True)
            tmp = self.directory / f"{key}.tmp"
            tmp.write_bytes(pcm)
            tmp.replace(self.directory / f"{key}.pcm")

    def _remember(self, key: str, pcm: bytes) -> None:
        if len(pcm) > self.memory_bytes:
            return
        old = self._items.pop(key, None)
        if old is not None:
            self._size -= len(old)
        self._items[key] = pcm
        self._size += len(pcm)
        while self._size > self.memory_bytes and self._items:
            _, dropped = self._items.popitem(last=False)
            self._size -= len(dropped)


class SpeechService:
    def __init__(self, engine: Synth | None, cache_dir: Path | None = None, memory_mb: int = 64,
                 stock: Callable[[str], bool] = lambda s: False):
        self.engine = engine
        self.stock = stock
        tag = self._tag()
        self.cache = PcmCache(memory_mb * 1024 * 1024, cache_dir / tag if cache_dir and tag else None)
        self.last: dict[str, Any] = {}

    def _tag(self) -> str:
        e = self.engine
        if e is None:
            return ""
        parts = [e.name, getattr(e, "variant", ""), e.voice, getattr(e, "lang", ""), str(getattr(e, "speed", 1.0))]
        return re.sub(r"[^A-Za-z0-9_.-]+", "_", "-".join(p for p in parts if p))

    def key(self, sentence: str) -> str:
        return hashlib.sha256(f"{self._tag()}|{sentence}".encode()).hexdigest()[:32]

    def features(self) -> dict[str, Any]:
        """Advertised to the phone in ``welcome``; ``available`` means it is worth asking."""
        e = self.engine
        if e is None:
            return {"available": False, "reason": "PC voice disabled in jarvis.toml"}
        status = getattr(e, "status", None)
        missing = e.missing() if hasattr(e, "missing") else []
        if missing:
            return {"available": False, "reason": "missing: " + ", ".join(missing)}
        if status is not None and not status.available and status.reason.startswith("load failed"):
            return {"available": False, "reason": status.reason}
        return {"available": True, "ready": e.ready(), "engine": e.name, "voice": e.voice, "rate": e.sample_rate,
                "format": "pcm_s16le"}

    async def warm_up(self, phrases: Iterable[str] = ()) -> None:
        """Load the model, then pre-synthesise stock phrases that are not cached yet (background task)."""
        if self.engine is None or not self.features()["available"]:
            return
        loop = asyncio.get_running_loop()
        if hasattr(self.engine, "load"):
            status = await loop.run_in_executor(None, self.engine.load)
            if not status.available:
                log.warning("PC voice unavailable: %s", status.reason)
                return
        made = 0
        for phrase in phrases:
            for sentence in split_sentences(phrase):
                key = self.key(sentence)
                if self.cache.has_on_disk(key) or not can_speak(sentence):
                    continue
                pcm = await loop.run_in_executor(None, self.engine.synthesize, sentence)
                self.cache.put(key, pcm, disk=True)
                made += 1
                await asyncio.sleep(0)  # let real requests in between phrases
        if made:
            log.info("PC voice: pre-synthesised %d stock sentences", made)

    async def speak(self, request_id: str, text: str, send: Send, personal: bool = False) -> dict[str, Any]:
        """Synthesise and stream ``text``. Returns the ``speech_end`` message it sent."""
        started = time.monotonic()
        end: dict[str, Any] = {"type": "speech_end", "in_reply_to": request_id}
        text = (text or "").strip()[:MAX_TEXT]
        feats = self.features()
        if not feats["available"]:
            end.update(ok=False, code="TTS_UNAVAILABLE", reason=feats.get("reason", ""))
        elif not can_speak(text):
            end.update(ok=False, code="TTS_LANGUAGE", reason="text the English voice cannot read")
        else:
            seq, first_ms = 0, None
            loop = asyncio.get_running_loop()
            try:
                for index, sentence in enumerate(split_sentences(text)):
                    key = self.key(sentence)
                    pcm = None if personal else self.cache.get(key)
                    if pcm is None:
                        pcm = await loop.run_in_executor(None, self.engine.synthesize, sentence)
                        if not personal:
                            self.cache.put(key, pcm, disk=self.stock(sentence))
                    for offset in range(0, len(pcm), FRAME_BYTES):
                        frame = {"type": "speech", "in_reply_to": request_id, "seq": seq, "sentence": index,
                                 "rate": self.engine.sample_rate, "format": "pcm_s16le",
                                 "data_b64": base64.b64encode(pcm[offset:offset + FRAME_BYTES]).decode("ascii")}
                        if offset == 0:
                            frame["text"] = sentence
                        await send(frame)
                        if first_ms is None:
                            first_ms = int((time.monotonic() - started) * 1000)
                        seq += 1
            except asyncio.CancelledError:
                self.last = {"cancelled": True, "chunks": seq}
                raise
            except Exception as exc:  # engine failure: the phone falls back instead of waiting
                log.exception("speech synthesis failed")
                end.update(ok=False, code="TTS_FAILED", reason=type(exc).__name__, chunks=seq)
            else:
                end.update(ok=True, chunks=seq, first_ms=first_ms)
        end["total_ms"] = int((time.monotonic() - started) * 1000)
        self.last = {k: v for k, v in end.items() if k not in ("type", "in_reply_to")}
        await send(end)
        return end

    def status(self) -> dict[str, Any]:
        return {**self.features(), "cache_hits": self.cache.hits, "cache_misses": self.cache.misses,
                "last": self.last}
