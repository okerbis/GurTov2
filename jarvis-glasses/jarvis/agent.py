"""The JARVIS orchestrator: turns utterances, photos and UI commands into actions.

Message flow (see ARCHITECTURE.md):
  phone → utterance text → intent → (needs photo? → capture_request → phone sends image)
                                   → (risky? → confirm_request → phone/PC answers) → action → reply
Every reply has a Hebrew ``speech`` field that the phone speaks through the glasses.
"""

from __future__ import annotations

import base64
import logging
import re
import time
from collections import deque
from dataclasses import dataclass, field
from typing import Any, Awaitable, Callable

from .ai import AIRouter, ChatMessage, ChatRequest
from .desktop import DesktopController
from .errors import JarvisError
from .intents import Intent, parse
from .glasses.validation import apply_report, save_report, summary_he, validate_report
from .memory import MemoryStore
from .security import ConfirmationGate
from .vision import Garment, ImagePipeline, decode_image, encode_jpeg
from .vision.pipeline import garment_from_image

log = logging.getLogger(__name__)

CHAT_SYSTEM_HE = (
    "אתה ג'רוויס, עוזר אישי קולי בעברית שמדבר דרך משקפיים חכמים. ענה בקצרה (עד שני משפטים), "
    "בעברית טבעית, בלי רשימות ובלי סימני Markdown. אם אינך יודע – אמור זאת."
)

# Sprint 4 persona, used when the phone asks for English replies ("reply_lang": "en-GB", the app default).
CHAT_SYSTEM_EN_GB = (
    "You are JARVIS, a personal assistant who speaks through the user's phone and smart glasses. "
    "Always reply in British English (British spelling and idiom), whatever language the user writes or speaks; "
    "the user often speaks Hebrew. Address the user as \"sir\" or \"Mr. Kerbis\". "
    "Personality: intelligent, witty, playful and slightly cheeky; confident, but never dishonest. "
    "Keep replies short: two or three sentences, no lists and no Markdown, because they are read aloud. "
    "You cannot carry out actions from this conversation. Never say that something was done, sent, saved or "
    "changed unless the system has confirmed it; offer to do it instead. If you do not know, say so plainly."
)
CHAT_SERIOUS_EN_GB = (
    " The user's message concerns health, safety, grief or another sensitive or urgent matter: no humour, "
    "teasing or flippancy at all. Be calm, clear and kind. If someone may be in danger, tell them to contact "
    "emergency services now (in Israel: 101 for an ambulance, 100 for the police)."
)
_SERIOUS = re.compile(
    r"\b(hospital|doctor|ambulance|emergency|urgent|pain|bleed\w*|chest|heart attack|stroke|seizure|allerg\w*|"
    r"overdose|poison\w*|injur\w*|accident|unconscious|suicid\w*|self[- ]harm|died|dead|death|funeral|cancer|"
    r"diagnos\w*|panic attack|abuse\w*|police)\b|"
    r"בית חולים|רופא|אמבולנס|מד\"א|חירום|דחוף|כאב|כואב|דימום|מדמם|התקף|שבץ|אלרגי|הרעלה|פציע|פצוע|תאונה|"
    r"מחוסר הכרה|התאבד|לפגוע בעצמי|נפטר|מת |מוות|הלוויה|שבעה|סרטן|אבחנה|משטרה|שריפה",
    re.IGNORECASE)


def is_serious(text: str) -> bool:
    """Medical, safety, grief or urgent topics: the persona drops its humour for these."""
    return bool(_SERIOUS.search(text or ""))


def chat_system(text: str, reply_lang: str) -> str:
    if reply_lang.lower().startswith("en"):
        return CHAT_SYSTEM_EN_GB + (CHAT_SERIOUS_EN_GB if is_serious(text) else "")
    return CHAT_SYSTEM_HE


NEEDS_PHOTO = {"color.identify", "vision.describe", "color.compare", "color.match", "outfit.save",
               "glasses.capture"}
MEDIA_INTENTS = {"media.play_pause": "play_pause", "media.next": "next", "media.previous": "previous",
                 "media.volume_up": "volume_up", "media.volume_down": "volume_down", "media.mute": "mute"}

Send = Callable[[dict[str, Any]], Awaitable[None]]


@dataclass
class Session:
    device_id: str
    send: Send
    last_image: bytes | None = None
    last_image_at: float = 0.0
    garments: list[Garment] = field(default_factory=list)
    history: deque = field(default_factory=lambda: deque(maxlen=8))
    glasses: dict[str, Any] = field(default_factory=dict)


