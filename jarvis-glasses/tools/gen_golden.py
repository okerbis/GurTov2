"""Regenerate shared golden vectors used by both the Python and the Android (Kotlin) tests.

    python tools/gen_golden.py          # rewrite testdata/*.json from the Python implementation
    python tools/gen_golden.py --check  # exit 1 if the files are stale (used by tests)

The Kotlin ports (ColorNamer, Hebrew, WakeWord, GlassesProfiles.classifyName) must reproduce these.
"""

from __future__ import annotations

import json
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT))

from jarvis.glasses.identify import classify_name  # noqa: E402
from jarvis.vision.color import name_color, rgb_to_hsl  # noqa: E402
from jarvis.voice.hebrew import normalize, similarity, transliterate  # noqa: E402
from jarvis.voice.wakeword import TranscriptWakeWord  # noqa: E402

OUT = ROOT / "testdata"


def colors() -> list[dict]:
    rows = []
    steps = [0, 18, 40, 64, 90, 115, 128, 150, 175, 200, 220, 238, 255]
    for r in steps:
        for g in steps[::2]:
            for b in steps[::3]:
                n = name_color(r, g, b)
                h, s, l = rgb_to_hsl(r, g, b)
                # Skip values sitting on a rule boundary, where float rounding could differ by platform.
                if any(abs(h - t) < 0.01 for t in (15, 20, 42, 60, 68, 165, 200, 255, 292, 320, 345)):
                    continue
                if any(abs(l - t) < 1e-6 for t in (0.10, 0.22, 0.28, 0.32, 0.35, 0.42, 0.62, 0.72, 0.75, 0.9, 0.93)):
                    continue
                rows.append({"rgb": [r, g, b], "he": n.he, "en": n.en})
    for rgb in [(128, 0, 128), (150, 60, 170), (255, 192, 203), (25, 35, 80), (214, 196, 160), (200, 30, 40)]:
        n = name_color(*rgb)
        rows.append({"rgb": list(rgb), "he": n.he, "en": n.en})
    return rows


def wake() -> dict:
    phrases = ["ג'רוויס", "jarvis"]
    ww = TranscriptWakeWord(phrases)
    transcripts = [
        "ג'רוויס מה הצבע", "גרוויס תפתח כרום", "jarvis open chrome", "Jarvis, what time is it",
        "ג׳רביס מה השעה", "היי ג'רוויס תזכור שהמפתחות במגירה", "ג'רוויס", "מה הצבע של החולצה",
        "תפתח את ג'רוויס בבקשה עכשיו", "ג'ארוויס תשווה", "שלום מה שלומך", "jervis show screen two",
        "צ'רלי מה הצבע", "", "ג'רוויס, הצג את התמונה על מסך 2",
    ]
    cases = []
    for t in transcripts:
        r = ww.detect(t)
        cases.append({"transcript": t, "detected": r.detected, "remainder": r.remainder,
                      "score": round(r.score, 4)})
    custom = TranscriptWakeWord(["עוזר"])
    custom_cases = [{"transcript": t, "detected": custom.detect(t).detected, "remainder": custom.detect(t).remainder}
                    for t in ["עוזר מה הצבע", "ג'רוויס מה הצבע", "העוזר פתח כרום"]]
    pairs = [["ג'רוויס", "jarvis"], ["גרוויס", "ג'רוויס"], ["כרום", "chrome"], ["מסך", "מסכים"],
             ["שלום", "jarvis"], ["חולצה", "חולצות"]]
    return {
        "phrases": phrases, "threshold": ww.threshold, "cases": cases,
        "custom_phrases": ["עוזר"], "custom_cases": custom_cases,
        "similarity": [{"a": a, "b": b, "score": round(similarity(a, b), 4)} for a, b in pairs],
        "normalize": [{"in": s, "out": normalize(s), "finals": normalize(s, True)}
                      for s in ["שָׁלוֹם, עולם!", "ג׳רוויס", "מה-הצבע?", "  Hello   WORLD  ", "תל־אביב", "״ציטוט״"]],
        "transliterate": [{"in": s, "out": transliterate(s)} for s in ["ג'רוויס", "שלום", "צ'יפס", "כרום", "וואטסאפ"]],
    }


def glasses() -> list[dict]:
    names = ["XKOENPRO-12", "xkoenpro_a1", "LensMoo Glass", "XK One Pro", "TuneBuds AI", "AB Mate X", "HeyCyan W610",
             "O_1234", "Q_ABCD", "XK-O2", "xk pro", "Galaxy Buds2", "", "Smart Glasses"]
    return [{"name": n, "family": classify_name(n).name} for n in names]


FILES = {"color_names.json": colors, "wake_words.json": wake, "glasses_names.json": glasses}


def render(fn) -> str:
    return json.dumps(fn(), ensure_ascii=False, indent=1) + "\n"


def main() -> int:
    check = "--check" in sys.argv
    stale = []
    OUT.mkdir(exist_ok=True)
    for name, fn in FILES.items():
        text = render(fn)
        path = OUT / name
        if check:
            if not path.exists() or path.read_text(encoding="utf-8") != text:
                stale.append(name)
        else:
            path.write_text(text, encoding="utf-8")
    if stale:
        print("stale golden files:", ", ".join(stale), "— run: python tools/gen_golden.py")
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
