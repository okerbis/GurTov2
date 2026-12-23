"""Benchmark Kokoro bm_george on this machine's CPU.

Usage (from jarvis-glasses, inside the project venv):
    python tools/tts_benchmark.py                 # every downloaded variant
    python tools/tts_benchmark.py --variant fp32 --wav sample.wav

Prints a table and writes ``voice-benchmark.txt`` next to the current directory. The report holds the CPU
name, core count and timings only: review it before sharing, and do not commit it (the repository is public).

Metrics per variant:
  load_s   model load + warm-up
  first_s  time to synthesise the first sentence of a typical reply (what the user waits for)
  rtf      synthesis time / audio duration over all sentences (below 1.0 = faster than real time)
"""

from __future__ import annotations

import argparse
import os
import platform
import statistics
import sys
import time
import wave
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

from jarvis.config import default_data_dir  # noqa: E402
from jarvis.voice.kokoro_tts import MODEL_FILES, SAMPLE_RATE, KokoroEngine, model_dir  # noqa: E402

SENTENCES = [
    "Good morning, sir.",
    "Chrome is open on the main screen.",
    "You have two meetings today; the first is at ten with the design team.",
    "I'm afraid the PC didn't confirm that, so I won't pretend it worked.",
    "Shall I move the window to the second monitor, Mr. Kerbis?",
    "Reminder: call the garage about the car before five o'clock this afternoon.",
]


def cpu_name() -> str:
    name = platform.processor()
    if sys.platform == "win32":  # pragma: no cover - Windows only
        try:
            import winreg

            key = winreg.OpenKey(winreg.HKEY_LOCAL_MACHINE, r"HARDWARE\DESCRIPTION\System\CentralProcessor\0")
            name = winreg.QueryValueEx(key, "ProcessorNameString")[0].strip()
        except OSError:
            pass
    elif Path("/proc/cpuinfo").exists():
        for line in Path("/proc/cpuinfo").read_text().splitlines():
            if line.startswith("model name"):
                return line.split(":", 1)[1].strip()
    return name or "unknown"


def bench(engine: KokoroEngine, rounds: int) -> dict:
    status = engine.load()
    if not status.available:
        return {"variant": engine.variant, "error": status.reason}
    firsts, synth, audio = [], 0.0, 0.0
    pcm_all = b""
    for r in range(rounds):
        for i, sentence in enumerate(SENTENCES):
            t0 = time.perf_counter()
            pcm = engine.synthesize(sentence)
            if not pcm:
                return {"variant": engine.variant, "error": "no PCM returned"}
            dt = time.perf_counter() - t0
            if i in (1, 2):  # typical opening sentences of a reply
                firsts.append(dt)
            synth += dt
            audio += len(pcm) / 2 / SAMPLE_RATE
            if r == 0:
                pcm_all += pcm + b"\0\0" * (SAMPLE_RATE // 4)
    return {"variant": engine.variant, "load_s": status.load_s, "first_s": statistics.median(firsts),
            "rtf": synth / audio, "audio_s": audio / rounds, "pcm": pcm_all}


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--dir", type=Path, default=None, help="model directory (default: <data dir>/models/kokoro)")
    ap.add_argument("--variant", choices=sorted(MODEL_FILES), action="append")
    ap.add_argument("--threads", type=int, default=0, help="ONNX intra-op threads (0 = all cores)")
    ap.add_argument("--rounds", type=int, default=2)
    ap.add_argument("--wav", type=Path, help="write the first variant's sentences to this WAV file")
    ap.add_argument("--out", type=Path, default=Path("voice-benchmark.txt"))
    args = ap.parse_args()

    directory = args.dir or model_dir(default_data_dir())
    variants = args.variant or [v for v, (f, _, _) in MODEL_FILES.items() if (directory / f).exists()]
    if not variants:
        print(f"No Kokoro model in {directory}. Run: python tools/fetch_kokoro.py")
        return 2
    lines = [
        "JARVIS voice benchmark (Kokoro bm_george, en-gb)",
        f"CPU: {cpu_name()} | logical cores: {os.cpu_count()} | threads: {args.threads or 'auto'}",
        f"OS: {platform.system()} {platform.release()} | Python {platform.python_version()}",
        "",
        f"{'variant':8} {'load_s':>7} {'first_s':>8} {'rtf':>6} {'audio_s':>8}",
    ]
    succeeded = False
    wav_written = False
    for v in variants:
        res = bench(KokoroEngine(directory, v, threads=args.threads), args.rounds)
        if "error" not in res and not any(res["pcm"]):
            res["error"] = "empty or silent audio"
        if "error" in res:
            lines.append(f"{v:8} error: {res['error']}")
            continue
        lines.append(f"{v:8} {res['load_s']:7.2f} {res['first_s']:8.3f} {res['rtf']:6.3f} {res['audio_s']:8.1f}")
        succeeded = True
        if args.wav and not wav_written:
            with wave.open(str(args.wav), "wb") as w:
                w.setnchannels(1)
                w.setsampwidth(2)
                w.setframerate(SAMPLE_RATE)
                w.writeframes(res["pcm"])
            wav_written = True
    lines += ["", "first_s = wait before the first sentence of a reply starts playing (plus network).",
              "rtf < 0.5 keeps long replies flowing without gaps."]
    report = "\n".join(lines)
    print(report)
    args.out.write_text(report + "\n", encoding="utf-8")
    print(f"\nWrote {args.out.resolve()}" + (f" and {args.wav.resolve()}" if wav_written else ""))
    return 0 if succeeded else 1


if __name__ == "__main__":
    raise SystemExit(main())