def reply(text: str, data: dict | None = None, **extra) -> dict[str, Any]:
    return {"type": "reply", "speech": text, "data": data or {}, **extra}


class Agent:
    def __init__(self, router: AIRouter | None, memory: MemoryStore, pipeline: ImagePipeline,
                 desktop: DesktopController, gate: ConfirmationGate, monitor_aliases: dict[str, int] | None = None):
        self.router = router
        self.memory = memory
        self.pipeline = pipeline
        self.desktop = desktop
        self.gate = gate
        self.monitor_aliases = monitor_aliases or {}
        self.sessions: dict[str, Session] = {}

    def session(self, device_id: str, send: Send) -> Session:
        s = self.sessions.get(device_id)
        if s is None:
            s = Session(device_id, send)
            self.sessions[device_id] = s
        else:
            s.send = send  # reconnect: keep state, rebind the transport
        return s

    async def _guard(self, s: Session, action: str, summary_he: str, params: dict | None = None) -> None:
        await self.gate.authorize(action, summary_he, params or {}, s.device_id, s.send)

    # -- entry points ---------------------------------------------------------------------------------
    async def handle(self, s: Session, msg: dict[str, Any]) -> dict[str, Any] | None:
        kind = msg.get("type")
        try:
            if kind == "utterance":
                return await self.utterance(s, str(msg.get("text", "")), str(msg.get("reply_lang") or ""))
            if kind == "image":
                data = base64.b64decode(msg.get("jpeg_b64", ""), validate=True)
                return await self.image(s, data, msg.get("purpose", "identify"), msg.get("question"),
                                        msg.get("label"), msg.get("screen"))
            if kind == "command":
                return await self.command(s, str(msg.get("name", "")), msg.get("args") or {})
            if kind == "glasses_status":
                s.glasses = {k: msg.get(k) for k in ("family", "name", "connected", "battery", "capabilities")}
                return None
            if kind == "glasses_event":
                return await self.glasses_event(s, msg)
            raise JarvisError(code="PROTO_UNKNOWN_TYPE", message=f"Unknown message type {kind!r}",
                              message_he="הודעה לא מוכרת.", action="Update the app.")
        except JarvisError as exc:
            return {"type": "error", "error": exc.to_dict(), "speech": exc.message_he}
        except (ValueError, TypeError) as exc:
            err = JarvisError(code="PROTO_BAD_MESSAGE", message=str(exc)[:200], message_he="ההודעה לא תקינה.",
                              action="Update the app.")
            return {"type": "error", "error": err.to_dict(), "speech": err.message_he}

    async def utterance(self, s: Session, text: str, reply_lang: str = "") -> dict[str, Any]:
        intent = parse(text, self.monitor_aliases)
        log.info("intent %s", intent.name)
        if intent.name in NEEDS_PHOTO:
            return {"type": "capture_request", "purpose": intent.name, "question": text if intent.name ==
                    "vision.describe" else None, "label": intent.slots.get("label"),
                    "speech": "מצלם."}
        return await self.run_intent(s, intent, reply_lang)

    async def glasses_event(self, s: Session, msg: dict[str, Any]) -> dict[str, Any] | None:
        # The physical AI button means "listen now"; the phone opens the microphone itself.
        if msg.get("kind") == "photo_button":
            return {"type": "capture_request", "purpose": "glasses.capture", "speech": ""}
        return None

    async def run_intent(self, s: Session, intent: Intent, reply_lang: str = "") -> dict[str, Any]:
        n, slots = intent.name, intent.slots
        if n == "confirm.yes" or n == "confirm.no":
            ok = self.gate.resolve_latest(n == "confirm.yes", s.device_id)
            return reply("" if ok else "אין פעולה שמחכה לאישור.", {"resolved": ok}, silent=ok)
        if n == "memory.remember":
            item_id = self.memory.remember(slots["text"], source=s.device_id)
            return reply("אזכור.", {"id": item_id})
        if n == "memory.recall":
            hits = self.memory.recall(slots.get("text") or intent.text, limit=3)
            if not hits:
                return reply("לא מצאתי את זה בזיכרון.", {"hits": []})
            return reply(hits[0].text, {"hits": [h.to_dict() for h in hits]})
        if n == "memory.forget":
            hits = self.memory.recall(slots.get("text", ""), limit=1)
            if not hits:
                return reply("לא מצאתי מה לשכוח.")
            await self._guard(s, "memory.forget", f"למחוק מהזיכרון: \"{hits[0].text[:60]}\"?", {"id": hits[0].id})
            self.memory.forget(hits[0].id)
            return reply("מחקתי.", {"id": hits[0].id})
        if n == "desktop.open_app":
            match = self.desktop.resolve_app(slots["app"])
            await self._guard(s, "desktop.open_app", f"לפתוח את {match.name} במחשב?", {"target": match.target})
            res = self.desktop.open_app(slots["app"])
            return reply(res["speech_he"], res)
        if n == "desktop.find_file":
            res = self.desktop.find_files(slots["query"])
            return reply(res["speech_he"], res)
        if n == "desktop.screenshot":
            return await self.screenshot_reply(s, analyze="על המסך" in intent.text or "screen" in intent.text)
        if n == "display.show":
            return await self.show_last_image(s, slots.get("screen"), slots.get("screen_alias", ""))
        if n == "window.move":
            target = slots.get("screen")
            await self._guard(s, "window.move", f"להעביר את החלון הפעיל למסך {target or 'הראשי'}?",
                              {"screen": target})
            res = self.desktop.move_window(target, alias=slots.get("screen_alias", ""))
            return reply(res["speech_he"], res)
        if n in MEDIA_INTENTS:
            res = self.desktop.media(MEDIA_INTENTS[n])
            return reply(res["speech_he"], res)
        if n == "system.status":
            return reply(self.status_speech(s), self.status(s))
        return await self.chat(s, intent.text, reply_lang)

    async def chat(self, s: Session, text: str, reply_lang: str = "") -> dict[str, Any]:
        if self.router is None:
            return reply("I have no language model configured on the PC, sir." if reply_lang.startswith("en")
                         else "אין מודל שפה מוגדר במחשב.")
        s.history.append(ChatMessage("user", text))
        req = ChatRequest(task="chat", system=chat_system(text, reply_lang), messages=list(s.history), max_tokens=300)
        res = await self.router.generate(req)
        s.history.append(ChatMessage("assistant", res.text))
        return reply(res.text, {"provider": res.provider, "model": res.model})

    # -- images -----------------------------------------------------------------------------------------
    async def image(self, s: Session, jpeg: bytes, purpose: str, question: str | None = None,
                    label: str | None = None, screen: int | None = None) -> dict[str, Any]:
        decode_image(jpeg)  # validates; raises IMG_INVALID
        s.last_image, s.last_image_at = jpeg, time.time()
        if purpose in ("identify", "color.identify"):
            res = self.pipeline.colors(jpeg).to_dict()
            return reply(res["speech_he"], res)
        if purpose in ("describe", "vision.describe"):
            res = await self.pipeline.describe(jpeg, question)
            return reply(res["speech_he"], res)
        if purpose in ("compare", "color.compare"):
            res = self.pipeline.compare_in_one_photo(jpeg)
            return reply(res["speech_he"], res)
        if purpose in ("save", "outfit.save"):
            garment = garment_from_image(decode_image(jpeg), label or f"פריט {len(s.garments) + 1}")
            s.garments.append(garment)
            self.memory.add_image(jpeg, f"{garment.label_he} {garment.name.he}",
                                  {"colors_he": [garment.name.he], "label": garment.label_he}, source=s.device_id)
            return reply(f"שמרתי: {garment.label_he}, {garment.name.he}.", {"garments": len(s.garments)})
        if purpose in ("match", "color.match"):
            current = garment_from_image(decode_image(jpeg), label or "הפריט הנוכחי")
            if not s.garments:
                return reply(f"זה {current.name.he}. כדי לבדוק התאמה, קודם תגיד 'שמור את החולצה' על פריט אחר.")
            res = self.pipeline.match_garments([*s.garments[-2:], current])
            return reply(res["speech_he"], res)
        if purpose in ("capture", "glasses.capture"):
            colors = self.pipeline.colors(jpeg)
            item_id = self.memory.add_image(jpeg, "תמונה מהמשקפיים",
                                            {"colors_he": [c["name_he"] for c in colors.dominant[:3]]},
                                            source=s.device_id)
            return reply("צילמתי ושמרתי.", {"id": item_id})
        if purpose == "show":
            return await self.show_last_image(s, screen, "")
        raise JarvisError(code="PROTO_BAD_PURPOSE", message=f"Unknown image purpose {purpose!r}",
                          message_he="לא הבנתי מה לעשות עם התמונה.", action="Update the app.")

    async def show_last_image(self, s: Session, screen: int | None, alias: str) -> dict[str, Any]:
        if not s.last_image:
            return {"type": "capture_request", "purpose": "show", "screen": screen, "speech": "מצלם."}
        await self._guard(s, "display.show", f"להציג את התמונה האחרונה על מסך {screen or 'הראשי'}?",
                          {"screen": screen})
        jpeg = encode_jpeg(decode_image(s.last_image))
        res = await self.desktop.show_image(screen, jpeg, alias=alias)
        return reply(res["speech_he"], res)

    async def screenshot_reply(self, s: Session, analyze: bool, screen: int | None = None) -> dict[str, Any]:
        png, meta = self.desktop.screenshot(screen)
        jpeg = encode_jpeg(decode_image(png), quality=70)
        data = {**meta, "preview_jpeg_b64": base64.b64encode(jpeg).decode()}
        if analyze and self.router is not None:
            res = await self.pipeline.describe(jpeg, "מה מוצג על מסך המחשב? תאר בקצרה.")
            if res.get("ai", {}).get("available"):
                return reply(res["ai"]["text"], data)
        return reply(meta["speech_he"], data)

    # -- structured commands from the app UI -------------------------------------------------------------
    async def command(self, s: Session, name: str, args: dict[str, Any]) -> dict[str, Any]:
        if name == "confirm":
            ok = self.gate.resolve(str(args.get("confirmation_id")), bool(args.get("approved")), s.device_id)
            return reply("", {"resolved": ok}, silent=True)
        if name == "desktop.list_monitors":
            res = self.desktop.monitors()
            return reply(res["speech_he"], res)
        if name == "desktop.list_windows":
            res = self.desktop.list_windows()
            return reply(res["speech_he"], res)
        if name == "desktop.open_file":
            target = args.get("path") or f"#{args.get('index')}"
            await self._guard(s, "desktop.open_file", f"לפתוח את הקובץ {target}?", {"path": target})
            res = self.desktop.open_file(args.get("path"), args.get("index"))
            return reply(res["speech_he"], res)
        if name == "desktop.input":
            text = args.get("text")
            keys = args.get("keys")
            summary = f"להקליד במחשב: \"{text[:40]}\"?" if text else f"ללחוץ {'+'.join(keys or [])}?"
            await self._guard(s, "desktop.input", summary, {"len": len(text or "")})
            res = self.desktop.type_text(text) if text else self.desktop.hotkey(list(keys or []))
            return reply(res["speech_he"], res)
        if name == "desktop.click":
            await self._guard(s, "desktop.input", f"ללחוץ בעכבר בנקודה {args.get('x')},{args.get('y')}?", args)
            res = self.desktop.click(int(args["x"]), int(args["y"]), args.get("button", "left"))
            return reply(res["speech_he"], res)
        if name == "window.move":
            await self._guard(s, "window.move", f"להעביר חלון למסך {args.get('screen')}?", args)
            res = self.desktop.move_window(args.get("screen"), args.get("handle"), args.get("title", ""),
                                           bool(args.get("maximize", True)))
            return reply(res["speech_he"], res)
        if name == "window.close":
            w = self.desktop._window(args.get("handle"), args.get("title", ""))
            await self._guard(s, "window.close", f"לסגור את החלון \"{w.title[:40]}\"? שינויים שלא נשמרו עלולים ללכת לאיבוד.",
                              {"handle": w.handle})
            res = self.desktop.close_window(w.handle)
            return reply(res["speech_he"], res)
        if name == "media.key":
            res = self.desktop.media(str(args.get("key")))
            return reply(res["speech_he"], res)
        if name == "desktop.screenshot":
            return await self.screenshot_reply(s, bool(args.get("analyze")), args.get("screen"))
        if name == "display.presentation":
            images = list(args.get("images_b64") or [])
            await self._guard(s, "display.presentation", f"להציג מצגת של {len(images)} תמונות על מסך "
                              f"{args.get('screen') or 'הראשי'}?", {"count": len(images)})
            res = await self.desktop.show_on_screen(args.get("screen"), {"kind": "slides", "images_b64": images})
            return reply(res["speech_he"], res)
        if name == "display.url":
            url = str(args.get("url", ""))
            if not url.startswith(("https://", "http://")):
                raise JarvisError(code="DISPLAY_BAD_URL", message="Only http(s) URLs can be shown",
                                  message_he="כתובת לא תקינה.", action="Use an https:// link.")
            await self._guard(s, "display.show", f"לפתוח את {url[:60]} על מסך {args.get('screen') or 'הראשי'}?",
                              {"url": url})
            res = await self.desktop.show_on_screen(args.get("screen"), {"kind": "url", "url": url})
            return reply(res["speech_he"], res)
        if name == "transfer.receive":
            return await self.receive_file(s, args)
        if name == "memory.list":  # read-only listing for the phone's Memory Vault page; never spoken
            limit = max(1, min(int(args.get("limit") or 50), 200))
            items = [{"id": i.id, "kind": i.kind, "text": i.text, "created": i.created_at}
                     for i in self.memory.recent(limit=limit)]
            return reply("", {"items": items, "total": sum(self.memory.stats().values())}, silent=True)
        if name == "memory.forget":  # by id, from the Memory Vault page; always confirmed (DESTRUCTIVE)
            item = self.memory.get(int(args.get("id", 0)))
            if item is None:
                raise JarvisError(code="MEMORY_NOT_FOUND", message="No such memory item",
                                  message_he="הפריט לא נמצא בזיכרון.", action="Refresh the Memory page.")
            await self._guard(s, "memory.forget", f"למחוק מהזיכרון: \"{item.text[:60]}\"?", {"id": item.id})
            self.memory.forget(item.id)
            return reply("מחקתי.", {"id": item.id})
        if name == "memory.purge":
            await self._guard(s, "memory.purge", "למחוק לצמיתות את כל מה שסומן למחיקה בזיכרון?")
            return reply(f"נמחקו לצמיתות {self.memory.purge()} פריטים.")
        if name == "system.status":
            return reply(self.status_speech(s), self.status(s))
        if name == "hardware.report":
            report = validate_report(args.get("report") or {})
            path = save_report(report, self.memory.db_path.parent / "hardware_reports")
            caps = {k: c.evidence.value for k, c in apply_report(report).items()}
            s.glasses["capabilities"] = caps
            return reply(summary_he(report), {"path": str(path), "capabilities": caps})
        if name == "wireless_display":
            res = self.desktop.wireless_display()
            return reply(res["speech_he"], res)
        if name == "utterance":
            return await self.utterance(s, str(args.get("text", "")))
        raise JarvisError(code="PROTO_UNKNOWN_COMMAND", message=f"Unknown command {name!r}",
                          message_he="פקודה לא מוכרת.", action="Update the app.")

    async def receive_file(self, s: Session, args: dict[str, Any]) -> dict[str, Any]:
        from pathlib import Path

        name = Path(str(args.get("filename", "file.bin"))).name  # strip any directories
        if not name or name in (".", ".."):
            raise JarvisError(code="TRANSFER_BAD_NAME", message="bad filename", message_he="שם קובץ לא תקין.",
                              action="Rename the file.")
        data = base64.b64decode(args.get("data_b64", ""), validate=True)
        await self._guard(s, "transfer.receive", f"לשמור את {name} ({len(data) // 1024} KB) בתיקיית ההורדות?",
                          {"filename": name, "size": len(data)})
        dest_dir = Path.home() / "Downloads" / "Jarvis"
        dest_dir.mkdir(parents=True, exist_ok=True)
        dest = dest_dir / name
        i = 1
        while dest.exists():
            dest = dest_dir / f"{Path(name).stem} ({i}){Path(name).suffix}"
            i += 1
        dest.write_bytes(data)
        return reply(f"שמרתי את {dest.name} בהורדות.", {"path": str(dest)})

    # -- status -----------------------------------------------------------------------------------------
    def status(self, s: Session | None = None) -> dict[str, Any]:
        return {
            "ai": self.router.status() if self.router else None,
            "memory": self.memory.stats(),
            "glasses": s.glasses if s else {},
            "pending_confirmations": len(self.gate.pending),
            "devices_online": len(self.sessions),
        }

    def status_speech(self, s: Session) -> str:
        g = s.glasses or {}
        glasses = ("המשקפיים מחוברים" + (f", סוללה {g['battery']} אחוז" if g.get("battery") is not None else "")
                   if g.get("connected") else "המשקפיים לא מחוברים")
        ai_ok = bool(self.router and any(p["enabled"] for p in self.router.status()["providers"].values()))
        return f"המחשב מחובר. {glasses}. {'יש מודל שפה זמין' if ai_ok else 'אין מודל שפה מוגדר'}."
