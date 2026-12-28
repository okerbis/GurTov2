# Project state — JARVIS Glasses V1

## 2026-12-28 · [Integrated assistant release](docs/INTEGRATED_RELEASE.md)

Development only. PC chat containing remembered tool turns or memory-derived answers now requires loopback Ollama for that context. If unavailable, a retry can see only the current question when history is restricted. This can limit continuity until the coordinator handles missing context. No changes to installed builds or direct Claude mode. Unified Daily results and model-driven follow-ups remain pending.

## 2026-12-28 · Daily 0.6.6 recovery trial

Daily 0.6.5 field failure: FORMAT_CHANGED after four key pictures spanning 60 ms. No reported transfer loss. The precise header change is unknown. 0.6.6 keeps the initial track configuration and carries same-size changes in-band. One early dimension change on an IDR can restart the track. Incompatible updates still stop safely. Preview-only bypasses the clip writer. Hebrew recognition now has a bounded end and ignores stale turns. Reconnect attempts after established sessions keep the existing in-memory factory for transient I/O or timeout errors only. Rejections, manual disconnect, exhausted attempts and process death still require user action. The cause of periodic radio disconnects is unverified.

## 2026-12-28 · Daily 0.6.5 (13) · WhatsApp alerts

WhatsApp repost suppression in RAM, transfer filtering and voice cooldowns. Each named chat gets 15 seconds, generic announcements share 60 seconds. Daily watches one configured contact and one group. While the current alert card is active, request one reminder in ten minutes or mute the group in JARVIS. The reminder checks the matching active key and message fingerprint. Removal, observed self-reply, replacement, disconnect or process death can cancel it. No claim of knowing actual read or reply state. Quiet hours and pending confirmations still take precedence.

## 2026-12-28 · Daily 0.6.4 signed trial QA

Signed trial ready for physical checks. Preview now supplies missing cached AVC parameters to a keyframe after split delivery or queue loss. Recording bytes are unchanged. Added Hebrew album commands, pending-question protection and explicit external vision notice. The fallback photo choice remains accessible during an album. Camera alignment, playback, key routing and display output still require hardware.

## 2026-12-28 · Daily 0.6.4 (12) · CAM-01 to CAM-05 implemented, not hardware verified

| Ticket | State | Still unknown |
|---|---|---|
| CAM-01 frozen video | Code-level causes fixed, checked on an Android emulator | Whether these were the causes on the real glasses |
| CAM-02 framing | Live check, cues for printed codes, colour calibration | Real offset, distance error, comfort |
| CAM-03 stills | Before, during and after instructions, bound to one picture id | Native still quality and delay |
| CAM-04 shutter | Learn, test, unmap, 30 minute mode | Which presses the glasses send at all |
| CAM-05 albums and TV | Local albums, approved slideshow through the PC | Real TV, Windows monitor names |

No hardware evidence level changed. New Android permission: VIBRATE. No new dependency in the app, no cost, no firmware,
pairing or signing change.
See [stills and albums](docs/STILLS_064.md), [video and framing](docs/CAMERA_064.md) and [what was built](docs/CAMERA_064_RESULT.md).

## 2026-12-28 · Daily 0.6.4 · Stills and event albums

Named snapshot memory and talk gesture handling exist. An unnamed shutter with contextual routing, hardware mapping and an ordered TV album are requested, not implemented or hardware verified.
See [stills and albums](docs/STILLS_064.md) and [video and framing](docs/CAMERA_064.md).

## 2026-12-28 · Daily 0.6.4 planning · CAM-01 / CAM-02

Two open physical findings on Daily 0.6.3. Video appears frozen on a single frame. The camera points slightly left of the intended view. Root cause and offset are unmeasured. No fix shipped.
See the [camera work order](docs/CAMERA_064.md) for acceptance criteria and field tests.

## 2026-12-25 · Combined trial 0.6.3

PC correction support from de7886c is integrated with a restricted target set and independent confirmation.
The separate Full notification path was intentionally excluded. Daily uses a single-use local product
offer with generic reminder alerts. No automatic message forwarding. See TEST_REPORT.md for coverage.

## 2026-12-25 · Android Daily 0.6.3 (11)

