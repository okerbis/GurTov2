"""Clothing colour-matching assistance for a colour-blind user.

The rules are deliberately conservative, explainable and deterministic, so the
same outfit always gets the same advice and the advice can be spoken in
Hebrew. They encode common styling heuristics, not absolute truths; the output
is phrased as a recommendation.
"""

from __future__ import annotations

from dataclasses import dataclass, field

import numpy as np

from .color import ColorName, delta_e2000, lab_to_lch, name_color, rgb_to_lab, uk
from .cvd import confusable

VERDICTS_HE = {
    "great": "מתאים מאוד",
    "good": "מתאים",
    "bold": "מתאים, אבל נועז",
    "near_miss": "כמעט אותו צבע – עלול להיראות כמו טעות",
    "clash": "לא מומלץ",
}
VERDICTS_EN = {
    "great": "an excellent match",
    "good": "a good match",
    "bold": "a match, if a bold one",
    "near_miss": "almost the same colour, which can look like a mistake",
    "clash": "not one I'd recommend",
}
# Garment words the user says in Hebrew, for English replies. Unknown labels are spoken as given.
LABELS_EN = {
    "חולצה": "shirt", "החולצה": "the shirt", "מכנסיים": "trousers", "המכנסיים": "the trousers",
    "חצאית": "skirt", "שמלה": "dress", "נעליים": "shoes", "הנעליים": "the shoes", "ז'קט": "jacket",
    "מעיל": "coat", "סוודר": "jumper", "עניבה": "tie", "כובע": "hat", "גרביים": "socks", "חגורה": "belt",
    "תיק": "bag", "צעיף": "scarf", "הפריט השמאלי": "the left item", "הפריט הימני": "the right item",
    "הפריט העליון": "the top item", "הפריט התחתון": "the bottom item", "הפריט הנוכחי": "the current item",
}


