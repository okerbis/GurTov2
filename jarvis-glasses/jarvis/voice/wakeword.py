"""Configurable wake-word detection.

Three interchangeable triggers (see ARCHITECTURE.md §Voice):

* ``TranscriptWakeWord`` – fuzzy match on speech-recognition text. Works for
  Hebrew today with Android's recogniser; costs battery when listening
  continuously.
* ``OpenWakeWordDetector`` – on-device acoustic model (openWakeWord, Apache-2.0)
  for the PC microphone; custom phrases can be trained on Colab.
* Physical glasses button events (LensMoo ``C001``) – delivered by the HAL and
  treated as an always-on wake trigger. Upstream reports no on-device wake word.
"""

from __future__ import annotations

from dataclasses import dataclass

from .hebrew import normalize, similarity


@dataclass
class WakeResult:
    detected: bool
    phrase: str = ""
    score: float = 0.0
    remainder: str = ""


class TranscriptWakeWord:
    def __init__(self, phrases: list[str], threshold: float = 0.78, search_window: int = 3):
        if not phrases:
            raise ValueError("at least one wake phrase is required")
        self.phrases = phrases
        self.threshold = threshold
        self.search_window = search_window  # wake word must be within the first N words

    def detect(self, transcript: str) -> WakeResult:
        words = normalize(transcript).split()
        best = WakeResult(False)
        for phrase in self.phrases:
            n = max(1, len(normalize(phrase).split()))
            for start in range(0, min(self.search_window, max(1, len(words) - n + 1))):
                candidate = " ".join(words[start : start + n])
                score = similarity(candidate, phrase)
                if score > best.score:
                    rest = " ".join(words[start + n :])
                    best = WakeResult(score >= self.threshold, phrase, score, rest)
        if not best.detected:
            best.remainder = ""
        return best


class OpenWakeWordDetector:  # pragma: no cover - needs the optional package and audio hardware
    """Thin wrapper; install with ``pip install jarvis-glasses[voice]``."""

    def __init__(self, model_paths: list[str], threshold: float = 0.5):
        try:
            from openwakeword.model import Model
        except ImportError as exc:
            raise RuntimeError("openwakeword is not installed (pip install openwakeword)") from exc
        self._model = Model(wakeword_models=model_paths)
        self.threshold = threshold

    def process(self, pcm16_frame) -> WakeResult:
        scores = self._model.predict(pcm16_frame)
        name, score = max(scores.items(), key=lambda kv: kv[1]) if scores else ("", 0.0)
        return WakeResult(score >= self.threshold, name, float(score))
