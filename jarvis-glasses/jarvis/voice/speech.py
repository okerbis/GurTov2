"""Speech-to-text and text-to-speech interfaces.

Production speech runs on the phone (Android ``SpeechRecognizer`` and
``TextToSpeech`` with ``he-IL``), which is free and needs no PC resources. The
PC backends below are optional and capability-tested at runtime:

* ``FasterWhisperSTT`` – local Whisper (CTranslate2). Hebrew-tuned checkpoints
  exist (e.g. ivrit-ai); pick the size after the hardware audit.
* ``SapiTTS`` – Windows SAPI voices through PowerShell; Hebrew needs a Hebrew
  voice to be installed (Windows "Speech" language feature). Reported, not assumed.
"""

from __future__ import annotations

import abc
import subprocess
import sys
from dataclasses import dataclass


@dataclass
class Transcript:
    text: str
    language: str
    confidence: float = 1.0


class SpeechToText(abc.ABC):
    @abc.abstractmethod
    def transcribe(self, pcm16: bytes, sample_rate: int = 16000, language: str = "he") -> Transcript: ...


class TextToSpeech(abc.ABC):
    @abc.abstractmethod
    def speak(self, text: str, language: str = "he") -> None: ...

    def available_voices(self) -> list[str]:
        return []


class FakeSTT(SpeechToText):
    """Deterministic STT for tests: returns scripted transcripts in order."""

    def __init__(self, scripted: list[str], language: str = "he"):
        self._scripted = list(scripted)
        self._language = language

    def transcribe(self, pcm16, sample_rate=16000, language="he"):
        if not self._scripted:
            return Transcript("", self._language, 0.0)
        return Transcript(self._scripted.pop(0), self._language, 0.95)


class FakeTTS(TextToSpeech):
    def __init__(self):
        self.spoken: list[tuple[str, str]] = []

    def speak(self, text, language="he"):
        self.spoken.append((text, language))


class FasterWhisperSTT(SpeechToText):  # pragma: no cover - optional heavy dependency
    def __init__(self, model: str = "small", device: str = "auto", compute_type: str = "default"):
        try:
            from faster_whisper import WhisperModel
        except ImportError as exc:
            raise RuntimeError("faster-whisper is not installed (pip install faster-whisper)") from exc
        self._model = WhisperModel(model, device=device, compute_type=compute_type)

    def transcribe(self, pcm16, sample_rate=16000, language="he"):
        import numpy as np

        audio = np.frombuffer(pcm16, dtype=np.int16).astype(np.float32) / 32768.0
        segments, info = self._model.transcribe(audio, language=language[:2], vad_filter=True)
        text = " ".join(s.text.strip() for s in segments).strip()
        return Transcript(text, info.language, float(getattr(info, "language_probability", 1.0)))


class SapiTTS(TextToSpeech):  # pragma: no cover - Windows only
    """Uses System.Speech via PowerShell: no extra Python packages."""

    def available_voices(self) -> list[str]:
        if sys.platform != "win32":
            return []
        script = ("Add-Type -AssemblyName System.Speech; "
                  "(New-Object System.Speech.Synthesis.SpeechSynthesizer).GetInstalledVoices() | "
                  "ForEach-Object { $_.VoiceInfo.Name + '|' + $_.VoiceInfo.Culture }")
        out = subprocess.run(["powershell", "-NoProfile", "-Command", script], capture_output=True, text=True,
                             timeout=20)
        return [line.strip() for line in out.stdout.splitlines() if line.strip()]

    def hebrew_voice(self) -> str | None:
        for v in self.available_voices():
            name, _, culture = v.partition("|")
            if culture.lower().startswith("he"):
                return name
        return None

    def speak(self, text, language="he"):
        voice = self.hebrew_voice() if language.startswith("he") else None
        if language.startswith("he") and not voice:
            raise RuntimeError("No Hebrew SAPI voice installed: add the Hebrew speech pack in Windows settings")
        select = f"$s.SelectVoice('{voice}'); " if voice else ""
        script = ("Add-Type -AssemblyName System.Speech; $s = New-Object System.Speech.Synthesis.SpeechSynthesizer; "
                  f"{select}$s.Speak([Console]::In.ReadToEnd())")
        subprocess.run(["powershell", "-NoProfile", "-Command", script], input=text, text=True, timeout=120,
                       check=True)
