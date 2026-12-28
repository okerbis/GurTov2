# Handoff

## 2026-12-28 · [Integrated assistant release](docs/INTEGRATED_RELEASE.md)

Do not request another incremental field install. Follow the integrated release plan first. Next implement the Daily-to-PC action receipt contract and integration tests for Hebrew follow-ups, stale results and independent approval. Earlier field instructions below are historical.

## 2026-12-28 · Daily 0.6.6 recovery trial

Update Daily in place to build 14. Keep PC 0.6.4. Field retest: start the independent live-only viewer, stop it, then record ten seconds of motion. Compare gallery playback with preview and collect the new short report on failure. From home ask למה הסרטון לא נשמר? for the last local fixed result. Try a short Hebrew command, manual end, and a Bluetooth interruption after successful authentication. No firmware or pairing changes.

## 2026-12-28 · Daily 0.6.5 (13) · WhatsApp alerts

Update Daily in place. Keep PC 0.6.4. Disable notification access for legacy JARVIS listeners before field testing. The English 'sir' WhatsApp line is from the general listener, absent from the Daily APK. The shared code changes only apply to other editions when rebuilt. Do not remove or re-pair devices.

## 2026-12-28 · Daily 0.6.4 signed trial QA

Use branch `codex/jarvis-camera-064-qa` based on Claude's 3f51b80. Signed Daily build 12 matches the previous Daily signing certificate. Update in place, preserve pairing and albums. Use the matching PC folder for TV. Start with C06/C07 on a moving scene and compare live preview with the saved silent MP4. If either freezes, collect the counter report. Then check framing, photo transfer, media key ownership and the TV approval flow. The older build notes below describe Claude's environment only.

## 2026-12-28 · Daily 0.6.4 (12) · CAM-01 to CAM-05 implemented, not hardware verified

Branch `claude/jarvis-camera-064-impl`, from `bc5cde3`. Not merged, no APK published. For Codex:

1. Review, then build with the authorised signing setup: `:app:testStagingUnitTest :app:assembleStaging -PjarvisDaily=true`.
   The APK built here uses this container's own key. Do not hand it out as an update.
2. The TV show needs the PC code of this branch. An older PC keeps working and the phone says that TV is unavailable.
3. Physical C06 to C25 are all open. Start with C06 and C07. The recording report button copies counters only, no
   pictures, and says which stage stopped if video still freezes.
4. `JarvisCore.lens` (`CameraLease`) is the only way to use the glasses camera. New camera code must take a ticket and
   release it in `finally`.
5. A spoken yes goes to one owner at a time: PC approval, then framing screen, then camera. Keep that order in `sendText`.

Rollback: install 0.6.3 again. That needs an uninstall because of the lower version code, which deletes Daily's local
data and albums. Save wanted album pictures to the gallery first. On the PC, run the 0.6.3 folder again.
See [stills and albums](docs/STILLS_064.md), [video and framing](docs/CAMERA_064.md) and [what was built](docs/CAMERA_064_RESULT.md).

## 2026-12-28 · Daily 0.6.4 · Stills and event albums

Read both camera work orders before coding. Keep CAM-01 first. Add CAM-03 still capture, CAM-04 opt-in key mapping and CAM-05 offline album plus confirmed presentation. Share framing and exclusive camera ownership with CAM-02. Work from this branch tip, not the earlier planning commit.
See [stills and albums](docs/STILLS_064.md) and [video and framing](docs/CAMERA_064.md).

## 2026-12-28 · Daily 0.6.4 planning · CAM-01 / CAM-02

Start with CAM-01 video diagnostics and a failing motion regression. Then implement CAM-02 framing confirmation. Preserve the 0.6.3 baseline. Work on a separate implementation branch from this handoff.
See the [camera work order](docs/CAMERA_064.md) for acceptance criteria and field tests.

## 2026-12-25 · Combined trial 0.6.3

The PC 0.6.3 archive supersedes the previous PC recommendation for testing conversational corrections.
Extract separately, run CHECK_AGENT.cmd, then stop the old server and use VOICE_SERVER.cmd.
Ported the PC work and tests from claude/jarvis-agent-capabilities de7886c. Explicit corrections
can reissue an app, file search or screen move within 15 minutes. Each runs fresh policy checks.
Try opening Chrome, correcting to Spotify and declining the second prompt. This does not undo Chrome.
Daily excludes JarvisNotificationService. Keep DailyMessageService and the bounded follow-up path below.
Do not copy full notification bodies into reminders. Daily still works with the previous PC build.

