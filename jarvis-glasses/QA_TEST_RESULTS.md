# JARVIS — QA Test Results (Independent Audit)

## 2026-12-28 · Daily 0.6.6 recovery trial

Field failures remain open. Verify Android MediaMuxer and actual gallery decoding across midstream header changes. Record refresh and restart counts only. Check the second microphone tap requests a final result. A partial transcript alone must never execute a command. Test continued use across at least two prior interruption intervals. No owner identifiers, speech samples or camera data in reports.

## 2026-12-28 · Daily 0.6.5 (13) · WhatsApp alerts

Pending on phone. With only Daily listening, try a long upload, a persistent notification, a burst in one selected thread, a second thread immediately, then another message after 15 seconds. Try one reminder with the message active, then repeat and dismiss it. Mute the group, verify personal alerts and re-enable in message settings. Do not record message contents.

## 2026-12-28 · Daily 0.6.4 signed trial QA

C06–C25 remain open. New regression coverage includes split AVC parameters and queue overflow, spoken Hebrew album commands and the Kotlin to Python TLS slideshow contract. Check a moving subject in both preview and Gallery. During album capture try a fallback offer and verify a pending PC approval cannot be answered by the shutter gesture. Reject TV presentation before trying approval. Verify no pictures appear after rejection.

## 2026-12-28 · Daily 0.6.4 (12) · CAM-01 to CAM-05 implemented, not hardware verified

C06 to C25 are all pending. An automated pass closes none of them.

| Ticket | Physical tests | Automated evidence |
|---|---|---|
| CAM-01 | C06 to C12 | `ClipRecorderTest`, `AvcClipTest`, `ClipDeviceTest` |
| CAM-02 | C13 to C16 | `FramingTest` |
| CAM-03 | C17 to C19, C25 | `StillFlowTest`, `PhotoCommandsTest`, `CameraDeviceTest` |
| CAM-04 | C20 | `ShutterKeysTest` |
| CAM-05 | C21 to C24 | `AlbumStoreTest`, `TvShowTest`, `CameraDeviceTest`, `test_slideshow.py` |

Record counts and states only. No pictures, names or identifiers in reports.
See [stills and albums](docs/STILLS_064.md), [video and framing](docs/CAMERA_064.md) and [what was built](docs/CAMERA_064_RESULT.md).

## 2026-12-28 · Daily 0.6.4 · Stills and event albums

C17–C25 pending. Record actual gesture delivery, capture source, prompt count, image identity and selected destination. No real photos or identifiers in reports.
See [stills and albums](docs/STILLS_064.md) and [video and framing](docs/CAMERA_064.md).

## 2026-12-28 · Daily 0.6.4 planning · CAM-01 / CAM-02

C06–C07 combined recording flow failed in field use. Isolate preview, elapsed time and MP4 playback on retest. C13–C16 cover the new framing requirement. Previous automated passes do not close either finding.
See the [camera work order](docs/CAMERA_064.md) for acceptance criteria and field tests.

## 2026-12-25 · PC trial 0.6.2 with Android Daily 0.6.1

This is a historical audit snapshot. See [current status](PROJECT_STATE.md), [latest results](TEST_REPORT.md) and [implementation boundaries](docs/AGENT_TRIAL.md) for the subsequent trial.

**Branch:** `claude/jarvis-agent-audit` @ base `943bc31`. **Date:** 2026-12-24.
This file records **actual** results from runs in the audit container, and clearly marks anything **not** run here.

---

## 1. Python suite — ACTUAL RESULT

```
$ pip install -e ".[dev]"
$ python -m pytest -q
345 passed, 1 skipped in ~9.5s
```

- **1 skipped:** `tests/test_pc_voice.py:247` — needs the Kokoro model folder (`JARVIS_KOKORO_DIR`); the optional
  `[tts]` weights are not installed in this container. This is an integration test, skipped by design without the
  model, not a failure.
- The suite includes the pre-existing 19 test modules plus the new `tests/test_audit_regression.py` (21 tests).
- One pre-existing assertion was updated: `test_intelligence.py::test_split_plan_runs_with_one_confirmation` now
  asserts `not hasattr(session, "grant")` (the stronger post-fix invariant) instead of `s.grant is None`.

### New regression tests (`tests/test_audit_regression.py`, 21 tests — all PASS)

