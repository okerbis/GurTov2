# Test report

## 2026-12-28 · [Integrated assistant release](docs/INTEGRATED_RELEASE.md)

PC pytest suite passed 520 tests with one Kokoro model skip and one dependency deprecation warning. Scripted tests cover restricted tool turns, stripped retry, session expiry, derived memory and provider filtering. No Android build, live inference or physical validation in this change.

## 2026-12-28 · Daily 0.6.6 (14)

283 staging JVM tests passed with no skips. New coverage for recognition deadline, stale callbacks and manual end, transport classification, synthetic 4+60 all-keyframe AVC update at packet five. FFmpeg decoded all 64 elementary stream pictures using a fixed decoder test clock. Separately verified recorder timestamps (60 ms to 364 ms at transition), warm-up resize and refusal of later resize. Android mux, preview, physical reconnect and speech engine remain unverified. Offline build excludes lintVitalStaging. Verified update certificate, package, manifest, resources and alignment. PC unchanged.

## 2026-12-28 · Daily 0.6.5 (13) · WhatsApp alerts

279 staging JVM tests passed, zero skips. Six new cases cover 180 reposts, independent voice windows, generic throttling, transfer flags, stale snapshots, self replies and reminder identity. Offline build excluded lintVitalStaging. Verified APK signature continuity, alignment, package and single Daily listener. No physical WhatsApp delivery, TTS, delayed callback or legacy APK test. PC unchanged.

## 2026-12-28 · Daily 0.6.4 signed trial QA

Daily staging JVM 273 passed with zero skips including FFmpeg fixture and Python contract. Reproduced the split-header failure before the preview fix. Verified Kotlin client against Python via loopback TLS with a simulated screen, denial before upload, approval, two synthetic images, pause, resume, next and stop. Python 517 passed, one Kokoro weights skip. UI geometry and reminder SQL checks passed. Offline assembly excluded lintVitalStaging due to unavailable lint dependency. Verified signature continuity, alignment, manifest and resources. APK SHA-256 `0c5044259805f50a28e66657b90affc2fe49071eeb4b74ce0e30ae8db7dfc0d2`. Earlier emulator results below were not rerun.

## 2026-12-28 · Daily 0.6.4 (12) · CAM-01 to CAM-05 implemented, not hardware verified

Automated:
* Python: 517 passed, 1 skipped (Kokoro weights). 22 are new in `tests/test_slideshow.py`. One of them runs over loopback TLS.
* Android JVM, staging Daily: 269 tests, 0 failures, 2 skipped. The branch point had 183.
* `node tools/check_daily_ui.cjs`: 5 geometries, 25 tools, photo button, camera strip. `python tools/check_reminder_sql.py`: pass.
* `:app:assembleStaging`: builds.

Simulated, on an Android 11 x86 emulator:
* `ClipDeviceTest` 5 of 5: real codec, muxer and MediaStore, synthetic video.
* `CameraDeviceTest` 6 of 6: real storage and threads, fake camera. Covers one question, instruction during transfer, location
  removed on export, corrupt data, vision off, album order, lost link, framing refusal.
* Home page drawn with the real page in desktop Chromium at three sizes.

Not run:
* Nothing on the real glasses, phone, Windows PC or TV. No real speech recognition. Live framing pictures were never received.
* The Command Center page does not run in the emulator's old WebView (`replaceChildren` is missing there, also in 0.6.3).
* Phone and PC slideshow code were tested separately, not against each other. Both tests check the same field names.
See [stills and albums](docs/STILLS_064.md), [video and framing](docs/CAMERA_064.md) and [what was built](docs/CAMERA_064_RESULT.md).

## 2026-12-28 · Daily 0.6.4 · Stills and event albums

Planning only. No new runtime results. C17–C25 require distinct evidence for native capture, event source, speech during transfer, offline collection and approved display.
See [stills and albums](docs/STILLS_064.md) and [video and framing](docs/CAMERA_064.md).

## 2026-12-28 · Daily 0.6.4 planning · CAM-01 / CAM-02

User field observation supersedes any inference of video readiness from the automated suite. Preview versus exported playback remains unresolved. No measurements of framing accuracy yet. This change is documentation only.
See the [camera work order](docs/CAMERA_064.md) for acceptance criteria and field tests.

