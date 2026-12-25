"""No real network, notifications, or desktop actions."""
import asyncio

import pytest

from jarvis.tasks import MAX_DELAY, PER_DEVICE, TaskQueue, schedule_request


@pytest.fixture
def queue(tmp_path):
    q = TaskQueue(tmp_path/"work.db", clock=lambda: 100)
    yield q
    q.close()


def test_idempotent_restart_and_scoped_cancellation(tmp_path):
    path = tmp_path/"q.sqlite"
    q = TaskQueue(path)
    args = {"text":"synthetic"}
    a = q.enqueue("A", "key", "task.remind", args, 10)
    q.close()
    q = TaskQueue(path)
    assert q.enqueue("A", "key", "task.remind", args, 10) == a
    assert q.enqueue("B", "key", "task.remind", args, 10).id != a.id
    assert len(q.list("A")) == len(q.list("B")) == 1
    assert not q.cancel("B", a.id)
    assert q.cancel("A", a.id)
    assert not q.cancel("A", a.id)
    assert q.enqueue("A", "key", "task.remind", args, 10).state == "cancelled"
    assert q.list("A", history=True)[0].args == {}
    q.close()


@pytest.mark.parametrize("name,args,delay", [
    ("task.remind", {"text":""}, 1), ("claude.ask", {"text":"x"}, 1),
    ("task.remind", {"text":"x"*201}, 1), ("desktop.open_app", {"app":42}, 1),
    ("desktop.input", {}, 1), ("system.time", {"other":True}, 1), ("memory.purge", {}, 1),
    ("system.time", {}, True), ("system.status", {}, 0), ("system.date", {}, MAX_DELAY+1)
])
def test_invalid_deferred_actions(queue, name, args, delay):
    with pytest.raises(ValueError):
        queue.enqueue("A", "single", name, args, delay)
    assert not queue.list("A")


def test_pending_quota_is_per_device(queue):
    for i in range(PER_DEVICE):
        queue.enqueue("A", str(i), "system.date", {}, 10)
    with pytest.raises(ValueError):
        queue.enqueue("A", "full", "system.date", {}, 10)
    assert queue.enqueue("B", "full", "system.date", {}, 10)


async def test_single_flight_offline_and_expiry(queue):
    seen, busy = [], []
    async def run(job):
        busy.append(job.id)
        await asyncio.sleep(0)
        seen.append((job.device, len(busy), job.attempts))
        busy.remove(job.id)
        return "done"
    for i in range(3):
        queue.enqueue(str(i), "r", "system.time", {}, 20)
    queue.enqueue("4", "r", "desktop.open_app", {"app":"chrome"}, 20)
    assert not await queue.tick(lambda d: True, run)
    queue.clock = lambda: 120
    await asyncio.gather(*(queue.tick(lambda d: d in {"1","2"}, run) for _ in range(6)))
    assert seen == [("1",1,1), ("2",1,1)]
    queue.clock = lambda: 430
    assert await queue.tick(lambda d: True, run)
    assert seen[-1] == ("0",1,1)
    assert queue.list("4",history=True)[0].state == "expired"
    assert not await queue.tick(lambda d: True, run)


async def test_worker_failure_and_cancel_not_retried(queue):
    queue.enqueue("A","r","system.status",{},1)
    queue.enqueue("B","r","system.time",{},1)
    queue.clock = lambda: 110
    async def fail(job):
        if job.device == "B":
            raise asyncio.CancelledError()
        raise ValueError("synthetic")
    assert await queue.tick(lambda d: True,fail)
    with pytest.raises(asyncio.CancelledError):
        await queue.tick(lambda d: True,fail)
    assert not await queue.tick(lambda d: True,fail)
    assert [queue.list(d,True)[0].state for d in "AB"] == ["failed","uncertain"]


def test_interrupted_launch_and_pending_restart(tmp_path):
    path = tmp_path/"durable.db"
    q = TaskQueue(path,clock=lambda: 10)
    q.enqueue("A","k","desktop.open_app",{"app":"chrome"},1)
    q.enqueue("B","k","system.time",{},1)
    q.clock = lambda: 12
    assert q._claim(lambda d: True).state == "awaiting_confirmation"
    q.close()
    other = TaskQueue(path,clock=lambda: 15)
    assert other.list("A",True)[0].state == "uncertain"
    assert other._claim(lambda d: True).device == "B"
    assert other._claim(lambda d: True) is None
    other.close()


@pytest.mark.parametrize("text,seconds", [
    ("תזכיר לי בעוד דקה לקנות חלב", 60), ("תזכיר לי עוד 2 שעות לפתוח כרום",7200),
    ("remind me in 15 seconds to open chrome and mute", 15),
    ("פתח כרום בעוד 5 דקות",300), ("open chrome in 3 minutes",180),
])
def test_scheduled_phrases(text,seconds):
    assert schedule_request(text)[1]["delay"] == seconds


@pytest.mark.parametrize("text, seconds", [
    ("ג׳רוויס תזכיר לי בעוד חצי שעה לקנות חלב", 1800),
    ("תזכיר לי בעוד שתי דקות להתקשר", 120),
    ("תזכיר לי בעוד שעתיים לקנות חלב", 7200),
    ("תזכיר לי בעוד חמש עשרה דקות להתקשר", 900),
    ("פתח כרום בעוד חמש דקות", 300),
    ("please remind me in half an hour to call", 1800),
    ("open chrome in a minute", 60),
])
def test_spoken_durations(text, seconds):
    assert schedule_request(text)[1]["delay"] == seconds


@pytest.mark.parametrize("text", ["open chrome in several minutes", "פתח כרום בעוד כמה דקות",
                                  "תזכיר לי בעוד שעה וחצי לקנות חלב", "remind me in minutes to buy milk",
                                  "פתח כרום מחר", "open chrome and mute in ten minutes"])
def test_malformed_delay_never_falls_through_to_immediate_launch(text):
    with pytest.raises(ValueError):
        schedule_request(text)