R-C1 and R-C2 are partial. Implemented a single-use grocery offer, phone-local reminder creation,
bounded edits and cancellation, expiry and invalidation of old action cards, and a manual time menu.
Local reminders work independently of the PC queue. No new permissions, schema change or subscription.
Open work includes real device verification, general dialogue referents and a unified task view with
explicit device ownership. Hardware evidence levels are unchanged.

## 2026-12-25 · PC trial 0.6.2 with Android Daily 0.6.1

Implemented and tested on codex/jarvis-agent-tools-queue. Based on Daily af13866 with the two fixes,
tests, playbooks and design notes from the independent Claude audit ac819f5 ported onto it. Both original
branches are unchanged. R-P0.1–3, R-A1, and initial R-B1/R-B2 are available in the PC server.
See [trial limits and field checks](docs/AGENT_TRIAL.md). No Android changes, new dependencies, model
subscriptions, additional billing, firmware, pairing, signing or evidence-level changes.

## 2026-12-24 · JARVIS Daily 0.6.1

Implemented on the existing Daily package. The home screen has a video entry point, a local
countdown, a Claude menu and 20 manual tools. Short windows retain navigation and approvals.
Video copies the authenticated LensMoo preview to a silent, bounded MP4 with a visible recording
screen. This is not a new glasses firmware capability. Optional notification access uses a
separate Daily service with no persistent inbox. A one-shot follow-up can suggest one item for
explicit approval. Hebrew/English speech is split at script boundaries on the phone.
Optional PC actions cover masked intent classification via loopback Ollama and separate,
confirmed Claude Code questions. Both are off by default in the phone flows that require opt-in.
No hardware evidence levels changed. Field validation is still required. See docs/PHONE_ASSISTANT.md.

## 2026-12-24 · JARVIS Daily 0.5.0

Daily 0.5.0 adds a single Hebrew tools page for local scenarios. Implemented a bounded journal for
named stills from direct glasses preview, spoken parking or object notes, colour reference and
comparison, retail barcode matching with explicit list checks, price comparison, a script reader and
a battery refresh. Product links and script progress are local. No new server action, permission,
vendor command, paid dependency or firmware change. Real-device behaviour is unverified. Earlier
user-reported Lens Lab results remain specific to that app. Automatic whole-cart identification
and desktop job execution are still proposals.

## 2026-12-24 · JARVIS Vision 0.4.0

User-reported on E13C-3 firmware 1.0.0 in Lens Lab: accepted owner authentication, battery percentage
and direct fullscreen preview. No capability promotion. Trial package `com.jarvis.glasses.vision`
is independent of Full and has no notification listener. Settings adds a native session-only LensMoo
connection. Explicit local colour requests reuse the authenticated preview and require idle confirmation
before the answer. The phone samples YUV in the centre. No image upload for this path. A phone-local
shopping checklist supports Hebrew updates and remaining-item queries. Physical verification pending.
[Desktop tasks and cart recognition](docs/DAILY_ASSISTANT.md) remain proposals. No new paid services.

## 2026-12-24 · Lens Lab 0.6.0

Field observation on 05: user reports seeing the image after the one-frame test.
Standalone 06 adds an opt-in 30-second display experiment (up to eight samples per second), a separate
counter while the lab has window focus, last-frame hold, zoom/pan and local spot colour. The counter
measures changes in the crop, not native camera FPS. No video recording, image uploads, new permissions,
changes to Full pairing or hardware capability promotion. Physical verification pending.

## 2026-12-23 · Lens Lab 0.5.0 · implemented, hardware unverified

* Standalone lab only: Android 14+ optional user-approved one-frame preview crop from the official app.
  No microphone, camera, storage or internet permission. No projection components registered in Full.
  The OS picker controls the shared content. Select one app only. No continuous viewer or image upload.
* Lab direct connection: local shape preflight plus a successful owner-only response before the battery
  or preview path. Input stays in memory and clears on pause. The underlying protocol is unchanged.
* Gesture wizard rejects mixed/slow multi-event shortcuts and applies the new timing window in-session.
  Main-app single-key learning remains separate. No new device reports or changes to installed software.

## 2026-12-23 · Lens Lab 0.4.0 + Full 0.3.1 · gestures, opt-in talk, owner-ID research