## 2026-12-25 · Combined trial 0.6.3

* 495 Python tests passed, one Kokoro model test skipped without local weights. One anyio deprecation
  warning. Offline check_agent passed, including loopback TLS and a simulated desktop and phone.
  Eight new correction cases initially failed. Regression coverage includes Hebrew cues, indirect speech,
  refusal of a second prompt, reconnect, device isolation and queued job deduplication.
* Android Daily (11) built with Gradle --offline -PjarvisDaily=true :app:testStagingUnitTest
  :app:assembleStaging -x :app:lintVitalStaging. All 183 JVM tests passed including 500 stale card changes.
  Vital lint was excluded because its dependency was unavailable offline. APK v2 certificate matched
  0.6.1. Checked zipalign, manifest, DEX classes and packaged web assets.
* node tools/check_daily_ui.cjs passed five simulated geometries and 20 tools. python tools/check_reminder_sql.py
  passed host SQLite checks of the phone schema, stale updates, rollback, reopen and cancellation.
* Real Windows, models, speech, WhatsApp delivery, Android alarms, WebView rendering, Bluetooth and recording
  remain unverified. No firmware or pairing changes.

## 2026-12-25 · PC trial 0.6.2 with Android Daily 0.6.1

* The combined Daily and audit baseline ran 360 passes and one Kokoro skip. The first six new cases failed
  before the fixes, covering no-op deletes, an interleaved image insert, cache saturation and approval scope.
  Routing regressions covered near-matches and an English volume phrase mistaken for two actions.
* python -m pytest -q tests -rs ran 467 passes, one skip for missing Kokoro weights and one environment
  deprecation warning from the anyio pytest plugin. Network tests use real local TLS/WebSockets with simulated
  devices, providers and desktop actions. Mock model decisions exercise valid, ambiguous, wrong-target,
  malformed, disallowed and unavailable responses. Live model selection accuracy is unverified.
* python -m jarvis simulate and python -m tools.check_agent passed. A separate synthetic queue exercise used
  512 jobs, 512 duplicate IDs, 128 cancellations, two database reopens, intermittent availability and 12
  competing tick loops. All 384 remaining jobs dispatched once. A fixed seed supplied 10,000 malformed strings
  to the plan and single-tool parsers. Neither produced any actions.
* Daily staging Gradle JVM tests passed 168 of 168 with the synthetic AVC fixture and Python contract.
  node tools/check_daily_ui.cjs passed five simulated geometries and 20 tools. These checks do not render
  a real Android screen. No APK was rebuilt for this server-only release.
* Real Windows app control, live Ollama/Claude, phone, microphone, audio, camera, lock screen and Bluetooth
  were not tested. No device qualification changes. See docs/AGENT_TRIAL.md for physical checks.

## 2026-12-24 · JARVIS Daily 0.6.1

* Staging build with jarvisDaily=true, code 10. 168 JVM tests passed, including command parsing,
  missed approvals, offline send-once, ephemeral follow-up, message restrictions, mixed-language
  segmentation and Annex B assembly. Verified v2 signature and continuity with Daily 0.5.0,
  package and launcher, zip alignment, non-debuggable flag, manifest, only the optional Daily
  listener, matching embedded UI assets, and archive byte equality.
* The encoder fixture used FFmpeg testsrc2 at 320x240, 10 fps for two seconds with libx264,
  AUD enabled, two IDRs and B-frames disabled. JARVIS_TEST_AVC pointed at the fixture. The JVM
  test copied 20 pictures through AvcClip. FFmpeg remuxed the copied stream to MP4 and the SHA-256
  of the decoded raw frames matched the original. This did not run Android MediaMuxer or MediaStore.
* 339 Python tests passed. One real Kokoro test was skipped because no model directory was provided.
  The Claude tests used a fake CLI. Intent decisions used mocks. No live subscription was used.
* node tools/check_daily_ui.cjs exercised 20 tools, five geometry configurations and the JS bridge
  with a stub DOM and no GPU. The 25-case field checklist passed its interactive Node smoke test.
* Staging lint was excluded at invocation time. lint-gradle:31.13.2 is missing from the offline cache.
  Unverified on actual devices: Samsung UI, Android speech, real notifications, assistant selection,
  locked-screen microphone, alarms, SPP, media playback, Windows launcher and model quality.

