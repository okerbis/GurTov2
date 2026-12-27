"""Album slideshow: exact approval, exact pictures, exact monitor, and clearing on every loss."""

from __future__ import annotations

import asyncio
import base64
import hashlib

import pytest

from jarvis.agent import Agent
from jarvis.desktop import AppCatalog, DesktopController, FakePlatform, FileIndex, Monitor
from jarvis.desktop.slideshow import BLACK, MAX_IMAGE_BYTES, SlideShow
from jarvis.errors import JarvisError
from jarvis.security import ConfirmationGate, Risk, risk_of
from jarvis.tools import PLAN_ACTIONS, TOOLS

from test_server_network import connected_client, stack  # noqa: F401  (fixture)


def jpeg(n: int) -> bytes:
    return b"\xff\xd8\xff\xe0" + bytes([n]) * 40 + b"\xff\xd9"


def b64(n: int) -> str:
    return base64.b64encode(jpeg(n)).decode()


def items(*ns: int) -> list[dict]:
    return [{"id": f"pic-{n}", "sha256": hashlib.sha256(jpeg(n)).hexdigest(), "size": len(jpeg(n))} for n in ns]


class Rig:
    def __init__(self, viewers: int = 1):
        self.now = 1000.0
        self.viewers = viewers
        self.shown: list[tuple[int, dict]] = []
        self.platform = FakePlatform()
        self.desk = DesktopController(self.platform, AppCatalog({}, shortcut_dirs=[]), FileIndex([]), push=self.push)
        self.gate = ConfirmationGate(ttl_s=1)
        self.agent = Agent(None, None, None, self.desk, self.gate)
        self.agent.slides = SlideShow(self.desk, lambda: self.now)
        self.asked: list[dict] = []
        self.answer: bool | None = True
        self.while_asking = None
        self.s = self.agent.session("phone", self.send)
        self.s.reply_lang = "he"

    async def push(self, screen, item):
        self.shown.append((screen, item))
        return self.viewers

    async def send(self, msg):
        self.asked.append(msg)
        if self.while_asking:
            await self.while_asking()
        if self.answer is not None:
            asyncio.get_running_loop().call_soon(self.gate.resolve, msg["confirmation_id"], self.answer, "phone")

    async def cmd(self, name, **args):
        return await self.agent.handle(self.s, {"type": "command", "name": name, "args": args, "id": "x"})

    async def begin(self, ns=(1, 2, 3), screen=2, **over):
        name = next((m.name for m in self.platform.monitors() if m.index == screen), "?")
        return await self.cmd("slideshow.begin", **{"album": "נובי גוד", "items": items(*ns), "screen": screen,
                                                   "monitor": name, **over})

    async def load(self, ns=(1, 2, 3)):
        show = (await self.begin(ns))["data"]["show"]
        for n in ns:
            r = await self.cmd("slideshow.image", show=show, id=f"pic-{n}", jpeg_b64=b64(n))
        return show, r

    def pictures(self):
        return [i["jpeg_b64"] for _, i in self.shown if i["jpeg_b64"] != BLACK]

    async def tick(self, dt=0.0):
        self.now += dt
        await self.agent.slides.tick()


@pytest.fixture
async def rig():
    r = Rig()
    yield r
    await r.agent.slides.close()


def code(r):
    return r["error"]["code"] if r["type"] == "error" else None


async def test_approval_names_album_count_and_exact_screen_then_shows_in_order(rig):
    show, r = await rig.load()
    assert len(rig.asked) == 1
    text = rig.asked[0]["summary"]
    assert "נובי גוד" in text and "3 תמונות" in text and "מסך 2" in text and rig.platform.monitors()[1].name in text
    assert rig.asked[0]["risk"] == "EXTERNAL"
    assert r["data"] == {"state": "playing", "show": show, "index": 1, "count": 3, "received": 3}
    assert rig.pictures() == [b64(1)]                       # nothing before the last approved picture arrived
    for op, n in (("next", 2), ("next", 3), ("next", 1), ("previous", 3)):
        await rig.cmd("slideshow.control", show=show, op=op)
        assert rig.pictures()[-1] == b64(n)
    assert {s for s, _ in rig.shown} == {2}


