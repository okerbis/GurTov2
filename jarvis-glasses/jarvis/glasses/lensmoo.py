"""LensMoo / XKOENPRO Classic-Bluetooth SPP protocol (Python port).

Ported from CyanBridge PR #32 (``LensMooProtocol.kt`` / ``LensMooSession.kt``,
author Artem Pastukhov, contributed to an Apache-2.0 project). The upstream
implementation was validated on XKOENPRO-12 firmware 1.0.2 only; for the
user's glasses everything here is **DOCUMENTED, not VERIFIED** until the
hardware validation suite passes.

Scope of this port: framing, CRC, the handshake cipher, the session handshake
(auth → owner reconnect → clock → info/battery) and event decoding for the
physical buttons. It powers the PC-side probe (``tools/lensmoo_probe.py``) and
gives cross-language golden vectors for the Android port. Photo download
lives in the Android client, which owns the Bluetooth link in production.

Notes:
* The owner ID is a device-authorisation value set up by the vendor app; how
  to obtain it is **unknown** (upstream: "requires manual configuration").
  Never log it.
* No firmware commands (OTA/flash) are implemented, by design.
"""

from __future__ import annotations

import json
import queue
import secrets
import struct
import threading
import time
from dataclasses import dataclass
from typing import Callable, Protocol

SPP_UUID = "00001101-0000-1000-8000-00805f9b34fb"
KNOWN_HEADERS = frozenset({0x30, 0x1E, 0x1F, 0x2B, 0x1A, 0x0E, 0x4A})
MAX_FRAME = 32784
_ALNUM = b"0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz"


class ProtocolError(ValueError):
    pass


def crc16(data: bytes) -> int:
    """CRC-16/CCITT-FALSE (poly 0x1021, init 0xFFFF)."""
    crc = 0xFFFF
    for b in data:
        crc ^= b << 8
        for _ in range(8):
            crc = ((crc << 1) ^ 0x1021 if crc & 0x8000 else crc << 1) & 0xFFFF
    return crc


def envelope(head: int, order: int, cmd: int, data: bytes, divide: int = 0) -> bytes:
    return struct.pack("<BBHHHiI", head & 0xFF, order & 0xFF, cmd & 0xFFFF, divide & 0xFFFF, len(data), 0,
                       crc16(data)) + data


def node(order: int, pkg: int, urn: str, data: bytes, action: int, fmt: int, command: int = 1) -> bytes:
    if len(urn) != 4 or len(data) > 3000:
        raise ProtocolError("invalid node")
    payload = struct.pack("<HiHBB", pkg & 0xFFFF, -1, action & 0xFFFF, 0, 1) + urn.encode("ascii") + struct.pack(
        "<BH", fmt & 0xFF, len(data)) + data
    return envelope(0x30, order, command, payload, 4 if fmt == 2 else 0)


@dataclass
class Node:
    pkg: int
    urn: str
    format: int
    data: bytes


def frame_action(frame: bytes) -> int:
    return struct.unpack_from("<H", frame, 22)[0]


def nodes(frame: bytes) -> list[Node]:
    p = frame[16:]
    if len(p) < 10:
        raise ProtocolError("node payload too short")
    pkg = struct.unpack_from("<H", p, 0)[0]
    offset = 10
    out: list[Node] = []
    for _ in range(p[9]):
        if offset + 7 > len(p):
            raise ProtocolError("truncated node header")
        n = struct.unpack_from("<H", p, offset + 5)[0]
        if offset + 7 + n > len(p):
            raise ProtocolError("truncated node data")
        out.append(Node(pkg, p[offset:offset + 4].decode("ascii"), p[offset + 4], bytes(p[offset + 7:offset + 7 + n])))
        offset += 7 + n
    if offset != len(p):
        raise ProtocolError("trailing bytes after nodes")
    return out


class FrameParser:
    """Reassembles frames from a byte stream (handles fragmentation and coalescing)."""

    def __init__(self) -> None:
        self._pending = bytearray()

    def feed(self, data: bytes) -> list[bytes]:
        self._pending += data
        if len(self._pending) > 131072:
            raise ProtocolError("parser buffer overflow")
        out: list[bytes] = []
        while len(self._pending) >= 16:
            if self._pending[0] not in KNOWN_HEADERS:
                raise ProtocolError("Unknown SJ header")
            size = 16 + struct.unpack_from("<H", self._pending, 6)[0]
            if size > MAX_FRAME:
                raise ProtocolError("frame too large")
            if len(self._pending) < size:
                break
            frame = bytes(self._pending[:size])
            if struct.unpack_from("<I", frame, 12)[0] != crc16(frame[16:]):
                raise ProtocolError("SJ CRC mismatch")
            out.append(frame)
            del self._pending[:size]
        return out


