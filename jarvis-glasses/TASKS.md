# Tasks

## User actions (only the user can do these)
| ID | Action | Why |
|---|---|---|
| U-1 | Done: PowerShell audit completed on the PC | keep raw hardware data private |
| U-2 | Done: Windows extras and corrected simulation passed. | local server check |
| U-3 | Install the APK on the Z Flip 5; grant microphone, camera, notifications, nearby devices | phone client |
| U-4 | When the glasses arrive: note the Bluetooth name and which official app works with them (LensMoo / TuneBuds / other) | decides the protocol family |
| U-5 | If LensMoo: find the owner ID (see HARDWARE_VALIDATION.md section Owner ID) | required by the handshake |
| U-6 | Decide: may photos/notes ever go to a free cloud model (Gemini)? Default: no | privacy (D-005) |
| U-7 | Choose the colour-vision type (protan / deutan / tritan / unknown) | tailors warnings |
| U-8 | Optional: Gemini key from an AI Studio project **without billing** → `secrets.toml` | free cloud fallback |
| U-9 | Optional: Tailscale sign-in on PC and phone | access away from home Wi-Fi |
| U-10 | Done: Windows read-only checks passed | casting remains untested |
| U-11 | Optional: run `colab/hebrew_stt_benchmark.ipynb` with a few recorded commands | picks the PC STT model |
| U-12 | Run `CHECK_WINDOWS.cmd --move-only` on the extended desktop and observe the return to primary | validates real placement |
| U-13 | Install "JARVIS Test" (staging APK) beside the known-working app; pair from Advanced tools | Sprint 1–4 first run |
| U-14 | Grant notification access (App info → ⋮ → Allow restricted settings if greyed out); pick the apps | Notification Hub |
| U-15 | Allow calendar access; optionally allow exact alarms; install an English (UK) TTS voice | assistant, reminders, voice |
| U-16 | Run the updated PC agent from this branch (for the Memory page and English replies) | `memory.list`, persona |
| U-17 | Decide whether to merge `claude/happy-cannon-oelf0x` into `codex/jarvis-windows-validation` | branch policy |

## Agent backlog (priority order)
1. Triage the first phone run (U-13…U-16), then promote verified items in PROJECT_STATE.md.
   Sprint follow-ups: English text for the PC's fixed intent replies when `reply_lang` is en-GB · Kokoro
   `bm_george` on the PC (Apache-2.0 model, local, free) synthesising WAV that the phone plays, with the phone
   voice as fallback · notification context for AI only through `SensitiveFilter.forAi` and local-only routing ·
   optional Gmail OAuth (`docs/GMAIL_OAUTH.md`) · CI job for the staging APK with a stable signing key.
2. Hardware validation run with the real glasses (HARDWARE_VALIDATION.md); fix the LensMoo path or, if the unit
   is TuneBuds/AB Mate, implement that family from CyanBridge main (AB Mate 0xE1/0xE3 photo path).
3. Route TTS/mic through the glasses (HFP/SCO) once validated; make it the default when it works.
4. Phone camera capture without opening the app (CameraX in the service) if the glasses camera is unavailable.
5. PC→phone file transfer (`transfer.send_to_phone` exists in the risk map; no handler yet).
6. Presentation from a PC folder/PowerPoint export (currently: images sent from the phone or URLs).
7. Optional PC voice loop (faster-whisper + openWakeWord + SAPI) after U-1/U-11.
8. Release signing (local keystore, not in Git) and an installer/startup task for the PC agent.

## Done (this sprint)
AI router + zero-cost enforcement · vision/colour/matching/CVD · memory · Hebrew text + wake word · glasses HAL,
mock, LensMoo port (Python + Kotlin) · secure server, pairing, gates, reconnect · desktop control layer ·
Android app · Windows audit + report · hardware validation suite · smoke test · example config · STT benchmark
notebook · continuity docs · Command Center (staging APK) · Notification Hub · reminders/calendar/briefing ·
Memory Vault listing · British English persona.