async def test_automatic_steps_pause_and_resume(rig):
    show, _ = await rig.load((1, 2))
    await rig.tick(8)
    assert rig.pictures() == [b64(1), b64(2)]
    await rig.cmd("slideshow.control", show=show, op="pause")
    await rig.tick(60)
    assert len(rig.pictures()) == 2
    await rig.cmd("slideshow.control", show=show, op="resume")
    await rig.tick(1)
    assert len(rig.pictures()) == 2
    await rig.tick(8)
    assert rig.pictures()[-1] == b64(1)


@pytest.mark.parametrize("answer,expected", [(False, "CONFIRMATION_REJECTED"), (None, "CONFIRMATION_EXPIRED")])
async def test_denied_or_unanswered_shows_nothing(rig, answer, expected):
    rig.answer = answer
    rig.gate.ttl_s = 0.05
    assert code(await rig.begin()) == expected
    assert rig.agent.slides.show is None and not rig.shown and not rig.platform.calls


async def test_wrong_reordered_repeated_or_extra_picture_ends_the_show(rig):
    for bad in ({"id": "pic-2", "jpeg_b64": b64(2)},        # out of order
                {"id": "pic-1", "jpeg_b64": b64(9)},        # another picture under an approved id
                {"id": "pic-9", "jpeg_b64": b64(1)},
                {"id": "pic-1", "jpeg_b64": "%%%"},
                {"id": "pic-1", "jpeg_b64": None}):
        show = (await rig.begin())["data"]["show"]
        assert code(await rig.cmd("slideshow.image", show=show, **bad)) == "SLIDESHOW_MISMATCH"
        assert rig.agent.slides.show is None
        assert code(await rig.cmd("slideshow.image", show=show, id="pic-1", jpeg_b64=b64(1))) == "SLIDESHOW_ENDED"
    show, _ = await rig.load()
    assert code(await rig.cmd("slideshow.image", show=show, id="pic-1", jpeg_b64=b64(1))) == "SLIDESHOW_MISMATCH"


async def test_unknown_screen_never_falls_back(rig):
    for over in ({"screen": 7}, {"screen": 2, "monitor": "Another TV"}):
        assert code(await rig.begin(**over)) == "DISPLAY_CHANGED"
    assert not rig.asked and not rig.shown and not rig.platform.calls
    assert code(await rig.begin(screen="2")) == "PROTO_BAD_MESSAGE"
    assert code(await rig.begin(screen=True)) == "PROTO_BAD_MESSAGE"


async def test_screen_changed_while_asking(rig):
    async def swap():
        m = rig.platform._monitors[1]
        rig.platform._monitors[1] = Monitor(2, m.name, m.x, m.y + 1, m.width, m.height)
    rig.while_asking = swap
    assert code(await rig.begin()) == "DISPLAY_CHANGED"
    assert not rig.shown


async def test_phone_lost_while_asking_cannot_start_later(rig):
    async def drop():
        await rig.agent.slides.device_lost("phone")
    rig.while_asking = drop
    assert code(await rig.begin()) == "LINK_LOST"
    assert rig.agent.slides.show is None


async def test_every_loss_clears_the_screen_and_the_memory(rig):
    async def monitor_gone():
        rig.platform._monitors.pop()
        await rig.tick()

    async def link_gone():
        await rig.agent.slides.device_lost("phone")

    async def too_long():
        await rig.tick(30 * 60)

    async def stop():
        await rig.cmd("slideshow.control", show=rig.agent.slides.show.id, op="stop")

    for loss, why in ((stop, "stopped"), (link_gone, "link"), (too_long, "time"), (monitor_gone, "display")):
        await rig.load()
        show = rig.agent.slides.show
        await loss()
        assert rig.agent.slides.show is None and rig.agent.slides.last_end == why
        assert show.images == [] and rig.shown[-1][1]["jpeg_b64"] == BLACK
        assert 2 not in rig.desk.display.content            # nothing for a page that reconnects later
        assert code(await rig.cmd("slideshow.control", show=show.id, op="next")) == "SLIDESHOW_ENDED"


