"""Static tool catalogue. Handler names are private constants, never wire or model input.

Only tools explicitly marked plannable expose typed arguments to a model. The voice
and UI adapters for a tool can have different contracts (e.g. forget by phrase vs ID).
"""
from __future__ import annotations

import re
from dataclasses import dataclass
from types import MappingProxyType

from .security import ACTION_RISK, Risk


@dataclass(frozen=True)
class ToolSpec:
    name: str
    action: str
    summary: str
    patterns: tuple[re.Pattern, ...] = ()
    voice: str = ""
    command: str = ""
    photo: bool = False
    plannable: bool = False
    schema: tuple[tuple[str, type], ...] = ()
    resolvable: bool = False
    deferred: bool = False
    request_key: bool = False

    @property
    def risk(self) -> Risk:
        return ACTION_RISK[self.action]

    def validate(self, args: object) -> dict | None:
        """The strict model/deferred schema. No implicit casts or extra keys."""
        if not isinstance(args, dict) or args.keys() != dict(self.schema).keys():
            return None
        result = {}
        for key, kind in self.schema:
            value = args[key]
            if type(value) is not kind:
                return None
            if kind is int and not 1 <= value <= 8:
                return None
            if kind is str:
                if not value.strip() or len(value) > 200 or not value.isprintable():
                    return None
                value = value.strip()
            result[key] = value
        return result

    def describe(self) -> str:
        args = ", ".join(k + (": integer 1-8" if t is int else ": string") for k, t in self.schema)
        return f"{self.name} {{{args}}} ({self.summary})"


def _rx(*alternatives: str) -> re.Pattern:
    return re.compile(r"^(?:" + "|".join(alternatives) + r")", re.IGNORECASE)


