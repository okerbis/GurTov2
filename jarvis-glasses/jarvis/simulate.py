"""End-to-end simulation: mock glasses + simulated phone + real server stack.

Runs entirely on one machine with a temporary data directory, the fake desktop
platform and a scripted local "Ollama". Demonstrates the user journeys before
the hardware arrives:  ``python -m jarvis simulate``.
"""

from __future__ import annotations

import asyncio
import base64
import tempfile
from pathlib import Path

from aiohttp import web

from .ai.http import HttpResult
from .config import Config, default_ai_config
from .desktop import FakePlatform
from .glasses import MockGlasses
from .runtime import build_runtime
from .security.pairing import issue_token_offline
from .security.tls import server_ssl_context
from .server.client import ReconnectingClient


class ScriptedOllama:
    async def post_json(self, url, payload, headers, timeout_s):
        last = payload["messages"][-1]
        if last.get("images"):
            return HttpResult(200, {"message": {"content": "חולצה"}})
        return HttpResult(200, {"message": {"content": "אני ג'רוויס, במצב סימולציה."}})


async def run_simulation(verbose: bool = False, port: int = 0) -> int:
    log = print if verbose else (lambda *a, **k: None)
    with tempfile.TemporaryDirectory() as tmp:
        cfg = Config(data_dir=Path(tmp), ai=default_ai_config())
        rt = build_runtime(cfg, platform=FakePlatform(), http=ScriptedOllama())
        runner = web.AppRunner(rt.server.make_app())
        await runner.setup()
        site = web.TCPSite(runner, "127.0.0.1", port, ssl_context=server_ssl_context(rt.cert_path, rt.key_path))
        await site.start()
        actual_port = site._server.sockets[0].getsockname()[1]  # type: ignore[union-attr]
        _, token = issue_token_offline(rt.registry, "simulated-phone")
        # Each photo command advances the mock camera, including saving the same shirt.
        glasses = MockGlasses(scenes=[
            "navy_shirt", "navy_shirt", "beige_pants", "navy_vs_purple",
        ])
        await glasses.connect()

        confirmations = []

        async def on_message(msg):
            if msg.get("type") == "confirm_request":
                confirmations.append(msg["confirmation_id"])
                log(f"  ⚠ אישור נדרש: {msg['summary_he']} → מאשר")
                await client.send({"type": "confirm_response", "confirmation_id": msg["confirmation_id"],
                                   "approved": True})

        client = ReconnectingClient(f"wss://127.0.0.1:{actual_port}/ws", token, rt.fingerprint, on_message)
        task = asyncio.create_task(client.run())
        await asyncio.wait_for(client.connected.wait(), 10)

        async def say(text: str):
            log(f"🗣  {text}")
            res = await client.request({"type": "utterance", "text": text})
            if res.get("type") == "capture_request":
                photo = await glasses.capture_photo()
                res = await client.request({"type": "image", "purpose": res["purpose"], "label": res.get("label"),
                                            "question": res.get("question"),
                                            "jpeg_b64": base64.b64encode(photo).decode()})
            log(f"🤖 {res.get('speech')}")
            return res

        results = [
            await say("מה הצבע"),
            await say("שמור את החולצה"),
            await say("זה מתאים?"),
            await say("תשווה בין שני הפריטים"),
            await say("תזכור שהמפתחות במגירה העליונה"),
            await say("איפה שמתי את המפתחות"),
            await say("פתח כרום"),
            await say("הצג את התמונה על מסך 2"),
            await say("ספר לי משהו"),
        ]
        await client.stop()
        task.cancel()
        await runner.cleanup()
        rt.agent.memory.close()
        failures = check_journey(results, confirmations)
        for name in failures:
            log(f"Failed: {name}")
        ok = not failures
        log("✅ simulation passed" if ok else "❌ simulation had errors")
        return 0 if ok else 1


def check_journey(results: list[dict], confirmations: list[str]) -> list[str]:
    """Validate the scripted outcomes, including replies containing an error message."""
    if len(results) != 9 or any(r.get("type") != "reply" for r in results):
        return ["expected nine replies"]
    color, saved, match, compare, remember, recall, app, display, chat = [
        r.get("data") or {} for r in results
    ]

    def names(data):
        return [item.get("name_he") for item in data.get("garments", [])]

    checks = {
        "identify shirt": color.get("center", {}).get("name_he") == "כחול כהה",
        "save shirt": saved.get("garments") == 1 and "dark blue" in results[1].get("speech", ""),
        "match saved shirt": names(match) == ["כחול כהה", "בז'"],
        "compare split image": names(compare) == ["כחול כהה", "סגול"],
        "recall saved fact": bool(remember.get("id")) and any(
            h.get("id") == remember["id"] and h.get("text") == "המפתחות במגירה העליונה"
            for h in recall.get("hits", [])
        ),
        "two distinct confirmations": len(confirmations) == len(set(confirmations)) == 2,
        "open Chrome": app.get("target") == "chrome",
        "display image": display.get("screen") == 2 and display.get("kind") == "image",
        "scripted chat": chat.get("provider") == "ollama" and "סימולציה" in results[8].get("speech", ""),
    }
    return [name for name, passed in checks.items() if not passed]
