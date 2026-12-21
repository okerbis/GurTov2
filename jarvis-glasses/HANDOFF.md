# Handoff

Last update: 2026-12-21 (sprint deadline 2026-12-26). Branch: `codex/jarvis-windows-validation`. No pull request.
Read AGENTS.md first; PROJECT_STATE.md holds the per-capability matrix.

## Latest field result · 2026-12-21

U-1 and U-10 passed on the PC after a clean checkout and local Pillow setup.
The import failure cleared. Seven read-only probes passed across monitor and window
enumeration, per-display screenshots (dimensions only), Start menu discovery, Chrome
resolution, fixture search and browser detection. Wireless display support was
reported by Windows. Casting and input injection remain untested.

U-12 passed on Windows. The test window was visible and its measured center
moved from primary to secondary and back. Other applications remain untested.

U-2 passed installation and the original local simulation on Windows (9a39b88).
The old demo checked reply types only. Three rotating mock scenes supplied four
captures and confused the garment sequence. The corrected four captures and
outcome checks passed on Linux and Windows (4d0a105). See TEST_REPORT.md.

No Android build tools or APK detected at the checked Windows locations.
Android CI run [50876836830](https://github.com/okerbis/GurTov2/actions/runs/50876836830)
at e32d130 passed JVM test task, debug assembly and APK signature verification.
The debug APK was extracted and checked. See TEST_REPORT.md for its digest.
Next: install on phone, start the Windows server, scan the QR from the PC
loopback page and send a typed status request. Keep QR and codes private.
No Ollama setup required.

## Earlier import failure · 2026-12-21

U-1 succeeded on Windows. The launcher found Git. U-10 stopped at the first Python
import before any desktop metrics. The reported line at the package root matches
the AI subpackage initializer. The upstream files are distinct at `9b2c9a0`.
Copying the AI initializer over the package root in a throwaway checkout reproduced
`ModuleNotFoundError: jarvis.cost_policy`. How the local copy diverged is unknown.
Do not install a cost_policy package, edit the guard or overwrite the existing checkout.

Next: use Git to clone the validation branch into a new directory. From jarvis-glasses,
run `CHECK_WINDOWS.cmd` (optional `--prepare` for missing Pillow in a new local venv).
The launcher keeps partial progress and an exit code. Review SHARE.txt privately.
Expect PASS layout and desktop imports before Win32 probes. If that fails, inspect
the named stage. No private device inventory, screenshots, identifiers or logs in Git.

Changed tools/windows_smoke_test.py, CHECK_WINDOWS.cmd, tests/test_windows_checks.py
and continuity docs. The new preflight passed on a clean Linux source tree. 228 Python
tests passed, including a disposable corrupted-copy reproduction. Simulate and golden
checks passed. Windows retest, phone, glasses and local inference are still pending.

## Earlier Windows validation handoff · 2026-12-21

Base `claude/happy-cannon-oelf0x` at `631428b`. The user observed PowerShell could not
resolve Git, so clone did not run. This does not establish whether Git is installed.
The other location errors follow from the missing checkout and concatenated commands.

1. Download this branch ZIP and extract it. Run `jarvis-glasses\CHECK_WINDOWS.cmd` locally.
   The launcher calls both tools, without Git or an administrator prompt. Close sensitive windows
   first. Review and share only `SHARE.txt` privately. The repository is public.
2. If the full audit is incomplete, inspect `audit-local.log` locally. A limited CIM summary does
   not count as a complete audit. If Python is missing use 3.11+. If Pillow is missing follow the
   README venv instructions. After correcting a failure rerun the launcher.
3. Record actual results only when received. Keep machine identifiers, screenshots, network names,
   paths and raw diagnostic logs out of Git. No Windows, phone or XK capability is verified here.

Changes: launcher, ignored summary, audit output validation and UTF-8 BOM for Windows PowerShell,
newest wildcard report handling, synthetic file fixture, screenshot decoding and dimensions in
memory, private diagnostics and optional move-only Tk probe in place of global Notepad input.
The first run never types or moves windows. Focus, SendInput, close and casting remain untested.

Codex Linux / Python 3.12.16: `python -m pytest -q` 215 baseline, 223 after edits (one dependency
deprecation warning). `python -m jarvis simulate` and `python tools/gen_golden.py --check` passed.
PowerShell syntax parsed with tree-sitter only. No Windows runtime was available. Android unchanged,
not rebuilt. See TEST_REPORT.md. Next agent should triage U-1 and U-10 from actual user output first.

## Current progress
* **Phases 2, 3 and 5 are implemented and pass their automated tests in simulation.** This covers the Python PC agent,
  the Android app, desktop control, gates, AI router, vision, memory, voice text processing and the glasses HAL.
* **Phase 1 audit (U-1) completed on the PC.** Real model performance remains unmeasured.
* **Phase 4 (hardware) is researched and has a validation suite**, but nothing has run on real glasses yet. They have
  not arrived, and the family of the "XK One Pro" unit is unknown.
* **Not run on the real OS or devices:** third-party window placement and input injection, the Android app on the Z Flip 5, and live
  Ollama/Gemini.

## Original development commits (before Windows validation)
| Commit | Content |
|---|---|
| f49219b | errors, config, zero-cost AI router + tests |
| d88d3b2 | colour identification, clothing matching, CVD |
| 6277c53 | memory, Hebrew text/wake word, intents, glasses HAL, LensMoo port (Python) |
| 67a0240 | secure server, agent, desktop control, confirmation gates |
| 0d2b8f5 | close sockets on shutdown so clients reconnect promptly |
| 4c74a3e | Android client: pinned pairing, reconnecting link, Hebrew voice, LensMoo port (Kotlin) |
| 29fe6da | Windows audit + report, hardware validation suite, Windows smoke test, example config, Colab STT notebook |
| baa3da1 | Android: file send to PC, screenshot preview, message size cap |
| 2537658 | Android: fresh LensMoo session per capture, app-owned headset playback (PR #32 findings) |
| 631428b | continuity docs; pairing hint text; config comment |

## Files (where things are)
* Python agent: `jarvis/`, which contains `ai/`, `vision/`, `memory/`, `voice/`, `glasses/`, `security/`,
  `desktop/`, `server/`, `agent.py`, `__main__.py` and `simulate.py`. Its tests are in `tests/`.
* Android app: `android/` (Kotlin, package `com.jarvis.glasses`). Its tests are in `android/app/src/test/`.
* Shared golden vectors: `testdata/` (regenerate with `tools/gen_golden.py`).
* Tools for the user's PC: `tools/windows_audit.ps1` and `tools/audit_report.py`, `tools/windows_smoke_test.py`.
* Test-only tool: `tools/contract_server.py`.
* Configuration: `config/jarvis.example.toml`. The real `jarvis.toml` and `secrets.toml` live in the data dir and
  are never committed.
* Colab: `colab/hebrew_stt_benchmark.ipynb`.

## Original build commands (Linux container)
```bash
V=<python of a venv with: pip install -e ".[dev]">
$V -m pytest -q tests/                                   # 215 passed
$V -m jarvis simulate                                    # ✅ simulation passed
$V tools/gen_golden.py --check                           # golden files current
cd android
JARVIS_PYTHON=$V ANDROID_HOME=/opt/android-sdk ./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
                                                         # APK built; 40 tests passed; lint 0 errors
```
`android/local.properties` (`sdk.dir=...`) is local only and git-ignored.

## Test results
See TEST_REPORT.md.

| Suite | Result |
|---|---|
| Python | 236 passed on the validation branch |
| Android JVM | 40 passed, including 2 Kotlin↔Python contract tests against the real PC server |
| Simulation | passed |
| Lint | 0 errors |

## Known bugs and limitations
* **Never run on the real OS or devices:**
  * Win32 code: SendInput, third-party window placement, Edge kiosk.
  * Android runtime behaviour: Hebrew recogniser and TTS availability, foreground service, Keystore, camera, QR scan.
  * LensMoo SPP and SCO audio.
* Continuous hands-free listening uses Android's recogniser in a loop. Expect start beeps on some devices and extra
  battery use. The physical AI button or push-to-talk avoid it.
* Glasses-routed audio (SCO + MediaPlayer) needs Android 12+. On older Android the toggle falls back to the normal
  speaker.
* Phone-camera capture uses the system camera app, so JARVIS must be in the foreground. A background CameraX capture
  is in the backlog.
* A spoken "yes"/"no" resolves a confirmation only when exactly one is pending. With several pending, the on-screen
  buttons are needed.
* Only the LensMoo family is implemented. TuneBuds/AB Mate and HeyCyan are identified but not driven.
* LensMoo needs the owner ID, and its source is undocumented (HARDWARE_VALIDATION.md section Owner ID).
* PC→phone transfer is not implemented beyond screenshot previews. Phone→PC files are capped at 8 MB.
* WebSocket messages are capped at 12 MiB on the phone (OkHttp closes at 16 MiB of queued data).
* Wireless display: Miracast capability detection only. Casting itself stays manual (Win+K).
* A new PC certificate (deleted data dir) requires re-pairing the phone.
* Debug-signed APK only; no release signing yet.

## Blockers (need the user)
* U-3: install the APK on the Z Flip 5.
* U-4/U-5: the glasses' Bluetooth name, companion app and, for LensMoo, the owner ID.
* U-6/U-7: the privacy decision on cloud images, and the colour-vision type.

The full list with reasons is in TASKS.md.

## First-run checklist (phone + PC)
1. On the PC:
   * Install Python 3.11+, then run `pip install -e ".[windows]"` in `jarvis-glasses/`.
   * Only if a local model is selected, install Ollama and run `ollama pull <model from the audit>`.
   * Run `python -X utf8 -m jarvis serve --pair`.
2. Use the server QR code with a single-use pairing code, valid for 5 minutes.
3. On the phone:
   * Install `app-debug.apk` (allow installs from this source).
   * Open JARVIS, tap "סריקת קוד צימוד" and scan the QR code.
   * Grant the microphone, camera, notification and nearby-device permissions.
4. Try it:
   * Type "מה המצב" (status) and "פתח כרום". The second asks for confirmation on the phone.
   * Tap "מה הצבע?" and photograph a shirt.
   * Tap "צילום מסך".
5. If anything fails, the app's log line and the PC console show an error code (ARCHITECTURE.md section Error model).

## Next recommended actions (agents)
1. Triage the first phone run. Then promote the verified rows in PROJECT_STATE.md.
2. When the glasses arrive, follow HARDWARE_VALIDATION.md.
   * LensMoo family: fix the port against the report.
   * TuneBuds/AB Mate family: port that path from CyanBridge `main`.
3. Make glasses audio the default once `hfp_speaker`/`hfp_microphone` pass.
4. Pick the PC STT model from the Colab benchmark (U-11). Optionally add a PC voice loop.
5. Backlog items 4–8 in TASKS.md.