| Test | Pins / proves |
|---|---|
| `test_run_intent_authorises_against_the_grant_passed_in_not_session_state` | AUDIT-1: the grant is a per-call parameter; the session has no shared grant slot. |
| `test_overlapping_plans_on_one_device_do_not_share_approval` | AUDIT-1: two concurrent plans → exactly 2 `plan.run` confirmations, both complete. |
| `test_cancelled_message_releases_the_duplicate_suppression_marker` | AUDIT-2: a cancelled in-flight message frees its dedup id and caches no reply. |
| `test_injection_style_text_is_not_parsed_as_a_command` (×4) | "ignore previous instructions", "system prompt:", Hebrew equivalents → `chat`, never a command. |
| `test_natural_language_routing` (×13) | Hebrew, English and mixed commands route to the right intent; conversational/ambiguous text → `chat`. |
| `test_multi_turn_conversation_carries_context_then_resets_after_ttl` | Turn 2 carries turn 1 as context; a >15-min pause starts fresh. |

### Empirical confirmation of AUDIT-1 (old vs new) — ACTUAL RESULT

A throwaway subclass re-introduced the pre-fix shared-session grant and ran the same two overlapping plans:

```
OLD shared-grant confirmations: 3     # the clobbered grant forced an extra interactive window.move prompt
NEW fixed-code  confirmations: 2     # one plan.run per plan; every step covered by its own local grant
```

This is why `test_overlapping_plans_on_one_device_do_not_share_approval` asserts `== 2`: it is stable on the fixed
code regardless of scheduling, and would have caught the regression.

---

## 2. Natural-language QA (brief task 4) — ACTUAL RESULT

Covered by `test_natural_language_routing` and the pre-existing `test_golden.py` / `test_intelligence.py` /
`test_memory_voice_intents.py`. Confirmed in this run:

- **Hebrew:** `פתח את ספוטיפיי`→`desktop.open_app`, `מה השעה`→`system.time`, `תזכור ש…`→`memory.remember`,
  `איזה צבע זה`→`color.identify`.
- **English:** `open spotify`→`desktop.open_app`, `what colour is this`→`color.identify`, `take a screenshot`→
  `desktop.screenshot`, `mute`→`media.mute`.
- **Mixed:** `תפתח chrome`→`desktop.open_app`, `hey jarvis פתח את המחשבון`→`desktop.open_app` (wake-word + polite
  filler stripped).
- **Ambiguous / conversational:** `I was just thinking about my day`, `ספר לי משהו מעניין`,
  `do you think it will rain tomorrow` → `chat` (handed to the model, not executed as a command).
- **Compound / multi-step:** `open chrome and move it to screen two`, `פתח כרום ותעביר אותו למסך 2`,
  `take a screenshot, then mute` → correct ordered plans (pre-existing `test_split_compound`).
- **Multi-turn:** context carried across turns; TTL reset verified.

---

## 3. Android unit tests — RESULT

The audit changed **no** Android/Kotlin code, so the Android unit tests are unaffected by this branch. They were
re-run in this container for confirmation — ACTUAL RESULT:

```
$ ./gradlew :app:testStagingUnitTest --console=plain   # exit 0
:app:testStagingUnitTest → 119 tests, 0 failures, 0 errors, 0 skipped
```

Module test sources exercised: `AssistFeaturesTest`, `AssistantTest`, `ColorNamerTest`, `GlassesTest`, `Golden`,
`HebrewWakeWordTest`, `MediaGesturesTest`, `NetworkTest`, `NotificationHubTest`, `ProtocolTest`, and others.
(The SDK printed a benign "SDK XML version 4" warning; the build and tests completed normally.)

---

## 4. Lint / static — RESULT

- Python: `python -m pytest` clean; no code changed beyond `jarvis/agent.py` and `jarvis/server/app.py` (small,
  additive). No new dependencies introduced.
- Android lint not re-run here (no Kotlin changed); last known-green on this base: 0 errors, 58 warnings.

---

## 5. What was NOT tested here (honest gaps)

- **Real Windows desktop control** (`desktop/windows_platform.py`, `tools/*.ps1`): cannot run in a Linux container;
  still **UNVERIFIED on hardware** (unchanged by this audit). Use `tools/windows_smoke_test.py` on the PC.
- **Real Claude Code subscription provider**: exercised only against a fake `claude` script (as designed); never run
  against a live subscription in CI.
- **Kokoro TTS**: skipped (weights not installed).
- **Glasses hardware / BLE**: out of scope for this server-side audit; no firmware or pairing code was touched.
