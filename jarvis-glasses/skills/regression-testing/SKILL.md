---
name: regression-testing
description: >-
  Turn any confirmed JARVIS bug into a regression test that FAILS on the old code and PASSES on the fix, and keep the
  suite deterministic and offline. Use whenever a finding is confirmed, a fix is written, or flaky/over-specified
  tests need tightening.
license: Apache-2.0
---

# Regression testing

## Principle
A regression test is only worth committing if it **would have caught the bug**. Prove that: either reproduce the old
behaviour (temporary subclass / revert in a scratch run) and show the test fails, or reason explicitly why it must.

## Recipe
1. **Name the invariant** the bug violated (e.g. "a plan's approval is local, not shared").
2. **Write the smallest deterministic test** that pins it. Avoid timing races; if you must test concurrency, assert a
   property that is **stable on the fixed code regardless of scheduling** but violated when the bug manifests
   (example: AUDIT-1 asserts "exactly 2 confirmations" — always true once fixed, 3 under the bug).
3. **Confirm it catches the bug.** Run it against the old logic. Record the actual old-vs-new result in the test
   docstring or the audit report (AUDIT-1 recorded `3 vs 2` confirmations).
4. **Keep it offline & free.** Use the scripted router and fake `send`/platform fixtures; never the real subscription,
   never a paid provider, never real hardware. Gate model/hardware-dependent tests behind markers/skips (see the
   Kokoro skip in `tests/test_pc_voice.py`).
5. **Assert behaviour, not prose.** Intent names, confirmation counts, `done/total`, audit decisions, history roles —
   not exact persona wording.

## This repo's harness
- `pip install -e ".[dev]"`; `python -m pytest -q` (asyncio auto-mode).
- Fixtures: `make_agent`/`session` in `tests/test_intelligence.py`; `_Scripted` router and `runtime` fixture in
  `tests/test_audit_regression.py` (builds a real `JarvisServer` via `build_runtime` without opening a socket).
- Android: `./gradlew :app:testStagingUnitTest` (needs the SDK at the `local.properties` `sdk.dir`).

## Output
Report the exact command and the actual counts (`N passed, M skipped`). If a test can't run here (hardware, model,
Windows), say so and mark it not-run rather than implying success.