## 2026-12-25 · Android Daily 0.6.3 (11)

The Android update is standalone. PC 0.6.2 remains compatible. See [phone guide](docs/PHONE_ASSISTANT.md).
This is a narrow R-C1/R-C2 trial. A known grocery from the latest eligible alert can become a phone
reminder or a shopping-list entry. Each action needs an explicit choice. Corrections operate on the
same unposted row. A reminder may also be edited manually from the phone list. Fields to check later
are actual Android alarm timing, notification channel access, lock screen privacy, talkback, live
WhatsApp updates and mixed-language speech. Do not change the signing identity, pairing or firmware.
The app handles phone reminders before reaching the PC. The prior PC command examples target the PC
protocol and are not a guarantee that the phone forwards the same wording.

## 2026-12-25 · PC trial 0.6.2 with Android Daily 0.6.1

Use the new PC folder and existing Daily app. Run CHECK_AGENT.cmd, then stop the previous server and run
VOICE_SERVER.cmd. No need to pair again on the same PC profile. The optional --ollama diagnostic evaluates
three synthetic queries without taking action. For the scoped workflow, rollback and test phrases see
[AGENT_TRIAL.md](docs/AGENT_TRIAL.md). The older audit below describes a different branch point.

* Compare against af13866, not the older 943bc31 audit base. Both of Claude's concurrency fixes were ported.
* Preserve the per-plan grant, strict device-bound boolean approvals, bounded duplicate suppression and the
  separation of deterministic, resolver, planner, notification and deferred tools.
* Test a real restart with a neutral reminder, a denied delayed launch, mixed Hebrew and English and the
  lock screen. Validate actual Windows postconditions (R-A4) before claiming launch success. Next consider
  R-C1 for explicit clarifying turns and referents. No PR or development branch merge was made.

## 2026-12-24 · Independent audit & agent design · branch `claude/jarvis-agent-audit` (separate; NOT merged into dev)

An independent QA/security audit + architecture/research pass. **Branch is deliberately separate** from
`claude/happy-cannon-oelf0x`; it was **not** merged or force-pushed over the dev branch. No firmware, pairing,
Android UI or signing changed.

**Code changes (two safe, server-side fixes, both fail-safe, both regression-tested):**
* **AUDIT-1** `jarvis/agent.py`: the plan `PlanGrant` is now threaded **by value** through `run_intent`/`_guard`; the
  shared `Session.grant` field was **removed**. Fixes a race where two overlapping plans on one device could clobber
  each other's approval (reproduced: 3 vs 2 confirmations). Fails safe — never executes an unapproved action.
* **AUDIT-2** `jarvis/server/app.py`: `_process` releases the `ReplyCache.in_progress` dedup marker in a `finally:`,
  so a message cancelled mid-flight (disconnect/shutdown) doesn't pin its id forever and silently drop the resend.
* `tests/test_audit_regression.py` (21 tests): grant isolation, overlapping-plan confirmation count, cancel-releases-
  marker, injection-as-data, Hebrew/English/mixed/ambiguous routing, multi-turn context + TTL reset.
* One existing assertion updated: `test_intelligence.py::test_split_plan_runs_with_one_confirmation` now checks
  `not hasattr(session, "grant")`.

**New docs (deliverables):** `AUDIT_REPORT.md` (findings + verified defences + nits), `AGENT_ARCHITECTURE.md`
(tool registry, NL resolver, dialogue state, persistent task queue, personal-assistant design — all DESIGN, grounded
in the code), `QA_TEST_RESULTS.md` (actual run logs), `OSS_RESEARCH.md` (MCP, Agent Skills, openWakeWord, LiveKit,
mem0/Letta, promptfoo — licences/fit/cost), `FEATURE_ROADMAP.md` (prioritised). Five reusable `skills/*/SKILL.md`
playbooks (Claude Code + Codex), pointed to from `AGENTS.md`.

**Verified this session (ACTUAL):** Python **345 passed, 1 skipped** (Kokoro weights absent) · Android
`:app:testStagingUnitTest` **119 passed, 0 failures** · empirical AUDIT-1 old-vs-new **3 vs 2** confirmations.
**Not run here:** real Windows desktop control, live Claude Code subscription, Kokoro TTS, glasses/BLE — unchanged by
this audit; still hand-verify on hardware.

