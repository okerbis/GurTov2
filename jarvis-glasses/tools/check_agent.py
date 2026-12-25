"""Local acceptance checks for the packaged server. No live desktop or account is used."""
from __future__ import annotations

import argparse
import asyncio
import tempfile
from pathlib import Path

from jarvis.ai import AIRouter
from jarvis.ai.http import AiohttpClient
from jarvis.config import load_config
from jarvis.intents import parse
from jarvis.resolver import proposal, resolve
from jarvis.simulate import run_simulation
from jarvis.tasks import TaskQueue, schedule_request
from jarvis.tools import TOOLS


def check(condition, name):
    print(("PASS  " if condition else "FAIL  ") + name)
    if not condition:
        raise RuntimeError(name)


async def offline():
    check(parse("הבאתי חלב").name == "chat" and parse("תצלם את המסך").name == "desktop.screenshot",
          "Hebrew command boundaries")
    check(proposal('{"action":"claude.ask","args":{},"confidence":1}', "music") is None,
          "Reject an external tool proposal")
    print(f"INFO  {len(TOOLS)} tools, {sum(t.resolvable for t in TOOLS.values())} local resolver choices")
    with tempfile.TemporaryDirectory() as root:
        path = Path(root)/"test.sqlite3"
        _, args = schedule_request("תזכיר לי בעוד שתי דקות לפתוח כרום")
        q = TaskQueue(path, clock=lambda: 10)
        try:
            a = q.enqueue("demo", "one", args["tool"], args["args"], args["delay"])
        finally:
            q.close()
        q = TaskQueue(path, clock=lambda: 131)
        events = []

        async def collect(job):
            events.append((job.id, job.name))
            return "done"

        try:
            await q.tick(lambda _: False, collect)
            check(not events, "Wait for the paired device")
            await q.tick(lambda _: True, collect)
            await q.tick(lambda _: True, collect)
            check(events == [(a.id, "task.remind")], "One reminder after database restart")
        finally:
            q.close()
    check(await run_simulation() == 0, "Simulated phone, glasses, desktop and TLS session")


async def local_model():
    # No private input, no dispatch. AIRouter permits this task only on loopback Ollama.
    probes = [("תוכל להרים קצת את הווליום", "media.volume_up", {}),
              ("I could use a little less volume", "media.volume_down", {}),
              ("אפשר להעלות את chrome", "desktop.open_app", {"app": "chrome"})]
    http = AiohttpClient()
    try:
        router = AIRouter(load_config().ai, http)
        success = 0
        for text, action, args in probes:
            choice = await resolve(router, text)
            ok = bool(choice and choice.name == action and choice.slots == args)
            print(("PASS  " if ok else "CHECK ") + action + " -> " + (choice.name if choice else "no selection"))
            success += int(ok)
        print(f"Local model match {success}/{len(probes)}. No actions executed.")
        return success == len(probes)
    finally:
        await http.close()


async def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--ollama", action="store_true", help="also try three synthetic phrases on local Ollama")
    args = parser.parse_args()
    await offline()
    if args.ollama and not await local_model():
        print("Offline tests passed. Check the local Ollama service, selected model and its answers.")
        return 2
    if not args.ollama:
        print("SKIP  Live model, phone, Windows desktop, audio and glasses")
    return 0


if __name__ == "__main__":
    raise SystemExit(asyncio.run(main()))
