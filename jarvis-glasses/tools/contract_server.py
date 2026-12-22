"""Start the real JARVIS server stack for cross-language contract tests (Android client ↔ Python PC).

Prints one line of pairing JSON (same format as the QR code) on stdout, then serves on 127.0.0.1 until
stdin is closed. Uses a temporary data directory, the fake desktop platform and a scripted local model,
so nothing on the machine is touched and nothing leaves it.

    JARVIS_PYTHON=$(which python) ./gradlew :app:testDebugUnitTest   # from android/
"""

from __future__ import annotations

import asyncio
import base64
import sys
import tempfile
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

from aiohttp import web  # noqa: E402

from jarvis.config import Config, default_ai_config  # noqa: E402
from jarvis.desktop import FakePlatform  # noqa: E402
from jarvis.glasses.mock import SCENES, synth_scene  # noqa: E402
from jarvis.runtime import build_runtime  # noqa: E402
from jarvis.security.pairing import qr_payload  # noqa: E402
from jarvis.security.tls import server_ssl_context  # noqa: E402
from jarvis.simulate import ScriptedOllama  # noqa: E402
from jarvis.voice.speech_out import SpeechService  # noqa: E402


class ToneEngine:
    """Stand-in for Kokoro in contract tests: 0.2 s of a 440 Hz tone per sentence (the protocol is what is tested)."""

    name, voice, sample_rate = "tone", "bm_george", 24000

    def ready(self) -> bool:
        return True

    def missing(self) -> list[str]:
        return []

    def synthesize(self, text: str) -> bytes:
        import math
        import struct

        n = self.sample_rate // 5
        return b"".join(struct.pack("<h", int(8000 * math.sin(2 * math.pi * 440 * i / self.sample_rate)))
                        for i in range(n))


async def main() -> None:
    with tempfile.TemporaryDirectory() as tmp:
        cfg = Config(data_dir=Path(tmp), ai=default_ai_config())
        rt = build_runtime(cfg, platform=FakePlatform(), http=ScriptedOllama())
        rt.server.speech = SpeechService(ToneEngine())
        runner = web.AppRunner(rt.server.make_app())
        await runner.setup()
        site = web.TCPSite(runner, "127.0.0.1", 0, ssl_context=server_ssl_context(rt.cert_path, rt.key_path))
        await site.start()
        port = site._server.sockets[0].getsockname()[1]  # type: ignore[union-attr]
        code = rt.registry.new_pairing_code().code
        print(qr_payload(["127.0.0.1"], port, rt.fingerprint, code, "CONTRACT-PC"), flush=True)
        # Second line: a sample photo (red shirt on a light background) for image round trips.
        print(base64.b64encode(synth_scene(SCENES["red_shirt"])).decode(), flush=True)
        loop = asyncio.get_running_loop()
        await loop.run_in_executor(None, sys.stdin.read)  # until the test closes our stdin
        await runner.cleanup()
        rt.agent.memory.close()


if __name__ == "__main__":
    asyncio.run(main())
