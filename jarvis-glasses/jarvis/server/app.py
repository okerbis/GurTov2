"""Secure server used by the Android client.

Listeners:
* TLS (``server.port``, all interfaces): ``/api/health``, ``/api/pair``, ``/ws``,
  ``/v1/chat/completions`` (OpenAI-compatible bridge, token-protected).
* Plain HTTP on 127.0.0.1 only (``server.port + 1``): ``/viewer`` pages that
  the agent opens in a kiosk browser on a chosen monitor.

WebSocket protocol (JSON, ``v: 1``): every client message has an ``id``.
Replies carry ``in_reply_to``. Duplicate ids (resent after a reconnect) are
never executed twice: the cached reply is sent again instead.
"""

from __future__ import annotations

import asyncio
import base64
import json
import logging
import time
from collections import OrderedDict
from pathlib import Path

from aiohttp import WSMsgType, web

from .. import __version__
from ..agent import Agent, Session
from ..ai import ChatMessage, ChatRequest
from ..errors import JarvisError
from ..persona import is_english
from ..security.pairing import DeviceRegistry
from ..tasks import TaskQueue, Job
from ..voice.speech_out import SpeechService

log = logging.getLogger(__name__)

MAX_MESSAGE = 24 * 1024 * 1024
STATIC = Path(__file__).resolve().parent.parent / "static"


class ReplyCache:
    def __init__(self, size: int = 256):
        self.size = size
        self.done: OrderedDict[str, dict] = OrderedDict()
        self.in_progress: set[str] = set()

    def get(self, msg_id: str) -> dict | None:
        return self.done.get(msg_id)

    def put(self, msg_id: str, reply: dict) -> None:
        self.done[msg_id] = reply
        self.done.move_to_end(msg_id)
        while len(self.done) > self.size:
            self.done.popitem(last=False)


class Connection:
    """Binds one device's session to whichever WebSocket is currently open."""

    def __init__(self, device_id: str):
        self.device_id = device_id
        self.ws: web.WebSocketResponse | None = None
        self.outbox: list[dict] = []
        self.cache = ReplyCache()
        self.connected_at = 0.0
        self.speech_task: asyncio.Task | None = None
        self.speech_id = ""

    async def send(self, msg: dict, ephemeral: bool = False) -> None:
        msg = {"v": 1, **msg}
        ws = self.ws
        if ws is None or ws.closed:
            if ephemeral:  # e.g. speech audio: useless once the moment has passed
                return
            self.outbox.append(msg)
            del self.outbox[:-100]
            return
        try:
            await ws.send_json(msg)
        except (ConnectionError, RuntimeError):
            if not ephemeral:
                self.outbox.append(msg)

    async def send_ephemeral(self, msg: dict) -> None:
        await self.send(msg, ephemeral=True)

    def cancel_speech(self, target: str = "") -> bool:
        task = self.speech_task
        if task is None or task.done() or (target and target != self.speech_id):
            return False
        task.cancel()
        return True

    async def flush(self) -> None:
        pending, self.outbox = self.outbox, []
        for m in pending:
            await self.send(m)


