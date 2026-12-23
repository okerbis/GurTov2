"""Phone ↔ PC pairing and per-device tokens.

1. ``jarvis pair`` creates a one-time code (5 min TTL, 5 attempts) and shows a
   QR code containing: host addresses, port, certificate fingerprint, code.
2. The phone connects with the fingerprint pinned and POSTs the code to
   ``/api/pair``; it receives a random 256-bit device token.
3. Only SHA-256(token) is stored on the PC. Tokens can be revoked per device.
"""

from __future__ import annotations

import hashlib
import hmac
import json
import secrets
import threading
import time
from dataclasses import asdict, dataclass, field
from pathlib import Path
from typing import Any

from ..errors import JarvisError, auth_failed

CODE_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"  # no 0/O/1/I


def _hash(token: str) -> str:
    return hashlib.sha256(token.encode()).hexdigest()


@dataclass
class Device:
    device_id: str
    name: str
    token_sha256: str
    created_at: float
    last_seen: float = 0.0
    revoked: bool = False
    meta: dict[str, Any] = field(default_factory=dict)


@dataclass
class PairingCode:
    code: str
    expires_at: float
    attempts_left: int = 5


class DeviceRegistry:
    def __init__(self, path: Path | None, clock=time.time, ttl_s: int = 300):
        self._path = path
        self._clock = clock
        self._ttl = ttl_s
        self._lock = threading.Lock()
        self._devices: dict[str, Device] = {}
        self._code: PairingCode | None = None
        self._mtime = 0.0
        self._load()

    def _load(self) -> None:
        """(Re)read devices.json – lets the CLI add/revoke devices while the server runs."""
        if not self._path or not self._path.exists():
            return
        mtime = self._path.stat().st_mtime
        if mtime == self._mtime:
            return
        self._mtime = mtime
        self._devices = {d["device_id"]: Device(**d) for d in json.loads(self._path.read_text("utf-8"))}

    # -- pairing codes -------------------------------------------------------------------
    def new_pairing_code(self) -> PairingCode:
        code = "".join(secrets.choice(CODE_ALPHABET) for _ in range(8))
        with self._lock:
            self._code = PairingCode(code, self._clock() + self._ttl)
            return self._code

    def pair(self, code: str, device_name: str, meta: dict | None = None) -> tuple[Device, str]:
        with self._lock:
            pc = self._code
            if pc is None or self._clock() > pc.expires_at:
                self._code = None
                raise _pairing_error("no active pairing code (expired or not started)")
            if pc.attempts_left <= 0:
                self._code = None
                raise _pairing_error("too many attempts")
            if not hmac.compare_digest(pc.code, (code or "").strip().upper()):
                pc.attempts_left -= 1
                if pc.attempts_left <= 0:
                    self._code = None
                raise _pairing_error("wrong code")
            self._code = None  # single use
            token = secrets.token_urlsafe(32)
            device = Device(
                device_id="dev_" + secrets.token_hex(6),
                name=(device_name or "phone")[:60],
                token_sha256=_hash(token),
                created_at=self._clock(),
                meta=meta or {},
            )
            self._devices[device.device_id] = device
            self._save()
            return device, token

    # -- authentication --------------------------------------------------------------------
    def authenticate(self, token: str | None) -> Device:
        if not token:
            raise auth_failed("missing token")
        digest = _hash(token)
        with self._lock:
            self._load()
            for d in self._devices.values():
                if hmac.compare_digest(d.token_sha256, digest):
                    if d.revoked:
                        raise auth_failed("device revoked")
                    d.last_seen = self._clock()
                    return d
        raise auth_failed("unknown token")

    def revoke(self, device_id: str) -> bool:
        with self._lock:
            d = self._devices.get(device_id)
            if not d:
                return False
            d.revoked = True
            self._save()
            return True

    def devices(self) -> list[Device]:
        return list(self._devices.values())

    def _save(self) -> None:
        if not self._path:
            return
        self._path.parent.mkdir(parents=True, exist_ok=True)
        tmp = self._path.with_suffix(".tmp")
        tmp.write_text(json.dumps([asdict(d) for d in self._devices.values()], indent=2), "utf-8")
        tmp.replace(self._path)


def _pairing_error(reason: str) -> JarvisError:
    return JarvisError(
        code="PAIRING_FAILED",
        message=f"Pairing failed: {reason}",
        message_he="הצימוד נכשל. צור קוד חדש במחשב ונסה שוב.",
        action="Run 'python -m jarvis pair' on the PC and scan the new QR code within 5 minutes.",
        retryable=False,
        details={"reason": reason},
    )


def qr_payload(hosts: list[str], port: int, fingerprint: str, code: str, pc_name: str) -> str:
    """Compact JSON the Android app understands (see android/.../Pairing.kt)."""
    return json.dumps({"v": 1, "h": hosts, "p": port, "fp": fingerprint, "c": code, "n": pc_name},
                      separators=(",", ":"))


def render_qr_ascii(payload: str) -> str:
    import qrcode

    qr = qrcode.QRCode(border=1)
    qr.add_data(payload)
    qr.make(fit=True)
    lines = []
    matrix = qr.get_matrix()
    for y in range(0, len(matrix), 2):
        row = ""
        for x in range(len(matrix[0])):
            top = matrix[y][x]
            bottom = matrix[y + 1][x] if y + 1 < len(matrix) else False
            row += "█" if top and bottom else "▀" if top else "▄" if bottom else " "
        lines.append(row)
    return "\n".join(lines)


def render_qr_png(payload: str, path: Path) -> Path:
    import qrcode

    qrcode.make(payload).save(str(path))
    return path


def issue_token_offline(registry: DeviceRegistry, name: str) -> tuple[Device, str]:
    """CLI helper: create a device token without the phone flow (e.g. for an OpenAI-compatible client)."""
    code = registry.new_pairing_code().code
    return registry.pair(code, name, {"kind": "manual"})
