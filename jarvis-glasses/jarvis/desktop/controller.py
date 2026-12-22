"""High-level desktop actions used by the agent.

Authorisation (confirmation gates) happens in the agent *before* these
methods run; every method here returns a dict with a Hebrew ``speech_he``.
"""

from __future__ import annotations

import base64
import time
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any, Awaitable, Callable

from ..errors import JarvisError
from .apps import AppCatalog
from .files import FileIndex
from .platform import MEDIA_KEYS, DesktopPlatform, Monitor
from .screens import maximized_rect, monitor_of_window, pick_monitor, relocate

MEDIA_SPEECH = {"play_pause": "נגן/השהה", "next": "הבא", "previous": "הקודם", "volume_up": "הגברתי",
                "volume_down": "הנמכתי", "mute": "השתקתי", "stop": "עצרתי"}


@dataclass
class DisplayState:
    """What each screen's viewer should show (pulled by viewers on connect)."""

    content: dict[int, dict[str, Any]] = field(default_factory=dict)
    viewers: dict[int, int] = field(default_factory=dict)  # screen -> connected viewer count
    version: int = 0

    def set(self, screen: int, item: dict[str, Any]) -> dict[str, Any]:
        self.version += 1
        item = {**item, "version": self.version, "ts": time.time()}
        self.content[screen] = item
        return item


