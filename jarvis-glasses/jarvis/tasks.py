"""Durable one-shot work for a single PC server. Wall clock deadlines in UTC.

Only the owning device may cancel/list. An offline device does not spend
attempts. Once dispatched, a task is never replayed after a crash: there is
no transactional ACK for a Windows launch or for spoken audio.
"""
from __future__ import annotations

import asyncio
import json
import logging
import re
import sqlite3
import time
from dataclasses import dataclass
from pathlib import Path

from .tools import TOOLS

log = logging.getLogger(__name__)
MAX_DELAY = 30 * 86400
PER_DEVICE = 64
_TERMINAL = ("done", "failed", "cancelled", "expired", "uncertain")


@dataclass(frozen=True)
class Job:
    id: int
    device: str
    name: str
    args: dict
    due: float
    state: str
    attempts: int

    @classmethod
    def read(cls, row):
        return cls(row["id"], row["device"], row["name"], json.loads(row["args"]), row["due"],
                   row["state"], row["attempts"])


def checked(name, args):
    spec = TOOLS.get(name) if isinstance(name, str) else None
    clean = spec.validate(args) if spec and spec.deferred else None
    if clean is None:
        raise ValueError("Invalid deferred capability or arguments")
    return clean


class TaskQueue:
    def __init__(self, path: Path, clock=time.time):
        self.clock = clock
        self.db = sqlite3.connect(path)
        self.db.row_factory = sqlite3.Row
        self.db.executescript("""
            CREATE TABLE IF NOT EXISTS jobs (
                id INTEGER PRIMARY KEY AUTOINCREMENT, device TEXT NOT NULL, request TEXT,
                name TEXT NOT NULL, args TEXT NOT NULL, due REAL NOT NULL, expires REAL NOT NULL,
                state TEXT NOT NULL, updated REAL NOT NULL, attempts INTEGER NOT NULL DEFAULT 0,
                UNIQUE(device,request)
            );
            CREATE INDEX IF NOT EXISTS due_jobs ON jobs(state,due);
        """)
        # The PC service is the sole worker. A previous process may have died
        # between a side effect and its final state update.
        with self.db:
            self.db.execute("UPDATE jobs SET state='uncertain',args='{}',updated=? "
                            "WHERE state IN ('running','awaiting_confirmation')", (clock(),))
        self._single = asyncio.Lock()
        self._maintenance = 0.0

    def close(self):
        self.db.close()

    def enqueue(self, device: str, request: str, name: str, args: dict, delay: int) -> Job:
        clean = checked(name, args)
        if (type(delay) is not int or not 1 <= delay <= MAX_DELAY or not device
                or not isinstance(request, str) or len(request) > 128):
            raise ValueError("Invalid schedule")
        now = self.clock()
        grace = 300 if TOOLS[name].risk else 86400
        with self.db:
            self.db.execute("BEGIN IMMEDIATE")
            if request:
                prev = self.db.execute("SELECT * FROM jobs WHERE device=? AND request=?", (device, request)).fetchone()
                if prev:
                    return Job.read(prev)
            size = self.db.execute("SELECT COUNT(*) FROM jobs WHERE device=? AND state='pending'", (device,))
            if size.fetchone()[0] >= PER_DEVICE:
                raise ValueError("Too many pending tasks")
            cur = self.db.execute(
                "INSERT INTO jobs(device,request,name,args,due,expires,state,updated) "
                "VALUES(?,?,?,?,?,?,'pending',?)",
                (device, request or None, name, json.dumps(clean), now+delay, now+delay+grace, now))
            return Job(cur.lastrowid, device, name, clean, now+delay, "pending", 0)

    def list(self, device: str, history=False) -> list[Job]:
        where = "" if history else "AND state IN ('pending','running','awaiting_confirmation')"
        order = "updated DESC" if history else "due,id"
        return [Job.read(row) for row in self.db.execute(
            f"SELECT * FROM jobs WHERE device=? {where} ORDER BY {order} LIMIT 64", (device,))]

    def cancel(self, device: str, job_id: int) -> bool:
        with self.db:
            return self.db.execute("UPDATE jobs SET state='cancelled',args='{}',updated=? "
                                   "WHERE id=? AND device=? AND state='pending'",
                                   (self.clock(), job_id, device)).rowcount == 1

    def _finish(self, job_id, state):
        if state not in _TERMINAL:
            raise ValueError("Invalid completion state")
        with self.db:
            self.db.execute("UPDATE jobs SET state=?,args='{}',updated=? WHERE id=?",
                            (state, self.clock(), job_id))

    def _claim(self, online):
        now = self.clock()
        with self.db:
            if now >= self._maintenance:
                self.db.execute("DELETE FROM jobs WHERE updated<? AND state!='pending'", (now-7*86400,))
                self._maintenance = now + 3600
            self.db.execute("UPDATE jobs SET state='expired',args='{}',updated=? "
                            "WHERE state='pending' AND expires<=?", (now, now))
            for row in self.db.execute("SELECT * FROM jobs WHERE state='pending' AND due<=? ORDER BY due,id", (now,)):
                if not online(row["device"]):
                    continue
                try:
                    job = Job.read(row)
                    checked(job.name, job.args)
                except (ValueError, TypeError, RecursionError):
                    self._finish(row["id"], "failed")
                    continue
                state = "awaiting_confirmation" if TOOLS[job.name].risk else "running"
                taken = self.db.execute("UPDATE jobs SET state=?,attempts=attempts+1,updated=? "
                                        "WHERE id=? AND state='pending' AND attempts=0",
                                        (state, now, job.id))
                if taken.rowcount:
                    return Job(job.id, job.device, job.name, job.args, job.due, state, 1)
        return None

    async def tick(self, online, dispatch) -> bool:
        async with self._single:
            job = self._claim(online)
            if job is None:
                return False
            try:
                state = await asyncio.wait_for(dispatch(job), timeout=125)
            except asyncio.CancelledError:
                self._finish(job.id, "uncertain")
                raise
            except (TimeoutError, ConnectionError):
                state = "uncertain"
            except Exception as exc:
                log.warning("Scheduled task %d failed (%s)", job.id, type(exc).__name__)
                state = "failed"
            self._finish(job.id, state if state in _TERMINAL else "failed")
            return True

    async def worker(self, online, dispatch):
        while True:
            try:
                await self.tick(online, dispatch)
            except sqlite3.Error as exc:
                log.warning("Queue unavailable (%s)", type(exc).__name__)
                await asyncio.sleep(5)
            await asyncio.sleep(0.5)


