"""Builds the full system from configuration and runs the servers."""

from __future__ import annotations

import io
import logging
import socket
from dataclasses import dataclass
from pathlib import Path

from aiohttp import web

from .agent import Agent
from .ai import AIRouter, QuotaTracker
from .ai.http import AiohttpClient
from .config import Config
from .desktop import AppCatalog, DesktopController, FileIndex
from .desktop.platform import DesktopPlatform, current_platform
from .memory import MemoryStore
from .persona import stock_phrases, is_stock
from .remote import tailscale_ips
from .security import ConfirmationGate, DeviceRegistry, qr_payload
from .security.tls import ensure_certificate, fingerprint, local_ip_addresses, server_ssl_context
from .server import JarvisServer
from .vision import ImagePipeline
from .voice.kokoro_tts import engine_from_config
from .voice.speech_out import SpeechService

log = logging.getLogger(__name__)


@dataclass
class Runtime:
    config: Config
    agent: Agent
    registry: DeviceRegistry
    server: JarvisServer
    cert_path: Path
    key_path: Path
    fingerprint: str

    def hosts(self) -> list[str]:
        if self.config.server.public_host:
            return [self.config.server.public_host]
        return local_ip_addresses() + tailscale_ips()

    def new_pairing_payload(self) -> tuple[str, str]:
        code = self.registry.new_pairing_code().code
        payload = qr_payload(self.hosts(), self.config.server.port, self.fingerprint, code, socket.gethostname())
        return code, payload


def build_runtime(config: Config, platform: DesktopPlatform | None = None, http=None) -> Runtime:
    config.data_dir.mkdir(parents=True, exist_ok=True)
    router = AIRouter(config.ai, http or AiohttpClient(), QuotaTracker(config.data_dir / "quota.json"),
                      secret_lookup=config.secret)
    memory = MemoryStore(config.memory_db, config.media_dir)
    pipeline = ImagePipeline(router, cvd_type=config.user.color_vision)
    desktop = DesktopController(
        platform or current_platform(),
        AppCatalog(config.desktop.app_aliases),
        FileIndex([Path(p) for p in config.desktop.search_roots] or None),
        monitor_aliases=config.desktop.monitor_aliases,
        browser=config.desktop.browser,
        viewer_base_url=f"http://127.0.0.1:{config.server.port + 1}",
        profile_root=config.data_dir / "browser-profiles",
    )
    gate = ConfirmationGate(config.policy.confirmation_ttl_s, config.policy.auto_approve, config.policy.deny,
                            audit_path=config.data_dir / "audit.log")
    agent = Agent(router, memory, pipeline, desktop, gate, config.desktop.monitor_aliases,
                  reply_language=config.user.reply_language)
    speech = SpeechService(engine_from_config(config.data_dir, config.voice), config.data_dir / "tts-cache",
                           config.voice.tts_cache_mb, stock=is_stock)
    registry = DeviceRegistry(config.data_dir / "devices.json", ttl_s=config.server.pairing_ttl_s)
    cert, key = ensure_certificate(config.data_dir / "tls")
    fp = fingerprint(cert)
    server = JarvisServer(agent, registry, fp, socket.gethostname(), speech=speech)
    return Runtime(config, agent, registry, server, cert, key, fp)


def _pair_routes(rt: Runtime, app: web.Application) -> None:
    import qrcode

    async def pair_page(request: web.Request) -> web.Response:
        rt.server._loopback_only(request)
        code, payload = rt.new_pairing_payload()
        buf = io.BytesIO()
        qrcode.make(payload).save(buf, format="PNG")
        import base64

        img = base64.b64encode(buf.getvalue()).decode()
        html = (f"<!DOCTYPE html><html lang='he' dir='rtl'><meta charset='utf-8'><title>JARVIS pairing</title>"
                f"<body style='font-family:system-ui;text-align:center;background:#111;color:#eee'>"
                f"<h1>צימוד טלפון ל-JARVIS</h1><p>סרוק באפליקציה JARVIS בטלפון. הקוד תקף 5 דקות.</p>"
                f"<img style='background:#fff;padding:16px;width:min(70vh,90vw)' src='data:image/png;base64,{img}'>"
                f"<p style='font-size:2em;letter-spacing:.2em'>{code}</p>"
                f"<p>טביעת אצבע: <code>{rt.fingerprint[:16]}…</code></p></body></html>")
        return web.Response(text=html, content_type="text/html")

    app.router.add_get("/pair", pair_page)


async def serve(rt: Runtime) -> None:  # pragma: no cover - long-running entry point
    cfg = rt.config.server
    main_runner = web.AppRunner(rt.server.make_app())
    await main_runner.setup()
    await web.TCPSite(main_runner, cfg.host, cfg.port, ssl_context=server_ssl_context(rt.cert_path, rt.key_path)).start()
    viewer = rt.server.make_viewer_app()
    _pair_routes(rt, viewer)
    viewer_runner = web.AppRunner(viewer)
    await viewer_runner.setup()
    await web.TCPSite(viewer_runner, "127.0.0.1", cfg.port + 1).start()
    log.info("JARVIS listening on https://%s:%d (fingerprint %s)", cfg.host, cfg.port, rt.fingerprint)
    log.info("Pairing page: http://127.0.0.1:%d/pair", cfg.port + 1)
    feats = rt.server.speech.features()
    log.info("PC voice: %s", f"{feats.get('engine')} {feats.get('voice')}" if feats["available"]
             else f"off ({feats.get('reason')}); the phone will use its own voice")
    import asyncio as _asyncio

    warm = _asyncio.create_task(rt.server.speech.warm_up(stock_phrases()))  # noqa: F841 - runs in the background
    for w in rt.agent.router.config_warnings if rt.agent.router else []:
        log.warning("AI config: %s", w)
    try:
        import asyncio

        await asyncio.Event().wait()
    finally:
        await main_runner.cleanup()
        await viewer_runner.cleanup()
