"""Windows George setup. Keep the original server venv intact."""
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import wave

ROOT = Path(__file__).resolve().parents[1]


def run(*args, env=None):
    subprocess.run(args, cwd=ROOT, check=True, env=env)


def prepare(data):
    target = data / "voice-py312"
    python = target / "Scripts" / "python.exe"
    if not python.exists():
        if target.exists():
            raise RuntimeError("Incomplete voice environment. No files overwritten: " + str(target))
        if sys.version_info[:2] == (3, 12):
            run(sys.executable, "-m", "venv", target)
        else:
            print("Preparing a private Python 3.12 with uv. Original Python stays unchanged.", flush=True)
            with tempfile.TemporaryDirectory() as tmp:
                run(sys.executable, "-m", "venv", tmp)
                scripts = Path(tmp) / "Scripts"
                run(scripts / "python.exe", "-m", "pip", "install", "--only-binary=:all:", "uv>=0.8,<1")
                run(scripts / "uv.exe", "venv", "--no-project", "--managed-python", "--python",
                    "3.12", "--seed", target,
                    env=dict(os.environ, UV_PYTHON_INSTALL_DIR=str(data / "python-runtimes")))
    run(python, "-c", "import sys; print(sys.version); sys.exit(sys.version_info[:2] != (3, 12))")
    return python


def main():
    data = Path(os.environ["LOCALAPPDATA"]) / "Jarvis"
    checks = data / "checks"
    checks.mkdir(exist_ok=True, parents=True)
    out = Path(tempfile.mkdtemp(prefix="voice-", dir=checks))
    sample = out / "george-sample.wav"
    print("[1/3] Setting up the voice server in", data, flush=True)
    python = prepare(data)
    run(python, "-m", "pip", "install", "-e", ".[windows,tts]")
    print("[2/3] Fetching the verified model", flush=True)
    run(python, "-X", "utf8", "tools/fetch_kokoro.py", "--variant", "fp16")
    print("[3/3] Testing George", flush=True)
    run(python, "-X", "utf8", "tools/tts_benchmark.py", "--variant", "fp16",
        "--wav", sample, "--out", out / "voice-benchmark.txt")
    with wave.open(str(sample), "rb") as audio:
        if not audio.getnframes() or not any(audio.readframes(audio.getnframes())):
            raise RuntimeError("George produced no audio")
    print("George sample ready. Start the server with VOICE_SERVER.cmd --pair", flush=True)
    os.startfile(str(out))


if __name__ == "__main__":
    try:
        main()
    except (OSError, RuntimeError, subprocess.CalledProcessError, wave.Error, EOFError) as exc:
        print("Voice setup failed:", exc, file=sys.stderr)
        sys.exit(1)