**Headline for the next agent:** the safety architecture is sound — no path found to spend money, escalate privilege,
run an unapproved tool, or obey a notification as a command. Next highest-value work is `FEATURE_ROADMAP.md` **R-A1
(Tool Registry)** → **R-B1 (task queue)** → **R-B2 (NL→tool resolver)**. Keep the §6 invariants in
`AGENT_ARCHITECTURE.md` green. The P0 nits (R-P0.1/2/3) are tiny and safe to pick up first.

---

## 2026-12-24 · JARVIS Daily 0.6.1

Use the single Daily 0.6.1 APK, code 10. Keep Full and Lens Lab installed. The optional Daily
listener supersedes the earlier listener-free trial. It does not use the Full archive or read
previous alerts. Start with the built-in follow-up demos and manual timer, then connect glasses.
Test a five-second recording, cancellation, another colour request and return from lock.
Test real alerts only with the user's own selected names and permission. Check the System TTS
engine for both languages first. Voice and display name filters are not identity checks.
The optional Windows archive uses the existing environment. DAILY_CLAUDE.cmd prompts once for
the current run and restricts Claude Code to approved questions. The old launcher remains usable.
Read docs/PHONE_ASSISTANT.md before testing. Do not commit identifiers, signing keys or media.

## 2026-12-24 · JARVIS Daily 0.5.0

Install just Daily for this batch. Package `com.jarvis.glasses.daily` has an eye inside a D.
The prior Vision signing key was unavailable. Leave Full, Vision and Lens Lab intact. Only one app
should hold the media key or glasses camera at a time. Daily starts with fresh private state. No
notification listener. A separate PC pairing is optional for supported George speech.

* Start in Workspace / Daily. Try parking, object recall, a short script, unit prices, shopping,
  phone barcode recognition and a restart. The camera is not needed for text commands.
* Close other camera clients. Connect glasses with an already verified ID entered locally.
  Test battery, colour reference, comparison, named frame capture and barcode. Check two consecutive
  commands. Try tap-to-talk unlocked first and then in a pocket. Report symptoms without identifiers.
* For hardware and privacy limitations see [daily scenarios](docs/DAILY_ASSISTANT.md).
  No credentials, field photos or real device results belong in Git.
* Build with `gradle -PjarvisDaily=true :app:testStagingUnitTest :app:assembleStaging` on a provisioned
  Android 35 setup. A new signing certificate cannot update the installed trial. Keep local signing
  material private and reuse the original Daily certificate for later updates.

## 2026-12-24 · JARVIS Vision 0.4.0

The user reports that direct authenticated battery and full-screen preview in Lens Lab worked on
E13C-3 firmware 1.0.0. The dark scene was a black target. No new ID research or vendor contact needed.
Preserve Full for notifications. Keep the working Lab until the trial succeeds. Avoid simultaneous
media-key claims and close competing camera clients. No firmware changes.

* Install the separate Vision trial. Test Settings / LensMoo glasses / What colour? first, then a second
  target without reconnecting. Check service stop, cancellation, battery, no unsolicited preview and no
  phone camera fallback on decode failure. Do not request IDs, device logs or private images.
* Enable Glasses tap talks to JARVIS and teach the gesture. Ask `איזה צבע זה?` and test the phone
  unlocked first, then locked. Compare mic source and output. George needs separate PC pairing in
  Advanced tools. Use a fresh code on the running PC pairing page. Do not clear the Full pairing.
* Test Workspace / Shopping list. Restart and confirm the checks remain. See
  [daily scenarios](docs/DAILY_ASSISTANT.md) for voice examples and future work.
* Build from android with `gradle -PjarvisVision=true :app:testStagingUnitTest :app:assembleStaging`.
  The trial uses the local debug signature. Keep private keys outside this repository.

## 2026-12-24 · Lens Lab 06

Field update: the user saw a picture in Lab 05. This is evidence for a shared preview still.
There is no new evidence for a direct session, account authorization, stream continuity or the camera resolution.

* Keep Full and LensMoo installed. A separate Lab 06 package and numbered launcher icon distinguish
  it from the older labs. Each package has independent preferences. Keep Lab 05 until the new one works.
* Optional 30-second motion test. Hold the phone upright, choose the LensMoo app only in the Android
  picker, keep the preview visible for 5 seconds, switch back to the lab, then wave a hand across the
  glasses' field of view. Ask if the hand appeared after switching and for the in-lab changes count.
  No screenshot, identifiers or credentials needed. Repeated frames, black frames, UI transitions and
  a static scene make the count inconclusive. Prefer the user's own observation of deliberate movement.
