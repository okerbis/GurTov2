"""Desktop platform abstraction.

``WindowsPlatform`` (ctypes, no extra packages) is used on the user's PC;
``FakePlatform`` is used by tests and by the simulator on any OS.
"""

from __future__ import annotations

import abc
import io
from dataclasses import dataclass, field
from typing import Any

MEDIA_KEYS = ("play_pause", "next", "previous", "volume_up", "volume_down", "mute", "stop")


@dataclass
class Monitor:
    index: int  # 1-based, ordered left-to-right then top-to-bottom
    name: str
    x: int
    y: int
    width: int
    height: int
    primary: bool = False

    def contains(self, px: int, py: int) -> bool:
        return self.x <= px < self.x + self.width and self.y <= py < self.y + self.height

    def to_dict(self) -> dict[str, Any]:
        return {"index": self.index, "name": self.name, "x": self.x, "y": self.y, "width": self.width,
                "height": self.height, "primary": self.primary}


@dataclass
class WindowInfo:
    handle: int
    title: str
    process: str
    x: int
    y: int
    width: int
    height: int
    minimized: bool = False

    def to_dict(self) -> dict[str, Any]:
        return {"handle": self.handle, "title": self.title, "process": self.process, "x": self.x, "y": self.y,
                "width": self.width, "height": self.height, "minimized": self.minimized}


def order_monitors(monitors: list[Monitor]) -> list[Monitor]:
    ordered = sorted(monitors, key=lambda m: (m.x, m.y))
    for i, m in enumerate(ordered, 1):
        m.index = i
    return ordered


class DesktopPlatform(abc.ABC):
    name = "abstract"

    @abc.abstractmethod
    def monitors(self) -> list[Monitor]: ...

    @abc.abstractmethod
    def screenshot(self, monitor: Monitor | None = None) -> bytes:
        """PNG bytes of one monitor or the whole virtual desktop."""

    @abc.abstractmethod
    def launch(self, target: str, args: list[str] | None = None) -> None: ...

    @abc.abstractmethod
    def open_path(self, path: str) -> None: ...

    @abc.abstractmethod
    def windows(self) -> list[WindowInfo]: ...

    @abc.abstractmethod
    def move_window(self, handle: int, x: int, y: int, width: int, height: int, maximize: bool = False) -> None: ...

    @abc.abstractmethod
    def focus_window(self, handle: int) -> None: ...

    @abc.abstractmethod
    def close_window(self, handle: int) -> None: ...

    @abc.abstractmethod
    def send_text(self, text: str) -> None: ...

    @abc.abstractmethod
    def send_hotkey(self, keys: list[str]) -> None: ...

    @abc.abstractmethod
    def mouse_click(self, x: int, y: int, button: str = "left", double: bool = False) -> None: ...

    @abc.abstractmethod
    def media_key(self, key: str) -> None: ...

    @abc.abstractmethod
    def open_browser(self, url: str, monitor: Monitor, fullscreen: bool = True, browser: str = "msedge",
                     profile_dir: str | None = None) -> None: ...

    def wireless_display_report(self) -> dict[str, Any]:
        return {"supported": None, "detail": "not available on this platform"}


@dataclass
class FakePlatform(DesktopPlatform):
    """Records every call; state is fully scriptable."""

    name = "fake"
    _monitors: list[Monitor] = field(default_factory=lambda: [
        Monitor(1, "DISPLAY1", 0, 0, 1920, 1080, primary=True),
        Monitor(2, "DISPLAY2", 1920, 0, 2560, 1440),
    ])
    _windows: list[WindowInfo] = field(default_factory=lambda: [
        WindowInfo(101, "Document - Word", "WINWORD.EXE", 100, 100, 1200, 800),
        WindowInfo(102, "YouTube - Microsoft Edge", "msedge.exe", 2000, 50, 1600, 900),
    ])
    calls: list[tuple] = field(default_factory=list)
    fail: set[str] = field(default_factory=set)

    def _record(self, *call):
        if call[0] in self.fail:
            raise OSError(f"simulated failure in {call[0]}")
        self.calls.append(call)

    def monitors(self):
        return order_monitors([Monitor(m.index, m.name, m.x, m.y, m.width, m.height, m.primary)
                               for m in self._monitors])

    def screenshot(self, monitor=None):
        from PIL import Image

        self._record("screenshot", monitor.index if monitor else None)
        w, h = (monitor.width, monitor.height) if monitor else (3840, 1080)
        buf = io.BytesIO()
        Image.new("RGB", (w // 8, h // 8), (30, 60, 120)).save(buf, format="PNG")
        return buf.getvalue()

    def launch(self, target, args=None):
        self._record("launch", target, tuple(args or ()))

    def open_path(self, path):
        self._record("open_path", path)

    def windows(self):
        return list(self._windows)

    def move_window(self, handle, x, y, width, height, maximize=False):
        self._record("move_window", handle, x, y, width, height, maximize)
        for w in self._windows:
            if w.handle == handle:
                w.x, w.y, w.width, w.height = x, y, width, height

    def focus_window(self, handle):
        self._record("focus_window", handle)

    def close_window(self, handle):
        self._record("close_window", handle)
        self._windows = [w for w in self._windows if w.handle != handle]

    def send_text(self, text):
        self._record("send_text", text)

    def send_hotkey(self, keys):
        self._record("send_hotkey", tuple(keys))

    def mouse_click(self, x, y, button="left", double=False):
        self._record("mouse_click", x, y, button, double)

    def media_key(self, key):
        if key not in MEDIA_KEYS:
            raise ValueError(key)
        self._record("media_key", key)

    def open_browser(self, url, monitor, fullscreen=True, browser="msedge", profile_dir=None):
        self._record("open_browser", url, monitor.index, fullscreen, browser)

    def wireless_display_report(self):
        return {"supported": False, "detail": "fake platform"}


def current_platform() -> DesktopPlatform:
    import sys

    if sys.platform == "win32":
        from .windows_platform import WindowsPlatform

        return WindowsPlatform()
    return FakePlatform()