_SPECS = (
    ToolSpec("memory.remember", "memory.remember", "Save a fact",
        patterns=(
            _rx(r"(?:ת?זכור|תרשום|רשום|remember|make a note(?: that)?|note that)(?: ש| that)?\s*(?P<text>.+)"),
        ),
        voice="_voice_memory_remember",
        plannable=True,
        schema=(("text", str),)),
    ToolSpec("memory.forget", "memory.forget", "Memory forget",
        patterns=(
            _rx(r"(?:ת?שכח|מחק מהזיכרון|forget)\s*(?:את\s*)?(?P<text>.+)"),
        ),
        voice="_voice_memory_forget",
        command="_command_memory_forget"),
    ToolSpec("memory.recall", "memory.recall", "Recall a stored fact",
        patterns=(
            _rx(r"(?:מה (?:אתה )?(?:זוכר|זכרת)|what do you remember|איפה שמתי|where did i (?:put|leave)|"
                          r"what did i tell you|do you remember|where are my|recall)\s*(?:על|לגבי|about|את)?\s*"
                          r"(?P<text>.*)"),
        ),
        voice="_voice_memory_recall",
        plannable=True,
        schema=(("text", str),)),
    ToolSpec("color.compare", "vision.analyze", "Color compare",
        patterns=(
            _rx(r"(?:תשווה|השווה|compare)(?P<text>(?: .*\b(?:ה?פריטים|ה?צבעים|ה?בגדים|אלה|אלו|"
                r"these|items|colou?rs|garments|shirts))?)$"),
        ),
        photo=True),
    ToolSpec("color.match", "vision.analyze", "Color match",
        patterns=(
            _rx(r"(?:זה |האם זה |האם הם |הם )?(?:מתאים|מתאימים|תואם|תואמים|does (?:this|it) match|"
                        r"do these match|match)\b(?P<text>.*)"),
        ),
        photo=True),
    ToolSpec("outfit.save", "vision.analyze", "Outfit save",
        patterns=(
            _rx(r"(?:ת?שמור|save)\s+(?:את\s+)?(?:the |my |ה)?"
                r"(?P<label>(?:פריט|בגד|חולצה|מכנסיים|נעליים|מעיל|ז׳קט|ז'קט|שמלה|סוודר|כובע|חצאית|"
                r"item|garment|shirt|trousers|shoes|outfit|jacket|dress|sweater|hat|skirt)\b.*)"),
        ),
        photo=True),
    ToolSpec("color.identify", "vision.analyze", "Color identify",
        patterns=(
            _rx(r"(?:מה|איזה|באיזה) (?:ה)?צבע|what colou?r|which colou?r|colou?r\b"),
        ),
        photo=True),
    ToolSpec("vision.describe", "vision.analyze", "Vision describe",
        patterns=(
            _rx(r"(?:מה (?:אני רואה|זה|יש פה|יש כאן|מולי)|what(?:'s| is) (?:this|that)|what do you see)(?: (?:מולי|פה|כאן|לפני|in front of me))?$|"
            r"(?:ת?תאר|ת?קרא|describe|read)(?: (?:לי )?(?:את )?(?:מה שיש מולי|מה כתוב|ה?שלט|ה?טקסט|ה?תמונה|זה|ה?מסמך|this|that|(?:the )?(?:sign|text|image|picture|document|scene)))?$"),
        ),
        photo=True),
    ToolSpec("desktop.screenshot", "desktop.screenshot", "Capture the PC screen locally",
        patterns=(
            _rx(r"צילום מסך|ת?צלם (?:את )?המסך|screenshot|מה (?:יש )?על המסך|take a screenshot|"
                               r"grab the screen|what(?:'?s| is) on (?:my |the )?(?:pc |computer )?screen"),
        ),
        voice="_voice_desktop_screenshot",
        command="_command_desktop_screenshot",
        plannable=True),
    ToolSpec("glasses.capture", "vision.analyze", "Glasses capture",
        patterns=(
            _rx(r"(?:ת?צלם(?: (?:לי )?(?:תמונה|אותי|את זה))?|take a (?:photo|picture)|capture(?: a photo)?)$"),
        ),
        photo=True),
    ToolSpec("display.show", "display.show", "Display show",
        patterns=(
            _rx(r"(?:הצג|תציג|הראה|תראה|show)\s+(?=(?:את )?(?:ה?תמונה|על |ב?מסך|למסך|[בל]?טלוויזיה|[בל]?מקרן|(?:the )?(?:image|photo|picture)|on |screen|monitor|tv|projector))(?P<target>.*)"),
        ),
        voice="_voice_display_show"),
    ToolSpec("window.move", "window.move", "Move active window to monitor number",
        patterns=(
            _rx(r"(?:העבר|תעביר|move|put)(?: את)?(?: ה)?(?: the| this| that)?\s*(?:חלון|window)\s*"
                        r"(?P<target>.*)"),
            _rx(r"(?:העבר|תעביר|move|put|send)\s+(?:it|this|that|אותו|אותה)\s+(?P<target>.+)"),
        ),
        voice="_voice_window_move",
        command="_command_window_move",
        plannable=True,
        schema=(("screen", int),),
        resolvable=True),
    ToolSpec("desktop.find_file", "desktop.find_file", "Search personal files by name",
        patterns=(
            _rx(r"(?:חפש|תחפש|מצא|תמצא|find|search(?: for)?|look for)\s+(?:לי\s+)?(?:את\s+)?(?:ה)?"
                              r"(?:my |the |a )?(?:קובץ|קבצים|file|files|document)\s*(?:called |named )?"
                              r"(?P<query>.+)"),
        ),
        voice="_voice_desktop_find_file",
        plannable=True,
        schema=(("query", str),),
        resolvable=True),
    ToolSpec("desktop.open_app", "desktop.open_app", "Launch an installed application",
        patterns=(
            _rx(r"(?:פתח|תפתח|הפעל|תפעיל|open|launch|start)\s+(?:את\s+)?(?P<app>.+)"),
        ),
        voice="_voice_desktop_open_app",
        plannable=True,
        schema=(("app", str),),
        resolvable=True,
        deferred=True),
    ToolSpec("media.play_pause", "media.key", "Toggle playback",
        patterns=(
            _rx(r"(?:נגן|תנגן|עצור|תעצור|הפסק|המשך|play|pause|resume|stop)(?: (?:את )?(?:ה?(?:מוזיקה|מוסיקה|שיר|ניגון)|(?:the )?(?:music|song|track|playback)))?$"),
        ),
        voice="_voice_media_play_pause",
        plannable=True,
        resolvable=True),
    ToolSpec("media.next", "media.key", "Skip forward one track",
        patterns=(
            _rx(r"(?:הבא|השיר הבא|next|skip)(?: (?:song|track))?$"),
        ),
        voice="_voice_media_play_pause",
        plannable=True,
        resolvable=True),
    ToolSpec("media.previous", "media.key", "Previous track",
        patterns=(
            _rx(r"(?:הקודם|השיר הקודם|previous|back)(?: (?:song|track))?$"),
        ),
        voice="_voice_media_play_pause",
        plannable=True,
        resolvable=True),
    ToolSpec("media.volume_up", "media.key", "Media volume up",
        patterns=(
            _rx(r"(?:הגבר|תגביר|volume up|louder|turn (?:it |the volume )?up)(?: (?:את )?(?:ה?(?:קול|ווליום|מוזיקה|סאונד)|(?:the )?(?:music|sound|volume)))?$"),
        ),
        voice="_voice_media_play_pause",
        plannable=True,
        resolvable=True),
    ToolSpec("media.volume_down", "media.key", "Media volume down",
        patterns=(
            _rx(r"(?:הנמך|תנמיך|volume down|quieter|turn (?:it |the volume )?down)(?: (?:את )?(?:ה?(?:קול|ווליום|מוזיקה|סאונד)|(?:the )?(?:music|sound|volume)))?$"),
        ),
        voice="_voice_media_play_pause",
        plannable=True,
        resolvable=True),
    ToolSpec("media.mute", "media.key", "Toggle mute",
        patterns=(
            _rx(r"(?:השתק|תשתיק|mute)(?: (?:את )?(?:ה?(?:קול|ווליום|מוזיקה|סאונד)|(?:the )?(?:music|sound|volume)))?$"),
        ),
        voice="_voice_media_play_pause",
        plannable=True,
        resolvable=True),
    ToolSpec("system.time", "system.time", "Read local time",
        patterns=(
            _rx(r"(?:מה השעה|כמה השעה|what(?:'?s| is) the time|what time is it|time please)"),
        ),
        voice="_voice_system_time",
        plannable=True,
        resolvable=True,
        deferred=True),
    ToolSpec("system.date", "system.date", "Read current date",
        patterns=(
            _rx(r"(?:מה התאריך|איזה יום (?:היום|זה)|what(?:'?s| is) the date|what day is (?:it|today)|"
                        r"what(?:'?s| is) today)"),
        ),
        voice="_voice_system_time",
        plannable=True,
        resolvable=True,
        deferred=True),
    ToolSpec("system.status", "system.status", "Report system health",
        patterns=(
            _rx(r"(?:מה המצב|סטטוס|status|בדיקת מערכת|systems? check|how are (?:the )?systems)"),
        ),
        voice="_voice_system_status",
        command="_command_system_status",
        plannable=True,
        resolvable=True,
        deferred=True),
    ToolSpec("confirm.yes", "confirm", "Confirm yes",
        patterns=(
            _rx(r"(?:כן|מאשר|אישור|בטח|yes|yes please|yeah|yep|sure|ok|okay|go ahead|do it|confirm|"
                        r"approve|affirmative)$"),
        ),
        voice="_voice_confirm_yes"),
    ToolSpec("confirm.no", "confirm", "Confirm no",
        patterns=(
            _rx(r"(?:לא|בטל|ביטול|no|no thanks|nope|don ?t|never mind|cancel|reject|negative)$"),
        ),
        voice="_voice_confirm_yes"),
    ToolSpec("confirm", "confirm", "Confirm",
        command="_command_confirm"),
    ToolSpec("message.intent", "message.intent", "Message intent",
        command="_command_message_intent"),
    ToolSpec("claude.ask", "claude.ask", "Claude ask",
        command="_command_claude_ask"),
    ToolSpec("desktop.list_monitors", "desktop.list_monitors", "Desktop list monitors",
        command="_command_desktop_list_monitors"),
    ToolSpec("desktop.list_windows", "desktop.list_windows", "Desktop list windows",
        command="_command_desktop_list_windows"),
    ToolSpec("desktop.open_file", "desktop.open_file", "Desktop open file",
        command="_command_desktop_open_file"),
    ToolSpec("desktop.input", "desktop.input", "Desktop input",
        command="_command_desktop_input"),
    ToolSpec("desktop.click", "desktop.input", "Desktop click",
        command="_command_desktop_click"),
    ToolSpec("window.close", "window.close", "Window close",
        command="_command_window_close"),
    ToolSpec("media.key", "media.key", "Media key",
        command="_command_media_key"),
    ToolSpec("display.presentation", "display.presentation", "Display presentation",
        command="_command_display_presentation"),
    ToolSpec("slideshow.begin", "display.presentation", "Confirm an album slideshow",
        command="_command_slideshow_begin"),
    ToolSpec("slideshow.image", "display.approved_show", "Deliver one approved picture",
        command="_command_slideshow_image"),
    ToolSpec("slideshow.control", "display.approved_show", "Control the approved slideshow",
        command="_command_slideshow_control"),
    ToolSpec("display.url", "display.show", "Display url",
        command="_command_display_url"),
    ToolSpec("transfer.receive", "transfer.receive", "Transfer receive",
        command="_command_transfer_receive"),
    ToolSpec("memory.list", "memory.recall", "Memory list",
        command="_command_memory_list"),
    ToolSpec("memory.purge", "memory.purge", "Memory purge",
        command="_command_memory_purge"),
    ToolSpec("hardware.report", "hardware.report", "Hardware report",
        command="_command_hardware_report"),
    ToolSpec("wireless_display", "wireless_display", "Wireless display",
        command="_command_wireless_display"),
    ToolSpec("utterance", "system.route", "Utterance",
        command="_command_utterance", request_key=True),
    ToolSpec("task.schedule", "task.schedule", "Schedule one local task",
             command="_command_schedule", request_key=True),
    ToolSpec("task.list", "task.list", "List this device's tasks", command="_command_tasks"),
    ToolSpec("task.cancel", "task.cancel", "Cancel a pending task", command="_command_cancel"),
    ToolSpec("task.remind", "task.remind", "Deliver inert reminder text",
             schema=(("text", str),), deferred=True),
)
TOOLS = MappingProxyType({spec.name: spec for spec in _SPECS})
if len(TOOLS) != len(_SPECS) or any(
    t.risk is Risk.FORBIDDEN or (t.plannable and t.risk > Risk.SENSITIVE)
    or (t.resolvable and not t.plannable) or (t.deferred and t.risk > Risk.SENSITIVE)
    for t in _SPECS
):
    raise RuntimeError("Invalid capability registration")

RULES = tuple((t.name, rx) for t in _SPECS for rx in t.patterns)
NEEDS_PHOTO = frozenset(t.name for t in _SPECS if t.photo)
MEDIA_INTENTS = {t.name: t.name.split(".")[1] for t in _SPECS if t.action == "media.key" and t.voice}
PLAN_ACTIONS = {t.name: (t.action if t.risk is Risk.SENSITIVE else "", dict(t.schema))
                for t in _SPECS if t.plannable}