* Tap the tile to stop projection and check that spot. The zoom button cycles 1×, 2×, 3×. Drag to pan.
  A local English phone voice, if present, announces the result. No PC connection. The single-frame
  option retains the Lab 05 timing. Recheck with the same target if the motion test looks stale.
* The independent Bluetooth path is unchanged. Only a confirmed, legitimately provisioned ID may
  be checked locally. Ask solely for accepted/rejected/unknown. Never ask the user for logs or the ID.

## 2026-12-23 · Lens Lab 05 · next field check

Start with standalone 0.5.0. Leave Full and the existing phone/PC pairing alone. No identifier needed.
1. In portrait, aim at a bright familiar object and open live preview in LensMoo. In Lab 05 choose the first
   action and select **only LensMoo** in Android's sharing picker. Cancel if only full display is available.
   Keep the preview visible for 12 s, then return to the lab. Ask for a description only (object visible,
   wrong tile, dark, cancelled or timeout). The crop is a layout estimate, not proof of camera access.
2. Pause music and run gesture mapping in Lab 05. Wait a second between performing each gesture and Next.
   Copy the key report. Try the locked test separately. A lab voice response uses phone TTS, not George.
3. Direct Bluetooth tests are independent and require closing LensMoo. No more Device ID trials.
   The related-model account ID format remains a hypothesis for this firmware. Do not solicit an ID,
   log, account screenshot, or credentials. No acquisition tooling, vendor contact or firmware changes.
4. If the crop is good, next consider a user-controlled magnifier. If misaligned, adjust the crop first.
   Do not infer that a black crop proves capture protection. No hardware capability promotion.

## 2026-12-23 · Lens Lab 0.4.0 + Full 0.3.1 · what this sprint did (supersedes older unverified statements)

Built on the field reports above. All container-verified unless noted; nothing ran on the phone, PC or glasses.

**Done:**
* **Gesture model** (`glasses/MediaGestures.kt`, pure Kotlin, 9 JVM tests): media keys → signals (play/pause/hook =
  one TOGGLE), tap grouping (immediate or windowed with a per-tap-key fallback), a gesture map empty by default, and
  a mapping wizard that flags which gestures can be told apart. Records key codes and times only — no identifiers.
* **Media-button claim** (`glasses/MediaButtonClaim.kt`, framework APIs only): a MediaSession plus a short silent
  `USAGE_MEDIA` clip to become the media-button target without taking audio focus; reports when a music app takes the
  keys back; optional re-claim when music stops.
* **Lens Lab 0.4.0** (`com.jarvis.glasses.lenslab04`): gesture-mapping wizard; a 3-minute foreground
  `mediaPlayback` service logging taps with screen-on/locked/background flags; a music hand-back test; a
  gesture→"Yes, sir?" latency demo; a `VOICE_COMMAND` catcher (headset long-press); and an **SPP listen-only** mode
  (prefix, then observe pushed node names and lengths — no owner bind, no new commands).
* **Main app opt-in** "Glasses tap talks to JARVIS" (default **off**; `Prefs.glassesTalk`/`talkGesture`): teaches one
  gesture, then that gesture calls `pushToTalk()`. JARVIS holds the keys only while on and lets a music app take them
  back. Full bumped to 0.3.1 / versionCode 6, same container key as the delivered 0.3.0 (`adb install -r` keeps
  pairing, or fails harmlessly on a CI-signed install).
* **Owner-ID + camera/voice research** (`docs/OWNER_ID_RESEARCH.md`, docs only): the leading hypothesis is a **32-hex
  LensMoo account id** (two public sources + a second user-supplied report), not a device code — consistent with the fact the
  Device ID failed. **Voice through the glasses (HFP/SCO mic, A2DP speaker) needs no owner ID; the camera over SPP
  does.** Use only a documented, authorized source for an account identifier.
  `p3-companion` has **no LICENSE file** (facts only, no port); `beneduzi` is MIT. After a rejected `102E` the lab
  only hints at the 32-hex format; it never tries variants, binds, unbinds or touches the pairing.

**Verified this sprint:** Python 325 passed · Android 119/119 debug and staging · lint 0 errors · staging + full +
lab APKs built and signed · render check ALL PASSED. Hashes in TEST_REPORT.md.

**Remaining blockers (need the phone/user):** real media-button delivery and the gesture map; locked-screen and
background delivery; the music hand-back; gesture→voice latency; the `VOICE_COMMAND` chooser; the SPP listen result;
owner-ID acceptance; camera. And all PC/Windows paths.