## 2026-12-24 · JARVIS Daily 0.5.0

* Android staging assembled with `-PjarvisDaily=true`. All 152 JVM tests passed. The 11 new tests
  cover Hebrew commands and exclusions, parking levels, note and photo metadata, cue position,
  EAN-8/EAN-13/UPC-A on synthetic labels, product confirmation, price normalization, YUV crops
  and relative brightness. The PC suite had 324 passes and one skip.
* Android Lint could not run. The offline build cache lacks `lint-gradle:31.13.2`. This build used
  `-x :app:lintVitalStaging` for that invocation only. No lint policy change was committed.
* Verified the v2 APK signature, 4-byte alignment, Daily package and launcher, no debug flag,
  app-specific FileProvider, phone scanning activity, no notification listener or location permission,
  compiled feature classes and identical APK inside the fallback ZIP.
  SHA-256 `b5c63a2cd42de483fa9380fd4c490077f37a17e01404da0deef48f0aa95df01c`.
* The separate HTML field checklist passed a script-level test of counters, notes and report generation.
  No real phone or glasses attached. Physical camera focus, decoder output, Bluetooth audio, repeat
  sampling, lock-screen behaviour, state persistence and the manual UI flow need field checks.

## 2026-12-24 · JARVIS Vision 0.4.0

* Staging with `-PjarvisVision=true` assembled. 141 Android JVM tests passed, zero skips or failures.
  Simulated two preview cycles on one authenticated session, cancellation before start, unsuccessful
  stop and decoder failure. Synthetic colour cases cover chroma layout, crop, padded rows, dark
  frames, colour range, request parsing and shopping-list state/round trips.
* PC suite ran with 324 passed and 1 skipped. No live account actions.
* Verified APK v2 signature, 4-byte alignment, application ID, label, icon, provider authorities,
  absent notification listener, compiled classes and ZIP equality.
  APK SHA-256 `eb4ebbeaddab531f0e70c1c3378d02e9902b775315495f2adca8cbfe40a0d590`.
* No physical trial of the new build. Lab camera and battery success is user-reported only.
  MediaCodec image output, repeated colour accuracy, background mic, lock screen, Bluetooth audio
  routing, pairing to a second installation and spoken shopping commands need field verification.

## 2026-12-24 · Lens Lab 06

* Staging assembly passed. 132 Android JVM tests passed with zero failures or skips. Five new tests
  exercise the content-change counter, focus transitions, tap coordinates, letterboxing and pan limits.
* Standalone Lab 06 built, signed and verified (v3 signature, alignment, manifest, numbered resource,
  DEX classes and ZIP equality). Package `com.jarvis.glasses.lenslab06`. Same permissions as Lab 05.
  APK SHA-256 `55778f34efcfc937d5d23222100947f4729bd4f9f61b2f1e62613f79560f0092`.
* User reported seeing a picture in Lab 05. No Lab 06 device test yet. App sharing continuity, timing,
  touch and speech output require a real phone. A change count alone cannot confirm camera motion.
  No direct camera, owner credential or pairing test. No server changes.

## 2026-12-23 · Lens Lab 05

* Android staging built. 127 JVM tests passed, 0 skipped, including 2 Python contracts and 24 glasses
  tests (simulated transport). Eight new tests cover the lab owner gate (3), portrait RGBA crop (3)
  and gesture timing/ambiguity (2). No actual credentials, paired devices or camera used.
* Python: 324 passed, one real-model Kokoro test skipped (no model directory configured).
* Standalone `com.jarvis.glasses.lenslab05` 0.5.0 built with SDK 35. Signature, alignment, DEX entries,
  unexported projection components and permissions checked. ZIP contains an identical APK.
  Delivered APK SHA-256 `2dbb634b9742af3c10bfb65658afce3c7d01c637397060ba9fa7953051496105`.
* Unverified on Android: projection picker, whether the official preview is shareable, crop alignment,
  first-frame timing, idle/lock cancellation, gesture routing and the direct owner response. A non-black
  tile could still be a placeholder. Only compare with a recognizable physical object.

## 2026-12-23 · Lens Lab 0.4.0 + Full 0.3.1 · gestures, opt-in talk, owner-ID research

