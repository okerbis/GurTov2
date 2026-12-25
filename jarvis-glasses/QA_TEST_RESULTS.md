# JARVIS — QA Test Results (Independent Audit)

## 2026-12-25 · Conversation + notification→reminder · branch `claude/jarvis-agent-capabilities` — ACTUAL

Runs in this container, on top of `codex/jarvis-agent-tools-queue`. Everything below is an actual run; anything
needing hardware is called out as not run.

**Python**
```
$ pip install -e ".[dev]"
$ python -m pytest -q
483 passed, 1 skipped in ~13s     # stable across repeat runs
```
- 1 skipped by design: Kokoro TTS weights absent (`JARVIS_KOKORO_DIR`).
- New: `tests/test_corrections.py` (9) — bare-arg + full-command corrections, Hebrew "לא, התכוונתי…" not blocked by
  the veto, window-move re-target, find-file re-query, plain "no"/"לא" left to `confirm.no`, injection remainder
  refused, stale referent ignored, negated remainder refused.
- New: `tests/test_qa_integration.py` (7) — multi-turn correction over `agent.handle`, referent survives reconnect,
  injection turn refused + referent not poisoned, scheduled-reminder round-trip inert (body never in history/planner),
  duplicate schedule de-dup, burst respects per-device cap + device scope, concurrent ticks dispatch each due job once.
- Fixed: `test_audit_regression.py` restored `time.time` to the already-patched lambda (self-assignment), leaking a
  frozen clock into later tests; now captures and restores the original.

**Android**
```
$ ./gradlew :app:testStagingUnitTest        # sdk.dir=/opt/android-sdk (local.properties, not committed)
BUILD SUCCESSFUL
tests=175 failures=0 errors=0 skipped=2
```
- New: `NotificationReminderTest` (7) — builds a reminder from a notification; sensitive and own-outgoing refused;
  empty-body fallback; long body truncated + whitespace collapsed; delay clamped to [1 min, 7 days].

**NOT run here (needs hardware):** phone reminder alarms actually firing, Windows desktop control, Hebrew/mixed TTS
*pronunciation* (segmentation is unit-tested via `SpeechRuns.split`; the engine sound is not), glasses/BLE, live
Claude Code subscription. No code was changed in a way these unit tests cannot cover.

---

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
