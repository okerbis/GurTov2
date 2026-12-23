"""Identify the glasses family from the Bluetooth name.

Name rules follow CyanBridge (Apache-2.0, FerSaiyan/alternative-heycyan-app-and-sdk):
``DeviceClassifier`` in PR #32 (``lensmoo`` / ``xkoenpro`` → LensMoo) and
``BleDeviceClassifier`` on main (``xk one`` / ``tunebuds`` / ``ab mate`` →
TuneBuds). The SHEIN listing says "XK One Pro" but which firmware family a unit
runs is **unverified** until the glasses arrive; names matching neither rule
but looking XK-like are reported as ambiguous so both protocols get probed.
"""

from __future__ import annotations

import re

from .hal import Family

_XK_LIKE = re.compile(r"\bxk|xk[\s_-]?o", re.IGNORECASE)


def classify_name(name: str | None) -> Family:
    if not name:
        return Family.UNKNOWN
    lower = name.lower().strip()
    if "lensmoo" in lower or lower.startswith("xkoenpro"):
        return Family.LENSMOO
    if "xk one" in lower or "tunebuds" in lower or "ab mate" in lower:
        return Family.TUNEBUDS
    if "heycyan" in lower or name.startswith(("O_", "Q_")):
        return Family.HEYCYAN
    if _XK_LIKE.search(lower):
        return Family.AMBIGUOUS_XK
    return Family.UNKNOWN