Linux container. Nothing below ran on the phone, PC or glasses.

| Check | Result |
|---|---|
| Python `pytest -q tests/` with the real Kokoro model | **325 passed**, 0 skipped |
| Android `:app:testDebugUnitTest` | **119 passed**, 0 failed (new: `MediaGesturesTest` 9; `GlassesTest` +2: SPP listen-only, account-id hint) |
| `:app:testStagingUnitTest` | **119 passed** |
| Android `:app:lintDebug` | **0 errors**, 58 warnings (accepted classes: SharedPreferences KTX, static context, setText literals in the Kotlin-built lab/settings UI) |
| `:app:assembleStaging` | `com.jarvis.glasses.test` 0.3.1-test, versionCode 6, apksigner OK (container debug key `cd50c6bb…`) |
| `:app:assembleFull` | `com.jarvis.glasses.full` 0.3.1-full, versionCode 6, listener present, apksigner OK (same key as the delivered 0.3.0 → `adb install -r` updates in place), SHA-256 `245f366bbc260e5dda74d568fab4159883930570f9705827683b8e78bcd310ba` |
| `lenslab/build.sh` | `com.jarvis.glasses.lenslab04` 0.4.0, versionCode 4; permissions BLUETOOTH(+CONNECT), FOREGROUND_SERVICE(+MEDIA_PLAYBACK), POST_NOTIFICATIONS; throwaway-signed, apksigner verified, SHA-256 `fd77f3851805e3549de50246a9ecb6657e4505873f13ca3a8de704a0400a4af1` |
| `android/cc-dev/render-check.js` | **ALL PASSED** (approved UI unchanged; only settings rows added from Kotlin) |

What the gesture tests cover (JVM, no hardware): play/pause/hook map to one TOGGLE signal; next/previous grouping;
immediate and windowed tap counting with timeout and held-key handling, capped at five; gesture encode/decode;
a gesture map that stays empty by default and keeps one gesture per action; the mapping wizard's distinct vs
ambiguous detection and its identifier-free report. The SPP listen test asserts only the prefix is sent (no owner
bind, no new commands) and that pushed node names/lengths are reported.

Not run here: anything on the phone (media-button delivery, locked-screen behaviour, music hand-back, gesture→voice
latency, the VOICE_COMMAND chooser, MediaProjection), the SPP listen result on real glasses, owner-ID acceptance,
camera, and all PC/Windows paths.

## 2026-12-23 · Lens Lab 0.3.0

Android staging assembled. 108 JVM tests passed. Standalone APK signed and verified, Bluetooth permissions only.
Audio focus, pulse playback, output route and hardware button delivery require a phone test. No camera or protocol changes.

## 2026-12-23 · Lens Lab 0.2.0

* Android staging build successful. 108 JVM tests passed including Python contract tests.
* Simulator covers one reconnect, unknown reply, rejection, timeout, success, no subsequent
  clock/media commands and no requests for invalid input. Sampling tests include image edges.
* Independent APK signature verified. Manifest checked for Bluetooth-only permissions, new
  package name and a single-image share filter. No physical install of this version tested.
* User-reported 0.1.0 SPP prefix passed. Owner ID acceptance, display, speaker route, key
  routing and photo import remain unverified on the E13C-3 / Android combination.

## 2026-12-23 · Lens Lab 0.1.0

* Standalone APK built using JDK 17 and Android build-tools 35.0.0. Signature verified by apksigner;
  manifest checked for Bluetooth-only permissions and a separate package. No physical installation tested.
* 19 glasses JVM tests passed including prefix-only probe, timeout stage, authorization gate, fragment
  reconstruction, invalid length rejection and simulated start/packet/confirmed stop. No hardware claims.
* Python suite 324 passed, 1 skipped. Android staging assembly succeeded. 103 Android JVM tests passed including both Python contract tests.
* USB helper PowerShell body exercised with simulated PnP snapshots for added and unchanged devices.
  Windows cmd, real USB, SPP, media codec rendering, camera shutdown and firmware compatibility unverified.

## 2026-12-23 · Windows voice setup recovery