**Next agent:** triage U-23/U-24 (gesture report, opt-in talk) and promote what the phone confirms. By the owner-ID
decision (U-25/U-26): voice-first over HFP/SCO (not owner-gated) can ship first; for camera, prefer a consented
one-frame MediaProjection test (Lens Lab 05, no owner ID) before any SPP photo/preview that needs the id. Do **not**
port `p3-companion` (no LICENSE); use `beneduzi` (MIT) and CyanBridge (Apache-2.0), each with its notice. No firmware
changes; never derive, guess, capture or commit the owner ID. See D-028…D-031.

## 2026-12-23 · Dedicated Owner ID research workstream

Run in parallel with gesture integration. Investigate documented ownership provisioning, official pairing/account recovery, public protocol implementations and related hardware families. Compare identifier semantics, firmware compatibility and evidence quality. Explore independent camera integration alternatives, including user-consented Android screen capture where supported. Deliver ranked hypotheses, source links, reversible validation steps, risks and prerequisites. No vendor/developer contact, credential guessing, firmware flashing or changes to the working pairing. Keep research separate from production changes and distinguish confirmed results from hypotheses.

## 2026-12-23 · Latest real-device results and next sprint (supersedes older unverified statements)

User reports Lens Lab 0.3.0 button test **worked** on XK One Pro 18, E13C-3, firmware 1.0.0, LensMoo. Exact key codes, gesture mapping, locked-screen/background behavior and exclusive media routing remain unverified. Earlier imported-image color speech worked; earlier button test did not and gestures triggered music. User also reported George voice and notification reading working. SPP probe passed before owner authentication; Device ID did not establish authorization. Official app live preview reportedly works offline. Direct camera access remains unverified.

Next agent: read AGENTS.md and current code; reconcile PROJECT_STATE.md and TASKS.md with these field reports. Prioritize gesture mapping, background/locked-screen tests, opt-in media session routing and connecting a verified gesture to JARVIS voice conversation. Keep working Full app and pairing intact; use separate lab build first. Compare public sources https://github.com/Zdycomp/p3-companion and https://github.com/beneduzi/xk-one-pro-sdk and CyanBridge PR 32; verify compatibility and licenses before porting. Investigate documented owner provisioning and legitimate local pairing/account export options; do not contact vendor or developers (explicit user preference). Do not assume hardware ID equals owner ID or publish credentials. No firmware changes. Build/test next APK and update handoff with actual results and remaining blockers.

## 2026-12-23 · Lens Lab 0.3.0

Install JARVIS Lens Lab 03 alongside the earlier builds. Use the top photo/buttons tool.
No SPP probe, credential or firmware changes needed. Pause other players, lower media volume
and start the 30-second test. Check where the pulses play. Try the right touch area once,
twice and three times with gaps. Capture the reported output and events. Bluetooth output
does not identify a specific pair or establish who receives media keys. Android may route
keys to another player. Camera-button and proprietary firmware controls are out of scope.
Finish releases focus, session and playback. Phone validation still required.

## 2026-12-23 · Lens Lab 0.2.0

Use JARVIS Lens Lab 02, package com.jarvis.glasses.lenslab02, installed beside the first test build.
Run bash android/lenslab/build.sh with the same SDK, Gradle and JDK requirements as 0.1.0.
Read HARDWARE_VALIDATION.md before testing. For owner-check diagnostics only request the outcome
and stage. Never request a screenshot of a filled credential, an account password or a device ID.
Do not contact the vendor. A successful check is only a reconnect response and does not persist
authorization. Leave the notification-enabled JARVIS build installed and paired.

The tools page can also open one content URI from a gallery, share target or Android document picker.
An imported still is independent of SPP. No image, serial or key is sent to the PC by the lab.
Speech uses a local English Android voice if available. The 30-second media test plays a short cue
and registers a foreground Android MediaSession. It cannot authenticate the source of a key and
will not detect proprietary camera commands. Delivery depends on media routing. No background capture.

## 2026-12-23 · Lens Lab 0.1.0

Use the standalone Bluetooth-only Lens Lab first. Build with bash android/lenslab/build.sh
(JDK 17, ANDROID_HOME with android-35/build-tools 35.0.0, GRADLE_HOME pointing to Gradle 8.14.3).
One-use test key, separate app ID. Launch it with LensMoo fully stopped and Bluetooth on.
Choose the already paired glasses. Record only the final step or error. A successful probe stops
before owner authorization. Do not assume Device ID is Owner ID. The optional battery and preview
tests need a confirmed owner identifier. The regular Android client exposes Lens Lab under
Advanced tools, and a manual LensMoo choice for TuneBuds-like names. No PC or pairing change needed.
CHECK_GLASSES_USB.cmd optionally compares Windows PnP snapshots before/after attaching a cable.
Only class, status and VID/PID/interface are printed. Enumeration does not imply firmware access.
This supersedes U-4/U-5 below except for the unknown Owner ID and direct hardware validation.

