"""Remote access helpers.

Recommended free option: Tailscale (personal plan). It creates a private,
encrypted network between the phone and the PC without opening router ports.
Installing it and signing in is a user action; JARVIS only detects it and adds
the PC's Tailscale address to the pairing QR code. Port forwarding to the open
internet is deliberately not supported.
"""

from __future__ import annotations

import shutil
import subprocess


def tailscale_ips() -> list[str]:
    exe = shutil.which("tailscale")
    if not exe:
        return []
    try:
        out = subprocess.run([exe, "ip", "-4"], capture_output=True, text=True, timeout=5)
    except (OSError, subprocess.TimeoutExpired):
        return []
    return [ln.strip() for ln in out.stdout.splitlines() if ln.strip().startswith("100.")]