Python 3.15 rejected the requested Kokoro package on the PC. Run VOICE_SETUP.cmd once, then VOICE_SERVER.cmd --pair for Full 0.3.0. The original .venv stays separate. See docs/VOICE.md.
The setup checks for non-silent PCM. ONNX telemetry is disabled via the runtime API before loading Kokoro. The first Claude subscription check now also runs during the first 900 seconds of uptime.
Linux Python 3.12: 324 passed, simulation and golden checks passed. Real model test excluded. Local audio benchmark blocked by telemetry review. Windows setup, real playback and network behaviour remain unverified.

## 2026-12-22 · Sprint 5 (0.3.0): George voice, English replies, notification access, intelligence

Linux container (4-core Xeon 2.3 GHz, Python 3.13, JDK 21, Android SDK 35). Nothing below ran on the user's PC,
phone or glasses.

| Check | Result |
|---|---|
| Python `pytest -q tests/` with `JARVIS_KOKORO_DIR` (real Kokoro fp16 model) | **318 passed**, 0 skipped (without the model: 317 passed, 1 skipped) |
| New Python tests | `test_pc_voice.py` 14 (synthesis, streaming, cancel/replace, cache, Hebrew refusal, protocol), `test_british_persona.py`, `test_intelligence.py` 32 (planner split/validation, one-confirmation plans, partial-failure reporting, rejected plans, model plans, shared history + 15-min reset, memory only for local models, every Claude Code guard against a fake CLI) |
| `python -m jarvis simulate` | passed |
| `tools/fetch_kokoro.py --variant fp16` | both files present, SHA-256 verified |
| `tools/tts_benchmark.py` (bm_george, en-gb) | fp32 load 1.31 s / first 0.82 s / RTF 0.217 · **fp16 1.00 / 0.71 / 0.189** · int8 0.67 / 0.81 / 0.220 |
| Android `:app:testDebugUnitTest` (incl. `PythonContractTest` with the speech round trip) | **98 passed**, 0 failed (new: `VoiceRouterTest` 15, `TriageTest` 9) |
| Android `:app:lintDebug` | **0 errors**, 35 warnings (same accepted classes) |
| `:app:testStagingUnitTest` | passed |
| `:app:assembleStaging` | `com.jarvis.glasses.test` 0.3.0-test, versionCode 5, "JARVIS Test", no notification listener, apksigner OK (this container's debug key), SHA-256 `39b2f591b38d207141c6dab6dd0bc0dda98d2f18843e5134c5546eec5ff92edd` |
| `:app:assembleFull` | `com.jarvis.glasses.full` 0.3.0-full, versionCode 5, "JARVIS Full", listener present, apksigner OK (this container's debug key), SHA-256 `2d98f74c2008856fd67e932659b15cec3046d8af8f555c616eceb65edfcd429d` |
| `android/cc-dev/render-check.js` | **ALL PASSED** (approved UI unchanged; only settings rows added from Kotlin) |
| `ruff --select F,E9` on files changed this sprint | clean (one pre-existing unused variable left in `test_memory_voice_intents.py`) |
| CI workflow YAML (`.github/workflows/jarvis-android.yml`) | parses; adds the full build with package, listener and absent-permission checks |
| CI on `codex/jarvis-windows-validation` at `00a8121` | [run 51017895376](https://github.com/okerbis/GurTov2/actions/runs/51017895376) **success**; artifacts `JARVIS-Test-staging` (zip digest sha256:cc805de0…) and `JARVIS-Full-adb` (zip digest sha256:07b7715e…), signed with CI's own debug key |

Not run here: Windows (`VOICE_SETUP.cmd`, kokoro-onnx on Windows, CPU timings), the real Claude Code CLI (only
`claude auth status`, which makes no model call), Ollama, playback on the phone, Bluetooth, `adb install`, Play
Protect behaviour, real notifications.

## 2026-12-22 · JARVIS Test 0.2.2-test

Play Protect blocked installation of 0.2.1-test on the phone. Keep protection enabled.
Staging now omits the notification listener from the merged manifest and disables its onboarding.
Do not follow older notification access steps. No WhatsApp or email notification reading or replies in Test.
Pair from Settings → Advanced tools. Verify status, Chrome, calendar (optional) and local reminders.
CI checks the packaged manifest for absent listener and present reminder receiver. Phone installation unverified.
The unavailable status is informational only, with no action buttons.

## 2026-12-22 · Staging 0.2.1-test

Build 690a1b4, [CI run 50981919982](https://github.com/okerbis/GurTov2/actions/runs/50981919982): 72 staging JVM tests passed, two Python contract tests skipped (no JARVIS_PYTHON). APK signature and package ID verified. Linux Python suite 246 passed, simulation and golden checks passed.
Downloaded artifact digest matched GitHub. Extracted JARVIS-Test-0.2.1.apk (9,937,865 bytes), SHA-256 dace83e6ae53a9af2cc5c864f63ef43f655b2891da8b78f2b8985544576f9d41.


Added JVM regression cases for selection, secret filtering, group destinations, echo matching and reminder state. CI now checks the staging application ID and signature. Device tests pending for permissions, silent hours, reply action changes and Done. Original app pairing/status/Chrome confirmed by user.

## Sprints 1–4 on `claude/happy-cannon-oelf0x` · 2026-12-21 (Linux container)

| Check | Result |
|---|---|
| Python `pytest -q tests/` | **246 passed** (236 before + 10 in `test_persona_memory_vault.py`) |
| Android `:app:testDebugUnitTest` (incl. `PythonContractTest` against the real Python server) | **69 passed**, 0 failed (new: `AssistantTest` 10, `NotificationHubTest` 12, `AssistFeaturesTest` 7) |
| Android `:app:lintDebug` | **0 errors**, 35 warnings (same accepted classes as below) |
| `:app:assembleStaging` | `com.jarvis.glasses.test` 0.2.0-test, versionCode 2, label "JARVIS Test", launcher `ui.CommandCenterActivity`, signed with this container's debug key; SHA-256 `b83273b68b6bf64955c3057e28b92a6fdcb6f85cf13af235505f29890213af01` |
| `cc-dev/render-check.js` (DEVELOPMENT/TEST data only; headless Chromium, SwiftShader WebGL) | **all passed**: 412×1006 and 360×374 viewports, every state, `<img onerror>`/`<script>` text in labels, replies, rows and actions rendered as text, bridge messages, Flex-mode layout, canvas frozen while paused, no script errors |

Simulated only: notification parsing uses synthetic notifications; the Command Center ran in desktop Chromium,
not Android WebView. Nothing here ran on the Z Flip 5, with real WhatsApp/Gmail/Outlook/Calendar notifications,
the Calendar Provider, AlarmManager, or a real TTS engine. The debug APK built in this container is **not** the
known-working CI artifact below; do not replace that one with it.

## Android build and pairing readiness · 2026-12-21

GitHub Actions run 50876836830 at e32d130 passed :app:testDebugUnitTest,
:app:assembleDebug and apksigner verify. This run did not set JARVIS_PYTHON.
The downloaded ZIP matched the GitHub artifact digest. The extracted debug APK
passed ZIP integrity checks and has SHA-256
`4c4d9a40010dbd93763282c5bd5fe8c8bcac17384aa74d9430d9a70736645847`.

A temporary Linux loopback test loaded the QR page, paired over TLS with a
pinned certificate and confirmed HTTP 403 on code reuse. No handset or LAN
connection tested yet.

## Windows retest at 4d0a105 · 2026-12-21

Corrected simulation passed on the PC, including matching the saved navy shirt
with beige and distinguishing navy from purple. Phone, real AI, voice and glasses
remain untested. The Android workflow passed YAML parsing and shell syntax checks.
First CI attempt stopped before Gradle because sdkmanager was outside PATH. Retry using the preinstalled SDK passed. No APK was present in the checked Windows build location.

## Windows installation and loopback · 2026-12-21

Windows installed the editable package with desktop extras at 9a39b88 and
completed nine replies over loopback. Desktop actions, phone, camera, AI and
confirmation responses were simulated. The old test accepted mismatched colors.

The new mock sequence identifies and saves the same navy shirt, matches beige
pants and compares a separate navy/purple split image. Checks include response
data, saved fact identity and two distinct confirmations. Linux passed 236 tests
(one AnyIO warning), including a regression that rejects the old rotating scenes.
Simulation, golden check and offline wheel build passed. Package metadata now uses
the SPDX string for the existing license. The subsequent Windows rerun passed (see above).

## Windows retest and placement probe · 2026-12-21

U-1 and U-10 passed on the PC after a clean checkout and local Pillow setup.
The import failure cleared. Seven read-only probes passed across monitor and window
enumeration, per-display screenshots (dimensions only), Start menu discovery, Chrome
resolution, fixture search and browser detection. Wireless display support was
reported by Windows. Casting and input injection remain untested.

Linux suite passed 233 tests with one AnyIO deprecation warning. Simulation and golden
checks passed. Five tests cover routing with primary last and negative coordinates,
a no-op move, a changed handle, a single display and isolation from screenshot probes.
U-12 subsequently passed on Windows. The user saw the test window and the
probe confirmed its center on primary, secondary and primary in order. No other
application window was moved. This did not test casting or voice control.

After the audit recommendation fix, 234 Linux tests passed with the same warning.
The added regression covers absent and stopped Ollama when no model is recommended.
Simulation and golden checks passed.

## Earlier follow-up · 2026-12-21

* Actual Windows run from 9b2c9a0: U-1 audit OK. U-10 incomplete at package import,
  **zero desktop checks confirmed**. No conclusion about display capture or routing.
* Linux Python 3.12.16: a temporary tree with the wrong root initializer reproduced
  the original exception. The revised tool flags MisplacedInitializer before loading it.
  `python -I -S -B tools/windows_smoke_test.py --preflight` passed on clean sources.
* `python -m pytest -q`: **228 passed**, one AnyIO deprecation warning. Five new tests
  cover clean, misplaced and missing packages, a simulated backend failure and interrupted probes.
  `python -m jarvis simulate` and `python tools/gen_golden.py --check` passed.
* Updated Windows launcher, optional Pillow setup and Win32 probes await PC execution.
  No new Android build. Do not treat import success as a desktop or glasses test.

## Previous Windows validation branch run · 2026-12-21

Codex reproduced the 215-test baseline on Linux, Python 3.12.16. After edits, `python -m pytest -q`
passed **223 tests** including eight synthetic tests in `tests/test_windows_checks.py`.
The only warning was an AnyIO pytest-plugin deprecation. Simulation and golden vector checks passed.
No Windows hardware, display captures, physical devices, live AI calls or Android builds in this run.
PowerShell parsed with tree-sitter-powershell 0.26.4, which does not verify Windows runtime behavior.

New coverage: BOM and literal wildcard handling, incomplete files, private output, monitor geometry,
no displays, mismatched capture dimensions, failed probes, interactive opt-in and non-Windows guard.
Outstanding: run CHECK_WINDOWS.cmd on the actual PC and review the summary. Do not mark a missing
dependency, unknown Miracast support or partial audit as verified. No SendInput from diagnostics.

## Original build report

Run 2026-12-21 in the Linux build container (Python 3.13, JDK 21, Gradle 8.14.3, Android SDK 35). No Windows PC,
phone or glasses are attached to the container, so every result below is **tested in simulation** unless it says
otherwise.

## Summary
| Suite | Command (from `jarvis-glasses/`) | Result |
|---|---|---|
| Python unit/integration | `python -m pytest -q tests/` | **215 passed** |
| End-to-end simulation | `python -m jarvis simulate` | **passed** (mock glasses → colour → memory → gated desktop command → display) |
| Golden vectors current | `python tools/gen_golden.py --check` | **passed** |
| Android JVM tests | `cd android && JARVIS_PYTHON=<python> ./gradlew :app:testDebugUnitTest` | **40 passed, 0 failed** (stable over repeated `--rerun-tasks` runs) |
| Android build | `./gradlew :app:assembleDebug` | **APK built** (`app/build/outputs/apk/debug/app-debug.apk`, ~9 MB, debug-signed) |
| Android lint | `./gradlew :app:lintDebug` | **0 errors**, 25 warnings (see below) |

`JARVIS_PYTHON` must point at a Python with the agent's requirements; without it the Kotlin↔Python contract test is
reported as skipped (2 of the 40).

## Required test areas → where they are covered
| Area (from the sprint brief) | Python | Android |
|---|---|---|
| AI routing, quota exhaustion, no paid fallback | `test_ai_router.py` (26): local-first, paid never called even if enabled, no paid fallback when free ones fail, Gemini blocked without free-tier attestation / outside allow-list / Vertex, egress guard, rpm/rpd caps, Pacific-midnight reset, 429 → exhausted → local, persisted quota, personal images stay local | — (phone never calls AI providers) |
| Image processing | `test_vision.py` (42): CIEDE2000 reference values, Hebrew colour names, dominant colours, lighting, EXIF, two-item compare, matching, CVD warnings, offline describe | `ColorNamerTest` (golden vectors shared with Python) |
| Hebrew speech pipeline | `test_memory_voice_intents.py`: normalisation, transliteration, wake-word variants/rejection/custom word, speech pipeline with fake STT/TTS engines, intents and slots | `HebrewWakeWordTest` (shared vectors) |
| Memory retrieval | `test_memory_voice_intents.py`: Hebrew prefixes, stopword queries, soft delete/purge, persistence, visual search by colour | — |
| Desktop commands | `test_desktop.py` (31) against `FakePlatform`: app resolution (never raw exec), Start-menu scan, file search/open, window move/close, click bounds, Hebrew typing, hotkeys, media keys, screenshots | — |
| Permission boundaries | `test_server_network.py`: risk classes, auto-approve cannot bypass DESTRUCTIVE/EXTERNAL, FORBIDDEN never asks, reject/expiry, voice "yes" only for a single pending action, one device cannot confirm another's action | `PythonContractTest`: SENSITIVE approve and DESTRUCTIVE reject across the real wire |
| Network disconnect/reconnect | `test_server_network.py`: pinned TLS pairing, wrong fingerprint, revoked tokens, code attempt limit, reconnect keeps state, exactly-once resend, offline outbox, server restart, newer connection replaces older | `NetworkTest` (9): pinning, pairing host fallback, outbox clear, resend without double execution, oversize refusal, 401 stop, wrong cert, 1012 reconnect; `PythonContractTest` (2) against the real Python server |
| Multiple displays | `test_desktop.py`: monitor ordering, pick by index/alias, move window to monitor 2, viewer on a chosen monitor, wireless-display parsing | — |
| Hardware simulation | `test_hardware_sim.py` (25), `test_hardware_validation.py` (13): name classification, nothing VERIFIED before validation, display never assumed, mock fault injection, LensMoo CRC/crypt/framing, session vs simulator, report promotion rules | `GlassesTest` (14): shared vectors, parser, verify, handshake order, battery, photo download, AI button, wrong owner, timeout, link loss, fresh session per capture, failed reopen, missing owner ID |
| PC audit logic | `test_audit_report.py` (5): model tiers, integrated vs dedicated GPU, actions and warnings | — |
| Config safety | `test_example_config.py` (2): example config loads, no secret values in repo configs | — |

## Lint warnings (accepted)
AndroidGradlePluginVersion / GradleDependency / NewerVersionAvailable / OldTargetApi (version nags; upgrading is not
needed for the sprint) · CustomX509TrustManager (intentional: certificate pinning to the PC's fingerprint) ·
SetTextI18n · StaticFieldLeak (the app-scoped `JarvisCore` holds the application context only) · UseKtx.

## Not tested (needs the real device or OS)
| Item | Why not | How it will be verified |
|---|---|---|
| Win32 layer (`desktop/windows_platform.py`): SendInput, windows, monitors, screenshots, Start menu, Edge kiosk | Linux container | user runs `tools/windows_smoke_test.py` (U-10) |
| Windows audit script (`tools/windows_audit.ps1`) | Linux container | user runs it (U-1) |
| Android on the Z Flip 5: SpeechRecognizer/TTS in Hebrew, foreground service, camera, Keystore, QR scan | no phone | install the APK (U-3) and the first-run checklist in HANDOFF.md |
| Real glasses (any family), SCO audio routing, AI button | glasses not delivered | HARDWARE_VALIDATION.md procedure |
| Live Ollama and Gemini | no PC / no key; providers tested against fake HTTP servers | after U-2 / U-8: `python -m jarvis status` and a real question through the app |
| Hebrew STT accuracy on the PC | needs recordings / GPU | `colab/hebrew_stt_benchmark.ipynb` (U-11) |

## Hebrew STT benchmark
Not run yet. Paste the notebook's results table here (model, WER, CER, RTF, intent accuracy) and record the choice in
DECISIONS.md.
