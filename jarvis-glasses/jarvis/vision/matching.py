"""Clothing colour-matching assistance for a colour-blind user.

The rules are deliberately conservative, explainable and deterministic, so the
same outfit always gets the same advice and the advice can be spoken in
Hebrew. They encode common styling heuristics, not absolute truths; the output
is phrased as a recommendation.
"""

from __future__ import annotations

from dataclasses import dataclass, field

import numpy as np

from .color import ColorName, delta_e2000, lab_to_lch, name_color, rgb_to_lab
from .cvd import confusable

VERDICTS_HE = {
    "great": "מתאים מאוד",
    "good": "מתאים",
    "bold": "מתאים, אבל נועז",
    "near_miss": "כמעט אותו צבע – עלול להיראות כמו טעות",
    "clash": "לא מומלץ",
}


@dataclass
class Garment:
    label_he: str  # e.g. "חולצה"
    rgb: tuple[int, int, int]

    @property
    def lab(self) -> np.ndarray:
        return rgb_to_lab(np.array(self.rgb, dtype=np.float64))

    @property
    def name(self) -> ColorName:
        return name_color(*self.rgb)


@dataclass
class PairAdvice:
    a: str
    b: str
    verdict: str
    score: int
    reasons_he: list[str] = field(default_factory=list)
    cvd_warning_he: str | None = None

    def to_dict(self) -> dict:
        return {
            "a": self.a,
            "b": self.b,
            "verdict": self.verdict,
            "verdict_he": VERDICTS_HE[self.verdict],
            "score": self.score,
            "reasons_he": self.reasons_he,
            "cvd_warning_he": self.cvd_warning_he,
        }


def _hue_diff(h1: float, h2: float) -> float:
    d = abs(h1 - h2) % 360
    return min(d, 360 - d)


def advise_pair(g1: Garment, g2: Garment, cvd_type: str | None = None) -> PairAdvice:
    L1, C1, h1 = lab_to_lch(g1.lab)
    L2, C2, h2 = lab_to_lch(g2.lab)
    n1, n2 = g1.name, g2.name
    de = delta_e2000(g1.lab, g2.lab)
    reasons: list[str] = []
    dh = _hue_diff(h1, h2)
    both_chromatic = C1 >= 15 and C2 >= 15

    if n1.is_neutral and n2.is_neutral:
        verdict, score = ("near_miss", 45) if 2.5 < de < 10 else ("great", 90)
        reasons.append("שני צבעים ניטרליים – שילוב קלאסי." if verdict == "great"
                       else f"{n1.he} ו{n2.he} קרובים מאוד אבל לא זהים.")
    elif n1.is_neutral or n2.is_neutral:
        verdict, score = "great", 88
        neutral = n1 if n1.is_neutral else n2
        reasons.append(f"{neutral.he} הוא צבע ניטרלי שמתאים כמעט לכל צבע.")
    elif de <= 2.5:
        verdict, score = "good", 75
        reasons.append("אותו צבע בדיוק – מראה אחיד.")
    elif dh < 20 and abs(L1 - L2) < 10 and de < 12:
        verdict, score = "near_miss", 40
        reasons.append("הגוונים כמעט זהים אבל לא בדיוק – זה יכול להיראות כמו התאמה שלא הצליחה.")
    elif dh < 25:
        verdict, score = "great", 85
        reasons.append("אותו גוון בבהירות שונה – טון על טון.")
    elif dh < 60:
        verdict, score = "good", 75
        reasons.append("גוונים שכנים בגלגל הצבעים – שילוב הרמוני.")
    elif dh >= 150:
        if min(C1, C2) < 25:
            verdict, score = "good", 70
            reasons.append("צבעים משלימים, ואחד מהם עמום – ניגוד נעים.")
        else:
            verdict, score = "bold", 60
            reasons.append("צבעים משלימים וחזקים – ניגוד בולט מאוד.")
    elif both_chromatic and min(C1, C2) >= 30:
        verdict, score = "clash", 30
        reasons.append("שני צבעים חזקים שלא קשורים זה לזה – עלולים להתנגש.")
    else:
        verdict, score = "good", 65
        reasons.append("השילוב סביר כי לפחות אחד הצבעים עמום.")

    # Red/green: commonly clashes and is the hardest pair for protan/deutan users.
    if {n1.base, n2.base} == {"red", "green"} and both_chromatic:
        verdict, score = "clash", min(score, 30)
        reasons.append("אדום וירוק חזקים יחד בדרך כלל בולטים מדי.")

    cvd_warning = None
    kinds = [cvd_type] if cvd_type in ("protan", "deutan", "tritan") else (
        ["protan", "deutan"] if cvd_type in (None, "unknown") else [])
    for kind in kinds:
        if confusable(g1.rgb, g2.rgb, kind):
            cvd_warning = (f"שים לב: {g1.label_he} ({n1.he}) ו{g2.label_he} ({n2.he}) "
                           f"עלולים להיראות לך דומים, אבל הם צבעים שונים.")
            break

    return PairAdvice(g1.label_he, g2.label_he, verdict, score, reasons, cvd_warning)


def advise_outfit(garments: list[Garment], cvd_type: str | None = None) -> dict:
    pairs = [advise_pair(a, b, cvd_type) for i, a in enumerate(garments) for b in garments[i + 1 :]]
    if not pairs:
        overall = "good"
        score = 100
    else:
        score = min(p.score for p in pairs)
        worst = min(pairs, key=lambda p: p.score)
        overall = worst.verdict
    chromatic = [g for g in garments if not g.name.is_neutral]
    notes: list[str] = []
    if len(chromatic) >= 3:
        notes.append("יש שלושה צבעים בולטים או יותר – כדאי להחליף אחד מהם בצבע ניטרלי.")
        score = min(score, 55)
        if overall in ("great", "good"):
            overall = "bold"
    return {
        "verdict": overall,
        "verdict_he": VERDICTS_HE[overall],
        "score": score,
        "garments": [{"label_he": g.label_he, "name_he": g.name.he, "rgb": list(g.rgb)} for g in garments],
        "pairs": [p.to_dict() for p in pairs],
        "notes_he": notes,
        "speech_he": outfit_speech(garments, overall, pairs, notes),
    }


def outfit_speech(garments: list[Garment], verdict: str, pairs: list[PairAdvice], notes: list[str]) -> str:
    parts = [f"{g.label_he}: {g.name.he}." for g in garments]
    parts.append(f"ההתאמה: {VERDICTS_HE[verdict]}.")
    worst = min(pairs, key=lambda p: p.score) if pairs else None
    if worst and worst.reasons_he:
        parts.append(worst.reasons_he[0])
    for p in pairs:
        if p.cvd_warning_he:
            parts.append(p.cvd_warning_he)
    parts.extend(notes)
    return " ".join(parts)
