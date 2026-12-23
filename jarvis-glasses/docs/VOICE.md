# JARVIS voice: George from the PC, one voice at a time

Status: **implemented and tested in a Linux container** (real Kokoro model, phone-side logic in JVM tests, PC↔phone
speech round trip through the Python contract server). **Unverified** on the user's Windows PC, on the Z Flip 5
and through Bluetooth glasses.

## How it works

1. The phone sends `speak {id, text, personal}` for each English line it wants said.
2. The PC synthesises it with **Kokoro-82M** (Apache-2.0, local, free) using the voice **`bm_george`**
   (British male), sentence by sentence, and streams `speech` frames back over the existing pinned-TLS
   WebSocket: 24 kHz mono 16-bit PCM, base64, at most 96 000 bytes a frame. `speech_end` closes the line with
   `ok`, `chunks`, `first_ms` and `total_ms`. A newer `speak` replaces the one in flight; `speak_cancel` stops it.
3. The phone plays the frames as they arrive (`voice/AudioTrackSink.kt`, AudioTrack stream mode,
   `USAGE_ASSISTANT`). With "headset audio" on it uses the Bluetooth headset/glasses route.
4. **No overlap**: `voice/VoiceRouter.kt` decides per line: PC or phone, never both. Phone TTS is held while PC
   audio plays, and the next line starts before the hold is released, so the microphone never opens between lines.
5. **Fallback** (Settings → "Phone voice if the PC is unavailable", default on): if the PC has no voice, the link
   is down, the line is Hebrew, or no audio arrives within 5 s, the line is cancelled on the PC and spoken once by the
   phone's English voice (an installed en-GB male voice is preferred). With the fallback off, JARVIS stays silent
   and shows the text.
6. **Cache**: the PC keeps synthesised audio for stock phrases ("Very good, sir." …) on disk
   (`<data dir>\tts-cache`, 64 MB cap, LRU). Personal lines (reminders, notifications, briefings) are never
   cached. Stock phrases are warmed in the background when the server starts.

Hebrew is never sent to Kokoro (the British voice cannot pronounce it); the phone speaks Hebrew if that is needed.

## Set up on the PC (one time)

```
VOICE_SETUP.cmd
```

This uses a separate Python 3.12 environment in %LOCALAPPDATA%\\Jarvis\\voice-py312. When the launcher Python is not 3.12 it installs uv in a temporary environment and downloads a managed 3.12 runtime under Jarvis\\python-runtimes. Keep both folders. The original .venv stays unchanged.
Setup installs the Windows and voice extras, verifies the fp16 model and checks the sample for non-silent audio. The runtime telemetry API is disabled before model loading. Network behaviour on Windows is unverified.
Start the voice-enabled server with VOICE_SERVER.cmd --pair for a new pairing or VOICE_SERVER.cmd afterwards. Stop any earlier server first.

On the phone: Settings → "George voice from the PC" (default on) and "Speak a test line".

## Benchmark (container, 4-core Xeon 2.3 GHz; the user's PC will differ)

| Model | Load | First audio (short sentence) | Real-time factor |
|---|---|---|---|
| fp32 | 1.31 s | 0.82 s | 0.217 |
| **fp16 (default)** | 1.00 s | 0.71 s | 0.189 |
| int8 | 0.67 s | 0.81 s | 0.220 |

RTF 0.19 means one second of speech takes 0.19 s to make. Streaming per sentence means the first sentence plays
while the rest is synthesised. Run `tools\tts_benchmark.py` (VOICE_SETUP.cmd does) and share the text report.

## Settings (`jarvis.toml`, `[voice]`)

`pc_tts = "kokoro" | "off"`, `kokoro_variant`, `kokoro_voice = "bm_george"`, `kokoro_lang = "en-gb"`,
`kokoro_speed`, `kokoro_threads` (0 = all cores), `kokoro_dir`, `tts_cache_mb`.

## Not verified yet

Windows install of `kokoro-onnx` (it bundles espeak-ng), CPU timing on the user's PC, playback on the Z Flip 5,
the Bluetooth/glasses route, and audio focus with music playing.