def crypt(seed: int, data: bytes) -> bytes:
    """LFSR keystream XOR (self-inverse). Keystream depends only on ``seed``."""
    state = seed & 0xFFFF
    out = bytearray()
    for byte in data:
        v = 0
        for bit in range(7, -1, -1):
            high = (state >> 15) & 1
            v = (v << 1) | (((byte >> bit) & 1) ^ high)
            state = ((state << 1) ^ (0xD103 if high else 0)) & 0xFFFF
        out.append(v)
    return bytes(out)


def verify(request: bytes, response: bytes) -> bool:
    if len(request) != 64 or len(response) != 64:
        return False
    original = crypt((request[14] << 8) | request[15], request[16:48])
    restored = crypt(sum(request[16:48]), response[16:48])
    return all((restored[i] ^ request[48 + i % 16]) == original[i] for i in range(32))


def device_auth_response(request: bytes) -> bytes:
    """What a genuine device answers to URN 0002 (used by the simulator and tests)."""
    challenge = crypt((request[14] << 8) | request[15], request[16:48])
    masked = bytes(challenge[i] ^ request[48 + i % 16] for i in range(32))
    return bytes(16) + crypt(sum(request[16:48]), masked) + bytes(16)


def random_ascii(n: int) -> bytes:
    return bytes(secrets.choice(_ALNUM) for _ in range(n))


def battery_percent(fmt: int, data: bytes) -> int:
    if fmt != 0 or len(data) < 2:
        raise ProtocolError("Invalid battery response format")
    if data[1] > 100:
        raise ProtocolError("Invalid battery percentage")
    return data[1]


# --- blocking session (PC-side probe) -------------------------------------------------------


class ByteTransport(Protocol):
    def send(self, data: bytes) -> object: ...
    def recv(self, n: int) -> bytes: ...
    def close(self) -> None: ...


class LensMooSession:
    """Minimal blocking client: handshake, info, battery, button events.

    Mirrors the upstream ordering exactly; does not invent commands.
    """

    def __init__(self, transport: ByteTransport, on_event: Callable[[str, dict], None] = lambda k, d: None,
                 timeout_s: float = 12.0):
        self._t = transport
        self._on_event = on_event
        self._timeout = timeout_s
        self._order = 0
        self._pkg = 0
        self._write_lock = threading.Lock()
        self._order_lock = threading.Lock()
        self._replies: queue.Queue[tuple[Node, float, int]] = queue.Queue(maxsize=256)
        self._failure: BaseException | None = None
        self._closed = False
        self._reader = threading.Thread(target=self._read_loop, name="lensmoo-reader", daemon=True)
        self._reader.start()
        self.info: dict = {}

    def _next(self) -> int:
        with self._order_lock:
            self._order = (self._order + 1) % 253
            return self._order

    def _send(self, data: bytes) -> None:
        with self._write_lock:
            self._t.send(data)

    def _read_loop(self) -> None:
        parser = FrameParser()
        try:
            while not self._closed:
                chunk = self._t.recv(8192)
                if not chunk:
                    raise ConnectionError("SPP EOF")
                for frame in parser.feed(chunk):
                    self._handle(frame)
        except BaseException as exc:  # noqa: BLE001 - surfaced through _alive()
            if not self._closed:
                self._failure = exc
                self._on_event("disconnected", {"reason": type(exc).__name__})

    def _handle(self, frame: bytes) -> None:
        if frame[0] != 0x30 or frame[2] not in (1, 2):
            return
        self._send(envelope(0x30, self._next(), 4, bytes([1, frame[1]])))
        action = frame_action(frame)
        for n in nodes(frame):
            if n.urn in ("C001", "C002") and n.format == 0 and not n.data:
                self._send(node(self._next(), 0, n.urn, b"\x00", 100, 0, 2))
                if n.urn == "C001":
                    self._on_event("ai_button", {})
            if n.urn == "5710" and n.data == b"\x00":
                self._on_event("camera_idle", {})
            try:
                self._replies.put_nowait((n, time.monotonic(), action))
            except queue.Full:
                self._replies.get_nowait()
                self._replies.put_nowait((n, time.monotonic(), action))

    def _alive(self) -> None:
        if self._failure:
            raise ConnectionError(f"LensMoo connection failed: {type(self._failure).__name__}")
        if self._closed:
            raise ConnectionError("Disconnected")

    def request(self, urn: str, data: bytes = b"", action: int = 1, fmt: int = 0) -> tuple[bytes, int]:
        self._alive()
        self._pkg = (self._pkg + 1) & 0xFFFF
        sent_at = time.monotonic()
        self._send(node(self._next(), self._pkg, urn, data, action, fmt))
        deadline = sent_at + self._timeout
        while time.monotonic() < deadline:
            self._alive()
            try:
                n, at, act = self._replies.get(timeout=0.1)
            except queue.Empty:
                continue
            if at >= sent_at and n.urn == urn and (act & 7) != 3:
                return n.data, n.format
        self.close()
        raise TimeoutError(f"No operation response for {urn}")

    def handshake(self, owner_id: str) -> dict:
        owner = owner_id.encode("utf-8")
        if not 1 <= len(owner) <= 255:
            raise ValueError("owner id must be 1..255 bytes")
        self.request("0001", random_ascii(61), 3)
        prefix, seed, challenge = random_ascii(14), random_ascii(2), random_ascii(32)
        auth = prefix + seed + crypt((seed[0] << 8) | seed[1], challenge) + random_ascii(16)
        resp, _ = self.request("0002", auth, 3)
        if not verify(auth, resp):
            raise PermissionError("Handshake verification failed")
        self.request("7100")
        reply, _ = self.request("102E", bytes([2]) + bytes(16) + bytes([len(owner)]) + owner, 3)
        if reply != b"\x02\x00":
            raise PermissionError("Owner reconnect rejected")
        self.request("7110")
        now = time.time()
        clock = {
            "currDate": time.strftime("%Y-%m-%d", time.localtime(now)),
            "currTime": time.strftime("%Y-%m-%d %H:%M:%S", time.localtime(now)),
            "timeZoo": time.strftime("%Z", time.localtime(now)),
            "timestamp": int(now),
        }
        ok, _ = self.request("1007", json.dumps(clock, separators=(",", ":")).encode(), 3, 2)
        if ok != b"\x00":
            raise ProtocolError("Device rejected clock")
        info_raw, _ = self.request("1001")
        bat_raw, bat_fmt = self.request("1003")
        self.request("5713")
        try:
            details = json.loads(info_raw.decode("utf-8"))
        except ValueError:
            details = {}
        self.info = {
            "model": str(details.get("prod_mode", ""))[:80],
            "firmware": str(details.get("soft_ver", ""))[:40],
            "battery": battery_percent(bat_fmt, bat_raw) if len(bat_raw) >= 2 else None,
        }
        return self.info

    def battery(self) -> int:
        data, fmt = self.request("1003")
        return battery_percent(fmt, data)

    def close(self) -> None:
        self._closed = True
        try:
            self._t.close()
        except OSError:
            pass