class DesktopController:
    def __init__(self, platform: DesktopPlatform, apps: AppCatalog | None = None, files: FileIndex | None = None,
                 monitor_aliases: dict[str, int] | None = None, browser: str = "msedge",
                 viewer_base_url: str = "http://127.0.0.1:8766", profile_root: Path | None = None,
                 push: Callable[[int, dict], Awaitable[int]] | None = None):
        self.platform = platform
        self.apps = apps or AppCatalog()
        self.files = files or FileIndex()
        self.monitor_aliases = monitor_aliases or {}
        self.browser = browser
        self.viewer_base_url = viewer_base_url.rstrip("/")
        self.profile_root = profile_root
        self.display = DisplayState()
        self._push = push
        self._last_search: list[dict] = []

    # -- monitors / windows ---------------------------------------------------------------------
    def monitors(self) -> dict:
        ms = self.platform.monitors()
        return {"monitors": [m.to_dict() for m in ms], "speech_he": f"מחוברים {len(ms)} מסכים."}

    def _monitor(self, index: int | None, alias: str = "") -> Monitor:
        return pick_monitor(self.platform.monitors(), index, alias, self.monitor_aliases)

    def list_windows(self) -> dict:
        ws = self.platform.windows()
        return {"windows": [w.to_dict() for w in ws], "speech_he": f"פתוחים {len(ws)} חלונות."}

    def _window(self, handle: int | None = None, title: str = ""):
        ws = self.platform.windows()
        if handle is not None:
            for w in ws:
                if w.handle == handle:
                    return w
        if title:
            t = title.lower()
            for w in ws:
                if t in w.title.lower() or t in w.process.lower():
                    return w
        if handle is None and not title and ws:
            return ws[0]  # z-order: topmost first
        raise JarvisError(code="DESKTOP_NO_WINDOW", message=f"Window not found: {handle or title}",
                          message_he="לא מצאתי את החלון.", action="Name the window or the app more precisely.")

    def move_window(self, screen: int | None, handle: int | None = None, title: str = "",
                    maximize: bool = True, alias: str = "") -> dict:
        w = self._window(handle, title)
        monitors = self.platform.monitors()
        dst = pick_monitor(monitors, screen, alias, self.monitor_aliases)
        if maximize:
            rect = maximized_rect(dst)
        else:
            src = monitor_of_window(monitors, w.x, w.y, w.width, w.height) or monitors[0]
            rect = relocate((w.x, w.y, w.width, w.height), src, dst)
        self.platform.move_window(w.handle, *rect, maximize=maximize)
        return {"window": w.to_dict(), "screen": dst.index, "speech_he": f"העברתי את החלון למסך {dst.index}."}

    def focus_window(self, handle: int | None = None, title: str = "") -> dict:
        w = self._window(handle, title)
        self.platform.focus_window(w.handle)
        return {"window": w.to_dict(), "speech_he": "החלון בפוקוס."}

    def close_window(self, handle: int | None = None, title: str = "") -> dict:
        w = self._window(handle, title)
        self.platform.close_window(w.handle)
        return {"window": w.to_dict(), "speech_he": f"ביקשתי לסגור את {w.title[:40]}."}

    # -- apps / files ------------------------------------------------------------------------------
    def resolve_app(self, spoken: str):
        match = self.apps.resolve(spoken)
        if not match:
            raise JarvisError(code="DESKTOP_APP_UNKNOWN", message=f"No app matches '{spoken}'",
                              message_he=f"לא מצאתי אפליקציה בשם {spoken}.",
                              action="Add an alias in jarvis.toml under [desktop.app_aliases].",
                              details={"spoken": spoken})
        return match

    def open_app(self, spoken: str) -> dict:
        match = self.resolve_app(spoken)
        self.platform.launch(match.target)
        return {"app": match.name, "app_en": match.display_en, "target": match.target,
                "speech_he": f"פותח את {match.name}."}

    def find_files(self, query: str, limit: int = 5) -> dict:
        hits = self.files.search(query, limit)
        self._last_search = [h.to_dict() for h in hits]
        if not hits:
            return {"files": [], "speech_he": "לא מצאתי קבצים מתאימים."}
        names = ", ".join(h.name for h in hits[:3])
        return {"files": self._last_search, "speech_he": f"מצאתי {len(hits)} קבצים. הראשונים: {names}."}

    def open_file(self, path: str | None = None, result_index: int | None = None) -> dict:
        if path is None:
            if result_index is None or not (1 <= result_index <= len(self._last_search)):
                raise JarvisError(code="DESKTOP_NO_FILE", message="No file selected",
                                  message_he="איזה קובץ לפתוח? תגיד את המספר מהרשימה.",
                                  action="Search first, then open by number.")
            path = self._last_search[result_index - 1]["path"]
        if not Path(path).exists():
            raise JarvisError(code="DESKTOP_FILE_MISSING", message=f"File not found: {path}",
                              message_he="הקובץ לא נמצא.", action="Search again.")
        self.platform.open_path(path)
        return {"path": path, "speech_he": f"פותח את {Path(path).name}."}

    # -- screenshots / input / media ---------------------------------------------------------------
    def screenshot(self, screen: int | None = None) -> tuple[bytes, dict]:
        mon = self._monitor(screen) if screen else None
        png = self.platform.screenshot(mon)
        return png, {"screen": mon.index if mon else "all", "bytes": len(png), "speech_he": "צילמתי את המסך."}

    def type_text(self, text: str) -> dict:
        self.platform.send_text(text)
        return {"chars": len(text), "speech_he": "הקלדתי."}

    def hotkey(self, keys: list[str]) -> dict:
        self.platform.send_hotkey(keys)
        return {"keys": keys, "speech_he": "בוצע."}

    def click(self, x: int, y: int, button: str = "left", double: bool = False) -> dict:
        if not any(m.contains(x, y) for m in self.platform.monitors()):
            raise JarvisError(code="DESKTOP_OUT_OF_BOUNDS", message=f"({x},{y}) is outside every monitor",
                              message_he="הנקודה מחוץ למסכים.", action="Use coordinates on a connected monitor.")
        self.platform.mouse_click(x, y, button, double)
        return {"x": x, "y": y, "speech_he": "לחצתי."}

    def media(self, key: str) -> dict:
        if key not in MEDIA_KEYS:
            raise JarvisError(code="DESKTOP_BAD_MEDIA_KEY", message=key, message_he="פקודת מדיה לא מוכרת.",
                              action=f"Use one of {MEDIA_KEYS}")
        self.platform.media_key(key)
        return {"key": key, "speech_he": MEDIA_SPEECH[key] + "."}

    # -- browser display on a chosen screen ------------------------------------------------------------
    async def show_on_screen(self, screen: int | None, item: dict[str, Any], alias: str = "") -> dict:
        """item: {"kind": "image", "jpeg_b64": ...} | {"kind": "slides", "images_b64": [...]} | {"kind": "url"}"""
        mon = self._monitor(screen, alias)
        stored = self.display.set(mon.index, item)
        delivered = await self._push(mon.index, stored) if self._push else 0
        opened = False
        if delivered == 0:
            profile = str(self.profile_root / f"screen{mon.index}") if self.profile_root else None
            self.platform.open_browser(f"{self.viewer_base_url}/viewer?screen={mon.index}", mon, True,
                                       self.browser, profile)
            opened = True
        return {"screen": mon.index, "opened_viewer": opened, "kind": item.get("kind"),
                "speech_he": f"מציג על מסך {mon.index}."}

    async def show_image(self, screen: int | None, jpeg: bytes, caption: str = "", alias: str = "") -> dict:
        return await self.show_on_screen(screen, {"kind": "image", "caption": caption,
                                                  "jpeg_b64": base64.b64encode(jpeg).decode()}, alias)

    def wireless_display(self) -> dict:
        rep = self.platform.wireless_display_report()
        s = rep.get("supported")
        speech = ("המחשב תומך בהקרנה אלחוטית. חבר את הטלוויזיה עם Win+K." if s
                  else "המחשב לא תומך בהקרנה אלחוטית." if s is False else "לא הצלחתי לבדוק תמיכה בהקרנה אלחוטית.")
        return {**rep, "speech_he": speech}
