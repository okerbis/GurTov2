"""Rule-based Hebrew/English intent recognition.

Deterministic, offline and instant. Anything that is not recognised becomes a
``chat`` intent and goes to the AI router. Rules are ordered: the first match
wins, so more specific patterns come first.
"""

from __future__ import annotations

import re
from dataclasses import dataclass, field
from typing import Any

from .tools import RULES
from .voice.hebrew import normalize, parse_small_number


@dataclass
class Intent:
    name: str
    slots: dict[str, Any] = field(default_factory=dict)
    text: str = ""
    confidence: float = 1.0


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
    clean = re.sub(r"^(?:(?:hey |ok |okay )?jarvis|ג[' ]?א?רוויס)\s+", "", clean)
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
