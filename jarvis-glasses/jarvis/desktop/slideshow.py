"""One confirmed slideshow of an exact, frozen list of pictures on one chosen monitor.

``begin`` is confirmed by the user (display.presentation, always EXTERNAL) for this album name, picture list and
monitor. The approval covers nothing else: every picture must match the approved id, order, size and SHA-256, the
monitor must stay the same physical one, and there is never a fallback to another screen. Pictures live in memory
only. Any loss (phone link, viewer, monitor, time limit) ends the show, clears the screen and drops the pictures.
"""

from __future__ import annotations

import asyncio
import base64
import binascii
import hashlib
import logging
import re
import secrets
import time
from dataclasses import dataclass, field
from typing import Any, Awaitable, Callable

from ..errors import JarvisError
from .controller import DesktopController
from .platform import Monitor

log = logging.getLogger("jarvis.slideshow")

MAX_IMAGES = 60
MAX_IMAGE_BYTES = 2 * 1024 * 1024
MAX_TOTAL_BYTES = 64 * 1024 * 1024
OPS = ("next", "previous", "pause", "resume", "stop", "status")
_ID = re.compile(r"[A-Za-z0-9-]{1,64}")
_SHA = re.compile(r"[0-9a-f]{64}")
# A black pixel shown as an ordinary image, so a viewer page that was already open can also be cleared.
BLACK = ("/9j/4AAQSkZJRgABAQAAAQABAAD/2wBDAAgGBgcGBQgHBwcJCQgKDBQNDAsLDBkSEw8UHRofHh0aHBwgJC4nICIsIxwcKDcpLDAxNDQ0Hyc5"
         "PTgyPC4zNDL/wAALCAABAAEBAREA/8QAHwAAAQUBAQEBAQEAAAAAAAAAAAECAwQFBgcICQoL/8QAtRAAAgEDAwIEAwUFBAQAAAF9AQIDAAQR"
         "BRIhMUEGE1FhByJxFDKBkaEII0KxwRVS0fAkM2JyggkKFhcYGRolJicoKSo0NTY3ODk6Q0RFRkdISUpTVFVWV1hZWmNkZWZnaGlqc3R1dnd4"
         "eXqDhIWGh4iJipKTlJWWl5iZmqKjpKWmp6ipqrKztLW2t7i5usLDxMXGx8jJytLT1NXW19jZ2uHi4+Tl5ufo6erx8vP09fb3+Pn6/9oACAEB"
         "AAA/APn+v//Z")


ENDED_HE = {
    "time": "המצגת נעצרה אחרי 30 דקות.", "display": "המסך התנתק, ולכן המצגת נעצרה.",
    "viewer": "חלון ההצגה נסגר, ולכן המצגת נעצרה.", "other": "משהו אחר מוצג על המסך, ולכן המצגת נעצרה.",
    "upload": "העברת התמונות לא הושלמה, ולכן לא הוצג דבר.",
}


def _error(code: str, en: str, he: str) -> JarvisError:
    return JarvisError(code=code, message=en, message_he=he, action="Start a new slideshow from the album.")


@dataclass
class Show:
    id: str
    device: str
    album: str
    items: list[dict[str, Any]]
    monitor: Monitor
    started: float
    images: list[str] = field(default_factory=list)
    pos: int = 0
    paused: bool = False
    live: bool = False          # every picture arrived and the first one was sent to the screen
    due: float = 0.0            # next automatic step, or the end of the upload window
    version: int = 0            # the display item this show put on the screen
    missing_since: float = 0.0  # no viewer page received the picture since then


