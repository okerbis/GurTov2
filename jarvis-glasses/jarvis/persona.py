"""JARVIS's voice: what the PC says, in British English by default.

* Every fixed reply (commands, confirmations, errors, captures, status) comes from :data:`PHRASES`.
* Each entry has plain English variants, optional witty variants and the Hebrew text used when the
  phone asks for Hebrew replies (``reply_lang = "he"``).
* Wit is occasional (about one reply in three, never twice in a row for the same phrase) and is switched
  off entirely for serious topics (:func:`is_serious`) and for errors that matter.
* Honesty rules for authors of phrases: describe what the PC actually did ("launching", "I've asked it to
  close"), never an outcome nobody confirmed ("it's open and ready").

Slot-free English variants are "stock phrases": the PC voice pre-synthesises and caches them.
"""

from __future__ import annotations

import random
import re
from typing import Any

from .voice.speech_out import split_sentences

ENGLISH = "en-GB"

# key: {"en": [plain...], "wit": [witty...], "he": hebrew}
PHRASES: dict[str, dict[str, Any]] = {
    # -- confirmations and acknowledgements --------------------------------------------------------
    "capture.start": {"en": ["Taking a look, sir.", "One moment, sir, I'll have a look."],
                      "wit": ["Let's see what we have here, sir."], "he": "מצלם."},
    "confirm.nothing": {"en": ["There's nothing waiting for your approval, sir."],
                        "he": "אין פעולה שמחכה לאישור."},
    "cancelled": {"en": ["Cancelled, sir.", "Very well, I've cancelled it, sir."], "he": "הפעולה בוטלה."},
    "expired": {"en": ["No answer came in time, sir, so I've cancelled it."],
                "he": "לא התקבל אישור בזמן, הפעולה בוטלה."},
    # -- memory -----------------------------------------------------------------------------------------
    "memory.saved": {"en": ["Noted, sir.", "I'll remember that, sir."],
                     "wit": ["Filed away, sir. I never lose a note, unlike certain diaries."], "he": "אזכור."},
    "memory.none": {"en": ["I'm afraid I have nothing on that, sir.", "Nothing in my memory about that, sir."],
                    "he": "לא מצאתי את זה בזיכרון."},
    "memory.recall": {"en": ["You told me: {text}"], "he": "{text}"},
    "memory.nothing_to_forget": {"en": ["I couldn't find anything like that to forget, sir."],
                                 "he": "לא מצאתי מה לשכוח."},
    "memory.forget.ask": {"en": ["Delete this from my memory: “{text}”?"], "he": "למחוק מהזיכרון: \"{text}\"?"},
    "memory.forgotten": {"en": ["Deleted from my memory, sir."], "wit": ["Gone, sir. I shan't mention it again."],
                         "he": "מחקתי."},
    "memory.purge.ask": {"en": ["Permanently delete everything marked for deletion in my memory?"],
                         "he": "למחוק לצמיתות את כל מה שסומן למחיקה בזיכרון?"},
    "memory.purged": {"en": ["{count} items permanently deleted, sir."], "he": "נמחקו לצמיתות {count} פריטים."},
    # -- apps, files, windows -------------------------------------------------------------------------
    "app.ask": {"en": ["Open {app} on the PC?"], "he": "לפתוח את {app} במחשב?"},
    "app.launching": {"en": ["Launching {app}, sir.", "Starting {app} now, sir."],
                      "wit": ["{app}, coming right up, sir. Windows permitting."], "he": "פותח את {app}."},
    "files.none": {"en": ["I couldn't find any matching files, sir."], "he": "לא מצאתי קבצים מתאימים."},
    "files.found": {"en": ["I found {count} files, sir. The first: {names}."],
                    "he": "מצאתי {count} קבצים. הראשונים: {names}."},
    "files.found_one": {"en": ["I found one file, sir: {names}."], "he": "מצאתי קובץ אחד: {names}."},
    "file.ask": {"en": ["Open the file {target}?"], "he": "לפתוח את הקובץ {target}?"},
    "file.opening": {"en": ["Opening {name}, sir."], "he": "פותח את {name}."},
    "window.ask": {"en": ["Move the active window to {where}?"], "he": "להעביר את החלון הפעיל ל{where_he}?"},
    "window.moved": {"en": ["I've moved the window to screen {screen}, sir."],
                     "wit": ["Window relocated to screen {screen}, sir. It seems happier there."],
                     "he": "העברתי את החלון למסך {screen}."},
    "window.close.ask": {"en": ["Close “{title}”? Anything unsaved may be lost."],
                         "he": "לסגור את החלון \"{title}\"? שינויים שלא נשמרו עלולים ללכת לאיבוד."},
    "window.close.sent": {"en": ["I've asked “{title}” to close, sir."], "he": "ביקשתי לסגור את {title}."},
    "windows.count": {"en": ["{count} windows are open, sir."], "he": "פתוחים {count} חלונות."},
    "monitors.count": {"en": ["{count} screens are connected, sir."], "he": "מחוברים {count} מסכים."},
    "monitors.one": {"en": ["One screen is connected, sir."], "he": "מחובר מסך אחד."},
    # -- input, media, screenshots, display -----------------------------------------------------------
    "type.ask": {"en": ["Type “{text}” on the PC?"], "he": "להקליד במחשב: \"{text}\"?"},
    "keys.ask": {"en": ["Press {keys} on the PC?"], "he": "ללחוץ {keys}?"},
    "click.ask": {"en": ["Click at {x}, {y} on the PC?"], "he": "ללחוץ בעכבר בנקודה {x},{y}?"},
    "typed": {"en": ["Typed, sir."], "he": "הקלדתי."},
    "keys.sent": {"en": ["Keys sent, sir."], "he": "בוצע."},
    "clicked": {"en": ["Clicked, sir."], "he": "לחצתי."},
    "media.play_pause": {"en": ["Play-pause sent, sir."], "he": "נגן/השהה."},
    "media.next": {"en": ["Next track, sir."], "he": "הבא."},
    "media.previous": {"en": ["Previous track, sir."], "he": "הקודם."},
    "media.volume_up": {"en": ["Volume up, sir."], "wit": ["Turning it up, sir. The neighbours will cope."],
                        "he": "הגברתי."},
    "media.volume_down": {"en": ["Volume down, sir."], "he": "הנמכתי."},
    "media.mute": {"en": ["Muted, sir."], "he": "השתקתי."},
    "media.stop": {"en": ["Stopped, sir."], "he": "עצרתי."},
    "screenshot.taken": {"en": ["Screenshot taken, sir."], "he": "צילמתי את המסך."},
    "display.ask": {"en": ["Show the last photo on {where}?"], "he": "להציג את התמונה האחרונה על {where_he}?"},
    "display.showing": {"en": ["It's on screen {screen}, sir."], "he": "מציג על מסך {screen}."},
    "display.viewer_opened": {"en": ["I've opened the viewer on screen {screen}, sir."], "he": "מציג על מסך {screen}."},
    "slides.ask": {"en": ["Show a presentation of {count} images on {where}?"],
                   "he": "להציג מצגת של {count} תמונות על {where_he}?"},
    "url.ask": {"en": ["Open {url} on {where}?"], "he": "לפתוח את {url} על {where_he}?"},
    "wireless.yes": {"en": ["This PC supports wireless display, sir. Press Windows and K to connect the TV."],
                     "he": "המחשב תומך בהקרנה אלחוטית. חבר את הטלוויזיה עם Win+K."},
    "wireless.no": {"en": ["I'm afraid this PC doesn't support wireless display, sir."],
                    "he": "המחשב לא תומך בהקרנה אלחוטית."},
    "wireless.unknown": {"en": ["I couldn't check wireless display support, sir."],
                         "he": "לא הצלחתי לבדוק תמיכה בהקרנה אלחוטית."},
    # -- files from the phone ------------------------------------------------------------------------
    "transfer.ask": {"en": ["Save {name} ({kb} KB) to your Downloads folder?"],
                     "he": "לשמור את {name} ({kb} KB) בתיקיית ההורדות?"},
    "transfer.saved": {"en": ["Saved {name} to Downloads, sir."], "he": "שמרתי את {name} בהורדות."},
    # -- photos and colours ---------------------------------------------------------------------------
    "photo.saved": {"en": ["Photo taken and saved, sir."], "he": "צילמתי ושמרתי."},
    "outfit.saved": {"en": ["Saved: {label}, {colour}."], "he": "שמרתי: {label}, {colour}."},
    "outfit.first": {"en": ["That's {colour}. To check a match, save another item first, sir: say “save the shirt”."],
                     "he": "זה {colour}. כדי לבדוק התאמה, קודם תגיד 'שמור את החולצה' על פריט אחר."},
    # -- status and chat ------------------------------------------------------------------------------
    "status": {"en": ["The PC is connected, sir. {glasses} {ai}"], "he": "המחשב מחובר. {glasses}. {ai}."},
    "status.glasses_on": {"en": ["The glasses are connected."], "he": "המשקפיים מחוברים"},
    "status.glasses_battery": {"en": ["The glasses are connected, battery at {battery} per cent."],
                               "he": "המשקפיים מחוברים, סוללה {battery} אחוז"},
    "status.glasses_off": {"en": ["The glasses aren't connected."], "he": "המשקפיים לא מחוברים"},
    "status.ai_on": {"en": ["The language model answered last time I asked."], "he": "מודל השפה ענה בפעם האחרונה"},
    "status.ai_untested": {"en": ["A language model is configured, though I haven't tried it yet."],
                           "he": "מוגדר מודל שפה, עוד לא נבדק"},
    "status.ai_failing": {"en": ["The language model didn't answer last time, so I'm sticking to commands."],
                          "he": "מודל השפה לא ענה בפעם האחרונה"},
    "status.ai_off": {"en": ["No language model is set up yet, so I can only handle commands."],
                      "he": "אין מודל שפה מוגדר"},
    "time": {"en": ["It's {time}, sir."], "wit": ["It's {time}, sir. Time flies when one is this productive."],
             "he": "השעה {time}."},
    "date": {"en": ["Today is {date}, sir."], "he": "היום {date}."},
    "chat.no_model": {"en": ["I'm afraid I have no language model on the PC yet, sir, so I can only handle commands."],
                      "he": "אין מודל שפה מוגדר במחשב."},
    "chat.unavailable": {"en": ["I can't reach a free language model right now, sir. Commands still work."],
                         "he": "אין כרגע מודל חינמי או מקומי זמין."},
    "plan.done": {"en": ["Done, sir: {summary}."], "wit": ["All done, sir: {summary}. Efficiency itself."],
                  "he": "בוצע: {summary}."},
    "plan.ask": {"en": ["Shall I {steps}?"], "he": "ל{steps}?"},
    "plan.partial": {"en": ["I managed {done} of {total} steps, sir. {reason}"],
                     "he": "בוצעו {done} מתוך {total} צעדים. {reason}"},
    "hardware.saved": {"en": ["Hardware check saved: {passed} passed{failed}."],
                       "he": "בדיקת החומרה נשמרה: {passed} בדיקות עברו{failed}."},
    "error.generic": {"en": ["I'm afraid something went wrong on the PC, sir."], "he": "אירעה שגיאה במחשב."},
}

