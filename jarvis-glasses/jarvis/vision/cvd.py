"""Colour-vision-deficiency simulation (Machado, Oliveira & Fernandes 2009).

Used to warn the user when two garments that are actually different colours
would look alike to them (e.g. navy vs purple for a protan/deutan viewer).
"""

from __future__ import annotations

import numpy as np

from .color import delta_e2000, linear_to_srgb, rgb_to_lab, srgb_to_linear

# Severity 1.0 matrices, applied in linear RGB.
MACHADO_2009 = {
    "protan": np.array(
        [[0.152286, 1.052583, -0.204868], [0.114503, 0.786281, 0.099216], [-0.003882, -0.048116, 1.051998]]
    ),
    "deutan": np.array(
        [[0.367322, 0.860646, -0.227968], [0.280085, 0.672501, 0.047413], [-0.011820, 0.042940, 0.968881]]
    ),
    "tritan": np.array(
        [[1.255528, -0.076749, -0.178779], [-0.078411, 0.930809, 0.147602], [0.004733, 0.691367, 0.303900]]
    ),
}

CVD_TYPES = tuple(MACHADO_2009)


def simulate(rgb, kind: str, severity: float = 1.0) -> np.ndarray:
    """Return how ``rgb`` (0..255, shape (...,3)) appears to a ``kind`` viewer."""
    if kind not in MACHADO_2009:
        raise ValueError(f"unknown CVD type {kind!r}")
    severity = min(max(severity, 0.0), 1.0)
    m = np.eye(3) * (1 - severity) + MACHADO_2009[kind] * severity
    lin = srgb_to_linear(np.asarray(rgb, dtype=np.float64))
    return linear_to_srgb(lin @ m.T)


def confusable(rgb1, rgb2, kind: str, real_min: float = 10.0, perceived_max: float = 7.0) -> bool:
    """True if the colours differ for normal vision but look alike for ``kind``."""
    real = delta_e2000(rgb_to_lab(np.asarray(rgb1)), rgb_to_lab(np.asarray(rgb2)))
    if real < real_min:
        return False
    s1, s2 = simulate(rgb1, kind), simulate(rgb2, kind)
    return delta_e2000(rgb_to_lab(s1), rgb_to_lab(s2)) <= perceived_max


def confusable_for_any(rgb1, rgb2) -> list[str]:
    return [k for k in CVD_TYPES if confusable(rgb1, rgb2, k)]
