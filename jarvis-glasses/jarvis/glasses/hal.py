"""Hardware abstraction layer for XK One Pro glasses.

Every capability carries an evidence status so the UI, the logs and the docs
can always distinguish what was *verified on the user's own glasses* from
what upstream projects *documented on their units* and what is only
*simulated*. Nothing is promoted to VERIFIED except by the hardware
validation suite (HARDWARE_VALIDATION.md).
"""

from __future__ import annotations

import abc
import asyncio
import enum
from dataclasses import dataclass, field
from typing import Any, AsyncIterator


class Evidence(str, enum.Enum):
    VERIFIED = "verified"  # passed our validation suite on the user's glasses
    DOCUMENTED = "documented"  # validated by an upstream project on its own unit
    SIMULATED = "simulated"  # mock adapter only
    UNTESTED = "untested"  # plausible, no evidence yet
    UNSUPPORTED = "unsupported"  # known not to exist / not implemented


class Family(str, enum.Enum):
    LENSMOO = "lensmoo"  # "XKOENPRO-xx" names, LensMoo app, SPP protocol (CyanBridge PR #32)
    TUNEBUDS = "tunebuds"  # "XK ONE PRO" TuneBuds / Bluetrum AB Mate build (CyanBridge main)
    HEYCYAN = "heycyan"
    AMBIGUOUS_XK = "ambiguous_xk"  # XK-like name that matches neither rule – probe both
    MOCK = "mock"
    UNKNOWN = "unknown"


CAPABILITY_NAMES = (
    "device_info", "battery", "photo_capture", "live_preview", "physical_ai_button", "photo_button",
    "hfp_microphone", "hfp_speaker", "media_download", "wifi_transfer", "on_device_wake_word", "display",
)


@dataclass
class Capability:
    name: str
    evidence: Evidence
    source: str = ""
    notes: str = ""

    @property
    def usable(self) -> bool:
        return self.evidence in (Evidence.VERIFIED, Evidence.DOCUMENTED, Evidence.SIMULATED)

    def to_dict(self) -> dict[str, str]:
        return {"name": self.name, "evidence": self.evidence.value, "source": self.source, "notes": self.notes}


PR32 = "CyanBridge PR #32 (XKOENPRO-12 fw 1.0.2, Pixel/Android 16)"
CB_MAIN = "CyanBridge main, TuneBuds XK ONE PRO build"

