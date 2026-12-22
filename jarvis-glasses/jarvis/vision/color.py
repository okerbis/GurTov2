"""Colour science helpers and colour-blind-friendly Hebrew colour naming.

Naming rules are ported from the user's existing "מה הצבע" app
(okerbis/Ma-hatzeva, ``colorName``) so JARVIS speaks the same simple
vocabulary: אדום, כתום, צהוב, ירוק, טורקיז, כחול, סגול, ורוד, חום, בז',
אפור, שחור, לבן, optionally followed by "כהה" / "בהיר". Beige was part of
that app's AI prompt vocabulary and is added here as an explicit HSL rule.
"""

from __future__ import annotations

import re

import math
from dataclasses import dataclass

import numpy as np

# --- conversions -------------------------------------------------------------------

_M_RGB_TO_XYZ = np.array(
    [
        [0.4124564, 0.3575761, 0.1804375],
        [0.2126729, 0.7151522, 0.0721750],
        [0.0193339, 0.1191920, 0.9503041],
    ]
)
_WHITE_D65 = np.array([0.95047, 1.0, 1.08883])


def srgb_to_linear(rgb: np.ndarray) -> np.ndarray:
    c = np.asarray(rgb, dtype=np.float64) / 255.0
    return np.where(c <= 0.04045, c / 12.92, ((c + 0.055) / 1.055) ** 2.4)


def linear_to_srgb(lin: np.ndarray) -> np.ndarray:
    lin = np.clip(lin, 0.0, 1.0)
    c = np.where(lin <= 0.0031308, lin * 12.92, 1.055 * np.power(lin, 1 / 2.4) - 0.055)
    return np.clip(np.round(c * 255.0), 0, 255)


def rgb_to_lab(rgb: np.ndarray) -> np.ndarray:
    """sRGB (..., 3) in 0..255 → CIELAB (D65)."""
    xyz = srgb_to_linear(rgb) @ _M_RGB_TO_XYZ.T
    t = xyz / _WHITE_D65
    eps = 216 / 24389
    kappa = 24389 / 27
    f = np.where(t > eps, np.cbrt(t), (kappa * t + 16) / 116)
    L = 116 * f[..., 1] - 16
    a = 500 * (f[..., 0] - f[..., 1])
    b = 200 * (f[..., 1] - f[..., 2])
    return np.stack([L, a, b], axis=-1)


def lab_to_lch(lab: np.ndarray) -> tuple[float, float, float]:
    L, a, b = (float(v) for v in lab)
    return L, math.hypot(a, b), math.degrees(math.atan2(b, a)) % 360


def rgb_to_hsl(r: float, g: float, b: float) -> tuple[float, float, float]:
    """Same maths as Ma-hatzeva's ``rgbToHsl``: (hue°, saturation 0..1, lightness 0..1)."""
    r, g, b = r / 255, g / 255, b / 255
    mx, mn = max(r, g, b), min(r, g, b)
    h = s = 0.0
    l = (mx + mn) / 2
    if mx != mn:
        d = mx - mn
        s = d / (2 - mx - mn) if l > 0.5 else d / (mx + mn)
        if mx == r:
            h = (g - b) / d + (6 if g < b else 0)
        elif mx == g:
            h = (b - r) / d + 2
        else:
            h = (r - g) / d + 4
        h /= 6
    return h * 360, s, l


def delta_e2000(lab1, lab2) -> float:
    """CIEDE2000 colour difference."""
    L1, a1, b1 = (float(v) for v in lab1)
    L2, a2, b2 = (float(v) for v in lab2)
    C1, C2 = math.hypot(a1, b1), math.hypot(a2, b2)
    Cbar = (C1 + C2) / 2
    G = 0.5 * (1 - math.sqrt(Cbar**7 / (Cbar**7 + 25**7)))
    a1p, a2p = (1 + G) * a1, (1 + G) * a2
    C1p, C2p = math.hypot(a1p, b1), math.hypot(a2p, b2)
    h1p = math.degrees(math.atan2(b1, a1p)) % 360 if C1p else 0.0
    h2p = math.degrees(math.atan2(b2, a2p)) % 360 if C2p else 0.0
    dLp = L2 - L1
    dCp = C2p - C1p
    if C1p * C2p == 0:
        dhp = 0.0
    elif abs(h2p - h1p) <= 180:
        dhp = h2p - h1p
    elif h2p - h1p > 180:
        dhp = h2p - h1p - 360
    else:
        dhp = h2p - h1p + 360
    dHp = 2 * math.sqrt(C1p * C2p) * math.sin(math.radians(dhp / 2))
    Lbp = (L1 + L2) / 2
    Cbp = (C1p + C2p) / 2
    if C1p * C2p == 0:
        hbp = h1p + h2p
    elif abs(h1p - h2p) <= 180:
        hbp = (h1p + h2p) / 2
    elif h1p + h2p < 360:
        hbp = (h1p + h2p + 360) / 2
    else:
        hbp = (h1p + h2p - 360) / 2
    T = (
        1
        - 0.17 * math.cos(math.radians(hbp - 30))
        + 0.24 * math.cos(math.radians(2 * hbp))
        + 0.32 * math.cos(math.radians(3 * hbp + 6))
        - 0.20 * math.cos(math.radians(4 * hbp - 63))
    )
    dtheta = 30 * math.exp(-(((hbp - 275) / 25) ** 2))
    Rc = 2 * math.sqrt(Cbp**7 / (Cbp**7 + 25**7))
    Sl = 1 + (0.015 * (Lbp - 50) ** 2) / math.sqrt(20 + (Lbp - 50) ** 2)
    Sc = 1 + 0.045 * Cbp
    Sh = 1 + 0.015 * Cbp * T
    Rt = -math.sin(math.radians(2 * dtheta)) * Rc
    return math.sqrt(
        (dLp / Sl) ** 2 + (dCp / Sc) ** 2 + (dHp / Sh) ** 2 + Rt * (dCp / Sc) * (dHp / Sh)
    )