class SlideShow:
    def __init__(self, desktop: DesktopController, clock: Callable[[], float] = time.monotonic, *,
                 step_s: float = 8, upload_idle_s: float = 60, limit_s: float = 30 * 60, viewer_s: float = 20):
        self.desktop = desktop
        self.clock = clock
        self.step_s, self.upload_idle_s, self.limit_s, self.viewer_s = step_s, upload_idle_s, limit_s, viewer_s
        self.show: Show | None = None
        self.last_end = ""
        self._links: dict[str, int] = {}     # grows whenever a phone link is lost
        self._lock = asyncio.Lock()
        self._task: asyncio.Task | None = None

    @staticmethod
    def features() -> dict[str, Any]:
        return {"available": True, "max_images": MAX_IMAGES, "max_image_bytes": MAX_IMAGE_BYTES}

    # -- request --------------------------------------------------------------------------------------
    @staticmethod
    def checked(args: dict[str, Any]) -> tuple[str, list[dict[str, Any]], int, str]:
        """Validate the frozen request. Raises ValueError for anything unexpected."""
        if set(args) != {"album", "items", "screen", "monitor"}:
            raise ValueError("Expected album, items, screen and monitor")
        album, items, screen, name = args["album"], args["items"], args["screen"], args["monitor"]
        if type(album) is not str or not album.strip() or len(album) > 48 or not album.isprintable():
            raise ValueError("Bad album name")
        if type(screen) is not int or not 1 <= screen <= 16 or type(name) is not str or len(name) > 200:
            raise ValueError("Bad destination")
        if type(items) is not list or not 1 <= len(items) <= MAX_IMAGES:
            raise ValueError(f"Expected 1 to {MAX_IMAGES} pictures")
        clean = []
        for it in items:
            if type(it) is not dict or set(it) != {"id", "sha256", "size"}:
                raise ValueError("Bad picture entry")
            if (type(it["id"]) is not str or not _ID.fullmatch(it["id"]) or type(it["sha256"]) is not str
                    or not _SHA.fullmatch(it["sha256"]) or type(it["size"]) is not int
                    or not 4 <= it["size"] <= MAX_IMAGE_BYTES):
                raise ValueError("Bad picture entry")
            clean.append(dict(it))
        if len({it["id"] for it in clean}) != len(clean):
            raise ValueError("Repeated picture id")
        if sum(it["size"] for it in clean) > MAX_TOTAL_BYTES:
            raise ValueError("Too large")
        return album.strip(), clean, screen, name

    def destination(self, screen: int, name: str) -> Monitor:
        """Exactly the monitor the user picked: same number and same name, otherwise an error."""
        for m in self.desktop.platform.monitors():
            if m.index == screen and m.name == name:
                return m
        raise _error("DISPLAY_CHANGED", "The chosen screen is no longer connected",
                     "המסך שנבחר לא מחובר יותר, ולכן לא הוצג דבר.")

    def link(self, device: str) -> int:
        return self._links.get(device, 0)

    async def begin(self, device: str, album: str, items: list[dict], monitor: Monitor, link: int) -> Show:
        """Call only after the user approved exactly these values."""
        async with self._lock:
            if self.link(device) != link:
                raise _error("LINK_LOST", "The phone disconnected before the show started", "החיבור לטלפון נותק, ולכן לא הוצג דבר.")
            if not self._same(self.destination(monitor.index, monitor.name), monitor):
                raise _error("DISPLAY_CHANGED", "The chosen screen changed", "המסך שנבחר השתנה, ולכן לא הוצג דבר.")
            if self.show is not None:
                if self.show.device != device:
                    raise _error("SLIDESHOW_BUSY", "Another device is presenting", "מכשיר אחר מציג כרגע.")
                await self._end("replaced")
            now = self.clock()
            self.show = Show(secrets.token_hex(8), device, album, items, monitor, now, due=now + self.upload_idle_s)
            if self._task is None or self._task.done():
                self._task = asyncio.create_task(self._watch())
            return self.show

    def _mine(self, device: str, show_id: Any) -> Show:
        show = self.show
        if show is None or show.device != device or show.id != show_id:
            raise _error("SLIDESHOW_ENDED", "This slideshow has ended", ENDED_HE.get(self.last_end, "המצגת הסתיימה."))
        return show

    async def add(self, device: str, show_id: Any, item_id: Any, jpeg_b64: Any) -> Show:
        async with self._lock:
            show = self._mine(device, show_id)
            want = show.items[len(show.images)] if len(show.images) < len(show.items) else None
            data = b""
            if want is not None and item_id == want["id"] and type(jpeg_b64) is str and len(jpeg_b64) <= MAX_IMAGE_BYTES * 2:
                try:
                    data = base64.b64decode(jpeg_b64, validate=True)
                except (binascii.Error, ValueError):
                    data = b""
            if (want is None or len(data) != want["size"] or not data.startswith(b"\xff\xd8\xff")
                    or hashlib.sha256(data).hexdigest() != want["sha256"]):
                await self._end("mismatch")
                raise _error("SLIDESHOW_MISMATCH", "A picture did not match the approved list",
                             "תמונה לא התאימה לרשימה שאישרת, ולכן המצגת בוטלה.")
            show.images.append(jpeg_b64)
            show.due = self.clock() + self.upload_idle_s
            if len(show.images) == len(show.items):
                show.live = True
                await self._put(show, first=True)
            return show

    async def control(self, device: str, show_id: Any, op: Any) -> dict[str, Any]:
        if op not in OPS:
            raise ValueError("Unknown slideshow operation")
        async with self._lock:
            show = self._mine(device, show_id)
            if op == "stop":
                await self._end("stopped")
                return {"state": "ended", "reason": "stopped"}
            if op != "status" and not show.live:
                raise _error("SLIDESHOW_LOADING", "The pictures are still loading", "התמונות עדיין עוברות למחשב.")
            if op in ("next", "previous"):
                show.pos = (show.pos + (1 if op == "next" else -1)) % len(show.images)
                await self._put(show)
            elif op == "pause":
                show.paused = True
            elif op == "resume":
                show.paused = False
                show.due = self.clock() + self.step_s
            return self.status(show)

    @staticmethod
    def status(show: Show) -> dict[str, Any]:
        return {"state": ("paused" if show.paused else "playing") if show.live else "loading", "show": show.id,
                "index": show.pos + 1, "count": len(show.items), "received": len(show.images)}

    # -- losses -----------------------------------------------------------------------------------------
    async def device_lost(self, device: str) -> None:
        self._links[device] = self.link(device) + 1
        async with self._lock:
            if self.show is not None and self.show.device == device:
                await self._end("link")

    async def close(self) -> None:
        async with self._lock:
            await self._end("shutdown")
        if self._task is not None:
            self._task.cancel()
            await asyncio.gather(self._task, return_exceptions=True)

    async def tick(self) -> None:
        async with self._lock:
            show = self.show
            if show is None:
                return
            now = self.clock()
            if now - show.started >= self.limit_s:
                return await self._end("time")
            if not self._still_there(show):
                return await self._end("display")
            if not show.live:
                return await self._end("upload") if now >= show.due else None
            screen = show.monitor.index
            if (self.desktop.display.content.get(screen) or {}).get("version") != show.version:
                # Something else was shown there since. It is not ours to clear.
                return await self._end("other", clear=False)
            if show.missing_since:
                # Resend until the page that was just opened connects; a page that is gone ends the show.
                if self.desktop._push and await self.desktop._push(screen, self.desktop.display.content[screen]):
                    show.missing_since = 0.0
                    show.due = now + self.step_s
                elif now - show.missing_since >= self.viewer_s:
                    return await self._end("viewer")
                return None
            if not show.paused and now >= show.due and len(show.images) > 1:
                show.pos = (show.pos + 1) % len(show.images)
                await self._put(show)
            return None

    async def _watch(self) -> None:
        while self.show is not None:
            await asyncio.sleep(1)
            try:
                await self.tick()
            except Exception:
                log.exception("slideshow check failed")
                async with self._lock:
                    await self._end("error")

    # -- screen -------------------------------------------------------------------------------------------
    @staticmethod
    def _same(a: Monitor, b: Monitor) -> bool:
        return (a.index, a.name, a.x, a.y, a.width, a.height) == (b.index, b.name, b.x, b.y, b.width, b.height)

    def _still_there(self, show: Show) -> bool:
        return any(self._same(m, show.monitor) for m in self.desktop.platform.monitors())

    async def _put(self, show: Show, first: bool = False) -> None:
        if not self._still_there(show):
            await self._end("display")
            raise _error("DISPLAY_CHANGED", "The chosen screen is no longer connected", "המסך שנבחר התנתק, ולכן המצגת נעצרה.")
        screen = show.monitor.index
        item = {"kind": "image", "jpeg_b64": show.images[show.pos], "caption": f"{show.pos + 1} / {len(show.items)}"}
        now = self.clock()
        if first:   # may open the viewer page, once
            res = await self.desktop.show_on_screen(screen, item)
            show.missing_since = now if res["opened_viewer"] else 0.0
        else:
            stored = self.desktop.display.set(screen, item)
            if not (self.desktop._push and await self.desktop._push(screen, stored)):
                show.missing_since = show.missing_since or now
        show.version = self.desktop.display.content[screen]["version"]
        show.due = now + self.step_s

    async def _end(self, reason: str, clear: bool = True) -> None:
        show, self.show = self.show, None
        if show is None:
            return
        self.last_end = reason
        show.images.clear()
        log.info("slideshow ended: %s", reason)
        screen = show.monitor.index
        content = self.desktop.display.content
        if clear and show.version and (content.get(screen) or {}).get("version") == show.version:
            blank = self.desktop.display.set(screen, {"kind": "image", "jpeg_b64": BLACK, "caption": ""})
            content.pop(screen, None)      # a page that reconnects later must not get the picture back
            if self.desktop._push:
                await self.desktop._push(screen, blank)
