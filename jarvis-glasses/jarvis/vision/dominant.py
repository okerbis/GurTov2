"""Dominant colour extraction and lighting-quality checks (numpy only)."""

from __future__ import annotations

from dataclasses import dataclass, field

import numpy as np

from .color import ColorName, hex_of, lab_to_lch, name_color, rgb_to_lab


@dataclass
class ColorCluster:
    rgb: tuple[int, int, int]
    lab: tuple[float, float, float]
    proportion: float
    name: ColorName

    @property
    def hex(self) -> str:
        return hex_of(self.rgb)

    def to_dict(self) -> dict:
        L, C, h = lab_to_lch(np.array(self.lab))
        return {
            "hex": self.hex,
            "rgb": list(self.rgb),
            "lab": [round(v, 2) for v in self.lab],
            "chroma": round(C, 2),
            "hue": round(h, 1),
            "proportion": round(self.proportion, 3),
            "name_he": self.name.he,
            "name_en": self.name.en,
            "neutral": self.name.is_neutral,
        }


@dataclass
class LightingReport:
    mean_lightness: float
    clipped_fraction: float
    cast: str | None  # "warm" | "cool" | "green" | "magenta" | None
    warnings_he: list[str] = field(default_factory=list)
    reliable: bool = True
    warnings_en: list[str] = field(default_factory=list)

    def to_dict(self) -> dict:
        return {
            "mean_lightness": round(self.mean_lightness, 1),
            "clipped_fraction": round(self.clipped_fraction, 3),
            "cast": self.cast,
            "warnings_he": self.warnings_he,
            "warnings_en": self.warnings_en,
            "reliable": self.reliable,
        }


def center_crop(img: np.ndarray, fraction: float) -> np.ndarray:
    h, w = img.shape[:2]
    ch, cw = max(1, int(h * fraction)), max(1, int(w * fraction))
    y0, x0 = (h - ch) // 2, (w - cw) // 2
    return img[y0 : y0 + ch, x0 : x0 + cw]


def downsample(img: np.ndarray, max_side: int = 96) -> np.ndarray:
    h, w = img.shape[:2]
    step = max(1, int(np.ceil(max(h, w) / max_side)))
    return img[::step, ::step]


def center_sample(img: np.ndarray, box: int = 26) -> tuple[int, int, int]:
    """Median colour of the centre box – the Ma-hatzeva 'what am I pointing at' sample."""
    h, w = img.shape[:2]
    half = max(1, box // 2)
    cy, cx = h // 2, w // 2
    patch = img[max(0, cy - half) : cy + half, max(0, cx - half) : cx + half].reshape(-1, 3)
    med = np.median(patch, axis=0)
    return int(med[0]), int(med[1]), int(med[2])


def _kmeans(points: np.ndarray, k: int, iters: int = 25, seed: int = 7) -> tuple[np.ndarray, np.ndarray]:
    rng = np.random.default_rng(seed)
    n = len(points)
    k = min(k, n)
    # k-means++ initialisation (deterministic seed → reproducible answers).
    centers = [points[rng.integers(n)]]
    for _ in range(1, k):
        d2 = np.min(((points[:, None, :] - np.array(centers)[None]) ** 2).sum(-1), axis=1)
        total = d2.sum()
        if total <= 0:
            break
        centers.append(points[rng.choice(n, p=d2 / total)])
    c = np.array(centers, dtype=np.float64)
    labels = np.zeros(n, dtype=int)
    for _ in range(iters):
        dist = ((points[:, None, :] - c[None]) ** 2).sum(-1)
        new_labels = dist.argmin(1)
        if np.array_equal(new_labels, labels) and _ > 0:
            break
        labels = new_labels
        for j in range(len(c)):
            members = points[labels == j]
            if len(members):
                c[j] = members.mean(0)
    return c, labels


def dominant_colors(img: np.ndarray, k: int = 4, focus: float = 0.6, min_proportion: float = 0.04) -> list[ColorCluster]:
    """Cluster the central ``focus`` region of an RGB uint8 image in CIELAB."""
    region = downsample(center_crop(img, focus))
    rgb = region.reshape(-1, 3).astype(np.float64)
    lab = rgb_to_lab(rgb)
    centers, labels = _kmeans(lab, k)
    clusters: list[ColorCluster] = []
    total = len(labels)
    for j in range(len(centers)):
        mask = labels == j
        count = int(mask.sum())
        if count == 0 or count / total < min_proportion:
            continue
        mean_rgb = np.median(rgb[mask], axis=0)
        r, g, b = (int(round(v)) for v in mean_rgb)
        clusters.append(
            ColorCluster(
                rgb=(r, g, b),
                lab=tuple(float(v) for v in rgb_to_lab(np.array([r, g, b], dtype=np.float64))),
                proportion=count / total,
                name=name_color(r, g, b),
            )
        )
    clusters.sort(key=lambda c: c.proportion, reverse=True)
    return _merge_same_names(clusters)


def _merge_same_names(clusters: list[ColorCluster]) -> list[ColorCluster]:
    merged: dict[ColorName, ColorCluster] = {}
    for c in clusters:
        if c.name in merged:
            m = merged[c.name]
            merged[c.name] = ColorCluster(m.rgb, m.lab, m.proportion + c.proportion, m.name)
        else:
            merged[c.name] = c
    return sorted(merged.values(), key=lambda c: c.proportion, reverse=True)


def lighting_report(img: np.ndarray) -> LightingReport:
    small = downsample(img, 128).reshape(-1, 3).astype(np.float64)
    lab = rgb_to_lab(small)
    mean_L = float(lab[:, 0].mean())
    clipped = float(((small >= 250).all(1) | (small <= 5).all(1)).mean())
    warnings: list[str] = []
    warnings_en: list[str] = []
    reliable = True
    if mean_L < 22:
        warnings.append("התמונה חשוכה מדי – הצבעים עלולים להיות לא מדויקים. כדאי יותר אור.")
        warnings_en.append("It's rather dark, so the colours may be off. More light would help.")
        reliable = False
    if clipped > 0.25:
        warnings.append("חלק גדול מהתמונה שרוף או שחור לגמרי – צבעים עלולים להטעות.")
        warnings_en.append("Much of the picture is blown out or pitch black, so the colours may mislead.")
        reliable = False
    # White-patch cast estimate: bright, low-chroma pixels should be neutral.
    cast = None
    bright = lab[(lab[:, 0] > 70) & (np.hypot(lab[:, 1], lab[:, 2]) < 25)]
    if len(bright) >= max(20, 0.02 * len(lab)):
        a, b = float(bright[:, 1].mean()), float(bright[:, 2].mean())
        if b > 8:
            cast = "warm"
            warnings.append("התאורה צהובה/חמה – צבעים עשויים להיראות חמים מהמציאות.")
            warnings_en.append("The light is warm and yellowish, so colours may look warmer than they are.")
        elif b < -8:
            cast = "cool"
            warnings.append("התאורה כחלחלה/קרה – צבעים עשויים להיראות קרים מהמציאות.")
            warnings_en.append("The light is cool and bluish, so colours may look colder than they are.")
        elif a < -8:
            cast = "green"
            warnings.append("לתאורה יש גוון ירקרק – כדאי לבדוק באור יום.")
            warnings_en.append("The light has a greenish tint; worth checking in daylight.")
        elif a > 8:
            cast = "magenta"
            warnings.append("לתאורה יש גוון ורדרד – כדאי לבדוק באור יום.")
            warnings_en.append("The light has a pinkish tint; worth checking in daylight.")
    return LightingReport(mean_L, clipped, cast, warnings, reliable, warnings_en)