_AMOUNTS = {
    "a": 1, "an": 1, "one": 1, "אחת": 1, "two": 2, "שתי": 2,
    "three": 3, "שלוש": 3, "four": 4, "ארבע": 4, "five": 5, "חמש": 5,
    "six": 6, "שש": 6, "seven": 7, "שבע": 7, "eight": 8, "שמונה": 8,
    "nine": 9, "תשע": 9, "ten": 10, "עשר": 10, "fifteen": 15, "עשרים": 20,
    "twenty": 20, "שלושים": 30, "thirty": 30,
}
_SPECIAL = {"שעתיים": 7200, "דקתיים": 120, "חצי שעה": 1800, "רבע שעה": 900,
            "half an hour": 1800, "עשר דקות": 600, "חמש עשרה דקות": 900}
_DURATION = (r"(?P<duration>" + "|".join(_SPECIAL) + r"|(?:(?P<number>\d{1,7}|" + "|".join(_AMOUNTS)
             + r")\s*)?(?P<unit>שניות|שנייה|שניה|דקות|דקה|שעות|שעה|seconds?|minutes?|hours?))")
_REMIND = re.compile(r"(?:תזכיר לי|הזכר לי|remind me)\s+(?:בעוד|עוד|in)\s+" + _DURATION +
                     r"(?:\s+to)?[ ,:]+(?P<body>.+)", re.I)
_LATER = re.compile(r"(?P<app>(?:ת?פתח|open|launch|start)\s+.+?)\s+(?:בעוד|עוד|in)\s+" + _DURATION, re.I)


def delay_seconds(match):
    raw = match["duration"].lower()
    if raw in _SPECIAL:
        return _SPECIAL[raw]
    unit = match["unit"].lower()
    number = (match["number"] or "").lower()
    if not number and unit not in {"שנייה", "שניה", "דקה", "שעה"}:
        raise ValueError("Missing amount")
    factor = 3600 if unit.startswith(("hour", "שע")) else 60 if unit.startswith(("min", "דק")) else 1
    return (_AMOUNTS[number] if number in _AMOUNTS else int(number or 1)) * factor


def schedule_request(text: str):
    """Match the whole request before plan splitting. The reminder body is inert data."""
    clean = re.sub(r"^(?:(?:(?:hey )?jarvis|ג['׳]?א?רוויס|please|בבקשה|אפשר|can you|תוכל)[ ,]+)+",
                   "", text.strip(), flags=re.I).rstrip(".?!")
    m = _REMIND.fullmatch(clean)
    if m:
        if re.match(r"(?:ו?חצי|ו?רבע|ו?\d+ |and (?:a |[0-9]))", m["body"], re.I):
            raise ValueError("One duration only")
        return "task.schedule", {"tool": "task.remind", "args": {"text": m["body"]}, "delay": delay_seconds(m)}
    if re.match(r"^(?:תזכיר לי|הזכר לי|remind me)\b", clean, re.I):
        raise ValueError("Specify a duration and reminder")
    if re.fullmatch(r"(?:רשימת (?:התזכורות|המשימות)|מה התזכורות שלי|list (?:my )?(?:reminders|tasks))", clean, re.I):
        return "task.list", {}
    m = re.fullmatch(r"(?:ת?בטל (?:תזכורת|משימה)|cancel (?:reminder|task)) #?(\d{1,16})", clean, re.I)
    if m:
        return "task.cancel", {"id": int(m[1])}
    m = _LATER.fullmatch(clean)
    if m:
        from .intents import parse
        from .resolver import veto
        app = parse(m["app"])
        if (app.name != "desktop.open_app" or veto(m["app"])
                or re.search(r"\b(?:ואז|וגם|and|then|בעוד|עוד|in)\b", m["app"], re.I)):
            raise ValueError("One application only")
        return "task.schedule", {"tool": app.name, "args": app.slots, "delay": delay_seconds(m)}
    if re.match(r"^(?:ת?פתח|open|launch|start)\s+.+?\s+(?:בעוד|עוד|in|tomorrow|later|מחר|אחר כך|בשעה)\b", clean, re.I):
        raise ValueError("Unclear delay, do not launch now")
    return None
