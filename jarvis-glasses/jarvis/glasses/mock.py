"""Mock glasses for development before the hardware arrives.

Produces deterministic synthetic photos (solid garments, split outfits, test
charts) or images from a folder, simulates button presses and battery drain,
and supports fault injection (disconnects, capture failures, latency) so the
reconnection and error paths can be exercised in tests.
"""

from __future__ import annotations

import asyncio
import io
import itertools
from pathlib import Path
from typing import Any

import numpy as np
from PIL import Image

from ..errors import JarvisError, device_not_connected
from .hal import Family, GlassesAdapter, GlassesEvent

SCENES: dict[str, list[tuple[int, int, int]]] = {
    "red_shirt": [(200, 30, 30)],
    "navy_shirt": [(25, 30, 70)],
    "beige_pants": [(195, 176, 145)],
    "navy_vs_purple": [(30, 40, 110), (85, 35, 125)],
    "white_black": [(245, 245, 245), (25, 25, 25)],
}


def synth_scene(colors: list[tuple[int, int, int]], size: tuple[int, int] = (480, 640)) -> bytes:
    h, w = size
    img = np.full((h, w, 3), (128, 128, 128), dtype=np.uint8)
    n = len(colors)
    for i, c in enumerate(colors):
        img[h // 8 : h - h // 8, (w * i) // n + 8 : (w * (i + 1)) // n - 8] = c
    buf = io.BytesIO()
    Image.fromarray(img).save(buf, format="JPEG", quality=92)
    return buf.getvalue()


class MockGlasses(GlassesAdapter):
    family = Family.MOCK

    def __init__(self, scenes: list[str] | None = None, image_dir: Path | None = None, latency_s: float = 0.0):
        super().__init__()
        self._connected = False
        self._battery = 87
        self.latency_s = latency_s
        self.fail_next_capture = False
        self.drop_on_capture = False
        self.connect_failures = 0  # number of upcoming connect() calls that fail
        self.captures = 0
        files = sorted(p for p in (image_dir.glob("*.jp*g") if image_dir else []))
        self._images = itertools.cycle([p.read_bytes() for p in files]) if files else None
        self._scenes = itertools.cycle(scenes or list(SCENES))
        self.name = "MOCK-XK-ONE-PRO"

    @property
    def connected(self) -> bool:
        return self._connected

    async def connect(self) -> dict[str, Any]:
        await asyncio.sleep(self.latency_s)
        if self.connect_failures > 0:
            self.connect_failures -= 1
            raise device_not_connected(self.name)
        self._connected = True
        self.emit(GlassesEvent("connected", {"name": self.name}))
        return {"name": self.name, "model": "mock", "firmware": "0.0-sim", "battery": self._battery}

    async def disconnect(self) -> None:
        if self._connected:
            self._connected = False
            self.emit(GlassesEvent("disconnected", {"reason": "requested"}))

    def simulate_link_loss(self) -> None:
        self._connected = False
        self.emit(GlassesEvent("disconnected", {"reason": "link lost"}))

    def press_ai_button(self) -> None:
        self.emit(GlassesEvent("ai_button", {}))

    def press_photo_button(self) -> None:
        self.emit(GlassesEvent("photo_button", {}))

    async def battery(self) -> int | None:
        self.require("battery")
        return self._battery

    async def capture_photo(self) -> bytes:
        self.require("photo_capture")
        await asyncio.sleep(self.latency_s)
        if self.drop_on_capture:
            self.drop_on_capture = False
            self.simulate_link_loss()
            raise device_not_connected(self.name)
        if self.fail_next_capture:
            self.fail_next_capture = False
            raise JarvisError(code="HW_CAPTURE_FAILED", message="Simulated capture failure",
                              message_he="הצילום נכשל.", action="Try again.", retryable=True)
        self.captures += 1
        self._battery = max(0, self._battery - 1)
        if self._images is not None:
            return next(self._images)
        return synth_scene(SCENES[next(self._scenes)])
