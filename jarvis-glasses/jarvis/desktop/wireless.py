"""Wireless display (Miracast) capability detection – tested, never assumed.

Windows reports Miracast support in ``netsh wlan show drivers``. The text is
localised, so we parse the English line when present and otherwise return the
raw candidate lines with ``supported=None`` (unknown) for a human to read.
Casting itself is started by the user (Win+K); once connected, the TV/projector
appears as an ordinary monitor and JARVIS can place windows on it.
"""

from __future__ import annotations

import re


def parse_wireless_display(text: str) -> dict:
    lines = [ln.strip() for ln in (text or "").splitlines() if ln.strip()]
    for ln in lines:
        m = re.match(r"Wireless Display Supported\s*:\s*(Yes|No)\b(.*)", ln, re.I)
        if m:
            supported = m.group(1).lower() == "yes"
            gfx = re.search(r"Graphics Driver:\s*(Yes|No)", ln, re.I)
            wifi = re.search(r"Wi-?Fi Driver:\s*(Yes|No)", ln, re.I)
            return {
                "supported": supported,
                "graphics_driver": None if not gfx else gfx.group(1).lower() == "yes",
                "wifi_driver": None if not wifi else wifi.group(1).lower() == "yes",
                "detail": ln,
            }
    candidates = [ln for ln in lines if re.search(r"miracast|wireless display|תצוגה אלחוטית", ln, re.I)]
    return {"supported": None, "detail": "could not parse (localised output?)", "raw": candidates[:5]}