Field reports folded in: the Lens Lab 0.3.0 media-button test **worked** on the user's unit (E13C-3, fw 1.0.0);
colour-from-image, George voice and notification reading work; the SPP prefix passes; the Device ID is **not** the
owner ID. Nothing new is promoted to a verified hardware capability — these are user reports, not container tests.

New this sprint (all **Implemented + Tested in the container, Unverified on the phone**):

| Capability | Implemented | Tested | Verified on device | Notes |
|---|---|---|---|---|
| Pure-Kotlin gesture model: media-key→signal grouping, tap counting, gesture map, mapping wizard | yes | yes (`MediaGesturesTest`, 9) | no | `glasses/MediaGestures.kt`; no Android types, no identifiers recorded |
| Media-button claim: MediaSession + silent USAGE_MEDIA clip, hand-back when music plays | yes | no (needs a phone) | no | `glasses/MediaButtonClaim.kt`; framework APIs only |
| Lens Lab 0.4.0: gesture map, locked/background test, music hand-back, gesture→voice, VOICE_COMMAND catcher, SPP listen | yes | build + JVM | no | separate package `com.jarvis.glasses.lenslab04`, throwaway-signed |
| Main app opt-in "Glasses tap talks to JARVIS" (default **off**) + learn-gesture | yes | yes (map/prefs JVM) | no | `Prefs.glassesTalk`/`talkGesture`; claims keys only while on; a music app takes them back |
| SPP listen-only mode (prefix, then observe pushed node names/lengths; no new commands, no owner bind) | yes | yes (`GlassesTest`, simulator) | no | `LensMooSession.listen`; may see nothing before owner auth — inconclusive |
| Account-ID format hint after a rejected `102E` (32-hex); never tries variants | yes | yes (`GlassesTest`) | no | `LensMooProtocol.looksLikeAccountId` |
| Owner-ID + camera/voice research (docs only) | yes | n/a | n/a | `docs/OWNER_ID_RESEARCH.md`; voice via HFP/SCO needs **no** owner ID; camera does |

Related models suggest a 32-hex LensMoo account authorization ID. E13C-3 acceptance is unknown. Voice through the glasses as a Bluetooth headset is **not** owner-gated;
the camera over SPP is. `p3-companion` has no LICENSE file — facts only, no code port; `beneduzi` is MIT. No credential extraction. No firmware changes. See `DECISIONS.md`.

Full 0.3.1 (`com.jarvis.glasses.full`, versionCode 6) is signed with the same container key as the delivered
0.3.0, so `adb install -r` keeps pairing and notification access (or fails harmlessly if the CI build is installed).

## 2026-12-23 · Lens Lab 0.3.0

Field report for 02: a selected photo's colour was spoken. Media buttons started music
instead of producing lab events. The About Device identifier was not accepted for reconnect.
No hardware capability promoted. The new lab requests transient media focus, plays quiet
pulses via a foreground AudioTrack and records standard media controls on screen only.

## 2026-12-23 · Lens Lab 0.2.0

Field observation on E13C-3 firmware 1.0.0: the user provided a Lens Lab screenshot showing
SPP and the 0001 / 0002 / 7100 prefix completed. Owner reconnect, battery, camera, buttons and
media transport on this unit remain unverified. No hardware promotion. No authorization ID in Git.
The second lab adds a single owner check, a foreground media-key test and offline colour sampling
for a user-selected or shared picture.

## 2026-12-23 · Lens Lab 0.1.0

E13C-3 firmware 1.0.0 works with the official LensMoo app under an xk one Bluetooth name.
User reports smooth local preview with Wi-Fi and cellular disabled, slightly better stills,
and JARVIS notification audio via the glasses. The actual transport on this model remains unconfirmed.
Implemented manual LensMoo selection, a pre-owner check and an experimental, explicitly authorized
H.264 viewer. No SDK capability promoted. Direct protocol, Android decoder and camera stop on
the device remain unverified. See HARDWARE_VALIDATION.md.

Updated 2026-12-23. Deadline 2026-12-26. Branches `codex/jarvis-windows-validation` and `claude/happy-cannon-oelf0x`
(Sprints 1–4 below; merged into the codex branch on 2026-12-22).