Last update: 2026-12-23 (sprint deadline 2026-12-26). Branches: `codex/jarvis-windows-validation` (Windows validation) and
`claude/happy-cannon-oelf0x` (Sprints 1–5, see below). No pull request.
Read AGENTS.md first; PROJECT_STATE.md holds the per-capability matrix.

## 2026-12-23 · Windows voice setup recovery

Python 3.15 rejected the requested Kokoro package on the PC. Run VOICE_SETUP.cmd once, then VOICE_SERVER.cmd --pair for Full 0.3.0. The original .venv stays separate. See docs/VOICE.md.
The setup checks for non-silent PCM. ONNX telemetry is disabled via the runtime API before loading Kokoro. The first Claude subscription check now also runs during the first 900 seconds of uptime.
Linux Python 3.12: 324 passed, simulation and golden checks passed. Real model test excluded. Local audio benchmark blocked by telemetry review. Windows setup, real playback and network behaviour remain unverified.

## 2026-12-22 · Sprint 5 · 0.3.0: George voice, British English, notification access, intelligence (Claude Code)

Branch `claude/happy-cannon-oelf0x`, merged into `codex/jarvis-windows-validation`. Commits: `4de8e59` PC George voice
+ English replies · `eaf0509` Android voice arbitration + fallback · `be64a4f` JARVIS Full build, CI, notification
guide · the intelligence/docs commit after it (see `git log`). No pull request.

**Starting point (user-verified):** JARVIS Test 0.2.2 on the Z Flip 5; approved UI; Windows pairing; Hebrew speech
input. Problem: replies in Hebrew with a female Android voice; the earlier full APK was blocked by Play Protect.

### What changed (tested in the container, **unverified on the PC/phone**)
* **George voice** (docs/VOICE.md): `jarvis/voice/kokoro_tts.py` + `speech_out.py` synthesise `bm_george` on the PC
  and stream 24 kHz PCM per sentence (`speak` → `speech` … → `speech_end`). Phone: `voice/VoiceRouter.kt`,
  `AudioTrackSink.kt`, `VoicePick.kt`. One voice per line, phone TTS held while PC audio plays, fallback to the
  phone's English voice after 5 s without audio (switchable), stock phrases cached on the PC, personal lines never.
  Setup: `VOICE_SETUP.cmd` (private Python 3.12 environment; model SHA-256 checked). Benchmark: `tools/tts_benchmark.py`.
* **British English**: `reply_language = "en-GB"` default; every PC phrase, error (`message_en`) and confirmation
  (`summary`) has English; phone local lines, reminders and announcements in English; app names in English
  (`DISPLAY_EN`); time/date intents; English phrasings for commands. Hebrew input still understood. No sarcasm in
  serious/medical/urgent topics (`is_serious`). Remaining Hebrew: hardware-check prompts.
* **Notification access** (docs/NOTIFICATION_ACCESS.md): new build type `full` = `com.jarvis.glasses.full`
  "JARVIS Full" with the listener, installed by ADB. Play Protect stays on; nothing hidden. Staging keeps no
  listener. CI builds both and checks the manifests. KDE Connect evaluated, not adopted. Appeal path documented.
* **Intelligence** (docs/INTELLIGENCE.md): answer to "real LLM?": phrase rules first, model only when configured.
  New `planner.py` (deterministic split + validated JSON model plans), one confirmation per plan
  (`ConfirmationGate.authorize_plan`, `PlanGrant`), honest partial results; shared 12-turn history with 15-minute
  reset; Memory Vault retrieval only for local models; `claude-code` provider (your own Claude Code sign-in, opt-in,
  API keys stripped, sign-in and `apiKeySource` verified, attestation, caps); `python -m jarvis ask`; `status`
  checks the Claude sign-in without a model call. Phone: `notify/Triage.kt` ranks notifications with fixed rules;
  text addressing JARVIS is flagged and never executed.

### Install and try
1. **PC**: `git pull` this branch → `VOICE_SETUP.cmd` → `VOICE_SERVER.cmd`. The log shows
   `PC voice: kokoro bm_george ready`. Share `voice-benchmark.txt` privately.
