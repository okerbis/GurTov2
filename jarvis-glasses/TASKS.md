# Tasks

## User actions (only the user can do these)
| ID | Action | Why |
|---|---|---|
| U-1 | Done: PowerShell audit completed on the PC | keep raw hardware data private |
| U-2 | Done: Windows extras and corrected simulation passed. | local server check |
| U-3 | Keep original app. Pair JARVIS Test separately and test opt-in notifications and reminders | phone client |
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
| U-17 | Done: merged (fast-forward) into `codex/jarvis-windows-validation`, CI passed | branch policy |
| U-18 | On the PC: pull the branch, run `VOICE_SETUP.cmd`, start `VOICE_SERVER.cmd --pair`; share `voice-benchmark.txt` privately | George voice + CPU benchmark |
| U-19 | Keep JARVIS Test 0.2.2. Install **JARVIS Full** with `adb install` (docs/NOTIFICATION_ACCESS.md), pair it, then grant notification access and pick apps | notification access without Play Protect blocks |
| U-20 | In JARVIS Full: Settings → "Speak a test line"; check George plays on the phone and through Bluetooth; try PC off → phone voice | voice validation |
| U-21 | Optional AI: install Ollama + a local model, **or** Claude Code signed in with your subscription, extra usage off, then `enabled`/`subscription_attested` in jarvis.toml (docs/INTELLIGENCE.md); run `python -m jarvis status` | real conversation |
| U-22 | Add priority contacts in Settings; check that triage announces them and stays quiet for group chatter | notification triage |
| U-23 | Install **JARVIS Lens Lab 04** (`JARVIS-Lens-Lab-0.4.0.apk`) and open "מחוות". Pause music, run the mapping wizard, then the locked-screen test, the music hand-back and the voice reply. Copy the report (key names/times only) and share it | gesture mapping + routing |
| U-24 | Update to **JARVIS Full 0.3.1** with `adb install -r` (keeps pairing). Settings → "Glasses tap talks to JARVIS" → teach the gesture. It is off until you turn it on | opt-in glasses talk |
| U-25 | Read `docs/OWNER_ID_RESEARCH.md` and decide the owner-ID question (section 4). Voice through the glasses needs no owner ID; the camera does. The owner ID is a credential — never put it in Git, chat or a screenshot | owner-ID decision |
| U-26 | Optional, your decision: the Bluetooth-snoop-log route to read your own LensMoo account id on your phone (O2 in the research doc). It reads your own traffic but goes against "leave the official app alone" — only if you want the camera over SPP | owner-ID capture |

## Agent backlog (priority order)
0. Triage the Lens Lab 04 gesture report (U-23) and the opt-in talk run (U-24): confirm the learned gesture starts a
   voice command with the screen off, and that a music app cleanly takes the keys back. Promote verified items.
   Then, by the owner-ID decision (U-25/U-26): either Lens Lab 05 (consented one-frame MediaProjection test, no
   owner ID) for camera, or, if the user supplies their account id, the SPP photo/preview path. Voice via HFP/SCO
   (backlog 3) is not owner-gated and can go first. Do not port `p3-companion` (no LICENSE); `beneduzi` is MIT.
1. Triage the phone and PC runs of 0.3.0 (U-18…U-22), then promote verified items in PROJECT_STATE.md.
   Follow-ups: English prompts in the hardware check (`core/HardwareValidation.kt`) · notification context for AI
   only through `SensitiveFilter.forAi` and local-only routing · optional Gmail OAuth (`docs/GMAIL_OAUTH.md`) ·
   stable personal signing key for JARVIS Full updates (`JARVIS_KEYSTORE`, not in Git) · PC-side Hebrew voice if
   ever wanted (Kokoro has none).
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
Memory Vault listing · British English persona · Sprint 5: George voice (Kokoro on the PC, streamed), one-voice
arbitration and fallback, English replies everywhere, JARVIS Full ADB build, plan splitter and model plans, shared
conversation context, local-only memory retrieval, Claude Code subscription provider, notification triage.
