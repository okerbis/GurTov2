"""Download the Kokoro model files for the PC voice and verify their SHA-256 digests.

    python tools/fetch_kokoro.py                  # fp16 (about 170 MB) + voices (27 MB)
    python tools/fetch_kokoro.py --variant fp32   # reference quality, about 311 MB

Files go to ``<data dir>/models/kokoro`` (``%LOCALAPPDATA%\\Jarvis\\models\\kokoro`` on Windows), never into the
repository. Source: the kokoro-onnx project's ``model-files-v1.0`` GitHub release (MIT code, Apache-2.0 Kokoro-82M
weights). A file whose digest does not match is deleted and the script fails; nothing unverified is kept.
"""

from __future__ import annotations

import argparse
import hashlib
import sys
import urllib.request
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

from jarvis.config import default_data_dir  # noqa: E402
from jarvis.voice.kokoro_tts import MODEL_FILES, RELEASE, VOICES_FILE, model_dir  # noqa: E402


def sha256(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as fh:
        for block in iter(lambda: fh.read(1 << 20), b""):
            h.update(block)
    return h.hexdigest()


def fetch(name: str, digest: str, size_mb: int, directory: Path) -> bool:
    dest = directory / name
    if dest.exists() and sha256(dest) == digest:
        print(f"OK      {name} (already present)")
        return True
    tmp = dest.with_suffix(dest.suffix + ".part")
    print(f"GET     {name} (~{size_mb} MB) ...", flush=True)
    req = urllib.request.Request(RELEASE + name, headers={"User-Agent": "jarvis-voice-setup"})
    try:
        with urllib.request.urlopen(req, timeout=60) as r, tmp.open("wb") as out:
            total = int(r.headers.get("Content-Length") or 0)
            done = 0
            while block := r.read(1 << 20):
                out.write(block)
                done += len(block)
                if total:
                    print(f"\r        {done * 100 // total:3d}%", end="", flush=True)
        print()
    except OSError as exc:
        tmp.unlink(missing_ok=True)
        print(f"FAILED  {name}: {exc}")
        return False
    actual = sha256(tmp)
    if actual != digest:
        tmp.unlink(missing_ok=True)
        print(f"FAILED  {name}: SHA-256 mismatch ({actual[:16]}... expected {digest[:16]}...); file deleted")
        return False
    tmp.replace(dest)
    print(f"OK      {name} verified")
    return True


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--variant", choices=sorted(MODEL_FILES), default="fp16")
    ap.add_argument("--dir", type=Path, default=None)
    args = ap.parse_args()
    directory = args.dir or model_dir(default_data_dir())
    directory.mkdir(parents=True, exist_ok=True)
    print(f"Kokoro model folder: {directory}")
    ok = fetch(*MODEL_FILES[args.variant], directory) and fetch(*VOICES_FILE, directory)
    if ok and args.variant != "fp16":
        print(f'Set  kokoro_variant = "{args.variant}"  under [voice] in jarvis.toml to use it.')
    return 0 if ok else 1


if __name__ == "__main__":
    raise SystemExit(main())
