# JARVIS — Feature Roadmap (prioritised, post-audit)

## 2026-12-28 · [Integrated assistant release](docs/INTEGRATED_RELEASE.md)

The three integrated journeys now set release priorities. Keep individual tickets for engineering only. Batch all physical checks into one candidate session after internal acceptance.

## 2026-12-28 · Daily 0.6.4 (12) · CAM-01 to CAM-05 implemented, not hardware verified

CAM-01 to CAM-05 are implemented on `claude/jarvis-camera-064-impl` and wait for field tests. Next, by result: a second
CAM-01 round if the report shows another failing stage, native still quality against the live view, and album backup.
See [stills and albums](docs/STILLS_064.md), [video and framing](docs/CAMERA_064.md) and [what was built](docs/CAMERA_064_RESULT.md).

## 2026-12-28 · Daily 0.6.4 · Stills and event albums

CAM-03 contextual stills, CAM-04 optional shutter gesture and CAM-05 local event albums with separately approved TV presentation are planned for the next trial.
See [stills and albums](docs/STILLS_064.md) and [video and framing](docs/CAMERA_064.md).

## 2026-12-28 · Daily 0.6.4 planning · CAM-01 / CAM-02

Next trial priorities are P0 continuous recording with playback evidence, then P1 optional framing confirmation and spoken guidance. Calibration follows validated target detection. No gaze-tracking assumption.
See the [camera work order](docs/CAMERA_064.md) for acceptance criteria and field tests.

## 2026-12-25 · Combined trial 0.6.3

R-C1 now includes explicit PC corrections for launch, file search and screen move. Device-scoped
in-memory context only. R-C2 on Daily remains limited to eligible products with explicit user approval.

**Date:** 2026-12-24. Derived from `AUDIT_REPORT.md`, `AGENT_ARCHITECTURE.md` and `OSS_RESEARCH.md`. Priority is
**P0** (do first / safety or correctness) → **P3** (nice to have). Every item names the constraint it must respect.
**Update 2026-12-25.** The two audit fixes are ported. R-P0.1–3 and R-A1 are implemented. R-B1 is a
single-service, one-shot queue with a restricted deferred set. R-B2 is a loopback-only single-tool resolver
with local clarification on ambiguity. Recurrence, durable dialogue and live hardware validation remain open.
See [trial scope](docs/AGENT_TRIAL.md). The remaining items are planned.

## Done in this audit branch
- **AUDIT-1 fix** — plan grant threaded by value, shared `Session.grant` removed. *(DONE, regression-tested.)*
- **AUDIT-2 fix** — WebSocket dedup marker released on cancellation. *(DONE, regression-tested.)*
- Five reusable `skills/` playbooks; audit/architecture/research/QA docs. *(DONE.)*

---

## P0 — correctness & safety hardening (small, server-side, testable)
- IMPLEMENTED · **R-P0.1 Honest no-op results (nit N1).** `memory.forget`/`memory.purge` should say "nothing to forget" when the
  store returned `False`/`0`. *Guard:* no behaviour change to successful deletes. ~10 lines + test.
- IMPLEMENTED · **R-P0.2 `add_image` idempotency (nit N2).** Catch `sqlite3.IntegrityError` on the `UNIQUE(sha256)` insert and
  return the existing row. Removes a latent `INTERNAL` error under any future concurrent/cross-thread use.
- IMPLEMENTED · **R-P0.3 Bound `ReplyCache.in_progress` (nit N3).** Evict alongside `done`, or cap. Trivial.

## P1 — the Tool Registry (foundation for everything general)
- IMPLEMENTED · **R-A1 Capability/Tool Registry** (`AGENT_ARCHITECTURE.md` Layer A). Make `intents`, `planner.PLAN_ACTIONS` and the
  `run_intent`/`command` dispatch **views over one declarative registry** keyed by `security.policy` risk. Removes the
  hand-synced drift between three lists. *Pure refactor; behaviour identical; big safety + maintainability win.*
- **R-A4 Post-condition verification (nit N4).** Before a plan's "Done, sir, I opened X and moved the window,"
  verify the app is actually running / the window actually moved (on real Windows). Prevents "incorrect claim of
  success." Needs a Windows run to validate.

## P1 — personal-assistant core (highest user value)
- TRIAL · **R-B1 Persistent task queue + worker** (Layer D): local SQLite, single-flight, quota-disciplined, crash-safe
  (attempts/idempotency). Unlocks **reminders, timers, scheduled routines, background follow-ups**. No new dependency.
- TRIAL · **R-B2 Model→single-tool resolver** (Layer B): generalise `model_plan` so un-scripted NL requests map to **one**
  registered tool via the local model, validated against the registry. "No script per action," same allow-list.

## P2 — conversation intelligence

Daily 0.6.3 implements a bounded phone-only subset of R-C1 and R-C2. Grocery offers can be added or
scheduled once. A short correction targets one open, unchanged reminder. See docs/PHONE_ASSISTANT.md.
Cross-device dialogue, general referents and sending a message remain outside this trial.
- **R-C1 DialogueState**: named referents ("it/that window/screen two"), **corrections** ("no, I meant…") that
  re-run the previous tool and re-confirm by risk, and first-class **follow-up** questions. Durable across reconnect.
- **R-C2 Notification follow-ups**: "reply / snooze / remind me" as gated tools on top of `Triage`; text stays data,
  secrets stay out of prompts (`SensitiveFilter`).
- **R-C3 Local semantic recall**: optional Ollama-embedding ranking behind `MemoryStore.recall` (keep SQLite/FTS5 as
  the store). No hosted memory service. See `OSS_RESEARCH.md §4`.

## P2 — quality infrastructure
- **R-E1 Agent-trajectory regression**: add **promptfoo** (MIT) with a **local Ollama judge** for persona/prompt
  regressions, complementing the deterministic pytest goldens. Optional; keep everything offline/free.
- **R-E2 Hebrew wake-word validation**: measure openWakeWord recall/false-accepts for the Hebrew phrase with the
  chosen Hebrew TTS; document the **CC-BY-NC-SA-4.0** model-licence (personal-use only) in the repo.

## P3 — bigger bets (evaluate before committing)
- **R-D1 MCP for JARVIS's own local tools**: expose desktop/media/memory as a **loopback-only, gated** MCP server so
  the registry has a standard wire format — *never* to widen what the cloud model may call.
- **R-D2 Computer actions via Claude Code**: only if ever needed, and only through the registry + gate, never by
  enabling Claude Code's own tools (keep the current hard separation).
- **R-D3 Full-duplex realtime voice**: revisit LiveKit Agents only if barge-in/streaming voice becomes a goal; today
  it is too heavy for the phone↔PC WebSocket design.

---

## Sequencing note
Build **R-A1 (registry)** before R-B2/R-C1 — they all depend on capabilities being data. Ship each with regression
tests (`skills/regression-testing`) and keep the audit's verified defences green (no paid path, no ungated action, no
secret in the public repo, notifications never executed as commands, approvals passed by value).
