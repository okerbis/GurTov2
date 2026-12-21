"""Reference reconnecting client (Python).

Used by the tests and the phone simulator; the Android client implements the
same behaviour in Kotlin (``JarvisConnection.kt``):

* TLS with the server certificate pinned by SHA-256 fingerprint,
* exponential backoff with full jitter (0.5 s → 30 s),
* an outbox: messages without a reply are resent after reconnecting – the
  server de-duplicates by id, so actions run exactly once.
"""

from __future__ import annotations

import asyncio
import random
import uuid
from typing import Any, Awaitable, Callable

import aiohttp

OnMessage = Callable[[dict[str, Any]], Awaitable[None]]


def backoff_delays(base: float = 0.5, cap: float = 30.0, rng: random.Random | None = None):
    rng = rng or random.Random()
    attempt = 0
    while True:
        yield rng.uniform(0, min(cap, base * (2 ** attempt)))
        attempt += 1


class ReconnectingClient:
    def __init__(self, url: str, token: str, fingerprint_hex: str | None, on_message: OnMessage | None = None,
                 base_delay: float = 0.5, max_delay: float = 30.0):
        self.url = url
        self.token = token
        self.fingerprint = bytes.fromhex(fingerprint_hex) if fingerprint_hex else None
        self.on_message = on_message
        self.base_delay, self.max_delay = base_delay, max_delay
        self.outbox: dict[str, dict] = {}
        self.replies: dict[str, dict] = {}
        self.connected = asyncio.Event()
        self.connect_count = 0
        self.errors: list[str] = []
        self._ws: aiohttp.ClientWebSocketResponse | None = None
        self._stop = False
        self._waiters: dict[str, asyncio.Future] = {}

    async def run(self) -> None:
        delays = backoff_delays(self.base_delay, self.max_delay)
        ssl_param: Any = aiohttp.Fingerprint(self.fingerprint) if self.fingerprint else None
        async with aiohttp.ClientSession() as http:
            while not self._stop:
                try:
                    async with http.ws_connect(self.url, headers={"Authorization": f"Bearer {self.token}"},
                                               ssl=ssl_param, heartbeat=15) as ws:
                        self._ws = ws
                        self.connect_count += 1
                        delays = backoff_delays(self.base_delay, self.max_delay)
                        self.connected.set()
                        for msg in list(self.outbox.values()):
                            await ws.send_json(msg)
                        async for m in ws:
                            if m.type == aiohttp.WSMsgType.TEXT:
                                await self._dispatch(m.json())
                            elif m.type in (aiohttp.WSMsgType.ERROR, aiohttp.WSMsgType.CLOSED):
                                break
                except aiohttp.WSServerHandshakeError as exc:
                    self.errors.append(f"handshake:{exc.status}")
                    if exc.status == 401:
                        self._stop = True  # re-pairing needed; retrying cannot help
                        break
                except (aiohttp.ClientError, OSError, asyncio.TimeoutError) as exc:
                    self.errors.append(type(exc).__name__)
                finally:
                    self._ws = None
                    self.connected.clear()
                if not self._stop:
                    await asyncio.sleep(next(delays))

    async def _dispatch(self, msg: dict[str, Any]) -> None:
        ref = msg.get("in_reply_to")
        if ref and ref in self.outbox:
            self.outbox.pop(ref, None)
            self.replies[ref] = msg
            fut = self._waiters.pop(ref, None)
            if fut and not fut.done():
                fut.set_result(msg)
        if self.on_message:
            await self.on_message(msg)

    async def send(self, msg: dict[str, Any]) -> str:
        msg = {"v": 1, "id": msg.get("id") or uuid.uuid4().hex, **msg}
        self.outbox[msg["id"]] = msg
        if self._ws is not None and not self._ws.closed:
            try:
                await self._ws.send_json(msg)
            except (ConnectionError, RuntimeError):
                pass  # resent from the outbox after reconnecting
        return msg["id"]

    async def request(self, msg: dict[str, Any], timeout: float = 30) -> dict[str, Any]:
        msg_id = msg.get("id") or uuid.uuid4().hex
        fut = asyncio.get_running_loop().create_future()
        self._waiters[msg_id] = fut
        await self.send({**msg, "id": msg_id})
        return await asyncio.wait_for(fut, timeout)

    async def drop_connection(self) -> None:
        """Test hook: simulate a network drop."""
        if self._ws is not None:
            await self._ws.close()

    async def stop(self) -> None:
        self._stop = True
        if self._ws is not None:
            await self._ws.close()
