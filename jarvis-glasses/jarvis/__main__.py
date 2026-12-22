"""Command line: ``python -m jarvis <command>``.

serve      start the desktop agent (TLS server + local viewer + pairing page)
pair       show how to pair a phone (the server must be running)
devices    list paired devices;  ``devices revoke <id>``
token      issue a device token for an OpenAI-compatible client (e.g. CyanBridge)
status     show configuration, AI provider cost tiers, Ollama reachability and the Claude Code sign-in
ask        send one question through the configured free/local AI route (to test it)
simulate   run an end-to-end demo with mock glasses and a simulated phone
"""

from __future__ import annotations

import argparse
import asyncio
import json
import logging
import sys
from pathlib import Path

from .config import load_config


def _cfg(args):
    return load_config(Path(args.config) if args.config else None,
                       Path(args.data_dir) if args.data_dir else None)


def cmd_serve(args) -> int:  # pragma: no cover - long running
    from .runtime import build_runtime, serve
    from .security.pairing import render_qr_ascii

    rt = build_runtime(_cfg(args))
    if args.pair or not rt.registry.devices():
        code, payload = rt.new_pairing_payload()
        print(render_qr_ascii(payload))
        print(f"\nPairing code: {code}   (valid {rt.config.server.pairing_ttl_s // 60} min)")
        print(f"Or open http://127.0.0.1:{rt.config.server.port + 1}/pair on this PC.\n")
    asyncio.run(serve(rt))
    return 0


def cmd_pair(args) -> int:
    cfg = _cfg(args)
    print(f"Open http://127.0.0.1:{cfg.server.port + 1}/pair on this PC while 'serve' is running,")
    print("then tap 'סריקת קוד צימוד' in the JARVIS Android app and scan the QR code.")
    return 0


def cmd_devices(args) -> int:
    from .security import DeviceRegistry

    cfg = _cfg(args)
    reg = DeviceRegistry(cfg.data_dir / "devices.json")
    if args.action == "revoke":
        ok = reg.revoke(args.device_id)
        print("revoked" if ok else "no such device")
        return 0 if ok else 1
    for d in reg.devices():
        print(f"{d.device_id}  {d.name:<24} {'REVOKED' if d.revoked else 'active'}")
    return 0


def cmd_token(args) -> int:
    from .security import DeviceRegistry
    from .security.pairing import issue_token_offline

    cfg = _cfg(args)
    device, token = issue_token_offline(DeviceRegistry(cfg.data_dir / "devices.json"), args.name)
    print(f"device_id: {device.device_id}")
    print(f"token (shown once, store it in the client app only): {token}")
    return 0


def cmd_status(args) -> int:
    from .ai import AIRouter
    from .ai.http import AiohttpClient

    cfg = _cfg(args)
    router = AIRouter(cfg.ai, AiohttpClient(), secret_lookup=cfg.secret)
    print(json.dumps({"data_dir": str(cfg.data_dir), **router.status()}, ensure_ascii=False, indent=2,
                     default=str))

    async def probe():
        import aiohttp

        for p in cfg.ai.providers:
            if p.kind == "ollama" and p.enabled:
                try:
                    async with aiohttp.ClientSession() as s, s.get(p.base_url.rstrip("/") + "/api/tags",
                                                                    timeout=aiohttp.ClientTimeout(total=3)) as r:
                        tags = await r.json()
                        print("Ollama models:", [m["name"] for m in tags.get("models", [])])
                except Exception as exc:  # noqa: BLE001
                    print(f"Ollama not reachable at {p.base_url}: {type(exc).__name__}. Start it with 'ollama serve'.")
            if p.kind == "claude-code":
                import tempfile

                from .errors import JarvisError
                provider = router.providers.get(p.name)
                if provider is None:
                    continue
                try:   # sign-in check only: `claude auth status`, no model call, no usage
                    exe = provider.executable()
                    with tempfile.TemporaryDirectory() as cwd:
                        await provider.check_auth(exe, cwd)
                    state = "enabled" if p.enabled else "disabled in jarvis.toml"
                    attested = "attested" if p.subscription_attested else "NOT attested (blocked)"
                    print(f"Claude Code: signed in with a subscription ({exe}); {state}; {attested}.")
                except JarvisError as exc:
                    print(f"Claude Code: {exc.message}. {exc.action}")

    asyncio.run(probe())
    return 0