Legend: **Implemented** = code exists · **Tested** = automated tests pass (in a Linux container) ·
**Simulated** = exercised only with mocks/simulators · **Unverified** = never run on the real device/OS.

## 2026-12-23 · Windows voice setup recovery

Python 3.15 rejected the requested Kokoro package on the PC. Run VOICE_SETUP.cmd once, then VOICE_SERVER.cmd --pair for Full 0.3.0. The original .venv stays separate. See docs/VOICE.md.
The setup checks for non-silent PCM. ONNX telemetry is disabled via the runtime API before loading Kokoro. The first Claude subscription check now also runs during the first 900 seconds of uptime.
Linux Python 3.12: 324 passed, simulation and golden checks passed. Real model test excluded. Local audio benchmark blocked by telemetry review. Windows setup, real playback and network behaviour remain unverified.

## 2026-12-22 · Sprint 5 · 0.3.0 (claude/happy-cannon-oelf0x)

User-verified on the Z Flip 5 before this sprint: JARVIS Test 0.2.2 installed, approved Command Center UI, Windows
pairing, Hebrew speech input. Reported problem: replies in Hebrew with a female Android voice. Everything below is
**Implemented + Tested in the container, Unverified on the PC/phone** unless stated.

| Capability | Implemented | Tested | Verified on device | Notes |
|---|---|---|---|---|
| George voice: Kokoro `bm_george` on the PC, streamed PCM to the phone | yes | yes (real model; Kotlin router + contract round trip) | no | docs/VOICE.md; `VOICE_SETUP.cmd` |
| One voice at a time, 5 s first-audio fallback, fallback switch, stock-phrase cache | yes | yes | no | Settings: "George voice from the PC", "Phone voice if the PC is unavailable", "Speak a test line" |
| Phone fallback voice prefers an installed en-GB male voice | yes | no (needs a device) | no | `voice/VoicePick.kt` |
| British English replies by default (PC intents, errors, confirmations; phone local lines, reminders, announcements) | yes | yes | no | Hebrew understood; `reply_language = "he"` restores Hebrew. Hardware-check prompts still Hebrew |
| JARVIS Full (`com.jarvis.glasses.full`) with the notification listener, ADB install | yes | build + manifest checks | no | docs/NOTIFICATION_ACCESS.md; Play Protect outcome over ADB unverified |
| JARVIS Test (staging) without the listener | yes | yes | 0.2.2 yes, 0.3.0 no | 0.3.0-test from this container cannot update the CI-signed 0.2.2 (different key) |
| KDE Connect bridge | evaluated, not adopted | – | – | no documented Windows notification CLI |
| Deterministic multi-step plans, one confirmation, honest partial results | yes | yes | no | `planner.py`, `plan.run` |
| Model plans (JSON allow-list) | yes | yes (stub model) | no | needs Ollama or Claude subscription |
| Conversation context (12 turns, 15-min reset, commands included) | yes | yes | no | |
| Memory Vault retrieval for chat (local models only) | yes | yes | no | |
| Claude Code subscription provider (opt-in, attested, verified sign-in, API keys stripped) | yes | yes (fake CLI) | no | docs/INTELLIGENCE.md; off by default |
| Notification triage (urgent/priority/normal/low, injection flag) | yes | yes (JVM) | no | `notify/Triage.kt` |

## 2026-12-22 · JARVIS Test 0.2.2-test

Play Protect blocked installation of 0.2.1-test on the phone. Keep protection enabled.
Staging now omits the notification listener from the merged manifest and disables its onboarding.
Do not follow older notification access steps. No WhatsApp or email notification reading or replies in Test.
Pair from Settings → Advanced tools. Verify status, Chrome, calendar (optional) and local reminders.
CI checks the packaged manifest for absent listener and present reminder receiver. Phone installation unverified.
The unavailable status is informational only, with no action buttons.

## 2026-12-22 · Windows validation branch