# User-facing English for error codes (JarvisError.message stays technical; message_he stays Hebrew).
ERRORS_EN: dict[str, str] = {
    "AI_PAID_BLOCKED": "That service is blocked because it could cost money, sir.",
    "AI_QUOTA_EXHAUSTED": "The free allowance for that service is used up for today, sir.",
    "AI_NO_PROVIDER": "I can't reach a free or local language model right now, sir. Commands still work.",
    "AI_MODEL_MISSING": "The local language model isn't installed on the PC yet, sir.",
    "AI_PROVIDER_ERROR": "The language model returned an error, sir.",
    "AI_PROVIDER_UNREACHABLE": "I couldn't reach the language model, sir.",
    "AI_MISSING_KEY": "That language service has no key configured, sir.",
    "AI_EGRESS_BLOCKED": "I blocked a request to a service that isn't approved, sir.",
    "AI_COST_VIOLATION": "A service reported a cost, sir, so I've switched it off.",
    "AI_SUBSCRIPTION_LIMIT": "The Claude subscription allowance for scripts is used up for now, sir.",
    "CONFIRMATION_REJECTED": "Cancelled, sir.",
    "CONFIRMATION_EXPIRED": "No answer came in time, sir, so I've cancelled it.",
    "PERMISSION_DENIED": "I'm not permitted to do that, sir.",
    "CONFIRMATION_REQUIRED": "That needs your approval first, sir.",
    "HW_CAPABILITY_UNAVAILABLE": "That glasses feature hasn't been verified yet, sir.",
    "HW_NOT_CONNECTED": "The glasses aren't connected, sir. Check they're on and paired.",
    "HW_CAPTURE_FAILED": "The photo didn't come through, sir. Shall we try again?",
    "NET_CONNECTION_LOST": "The connection to the PC dropped, sir. Reconnecting.",
    "DESKTOP_APP_UNKNOWN": "I couldn't find an app called {spoken}, sir.",
    "DESKTOP_NO_WINDOW": "I couldn't find that window, sir.",
    "DESKTOP_NO_FILE": "Which file, sir? Say its number from the list.",
    "DESKTOP_FILE_MISSING": "That file is no longer there, sir.",
    "DESKTOP_OUT_OF_BOUNDS": "That point is outside every screen, sir.",
    "DESKTOP_BAD_MEDIA_KEY": "I don't know that media key, sir.",
    "DESKTOP_NO_MONITORS": "I can't see any screens connected, sir.",
    "DESKTOP_NO_SUCH_MONITOR": "There's no screen {index}, sir. {count} are connected.",
    "DISPLAY_BAD_URL": "That doesn't look like a web address I can open, sir.",
    "IMG_INVALID": "I couldn't read that image, sir.",
    "MEMORY_NOT_FOUND": "That memory no longer exists, sir. Refresh the page.",
    "TRANSFER_BAD_NAME": "That file name won't do, sir. Please rename it.",
    "PAIRING_FAILED": "Pairing failed, sir. Create a new code on the PC and try again.",
    "AUTH_FAILED": "Authentication failed, sir. The phone needs pairing again.",
    "INTERNAL": "Something went wrong inside the PC agent, sir.",
}
_PROTO = "The app and the PC disagree on the message format, sir. One of them needs updating."