class JarvisServer:
    def __init__(self, agent: Agent, registry: DeviceRegistry, fingerprint: str = "", pc_name: str = "PC",
                 speech: SpeechService | None = None):
        self.agent = agent
        self.speech = speech or SpeechService(None)
        self.registry = registry
        self.fingerprint = fingerprint
        self.pc_name = pc_name
        self.connections: dict[str, Connection] = {}
        self.viewers: dict[int, set[web.WebSocketResponse]] = {}
        self._tasks: set[asyncio.Task] = set()
        agent.desktop._push = self.push_to_viewer

    # -- apps -------------------------------------------------------------------------------------------
    def make_app(self) -> web.Application:
        app = web.Application(client_max_size=MAX_MESSAGE)
        app.router.add_get("/api/health", self.health)
        app.router.add_post("/api/pair", self.pair)
        app.router.add_get("/ws", self.ws_handler)
        app.router.add_post("/v1/chat/completions", self.openai_chat)
        app.router.add_get("/v1/models", self.openai_models)
        app.cleanup_ctx.append(self._queue_context)
        app.on_shutdown.append(self._close_all)
        return app

    async def _queue_context(self, app):
        queue = TaskQueue(self.agent.memory.db_path.parent / "tasks.sqlite3")
        self.agent.tasks = queue
        worker = asyncio.create_task(queue.worker(self._ready, self._dispatch_job))
        try:
            yield
        finally:
            worker.cancel()
            await asyncio.gather(worker, return_exceptions=True)
            self.agent.tasks = None
            queue.close()

    def _online(self, device):
        conn = self.connections.get(device)
        return (conn is not None and conn.ws is not None and not conn.ws.closed
                and device in self.agent.sessions
                and any(d.device_id == device and not d.revoked for d in self.registry.devices()))

    def _ready(self, device):
        return self._online(device) and not any(p.device_id == device for p in self.agent.gate.pending.values())

    async def _dispatch_job(self, job: Job) -> str:
        # Bind the prompt to the socket present at dispatch. Never put a stale
        # approval or a private reminder in a reconnect outbox.
        ws = self.connections[job.device].ws

        async def send(body):
            if not self._online(job.device) or self.connections[job.device].ws is not ws:
                raise ConnectionError("Task device disconnected")
            await ws.send_json({"v": 1, **body})

        active = self.agent.sessions[job.device]
        session = Session(job.device, send, reply_lang=active.reply_lang, glasses=active.glasses)
        try:
            result = await self.agent.run_job(session, job)
            state = "done"
        except JarvisError as exc:
            result = self.agent.error_reply(session, exc)
            state = "cancelled" if exc.code == "CONFIRMATION_REJECTED" else "failed"
        await send({**result, "task_id": job.id, "in_reply_to": f"task-{job.id}"})
        return state

    async def _close_all(self, app: web.Application) -> None:
        """Close client sockets on shutdown so clients reconnect promptly (code 1012 = service restart)."""
        await self.agent.slides.close()
        for conn in list(self.connections.values()):
            if conn.ws is not None and not conn.ws.closed:
                await conn.ws.close(code=1012, message=b"server restart")
        for screen in list(self.viewers.values()):
            for ws in list(screen):
                await ws.close()

    def make_viewer_app(self) -> web.Application:
        app = web.Application()
        app.router.add_get("/viewer", self.viewer_page)
        app.router.add_get("/viewer/ws", self.viewer_ws)
        return app

    # -- helpers -----------------------------------------------------------------------------------------
    def _auth(self, request: web.Request):
        header = request.headers.get("Authorization", "")
        token = header[7:] if header.startswith("Bearer ") else None
        try:
            return self.registry.authenticate(token)
        except JarvisError as exc:
            raise web.HTTPUnauthorized(text=json.dumps({"error": exc.to_dict()}), content_type="application/json")

    # -- HTTP ----------------------------------------------------------------------------------------------
    async def health(self, request: web.Request) -> web.Response:
        # Intentionally minimal: reachable without a token.
        return web.json_response({"ok": True, "service": "jarvis", "version": __version__})

    async def pair(self, request: web.Request) -> web.Response:
        try:
            body = await request.json()
            device, token = self.registry.pair(str(body.get("code", "")), str(body.get("device_name", "")),
                                               {"model": str(body.get("model", ""))[:60]})
        except JarvisError as exc:
            return web.json_response({"error": exc.to_dict()}, status=403)
        except ValueError:
            return web.json_response({"error": {"code": "PROTO_BAD_MESSAGE"}}, status=400)
        log.info("paired device %s (%s)", device.device_id, device.name)
        return web.json_response({"device_id": device.device_id, "token": token, "pc_name": self.pc_name})

    # -- WebSocket -------------------------------------------------------------------------------------------
    async def ws_handler(self, request: web.Request) -> web.WebSocketResponse:
        device = self._auth(request)
        ws = web.WebSocketResponse(heartbeat=20, max_msg_size=MAX_MESSAGE)
        await ws.prepare(request)
        conn = self.connections.setdefault(device.device_id, Connection(device.device_id))
        old = conn.ws
        conn.ws, conn.connected_at = ws, time.time()
        if old is not None and not old.closed:
            await old.close(code=4000, message=b"replaced by a newer connection")
        session = self.agent.session(device.device_id, conn.send)
        await conn.send({"type": "welcome", "device_id": device.device_id, "server_version": __version__,
                         "pc_name": self.pc_name, "features": {"speech": self.speech.features(),
                                                                    "slideshow": self.agent.slides.features()}})
        await conn.flush()
        try:
            async for msg in ws:
                if msg.type == WSMsgType.TEXT:
                    await self._on_text(conn, session, msg.data)
                elif msg.type == WSMsgType.ERROR:
                    log.warning("ws error: %s", ws.exception())
        finally:
            if conn.ws is ws:
                conn.ws = None
                conn.cancel_speech()
            await self.agent.slides.device_lost(device.device_id)
        return ws

    async def _on_text(self, conn: Connection, session: Session, raw: str) -> None:
        try:
            msg = json.loads(raw)
            if not isinstance(msg, dict):
                raise ValueError("message must be an object")
        except ValueError:
            await conn.send({"type": "error", "error": {"code": "PROTO_BAD_JSON", "message_he": "הודעה לא תקינה",
                                                        "message_en": "That message was malformed, sir."},
                             "speech": "That message was malformed, sir."})
            return
        mtype, msg_id = msg.get("type"), str(msg.get("id", ""))
        if mtype == "ping":
            await conn.send({"type": "pong", "in_reply_to": msg_id, "ts": time.time()})
            return
        if mtype == "confirm_response":  # must never wait behind the action it unblocks
            ok = self.agent.gate.resolve(str(msg.get("confirmation_id")), msg.get("approved"), conn.device_id)
            await conn.send({"type": "ack", "in_reply_to": msg_id, "resolved": ok})
            return
        if mtype == "speak":  # PC voice: one stream per device, a newer request replaces the older one
            conn.cancel_speech()
            conn.speech_id = msg_id
            conn.speech_task = asyncio.create_task(
                self.speech.speak(msg_id, str(msg.get("text", "")), conn.send_ephemeral, bool(msg.get("personal"))))
            self._tasks.add(conn.speech_task)
            conn.speech_task.add_done_callback(self._tasks.discard)
            return
        if mtype == "speak_cancel":
            conn.cancel_speech(str(msg.get("target") or ""))
            return
        if msg_id:
            cached = conn.cache.get(msg_id)
            if cached is not None:
                await conn.send(cached)
                return
            if msg_id in conn.cache.in_progress:
                return
            # Never evict an active id: resending it could execute an action twice.
            if len(conn.cache.in_progress) >= conn.cache.size:
                await conn.send({"type": "error", "in_reply_to": msg_id,
                                 "error": {"code": "SERVER_BUSY", "retryable": True,
                                           "message_he": "השרת עמוס. נסה שוב בעוד רגע.",
                                           "message_en": "Server busy. Please retry shortly."}})
                return
            conn.cache.in_progress.add(msg_id)
        task = asyncio.create_task(self._process(conn, session, msg, msg_id))
        self._tasks.add(task)
        task.add_done_callback(self._tasks.discard)

    async def _process(self, conn: Connection, session: Session, msg: dict, msg_id: str) -> None:
        try:
            try:
                result = await self.agent.handle(session, msg)
            except Exception as exc:  # last-resort guard: report, never crash the connection
                log.exception("unhandled error")
                text = ("Something went wrong inside the PC agent, sir." if is_english(session.reply_lang
                                                                                      or self.agent.reply_language)
                        else "אירעה שגיאה פנימית במחשב.")
                result = {"type": "error", "error": {"code": "INTERNAL", "message": type(exc).__name__,
                                                     "message_he": "אירעה שגיאה פנימית במחשב.", "message_en": text,
                                                     "retryable": True}, "speech": text}
            if result is None:
                result = {"type": "ack"}
            result = {"v": 1, **result, "in_reply_to": msg_id}
            if msg_id:
                conn.cache.put(msg_id, result)
            await conn.send(result)
        finally:
            # Always release the in-flight marker, even if this task is cancelled (connection teardown,
            # shutdown): otherwise the id stays pinned on the persistent per-device Connection and a later
            # resend of it after reconnect is silently dropped and never answered.
            if msg_id:
                conn.cache.in_progress.discard(msg_id)

    # -- OpenAI-compatible bridge (e.g. CyanBridge "Local Agent" endpoint) -----------------------------
    async def openai_models(self, request: web.Request) -> web.Response:
        self._auth(request)
        return web.json_response({"object": "list", "data": [{"id": "jarvis", "object": "model"}]})

    async def openai_chat(self, request: web.Request) -> web.Response:
        self._auth(request)
        body = await request.json()
        messages, images, system = [], [], ""
        for m in body.get("messages", []):
            content = m.get("content")
            if isinstance(content, list):
                texts = []
                for part in content:
                    if part.get("type") == "text":
                        texts.append(part.get("text", ""))
                    elif part.get("type") == "image_url":
                        url = (part.get("image_url") or {}).get("url", "")
                        if url.startswith("data:") and ";base64," in url:
                            images.append(base64.b64decode(url.split(",", 1)[1]))
                content = "\n".join(texts)
            if m.get("role") == "system":
                system = str(content)
            else:
                messages.append(ChatMessage(m.get("role", "user"), str(content or "")))
        if self.agent.router is None:
            return web.json_response({"error": {"message": "no router"}}, status=503)
        req = ChatRequest(task="vision" if images else "chat", messages=messages, images=images, system=system,
                          max_tokens=int(body.get("max_tokens") or 512), personal_data=True)
        try:
            res = await self.agent.router.generate(req)
        except JarvisError as exc:
            return web.json_response({"error": {"message": exc.message, "type": exc.code}}, status=503)
        return web.json_response({
            "id": f"chatcmpl-{int(time.time() * 1000)}", "object": "chat.completion", "created": int(time.time()),
            "model": res.model,
            "choices": [{"index": 0, "message": {"role": "assistant", "content": res.text}, "finish_reason": "stop"}],
            "usage": {"prompt_tokens": 0, "completion_tokens": 0, "total_tokens": 0},
        })

    # -- viewer (loopback only) ----------------------------------------------------------------------------
    @staticmethod
    def _loopback_only(request: web.Request) -> None:
        if request.remote not in ("127.0.0.1", "::1"):
            raise web.HTTPForbidden(text="viewer is local only")

    async def viewer_page(self, request: web.Request) -> web.Response:
        self._loopback_only(request)
        return web.FileResponse(STATIC / "viewer.html")

    async def viewer_ws(self, request: web.Request) -> web.WebSocketResponse:
        self._loopback_only(request)
        screen = int(request.query.get("screen", "1"))
        ws = web.WebSocketResponse(heartbeat=20, max_msg_size=MAX_MESSAGE)
        await ws.prepare(request)
        self.viewers.setdefault(screen, set()).add(ws)
        current = self.agent.desktop.display.content.get(screen)
        if current:
            await ws.send_json(current)
        try:
            async for _ in ws:
                pass
        finally:
            self.viewers.get(screen, set()).discard(ws)
        return ws

    async def push_to_viewer(self, screen: int, item: dict) -> int:
        delivered = 0
        for ws in list(self.viewers.get(screen, ())):
            try:
                await ws.send_json(item)
                delivered += 1
            except (ConnectionError, RuntimeError):
                self.viewers[screen].discard(ws)
        return delivered