async def test_unfinished_upload_ends(rig):
    show = (await rig.begin())["data"]["show"]
    await rig.cmd("slideshow.image", show=show, id="pic-1", jpeg_b64=b64(1))
    await rig.tick(59)
    assert rig.agent.slides.show
    await rig.tick(2)
    assert rig.agent.slides.last_end == "upload" and not rig.shown


async def test_viewer_opens_once_and_a_closed_viewer_ends_the_show(rig):
    rig.viewers = 0
    await rig.load()
    for _ in range(10):
        await rig.tick(1)
    rig.viewers = 1
    await rig.tick(1)
    await rig.tick(8)
    assert rig.pictures()[-1] == b64(2)
    rig.viewers = 0
    await rig.tick(8)
    await rig.tick(21)
    assert rig.agent.slides.last_end == "viewer"
    assert [c[0] for c in rig.platform.calls].count("open_browser") == 1


async def test_other_content_on_the_screen_is_left_alone(rig):
    await rig.load()
    await rig.desk.show_on_screen(2, {"kind": "url", "url": "https://example.com"})
    await rig.tick(1)
    assert rig.agent.slides.last_end == "other" and rig.shown[-1][1]["kind"] == "url"


async def test_another_phone_cannot_touch_the_show(rig):
    show, _ = await rig.load()
    other = rig.agent.session("tablet", rig.send)
    r = await rig.agent.handle(other, {"type": "command", "name": "slideshow.control", "args": {"show": show, "op": "stop"}})
    assert code(r) == "SLIDESHOW_ENDED" and rig.agent.slides.show


@pytest.mark.parametrize("change", [
    lambda i: i.pop("size"), lambda i: i.update(size=MAX_IMAGE_BYTES + 1), lambda i: i.update(id="../x"),
    lambda i: i.update(sha256="zz"), lambda i: i.update(extra=1), lambda i: i.update(size=True)])
def test_request_is_strict(change):
    it = items(1)
    change(it[0])
    with pytest.raises(ValueError):
        SlideShow.checked({"album": "a", "items": it, "screen": 1, "monitor": "m"})


def test_request_limits():
    base = {"album": "a", "items": items(1), "screen": 1, "monitor": "m"}
    SlideShow.checked(base)
    for over in ({"items": []}, {"items": items(1, 1)}, {"items": items(*range(61))}, {"album": "a\nb"}, {"album": " "},
                 {"screen": 0}, {"more": 1}):
        with pytest.raises(ValueError):
            SlideShow.checked({**base, **over})


def test_registration_never_reaches_the_planner():
    assert risk_of(TOOLS["slideshow.begin"].action) is Risk.EXTERNAL
    assert not any(n.startswith("slideshow") for n in PLAN_ACTIONS)


async def test_over_the_network_and_link_loss(stack):  # noqa: F811
    from jarvis.security.pairing import issue_token_offline
    _, token = issue_token_offline(stack.registry, "phone")
    seen = []

    async def on(msg):
        seen.append(msg)
        if msg["type"] == "confirm_request":
            await c.send({"type": "confirm_response", "confirmation_id": msg["confirmation_id"], "approved": True})

    c, task = await connected_client(stack, token, on)
    while not seen:
        await asyncio.sleep(0.01)
    assert seen[0]["features"]["slideshow"]["max_images"] == 60
    m = stack.platform.monitors()[1]
    r = await c.request({"type": "command", "name": "slideshow.begin", "args": {
        "album": "a", "items": items(1), "screen": m.index, "monitor": m.name}}, 5)
    show = r["data"]["show"]
    r = await c.request({"type": "command", "name": "slideshow.image", "args": {
        "show": show, "id": "pic-1", "jpeg_b64": b64(1)}}, 5)
    assert r["data"]["state"] == "playing"
    await c.stop()
    await asyncio.wait_for(task, 5)
    for _ in range(100):
        if stack.agent.slides.show is None:
            break
        await asyncio.sleep(0.02)
    assert stack.agent.slides.last_end == "link"