def hex_of(rgb) -> str:
    return "#" + "".join(f"{int(round(v)):02x}" for v in rgb)


def rgb_of_hex(value: str) -> tuple[int, int, int]:
    v = value.lstrip("#")
    return int(v[0:2], 16), int(v[2:4], 16), int(v[4:6], 16)


# --- naming ----------------------------------------------------------------------------

BASE_NAMES: dict[str, tuple[str, str]] = {
    "black": ("שחור", "black"),
    "white": ("לבן", "white"),
    "gray": ("אפור", "gray"),
    "beige": ("בז'", "beige"),
    "brown": ("חום", "brown"),
    "red": ("אדום", "red"),
    "orange": ("כתום", "orange"),
    "yellow": ("צהוב", "yellow"),
    "green": ("ירוק", "green"),
    "turquoise": ("טורקיז", "turquoise"),
    "blue": ("כחול", "blue"),
    "purple": ("סגול", "purple"),
    "pink": ("ורוד", "pink"),
}
MODIFIERS = {"dark": ("כהה", "dark"), "light": ("בהיר", "light")}
NEUTRAL_BASES = frozenset({"black", "white", "gray", "beige"})


@dataclass(frozen=True)
class ColorName:
    base: str
    modifier: str | None = None

    @property
    def he(self) -> str:
        name = BASE_NAMES[self.base][0]
        return f"{name} {MODIFIERS[self.modifier][0]}" if self.modifier else name

    @property
    def en(self) -> str:
        name = BASE_NAMES[self.base][1]
        return f"{MODIFIERS[self.modifier][1]} {name}" if self.modifier else name

    @property
    def is_neutral(self) -> bool:
        # Navy / dark denim behave as neutrals in clothing.
        return self.base in NEUTRAL_BASES or (self.base == "blue" and self.modifier == "dark")


def name_color(r: float, g: float, b: float) -> ColorName:
    """Port of Ma-hatzeva ``colorName`` with an explicit beige rule."""
    H, s, l = rgb_to_hsl(r, g, b)
    if l < 0.10:
        return ColorName("black")
    if l > 0.93 and s < 0.18:
        return ColorName("white")
    if s < 0.13:
        if l > 0.75:
            return ColorName("gray", "light")
        if l < 0.28:
            return ColorName("gray", "dark")
        return ColorName("gray")
    # Beige: warm, desaturated, light (sand, khaki-light, cream).
    if 20 <= H < 60 and s < 0.45 and l >= 0.62:
        return ColorName("beige")
    if H < 15 or H >= 345:
        base = "red"
    elif H < 42:
        base = "brown" if l < 0.42 else "orange"
    elif H < 68:
        base = "brown" if l < 0.32 else "yellow"
    elif H < 165:
        base = "green"
    elif H < 200:
        base = "turquoise"
    elif H < 255:
        base = "blue"
    elif H < 292:
        base = "purple"
    else:
        base = "pink"
    # Two documented refinements over Ma-hatzeva: very light reds are pink,
    # and dark magentas read as purple rather than "dark pink".
    if base == "red" and l > 0.72:
        return ColorName("pink", "light" if l > 0.9 else None)
    if base == "pink" and H < 320 and l < 0.35:
        base = "purple"
    if base == "brown":
        return ColorName("brown", "dark" if l < 0.22 else None)
    if l < 0.28:
        return ColorName(base, "dark")
    if l > 0.72:
        return ColorName(base, "light")
    return ColorName(base)


def uk(name_en: str) -> str:
    """British spelling for speech ("grey"); the stored names stay as the golden vectors define them."""
    return re.sub(r"\bgray\b", "grey", name_en)

