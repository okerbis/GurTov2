"""Rule-based Hebrew/English intent recognition.

Deterministic, offline and instant. Anything that is not recognised becomes a
``chat`` intent and goes to the AI router. Rules are ordered: the first match
wins, so more specific patterns come first.
"""

from __future__ import annotations

import re
from dataclasses import dataclass, field
from typing import Any

from .voice.hebrew import normalize, parse_small_number


@dataclass
class Intent:
    name: str
    slots: dict[str, Any] = field(default_factory=dict)
    text: str = ""
    confidence: float = 1.0


def _rx(*alternatives: str) -> re.Pattern:
    return re.compile(r"^(?:" + "|".join(alternatives) + r")", re.IGNORECASE)


_SCREEN_WORDS = r"(?:ל|על |ב)?(?:ה)?(?:מסך|צג|monitor|screen|display)"

RULES: list[tuple[str, re.Pattern]] = [
    # memory
    ("memory.remember", _rx(r"(?:ת?זכור|תרשום|רשום|remember|make a note(?: that)?|note that)(?: ש| that)?\s*(?P<text>.+)")),
    ("memory.forget", _rx(r"(?:ת?שכח|מחק מהזיכרון|forget)\s*(?:את\s*)?(?P<text>.+)")),
    ("memory.recall", _rx(r"(?:מה (?:אתה )?(?:זוכר|זכרת)|what do you remember|איפה שמתי|where did i (?:put|leave)|"
                          r"what did i tell you|do you remember|where are my|recall)\s*(?:על|לגבי|about|את)?\s*"
                          r"(?P<text>.*)")),
    # colour / clothing
    ("color.compare", _rx(r"(?:השווה|תשווה|compare)(?P<text>.*)")),
    ("color.match", _rx(r"(?:זה |האם זה |האם הם |הם )?(?:מתאים|מתאימים|תואם|תואמים|does (?:this|it) match|"
                        r"do these match|match)(?P<text>.*)")),
    ("outfit.save", _rx(r"(?:שמור|תשמור|save)\s+(?:את\s+)?(?:ה)?(?:פריט|בגד|item)?\s*(?P<label>.+)")),
    ("color.identify", _rx(r"(?:מה|איזה|באיזה) (?:ה)?צבע|what colou?r|which colou?r|colou?r\b")),
    # vision
    ("vision.describe", _rx(r"מה (?:אני רואה|זה|יש פה|יש כאן|מולי)|תאר|תתאר|what(?:'s| is) (?:this|that)|"
                            r"describe|what do you see|קרא|תקרא|read")),
    ("glasses.capture", _rx(r"צלם|תצלם|take a (?:photo|picture)|capture")),
    # desktop
    ("desktop.screenshot", _rx(r"צילום מסך|תצלם (?:את )?המסך|screenshot|מה (?:יש )?על המסך|take a screenshot|"
                               r"grab the screen|what(?:'?s| is) on (?:my |the )?(?:pc |computer )?screen")),
    ("display.show", _rx(r"(?:הצג|תציג|הראה|תראה|show)(?: את)?(?: ה)?(?:תמונה|image|photo)?\s*"
                         r"(?P<target>.*)")),
    ("window.move", _rx(r"(?:העבר|תעביר|move|put)(?: את)?(?: ה)?(?: the| this| that)?\s*(?:חלון|window)\s*"
                        r"(?P<target>.*)")),
    ("window.move", _rx(r"(?:העבר|תעביר|move|put|send)\s+(?:it|this|that|אותו|אותה)\s+(?P<target>.+)")),
    ("desktop.find_file", _rx(r"(?:חפש|תחפש|מצא|תמצא|find|search(?: for)?|look for)\s+(?:לי\s+)?(?:את\s+)?(?:ה)?"
                              r"(?:my |the |a )?(?:קובץ|קבצים|file|files|document)\s*(?:called |named )?"
                              r"(?P<query>.+)")),
    ("desktop.open_app", _rx(r"(?:פתח|תפתח|הפעל|תפעיל|open|launch|start)\s+(?:את\s+)?(?P<app>.+)")),
    ("media.play_pause", _rx(r"(?:נגן|תנגן|עצור|תעצור|הפסק|המשך|play|pause|resume|stop)(?:\s|$)")),
    ("media.next", _rx(r"(?:הבא|השיר הבא|next|skip)")),
    ("media.previous", _rx(r"(?:הקודם|השיר הקודם|previous|back)")),
    ("media.volume_up", _rx(r"(?:הגבר|תגביר|volume up|louder|turn (?:it |the volume )?up)")),
    ("media.volume_down", _rx(r"(?:הנמך|תנמיך|volume down|quieter|turn (?:it |the volume )?down)")),
    ("media.mute", _rx(r"(?:השתק|תשתיק|mute)")),
    ("system.time", _rx(r"(?:מה השעה|כמה השעה|what(?:'?s| is) the time|what time is it|time please)")),
    ("system.date", _rx(r"(?:מה התאריך|איזה יום (?:היום|זה)|what(?:'?s| is) the date|what day is (?:it|today)|"
                        r"what(?:'?s| is) today)")),
    ("system.status", _rx(r"(?:מה המצב|סטטוס|status|בדיקת מערכת|systems? check|how are (?:the )?systems)")),
    ("confirm.yes", _rx(r"(?:כן|מאשר|אישור|בטח|yes|yes please|yeah|yep|sure|ok|okay|go ahead|do it|confirm|"
                        r"approve|affirmative)$")),
    ("confirm.no", _rx(r"(?:לא|בטל|ביטול|no|no thanks|nope|don ?t|never mind|cancel|reject|negative)$")),
]


_EN_NUMBERS = {"one": 1, "first": 1, "two": 2, "second": 2, "three": 3, "third": 3, "four": 4, "fourth": 4}


def parse_screen(target: str, aliases: dict[str, int] | None = None) -> int | None:
    t = normalize(target)
    for alias, idx in (aliases or {}).items():
        if normalize(alias) in t:
            return idx
    for alias, idx in (("טלוויזיה", None), ("מקרן", None), ("tv", None), ("projector", None)):
        if alias in t:
            return None
    words = t.replace("מסך", " ").replace("screen", " ").replace("monitor", " ").split()
    for w in words:
        n = parse_small_number(w.lstrip("ל").lstrip("ב").lstrip("ה")) or parse_small_number(w) or _EN_NUMBERS.get(w)
        if n:
            return n
    return None


def parse(text: str, aliases: dict[str, int] | None = None) -> Intent:
    clean = normalize(text)
    # Drop polite fillers that precede commands.
    clean = re.sub(r"^(?:(?:hey |ok |okay )?jarvis|ג ?רוויס)\s+", "", clean)
    clean = re.sub(r"^(?:בבקשה|תגיד לי|תגיד|אפשר|please|can you|could you|would you|will you)\s+(?:please\s+)?", "",
                   clean)
    for name, rx in RULES:
        m = rx.search(clean)
        if not m:
            continue
        slots = {k: v.strip() for k, v in m.groupdict().items() if v is not None}
        if name in ("display.show", "window.move"):
            target = slots.get("target", "")
            slots["screen"] = parse_screen(target, aliases)
            slots["screen_alias"] = target
        return Intent(name, slots, text)
    return Intent("chat", {"text": text}, text, confidence=0.5)