_SERIOUS = re.compile(
    r"\b(hospital|doctor|ambulance|emergency|urgent|pain|bleed\w*|chest|heart attack|stroke|seizure|allerg\w*|"
    r"overdose|poison\w*|injur\w*|accident|unconscious|suicid\w*|self[- ]harm|died|dead|death|funeral|cancer|"
    r"diagnos\w*|panic attack|abuse\w*|police|fire|help me)\b|"
    r"בית חולים|רופא|אמבולנס|מד\"א|חירום|דחוף|כאב|כואב|דימום|מדמם|התקף|שבץ|אלרגי|הרעלה|פציע|פצוע|תאונה|"
    r"מחוסר הכרה|התאבד|לפגוע בעצמי|נפטר|מת |מוות|הלוויה|שבעה|סרטן|אבחנה|משטרה|שריפה|הצילו",
    re.IGNORECASE)


def is_serious(text: str) -> bool:
    """Medical, safety, grief or urgent topics: no humour at all."""
    return bool(_SERIOUS.search(text or ""))


def is_english(lang: str | None) -> bool:
    return not (lang or ENGLISH).lower().startswith("he")


class Persona:
    def __init__(self, lang: str = ENGLISH, serious: bool = False, wit_rate: float = 0.34,
                 rng: random.Random | None = None):
        self.lang = lang or ENGLISH
        self.serious = serious
        self.wit_rate = wit_rate
        self.rng = rng or random.Random()
        self._last: dict[str, str] = {}

    @property
    def english(self) -> bool:
        return is_english(self.lang)

    def say(self, key: str, **slots: Any) -> str:
        entry = PHRASES[key]
        if not self.english:
            return _fill(entry["he"], slots)
        plain, wit = entry["en"], entry.get("wit", [])
        last = self._last.get(key)
        use_wit = bool(wit) and not self.serious and last not in wit and self.rng.random() < self.wit_rate
        options = [v for v in (wit if use_wit else plain) if v != last] or (wit if use_wit else plain)
        choice = self.rng.choice(options)
        self._last[key] = choice
        return _fill(choice, slots)

    def error(self, exc) -> str:
        """User-facing text for a JarvisError in this persona's language."""
        if not self.english:
            return exc.message_he or exc.message
        if getattr(exc, "message_en", ""):
            return exc.message_en
        if exc.code.startswith("PROTO_"):
            return _PROTO
        template = ERRORS_EN.get(exc.code)
        if template is None:
            return PHRASES["error.generic"]["en"][0]
        try:
            return template.format(**(exc.details or {}))
        except (KeyError, IndexError):
            return re.sub(r"\s*\{[^}]+\}", "", template).replace(" ,", ",").replace("  ", " ")

    def where(self, screen: int | None) -> tuple[str, str]:
        """("screen 2", "מסך 2") or the main screen."""
        if screen:
            return f"screen {screen}", f"מסך {screen}"
        return "the main screen", "המסך הראשי"


class _Default(dict):
    def __missing__(self, key: str) -> str:
        return ""


def _fill(template: str, slots: dict[str, Any]) -> str:
    return template.format_map(_Default({k: ("" if v is None else v) for k, v in slots.items()}))


def stock_phrases() -> list[str]:
    """English variants without slots: safe to pre-synthesise and cache on disk."""
    out = []
    for entry in PHRASES.values():
        for v in entry["en"] + entry.get("wit", []):
            if "{" not in v:
                out.append(v)
    out += [v for v in ERRORS_EN.values() if "{" not in v] + [_PROTO]
    return out


_STOCK_SENTENCES: set[str] | None = None


def is_stock(sentence: str) -> bool:
    global _STOCK_SENTENCES
    if _STOCK_SENTENCES is None:
        _STOCK_SENTENCES = {s for p in stock_phrases() for s in split_sentences(p)}
    return sentence in _STOCK_SENTENCES