PROFILES: dict[Family, dict[str, Capability]] = {
    Family.LENSMOO: {
        "device_info": Capability("device_info", Evidence.DOCUMENTED, PR32, "URN 1001 JSON: prod_mode, soft_ver"),
        "battery": Capability("battery", Evidence.DOCUMENTED, PR32, "URN 1003, byte[1] = percent"),
        "photo_capture": Capability("photo_capture", Evidence.DOCUMENTED, PR32,
                                    "57B0 shoot, media list 7200, chunked download 7310/7300; 1280x720 JPEG"),
        "live_preview": Capability("live_preview", Evidence.DOCUMENTED, PR32, "5720=1, 320x240 H.264 frames"),
        "physical_ai_button": Capability("physical_ai_button", Evidence.DOCUMENTED, PR32,
                                         "C001 empty event; button mapping is device-specific"),
        "photo_button": Capability("photo_button", Evidence.DOCUMENTED, PR32, "observed via 5710=0 while streaming"),
        "hfp_microphone": Capability("hfp_microphone", Evidence.DOCUMENTED, PR32, "Android 12+ SCO route"),
        "hfp_speaker": Capability("hfp_speaker", Evidence.DOCUMENTED, PR32, "app-owned MediaPlayer on SCO"),
        "media_download": Capability("media_download", Evidence.DOCUMENTED, PR32, "JPEG only, not video"),
        "wifi_transfer": Capability("wifi_transfer", Evidence.UNSUPPORTED, PR32, "not used by this family"),
        "on_device_wake_word": Capability("on_device_wake_word", Evidence.UNSUPPORTED, PR32,
                                          "upstream: no wake-word recognition"),
        "display": Capability("display", Evidence.UNTESTED, "", "no evidence of a display; do not assume"),
    },
    Family.TUNEBUDS: {
        "device_info": Capability("device_info", Evidence.DOCUMENTED, CB_MAIN, "AB Mate cmd 0x27"),
        "battery": Capability("battery", Evidence.DOCUMENTED, CB_MAIN, "info type 0x01"),
        "photo_capture": Capability("photo_capture", Evidence.DOCUMENTED, CB_MAIN,
                                    "0xE1 payload 1 → 0xE3 JPEG stream (upstream 'verified AI-photo path')"),
        "live_preview": Capability("live_preview", Evidence.DOCUMENTED, CB_MAIN, "RTSP over P2P Wi-Fi"),
        "physical_ai_button": Capability("physical_ai_button", Evidence.UNTESTED, CB_MAIN,
                                         "AI chat state 0xB0 notifications"),
        "photo_button": Capability("photo_button", Evidence.UNTESTED, "", ""),
        "hfp_microphone": Capability("hfp_microphone", Evidence.DOCUMENTED, CB_MAIN, "AI chat over SCO"),
        "hfp_speaker": Capability("hfp_speaker", Evidence.UNTESTED, "", "standard BT headset profile"),
        "media_download": Capability("media_download", Evidence.DOCUMENTED, CB_MAIN, "Wi-Fi media sync"),
        "wifi_transfer": Capability("wifi_transfer", Evidence.DOCUMENTED, CB_MAIN, "P2P Wi-Fi + hotspot cleanup"),
        "on_device_wake_word": Capability("on_device_wake_word", Evidence.UNTESTED, "", ""),
        "display": Capability("display", Evidence.UNTESTED, "", "no evidence of a display; do not assume"),
    },
}


def profile_for(family: Family) -> dict[str, Capability]:
    if family is Family.MOCK:
        return {n: Capability(n, Evidence.SIMULATED, "MockGlasses") for n in CAPABILITY_NAMES if n != "display"} | {
            "display": Capability("display", Evidence.UNSUPPORTED, "MockGlasses")}
    if family in PROFILES:
        return {k: Capability(v.name, v.evidence, v.source, v.notes) for k, v in PROFILES[family].items()}
    return {n: Capability(n, Evidence.UNTESTED) for n in CAPABILITY_NAMES}


@dataclass
class GlassesEvent:
    kind: str  # "ai_button" | "photo_button" | "battery" | "connected" | "disconnected" | "error"
    data: dict[str, Any] = field(default_factory=dict)


class GlassesAdapter(abc.ABC):
    family: Family = Family.UNKNOWN

    def __init__(self) -> None:
        self._events: asyncio.Queue[GlassesEvent] = asyncio.Queue(maxsize=256)
        self.capabilities: dict[str, Capability] = profile_for(self.family)

    @property
    @abc.abstractmethod
    def connected(self) -> bool: ...

    @abc.abstractmethod
    async def connect(self) -> dict[str, Any]: ...

    @abc.abstractmethod
    async def disconnect(self) -> None: ...

    @abc.abstractmethod
    async def capture_photo(self) -> bytes: ...

    @abc.abstractmethod
    async def battery(self) -> int | None: ...

    def require(self, capability: str) -> None:
        from ..errors import capability_unavailable, device_not_connected

        if not self.connected:
            raise device_not_connected(self.family.value)
        cap = self.capabilities.get(capability)
        if cap is None or not cap.usable:
            raise capability_unavailable(capability, cap.evidence.value if cap else "unknown")

    def emit(self, event: GlassesEvent) -> None:
        if self._events.full():
            self._events.get_nowait()
        self._events.put_nowait(event)

    async def events(self) -> AsyncIterator[GlassesEvent]:
        while True:
            yield await self._events.get()

    def capability_report(self) -> list[dict[str, str]]:
        return [c.to_dict() for c in self.capabilities.values()]
