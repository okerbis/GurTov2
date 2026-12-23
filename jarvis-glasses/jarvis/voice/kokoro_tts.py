"""Kokoro text-to-speech on the PC with the approved British male voice ``bm_george``.

Kokoro-82M (Apache-2.0 weights) runs locally through ``kokoro-onnx`` (MIT) and ONNX Runtime on the CPU,
so it costs nothing and nothing leaves the PC. The model files are not in Git: ``tools/fetch_kokoro.py``
downloads them into ``<data dir>/models/kokoro`` and checks their SHA-256 digests.

The engine only synthesises; :mod:`jarvis.voice.speech_out` splits replies into sentences, caches and
streams them to the phone.
"""

from __future__ import annotations

import logging
import os
import re
import threading
import time
from dataclasses import dataclass
from pathlib import Path
from typing import Protocol

log = logging.getLogger(__name__)

SAMPLE_RATE = 24000
VOICE = "bm_george"
RELEASE = "https://github.com/thewh1teagle/kokoro-onnx/releases/download/model-files-v1.0/"

# Digests of the model-files-v1.0 release assets, checked after every download and before loading.
MODEL_FILES: dict[str, tuple[str, str, int]] = {
    # variant: (file name, sha256, approximate size in MB)
    "fp32": ("kokoro-v1.0.onnx", "7d5df8ecf7d4b1878015a32686053fd0eebe2bc377234608764cc0ef3636a6c5", 311),
    "fp16": ("kokoro-v1.0.fp16.onnx", "c1610a859f3bdea01107e73e50100685af38fff88f5cd8e5c56df109ec880204", 170),
    "int8": ("kokoro-v1.0.int8.onnx", "6e742170d309016e5891a994e1ce1559c702a2ccd0075e67ef7157974f6406cb", 88),
}
VOICES_FILE = ("voices-v1.0.bin", "bca610b8308e8d99f32e6fe4197e7ec01679264efed0cac9140fe9c29f1fbf7d", 27)

_HEBREW = re.compile(r"[\u0590-\u05FF]")


class Synth(Protocol):
    """What the speech service needs from an engine (the tests use a fake)."""

    name: str
    voice: str
    sample_rate: int

    def ready(self) -> bool: ...

    def synthesize(self, text: str) -> bytes:
        """Return 16-bit little-endian mono PCM at ``sample_rate``."""


def model_dir(data_dir: Path) -> Path:
    return data_dir / "models" / "kokoro"


def can_speak(text: str) -> bool:
    """Kokoro's English voices cannot pronounce Hebrew; the phone speaks those replies itself."""
    return bool(text.strip()) and not _HEBREW.search(text)


def prepare_text(text: str) -> str:
    """Small fixes so espeak reads names and symbols the way a person would."""
    t = text.replace("JARVIS", "Jarvis").replace("Mr.", "Mister").replace("Mrs.", "Missus")
    t = re.sub(r"\s*&\s*", " and ", t)
    t = re.sub(r"(\d)\s*%", r"\1 per cent", t)
    t = re.sub(r"[*_`#>|]+", " ", t)  # stray Markdown from a language model
    return re.sub(r"\s+", " ", t).strip()


@dataclass
class EngineStatus:
    available: bool
    reason: str = ""
    variant: str = ""
    load_s: float = 0.0


class KokoroEngine:
    """Lazy, thread-safe wrapper around ``kokoro_onnx.Kokoro``."""

    name = "kokoro"
    sample_rate = SAMPLE_RATE

    def __init__(self, directory: Path, variant: str = "fp32", voice: str = VOICE, lang: str = "en-gb",
                 speed: float = 1.0, threads: int = 0):
        if variant not in MODEL_FILES:
            raise ValueError(f"Unknown Kokoro variant {variant!r}; use one of {sorted(MODEL_FILES)}")
        self.directory = Path(directory)
        self.variant = variant
        self.voice = voice
        self.lang = lang
        self.speed = speed
        self.threads = threads
        self._kokoro = None
        self._lock = threading.Lock()
        self.status = EngineStatus(False, "not loaded", variant)

    @property
    def model_path(self) -> Path:
        return self.directory / MODEL_FILES[self.variant][0]

    @property
    def voices_path(self) -> Path:
        return self.directory / VOICES_FILE[0]

    def missing(self) -> list[str]:
        """Files or packages still needed, in words the setup script can print."""
        out = [p.name for p in (self.model_path, self.voices_path) if not p.exists()]
        try:
            import onnxruntime
            onnxruntime.disable_telemetry_events()
            import kokoro_onnx  # noqa: F401
        except (ImportError, OSError, AttributeError):
            out.append("python package kokoro-onnx (pip install -e .[tts])")
        return out

    def ready(self) -> bool:
        return self._kokoro is not None

    def load(self) -> EngineStatus:
        with self._lock:
            if self._kokoro is not None:
                return self.status
            missing = self.missing()
            if missing:
                self.status = EngineStatus(False, "missing: " + ", ".join(missing), self.variant)
                return self.status
            started = time.monotonic()
            try:
                import onnxruntime as rt
                from kokoro_onnx import Kokoro

                opts = rt.SessionOptions()
                if self.threads > 0:
                    opts.intra_op_num_threads = self.threads
                opts.graph_optimization_level = rt.GraphOptimizationLevel.ORT_ENABLE_ALL
                session = rt.InferenceSession(str(self.model_path), sess_options=opts,
                                              providers=["CPUExecutionProvider"])
                kokoro = Kokoro.from_session(session, str(self.voices_path))
                kokoro.get_voice_style(self.voice)  # fails now, not mid-reply, if the voice is absent
                kokoro.create("Ready.", voice=self.voice, speed=self.speed, lang=self.lang)  # warm-up
            except Exception as exc:  # pragma: no cover - depends on the PC's runtime
                log.exception("Kokoro failed to load")
                self.status = EngineStatus(False, f"load failed: {type(exc).__name__}: {exc}"[:200], self.variant)
                return self.status
            self._kokoro = kokoro
            self.status = EngineStatus(True, "", self.variant, time.monotonic() - started)
            log.info("Kokoro %s loaded in %.1fs (voice %s, %s)", self.variant, self.status.load_s, self.voice,
                     self.lang)
            return self.status

    def synthesize(self, text: str) -> bytes:
        import numpy as np

        if self._kokoro is None and not self.load().available:
            raise RuntimeError(self.status.reason)
        with self._lock:  # one inference at a time; ONNX Runtime already uses every core
            audio, rate = self._kokoro.create(prepare_text(text), voice=self.voice, speed=self.speed,
                                              lang=self.lang)
        if rate != SAMPLE_RATE:  # pragma: no cover - fixed by the model
            raise RuntimeError(f"unexpected sample rate {rate}")
        pcm = np.clip(np.asarray(audio, dtype=np.float32), -1.0, 1.0)
        return (pcm * 32767.0).astype("<i2").tobytes()


def engine_from_config(data_dir: Path, voice_cfg) -> KokoroEngine | None:
    if getattr(voice_cfg, "pc_tts", "kokoro") != "kokoro":
        return None
    directory = Path(voice_cfg.kokoro_dir) if voice_cfg.kokoro_dir else model_dir(data_dir)
    threads = voice_cfg.kokoro_threads or int(os.environ.get("JARVIS_TTS_THREADS", "0") or 0)
    return KokoroEngine(directory, voice_cfg.kokoro_variant, voice_cfg.kokoro_voice, voice_cfg.kokoro_lang,
                        voice_cfg.kokoro_speed, threads)