def label_en(label: str) -> str:
    if label in LABELS_EN:
        return LABELS_EN[label]
    if label.startswith("פריט ") and label[5:].isdigit():
        return f"item {label[5:]}"
    return label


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
    reasons_en: list[str] = field(default_factory=list)
    cvd_warning_en: str | None = None

    def to_dict(self) -> dict:
        return {
            "a": self.a,
            "b": self.b,
            "verdict": self.verdict,
            "verdict_he": VERDICTS_HE[self.verdict],
            "score": self.score,
            "reasons_he": self.reasons_he,
            "cvd_warning_he": self.cvd_warning_he,
            "verdict_en": VERDICTS_EN[self.verdict],
            "reasons_en": self.reasons_en,
            "cvd_warning_en": self.cvd_warning_en,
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
    en: list[str] = []
    e1, e2 = uk(n1.en), uk(n2.en)
    dh = _hue_diff(h1, h2)
    both_chromatic = C1 >= 15 and C2 >= 15

    if n1.is_neutral and n2.is_neutral:
        verdict, score = ("near_miss", 45) if 2.5 < de < 10 else ("great", 90)
        reasons.append("שני צבעים ניטרליים – שילוב קלאסי." if verdict == "great"
                       else f"{n1.he} ו{n2.he} קרובים מאוד אבל לא זהים.")
        en.append("Two neutrals: a classic pairing." if verdict == "great"
                  else f"{e1.capitalize()} and {e2} are very close but not identical.")
    elif n1.is_neutral or n2.is_neutral:
        verdict, score = "great", 88
        neutral = n1 if n1.is_neutral else n2
        reasons.append(f"{neutral.he} הוא צבע ניטרלי שמתאים כמעט לכל צבע.")
        en.append(f"{uk(neutral.en).capitalize()} is a neutral that goes with almost anything.")
    elif de <= 2.5:
        verdict, score = "good", 75
        reasons.append("אותו צבע בדיוק – מראה אחיד.")
        en.append("Exactly the same colour: a uniform look.")
    elif dh < 20 and abs(L1 - L2) < 10 and de < 12:
        verdict, score = "near_miss", 40
        reasons.append("הגוונים כמעט זהים אבל לא בדיוק – זה יכול להיראות כמו התאמה שלא הצליחה.")
        en.append("The shades are nearly but not quite the same, which can look like a failed match.")
    elif dh < 25:
        verdict, score = "great", 85
        reasons.append("אותו גוון בבהירות שונה – טון על טון.")
        en.append("The same hue at different depths: tone on tone.")
    elif dh < 60:
        verdict, score = "good", 75
        reasons.append("גוונים שכנים בגלגל הצבעים – שילוב הרמוני.")
        en.append("Neighbouring hues on the colour wheel: a harmonious pairing.")
    elif dh >= 150:
        if min(C1, C2) < 25:
            verdict, score = "good", 70
            reasons.append("צבעים משלימים, ואחד מהם עמום – ניגוד נעים.")
            en.append("Complementary colours, one of them muted: a pleasant contrast.")
        else:
            verdict, score = "bold", 60
            reasons.append("צבעים משלימים וחזקים – ניגוד בולט מאוד.")
            en.append("Strong complementary colours: a very striking contrast.")
    elif both_chromatic and min(C1, C2) >= 30:
        verdict, score = "clash", 30
        reasons.append("שני צבעים חזקים שלא קשורים זה לזה – עלולים להתנגש.")
        en.append("Two strong, unrelated colours that may clash.")
    else:
        verdict, score = "good", 65
        reasons.append("השילוב סביר כי לפחות אחד הצבעים עמום.")
        en.append("Reasonable, because at least one colour is muted.")

    # Red/green: commonly clashes and is the hardest pair for protan/deutan users.
    if {n1.base, n2.base} == {"red", "green"} and both_chromatic:
        verdict, score = "clash", min(score, 30)
        reasons.append("אדום וירוק חזקים יחד בדרך כלל בולטים מדי.")
        en.append("Strong red with strong green is usually too loud.")

    cvd_warning = cvd_en = None
    kinds = [cvd_type] if cvd_type in ("protan", "deutan", "tritan") else (
        ["protan", "deutan"] if cvd_type in (None, "unknown") else [])
    for kind in kinds:
        if confusable(g1.rgb, g2.rgb, kind):
            cvd_warning = (f"שים לב: {g1.label_he} ({n1.he}) ו{g2.label_he} ({n2.he}) "
                           f"עלולים להיראות לך דומים, אבל הם צבעים שונים.")
            cvd_en = (f"Careful: {label_en(g1.label_he)} ({e1}) and {label_en(g2.label_he)} ({e2}) may look alike "
                      f"to you, but they are different colours.")
            break

    return PairAdvice(g1.label_he, g2.label_he, verdict, score, reasons, cvd_warning, en, cvd_en)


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
    notes_en: list[str] = []
    if len(chromatic) >= 3:
        notes.append("יש שלושה צבעים בולטים או יותר – כדאי להחליף אחד מהם בצבע ניטרלי.")
        notes_en.append("Three or more strong colours: swap one for a neutral.")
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
        "verdict_en": VERDICTS_EN[overall],
        "notes_en": notes_en,
        "speech_en": outfit_speech_en(garments, overall, pairs, notes_en),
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


def outfit_speech_en(garments: list[Garment], verdict: str, pairs: list[PairAdvice], notes: list[str]) -> str:
    parts = [f"{label_en(g.label_he).capitalize()}: {uk(g.name.en)}." for g in garments]
    parts.append(f"I'd call it {VERDICTS_EN[verdict]}, sir.")
    worst = min(pairs, key=lambda p: p.score) if pairs else None
    if worst and worst.reasons_en:
        parts.append(worst.reasons_en[0])
    parts += [p.cvd_warning_en for p in pairs if p.cvd_warning_en]
    parts.extend(notes)
    return " ".join(parts)