Build 690a1b4, [CI run 50981919982](https://github.com/okerbis/GurTov2/actions/runs/50981919982): 72 staging JVM tests passed, two Python contract tests skipped (no JARVIS_PYTHON). APK signature and package ID verified. Linux Python suite 246 passed, simulation and golden checks passed.


Original phone pairing, status and Chrome launch user-confirmed. Staging 0.2.1-test adds opt-in app selection, pre-storage filtering, reply revalidation and reminder posted state independent of completion. Pending device validation including Android notification behaviour and database upgrade.

## Phase 1 — Environment audit

The Windows launcher and PowerShell audit ran on the PC. Git was detected. The first desktop
run stopped at package import before any Win32 probes. A clean checkout passed imports and all seven read-only probes.
The Windows extras installed and the original loopback simulation ran on Windows. The corrected color scenario also passed on Windows (4d0a105). No glasses capability has been promoted. Hardware inventory is kept out of the public repository.

| Item | State |
|---|---|
| Container audit (Linux build host: Python 3.13, JDK 21, Gradle 8.14.3, Android SDK 35) | done |
| Windows PC audit script + model recommendations | implemented, tested (report logic); **audit passed on the PC** |
| Existing JARVIS code | none found in the repository; the audit script lists JARVIS folders on the PC |
| Hardware of the PC (CPU/GPU/RAM/VRAM/disk/Windows) | audit completed, details private, benchmarks pending |

## Phase 2 — Core
| Capability | Implemented | Tested | Notes |
|---|---|---|---|
| AI router, local-first, strict zero-cost enforcement, quota tracking, no paid fallback | yes | yes (26 tests) | Ollama and Gemini calls tested against fake HTTP only; **live Ollama/Gemini unverified** |
| Image pipeline: decode, dominant colours, lighting warnings, AI description | yes | yes | AI description depends on a local vision model |
| Colour identification (Hebrew names, Ma-hatzeva vocabulary) | yes (PC + phone offline) | yes, shared golden vectors | |
| Clothing matching + colour-vision-deficiency warnings | yes | yes | user's CVD type still to be chosen |
| Local memory (SQLite + FTS5, Hebrew prefixes, images, soft delete/purge) | yes | yes | |
| Hebrew voice: phone recogniser + TTS | yes | protocol only | **unverified on the phone**; Hebrew availability depends on installed engines |
| Configurable wake word (fuzzy, Hebrew/English) | yes (PC + phone) | yes, shared vectors | continuous listening cost/beeps unverified |
| Glasses HAL, mock adapter, LensMoo SPP port | yes | simulated | **unverified on real glasses** |
| Secure phone↔PC link (QR pairing, pinned TLS, hashed tokens, Keystore storage) | yes | yes, incl. Kotlin↔Python contract test | Keystore storage unverified on device |
| Auto-reconnect, outbox, exactly-once, actionable errors | yes | yes (both sides) | |
| Android app (UI, service, camera, file send) | yes | JVM tests + lint (0 errors) | **not yet installed on the phone** |

## Phase 3 — Desktop control
| Capability | Implemented | Tested | Notes |
|---|---|---|---|
| App launching (Hebrew/English aliases, Start-menu scan) | yes | fake platform | Start menu scan and Chrome resolution passed on Windows. Launch unverified. |
| File search/open | yes | yes (real filesystem) | Windows fixture search passed. Shell open unverified. |
| Screenshot + analysis | yes | fake platform | Per-display capture passed on Windows. Only dimensions checked. Analysis unverified. |
| Mouse/keyboard automation | yes | fake platform | SendInput **unverified** |
| Window management, multi-monitor placement | yes | simulated round trip | Enumeration passed on Windows. U-12 passed for the test window on Windows. Other applications untested. |
| Media keys | yes | fake platform | **unverified** |
| Phone→PC file transfer (gated) | yes | server tests | PC→phone: screenshot previews only |
| Browser presentation / glasses image on a chosen screen | yes (kiosk viewer) | viewer + routing tests | Edge kiosk placement **unverified** |
| Wireless display (Miracast) | capability detection only | parser tests | Windows reported support. Casting untested, Win+K manual. |
| Remote access | Tailscale address in pairing QR | unit | needs the user's Tailscale sign-in |
| Confirmation gates | yes | yes | |

## Phase 4 — Hardware research
| Item | State |
|---|---|
| CyanBridge main (TuneBuds/AB Mate) and PR #32 (LensMoo/XKOENPRO) reviewed | done; see HARDWARE_VALIDATION.md |
| Documented vs untested capabilities | recorded per family in `glasses/hal.py` / `Hal.kt` |
| Hardware validation suite | implemented (app-guided run → `hardware.report` → `jarvis hardware`) |
| Which family the user's "XK One Pro" is | **unknown until the glasses arrive** |
| LensMoo owner ID source | **unknown** (upstream requires it; obtaining it is not documented) |

## Sprint 1 — Command Center (`claude/happy-cannon-oelf0x`)
| Capability | Implemented | Tested | Notes |
|---|---|---|---|
| Separate test APK (`com.jarvis.glasses.test`, "JARVIS Test") | yes | built + `aapt2`/`apksigner` checked | installs beside the known-working app |
| Approved holographic UI in a network-blocked WebView, origin-restricted bridge | yes | headless Chromium render check (`cc-dev/render-check.js`): all states, injection, bridge, pause | **unverified on the phone** (WebGL on the Flip 5 GPU, frame rate, heat) |
| States idle/listening/thinking/executing/speaking/success/error/notice from real events | yes | `AssistantTest` (10) | success only after the PC answers the executing request |
| Live transcription (partial results), mic level, TTS-driven reveal | yes | compile + logic | depends on the phone's recogniser/TTS reporting them |
| Labels and pages from real data only | yes | compile; page builders unexercised on device | unknown values say so |
| Flip 5 layouts: main screen, Flex mode, cover screen; IME | yes | browser viewports + fold simulation | **unverified on device** |
| Pause animations in background; low-power mode | yes | render check (paused canvas does not change) | |

## Sprint 2 — Notification Hub
| Capability | Implemented | Tested | Notes |
|---|---|---|---|
| NotificationListenerService + onboarding (incl. restricted settings) | yes | compile | **unverified on device** |
| Per-app selection: WhatsApp (+Business), Gmail, Outlook, Google Calendar | yes | — | |
| Parsing (MessagingStyle, inbox, big text), grouped/updated/dismissed without duplicates | yes | `NotificationHubTest` (12, synthetic data) | real app notification layouts unverified |
| Local storage with retention (1–90 days) | yes | retention unit test | SQLite on device unverified |
| Codes/sensitive items hidden, excluded from AI context | yes | detector + redactor tests | no notification text leaves the phone in this version |
| Notice state on the Command Center; proactive announcements | yes | `AssistantTest` | |
| RemoteInput replies with explicit confirmation, honest status | yes | compile | **unverified** (WhatsApp/Gmail behaviour) |

## Sprint 3 — Personal assistant
| Capability | Implemented | Tested | Notes |
|---|---|---|---|
| Calendar Provider (read-only, explicit permission) | yes | compile | unverified on device |
| Persistent reminders/tasks, Hebrew/English parser, reboot re-arm | yes | `AssistFeaturesTest` (parser) | exact timing only with the exact-alarm permission |
| Memory Vault page ↔ PC (`memory.list`, gated `memory.forget`) | yes | `test_persona_memory_vault.py` | needs the updated PC agent |
| Daily briefing, upcoming appointments, important notifications | yes (local) | briefing test | |
| Proactive alerts, quiet hours, priority contacts | yes | policy tests | |
| Gmail OAuth (optional) | design only | — | `docs/GMAIL_OAUTH.md` |

## Sprint 4 — Voice and personality
| Capability | Implemented | Tested | Notes |
|---|---|---|---|
| Hebrew speech and typing understood | existing | existing | |
| Replies in British English (`reply_lang`) with the JARVIS persona; no humour on sensitive topics | chat replies | persona tests | **fixed PC intent replies are still Hebrew** |
| Never claim success without confirmation | yes (state machine + prompt) | `AssistantTest`, persona test | |
| UK English TTS voice on the phone | yes (system voice) | helper tests | needs an installed en-GB voice |
| Kokoro George voice | **no** | — | planned PC-side synthesis; see TASKS.md |

## Phase 5 — Tests
See TEST_REPORT.md. Sprint branch: Python 246 passed, Android 69 passed, lint 0 errors, render check passed.
Validation branch: Python 236 passed and simulation passed. Android CI passed JVM test task, debug assembly and signature verification at e32d130. Original Android run: 40 passed, lint 0 errors.