# --- simulator (tests and demo without hardware) ------------------------------------------------


class SimulatedLensMooDevice:
    """Device side of the handshake, driven over a socket pair. Not a firmware model."""

    def __init__(self, transport: ByteTransport, owner_id: str = "owner-123", battery: int = 76):
        self._t = transport
        self.owner_id = owner_id.encode()
        self.battery = battery
        self.seen_urns: list[str] = []
        self._order = 0
        self._thread = threading.Thread(target=self._loop, daemon=True)
        self._thread.start()

    def _reply(self, urn: str, pkg: int, data: bytes, fmt: int = 0) -> None:
        self._order = (self._order + 1) % 253
        self._t.send(node(self._order, pkg, urn, data, 2, fmt, 1))

    def press_ai_button(self) -> None:
        self._order = (self._order + 1) % 253
        self._t.send(node(self._order, 0, "C001", b"", 1, 0, 1))

    def _loop(self) -> None:
        parser = FrameParser()
        try:
            while True:
                chunk = self._t.recv(8192)
                if not chunk:
                    return
                for frame in parser.feed(chunk):
                    if frame[0] != 0x30 or frame[2] != 1:
                        continue  # ACKs (cmd 4) and button replies (cmd 2)
                    for n in nodes(frame):
                        self.seen_urns.append(n.urn)
                        self._respond(n)
        except OSError:
            return

    def _respond(self, n: Node) -> None:
        if n.urn == "0002":
            self._reply("0002", n.pkg, device_auth_response(n.data))
        elif n.urn == "102E":
            owner = n.data[18:18 + n.data[17]]
            self._reply("102E", n.pkg, b"\x02\x00" if owner == self.owner_id else b"\x02\x01")
        elif n.urn == "1001":
            self._reply("1001", n.pkg, json.dumps({"prod_mode": "XKOENPRO-SIM", "soft_ver": "0.0.0"}).encode())
        elif n.urn == "1003":
            self._reply("1003", n.pkg, bytes([0, self.battery]))
        else:
            self._reply(n.urn, n.pkg, b"\x00")