2. **Phone, keep JARVIS Test 0.2.2.** Install **JARVIS-Full-0.3.0.apk** with `adb install` (USB or wireless
   debugging; steps in docs/NOTIFICATION_ACCESS.md). It installs beside Test; pair it from Settings → Advanced tools.
   Do **not** install JARVIS-Test-0.3.0 over 0.2.2: it is signed with this container's key and Android will refuse;
   only uninstalling 0.2.2 would allow it.
3. JARVIS Full → Settings → "Speak a test line" (George), then grant notification access and choose apps.
4. Optional AI: Ollama, or Claude Code with your subscription (docs/INTELLIGENCE.md), then
   `python -m jarvis status` and `python -m jarvis ask "Good evening"`.

### Commands used here
```
cd jarvis-glasses && python -m pytest -q tests/                     # + JARVIS_KOKORO_DIR=<model dir> for the real model
python -m jarvis simulate
cd android && ./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleStaging :app:assembleFull :app:testStagingUnitTest
NODE_PATH=$(npm root -g) node cc-dev/render-check.js <out dir>
```

### Results
Python 318 passed with the real Kokoro model (317 + 1 skipped without it); simulation passed; Android 98 JVM tests
passed, lint 0 errors; both APKs built and signature-verified (digests in TEST_REPORT.md); render check passed.
CI on `codex/jarvis-windows-validation` at `00a8121`: [run 51017895376](https://github.com/okerbis/GurTov2/actions/runs/51017895376)
passed (tests, staging and full assembly, manifest checks); artifacts `JARVIS-Test-staging` and `JARVIS-Full-adb`
(CI debug key, differs from the APK built here).

### Known issues / blockers
* Nothing ran on Windows or the phone in this sprint: kokoro-onnx on Windows, CPU timings, playback, Bluetooth,
  `adb install` against Play Protect, the real Claude Code CLI on Windows, Ollama, and triage on real
  notifications are all **unverified**.
* JARVIS Full updates need the same signing key: a build from another machine means uninstall/reinstall (and
  re-pairing) unless a personal keystore is set (`JARVIS_KEYSTORE`…, kept out of Git).
* Without Ollama or the Claude provider enabled, chat still answers "no language model on the PC".
* Hardware-check prompts are still Hebrew.

### Next actions
User: U-18…U-22 in TASKS.md. Agent: triage those results, promote verified rows in PROJECT_STATE.md, then the
backlog in TASKS.md.

## 2026-12-22 · JARVIS Test 0.2.2-test

Play Protect blocked installation of 0.2.1-test on the phone. Keep protection enabled.
Staging now omits the notification listener from the merged manifest and disables its onboarding.
Do not follow older notification access steps. No WhatsApp or email notification reading or replies in Test.
Pair from Settings → Advanced tools. Verify status, Chrome, calendar (optional) and local reminders.
CI checks the packaged manifest for absent listener and present reminder receiver. Phone installation unverified.
The unavailable status is informational only, with no action buttons.

## 2026-12-22 · JARVIS Test 0.2.1-test (supersedes earlier install instructions)

Build 690a1b4, [CI run 50981919982](https://github.com/okerbis/GurTov2/actions/runs/50981919982): 72 staging JVM tests passed, two Python contract tests skipped (no JARVIS_PYTHON). APK signature and package ID verified. Linux Python suite 246 passed, simulation and golden checks passed.


CI builds only staging (com.jarvis.glasses.test). Keep the original JARVIS installed. A prior Test build may have a different debug signer. Do not remove any app without checking its data first.
The user verified pairing, a status request and opening Chrome on the original app. Repeat on Test with a separate pairing. No glasses or Test device verification yet.
Choose WhatsApp in Settings → Notification apps before granting listener access. Confirm only test messages. Check group destination, updated notification rejection and silent reminders that remain open until Done. Filtering is heuristic. Existing selections persist.

## Sprint 1–4 · Command Center, Notification Hub, assistant · 2026-12-21 (Claude Code)

Branch `claude/happy-cannon-oelf0x`, based on `codex/jarvis-windows-validation` at `7d95a32` (fast-forward).
Commits: `551a805` staging build + Command Center assets · `6c6389b` Android Command Center, notification hub,
assistant core · `08ab984` PC agent vault/persona · `966fd78` docs. Fast-forwarded into
`codex/jarvis-windows-validation` on 2026-12-22 at the user's request; CI run 50976455575 passed there.
**Historical:** Previous CI built the *debug* type, so its artifact from `966fd78` on is the new Command Center under the
original package `com.jarvis.glasses` and would replace the known-working app. To keep that app, install the
staging APK ("JARVIS Test") instead; the known-working artifact is from run 50876836830 (digest in TEST_REPORT.md).

**Known-working app untouched.** The new build type `staging` produces `com.jarvis.glasses.test` ("JARVIS Test",
0.2.0-test), which installs *beside* the CI debug APK (`com.jarvis.glasses`, digest in TEST_REPORT.md). The
pairing protocol is unchanged (new fields are optional; old PCs ignore `reply_lang`). The staging APK built in
this container is signed with this container's debug key; a later CI-built staging APK will have another key, so
uninstall "JARVIS Test" before installing one from a different builder.

### What exists now (all **unverified on the phone**; JVM tests + headless browser only)
* **Command Center** (`ui/CommandCenterActivity`, `assets/cc/`): launcher screen. The approved design runs in a
  WebView that cannot reach the network (asset loader only, `blockNetworkLoads`, CSP). Kotlin pushes snapshots
  (`JarvisCC.apply`), the page posts actions through an origin-restricted bridge. States idle/listening/thinking/
  executing/speaking/success/error/notice come from `core/Assistant.kt`, driven by real events only. Partial
  transcripts and the mic level feed the listening state; TTS word ranges drive the reply reveal. Animations and
  JS timers stop in `onPause`; low-power mode halves the work; Flex mode (half-folded) and the cover screen have
  layouts. The old screen is now **Advanced tools** (`MainActivity`, unchanged): pairing, glasses, hardware check,
  files.
* **Labels/pages show real data or say "unknown"**: link state, glasses battery, next calendar event, camera
  source, next reminder, PC memory vault count (`memory.list`), PC monitor count (`desktop.list_monitors`),
  waiting notifications. Settings switches are real preferences (`store/Prefs.kt`).
* **Notification Hub** (`notify/`): listener for WhatsApp, WhatsApp Business, Gmail, Outlook, Google Calendar
  (per-app switches). Parser handles MessagingStyle, inbox lines and big text; skips group summaries and
  ongoing notifications; stable ids de-duplicate updates/re-posts; removal marks items dismissed;
  reconnect reconciles. SQLite (`jarvis-local.db`, no backup) with retention 1–90 days (default 7).
  Codes/secret notifications are flagged, hidden on screen and never read aloud. **Notification content is not
  sent to the PC or any AI in this version**; `SensitiveFilter.forAi` (tested) is the gate for when that is added.
  Replies: RemoteInput only, write → explicit "Send this reply?" dialog → send; status says "shown by the app" only
  if the app re-posts the user's own message, otherwise "handed over, not confirmed".
* **Assistant** (`assist/`): reminders/tasks from speech or text in Hebrew/English ("תזכיר לי בעוד 10 דקות…",
  "remind me at 6pm to…"), handled on the phone; alarms exact only if the user allows exact alarms, else up to
  10 min late (the UI says so); re-armed after reboot/update/time change. Read-only Calendar Provider. Daily
  briefing composed locally (never quotes notification text) on request ("briefing", "תדריך") or as a morning
  notification. Proactive alerts, quiet hours (default 23:00–07:00), priority contacts that break through.
* **Voice/persona**: the phone asks the PC for British English (`reply_lang: en-GB`, switch "Always answer in
  English"). PC chat uses the JARVIS persona (sir / Mr. Kerbis, witty, never claims an unconfirmed action, no
  humour on medical/sensitive/urgent topics). The phone picks a Hebrew or UK English TTS voice per reply.
  **Fixed PC intent replies are still Hebrew**, and **Kokoro George is not integrated yet** (TASKS.md).

### First run on the Z Flip 5 (user)
1. Install `JARVIS-Test-0.2.1.apk` (keep the known-working app installed). Open "JARVIS Test".
2. Pair: Settings → Advanced tools → scan the PC QR (same as before). Send a typed "status".
3. Notifications: tap the Notifications label → Grant access. If the switch is greyed out: App info → ⋮ →
   Allow restricted settings, then grant again. Choose apps in Settings → Notification apps.
4. Calendar label → Allow access. Settings → Exact reminder times → allow (optional).
5. Settings → English voice: install an English (UK) voice if it says "Not installed".
6. Report what each label shows, a reply test on a WhatsApp message to yourself, and any crash text.

### Next actions (agent)
See TASKS.md "Agent backlog". Top: triage the first phone run; English intent replies on the PC; Kokoro George
(PC synthesis → phone playback); notification context for AI behind `SensitiveFilter.forAi` + local-only routing.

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