def cmd_ask(args) -> int:
    from .ai import AIRouter, ChatMessage, ChatRequest
    from .ai.http import AiohttpClient
    from .errors import JarvisError
    from .agent import chat_system

    cfg = _cfg(args)
    http = AiohttpClient()
    router = AIRouter(cfg.ai, http, secret_lookup=cfg.secret)
    req = ChatRequest(task="chat", system=chat_system(args.text, cfg.user.reply_language),
                      messages=[ChatMessage("user", args.text)], max_tokens=300)
    try:
        async def once():
            try:
                return await router.generate(req)
            finally:
                await http.close()
        res = asyncio.run(once())
    except JarvisError as exc:
        print(f"{exc.code}: {exc.message}")
        print(json.dumps(exc.details, ensure_ascii=False, indent=2, default=str))
        return 1
    print(f"[{res.provider}/{res.model}, {res.latency_s:.1f} s]\n{res.text}")
    return 0


def cmd_hardware(args) -> int:
    from .glasses.validation import CHECKS, latest_report, render_markdown

    cfg = _cfg(args)
    report = latest_report(cfg.data_dir / "hardware_reports") if not args.report else \
        json.loads(Path(args.report).read_text(encoding="utf-8"))
    if report is None:
        print("No hardware report yet. Run 'בדיקת חומרה' in the phone app with the glasses connected.\n")
        for c in CHECKS:
            print(f"- {c.id} ({c.kind}): {c.how}")
        return 1
    print(render_markdown(report))
    return 0


def cmd_simulate(args) -> int:
    from .simulate import run_simulation

    return asyncio.run(run_simulation(verbose=True))


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(prog="jarvis", description=__doc__,
                                     formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--config", help="path to jarvis.toml")
    parser.add_argument("--data-dir", help="data directory (default: %%LOCALAPPDATA%%\\Jarvis)")
    parser.add_argument("-v", "--verbose", action="store_true")
    sub = parser.add_subparsers(dest="command", required=True)
    p = sub.add_parser("serve")
    p.add_argument("--pair", action="store_true", help="print a pairing QR code at start-up")
    p.set_defaults(func=cmd_serve)
    sub.add_parser("pair").set_defaults(func=cmd_pair)
    p = sub.add_parser("devices")
    p.add_argument("action", nargs="?", choices=["list", "revoke"], default="list")
    p.add_argument("device_id", nargs="?")
    p.set_defaults(func=cmd_devices)
    p = sub.add_parser("token")
    p.add_argument("--name", default="openai-client")
    p.set_defaults(func=cmd_token)
    sub.add_parser("status").set_defaults(func=cmd_status)
    sub.add_parser("simulate").set_defaults(func=cmd_simulate)
    p = sub.add_parser("ask", help="send one question through the AI route")
    p.add_argument("text")
    p.set_defaults(func=cmd_ask)
    p = sub.add_parser("hardware", help="show the latest glasses validation report")
    p.add_argument("report", nargs="?", help="path to a report JSON (default: latest saved)")
    p.set_defaults(func=cmd_hardware)
    args = parser.parse_args(argv)
    logging.basicConfig(level=logging.DEBUG if args.verbose else logging.INFO,
                        format="%(asctime)s %(levelname)s %(name)s: %(message)s")
    if sys.platform == "win32":
        try:
            sys.stdout.reconfigure(encoding="utf-8")  # Hebrew output in the Windows console
        except AttributeError:
            pass
    return args.func(args)


if __name__ == "__main__":
    sys.exit(main())
