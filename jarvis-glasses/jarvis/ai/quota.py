"""Local quota bookkeeping for free tiers.

We never rely on the provider to stop us: the tracker enforces the configured
requests-per-minute and requests-per-day *before* a call is made, persists the
counters across restarts, and honours ``429`` responses by marking the model as
exhausted until the reset time.
"""

from __future__ import annotations

import json
import threading
import time
from collections import deque
from dataclasses import dataclass, field
from datetime import datetime, timedelta, timezone
from pathlib import Path
from typing import Callable

try:  # Gemini daily quotas reset at midnight Pacific time.
    from zoneinfo import ZoneInfo

    _PACIFIC: timezone | ZoneInfo = ZoneInfo("America/Los_Angeles")
except Exception:  # pragma: no cover - Windows without tzdata
    _PACIFIC = timezone(timedelta(hours=-8))


def next_pacific_midnight(now: float) -> float:
    local = datetime.fromtimestamp(now, _PACIFIC)
    tomorrow = (local + timedelta(days=1)).replace(hour=0, minute=0, second=0, microsecond=0)
    return tomorrow.timestamp()


@dataclass
class _Bucket:
    minute: deque = field(default_factory=deque)
    day_count: int = 0
    day_reset_at: float = 0.0
    exhausted_until: float = 0.0


class QuotaTracker:
    def __init__(self, state_path: Path | None = None, clock: Callable[[], float] = time.time):
        self._clock = clock
        self._path = state_path
        self._lock = threading.Lock()
        self._buckets: dict[str, _Bucket] = {}
        self._load()

    @staticmethod
    def key(provider: str, model: str) -> str:
        return f"{provider}/{model}"

    def _bucket(self, key: str) -> _Bucket:
        b = self._buckets.get(key)
        now = self._clock()
        if b is None:
            b = _Bucket(day_reset_at=next_pacific_midnight(now))
            self._buckets[key] = b
        if now >= b.day_reset_at:
            b.day_count = 0
            b.day_reset_at = next_pacific_midnight(now)
        while b.minute and now - b.minute[0] >= 60:
            b.minute.popleft()
        return b

    def available(self, provider: str, model: str, rpm: int, rpd: int) -> tuple[bool, float | None]:
        """Return (ok, reset_at). ``rpm``/``rpd`` <= 0 means unlimited (local)."""
        with self._lock:
            b = self._bucket(self.key(provider, model))
            now = self._clock()
            if b.exhausted_until > now:
                return False, b.exhausted_until
            if rpd > 0 and b.day_count >= rpd:
                return False, b.day_reset_at
            if rpm > 0 and len(b.minute) >= rpm:
                return False, b.minute[0] + 60
            return True, None

    def record(self, provider: str, model: str) -> None:
        with self._lock:
            b = self._bucket(self.key(provider, model))
            b.minute.append(self._clock())
            b.day_count += 1
            self._save()

    def mark_exhausted(self, provider: str, model: str, retry_after_s: float | None = None) -> float:
        with self._lock:
            b = self._bucket(self.key(provider, model))
            now = self._clock()
            until = now + retry_after_s if retry_after_s else b.day_reset_at
            b.exhausted_until = max(b.exhausted_until, until)
            self._save()
            return b.exhausted_until

    def snapshot(self) -> dict[str, dict]:
        with self._lock:
            out = {}
            for k in list(self._buckets):
                b = self._bucket(k)
                out[k] = {
                    "last_minute": len(b.minute),
                    "today": b.day_count,
                    "day_reset_at": b.day_reset_at,
                    "exhausted_until": b.exhausted_until,
                }
            return out

    # -- persistence -------------------------------------------------------------
    def _load(self) -> None:
        if not self._path or not self._path.exists():
            return
        try:
            data = json.loads(self._path.read_text("utf-8"))
        except (OSError, ValueError):
            return
        for k, v in data.items():
            self._buckets[k] = _Bucket(
                minute=deque(v.get("minute", [])),
                day_count=int(v.get("day_count", 0)),
                day_reset_at=float(v.get("day_reset_at", 0)),
                exhausted_until=float(v.get("exhausted_until", 0)),
            )

    def _save(self) -> None:
        if not self._path:
            return
        data = {
            k: {
                "minute": list(b.minute),
                "day_count": b.day_count,
                "day_reset_at": b.day_reset_at,
                "exhausted_until": b.exhausted_until,
            }
            for k, b in self._buckets.items()
        }
        self._path.parent.mkdir(parents=True, exist_ok=True)
        tmp = self._path.with_suffix(".tmp")
        tmp.write_text(json.dumps(data), "utf-8")
        tmp.replace(self._path)
