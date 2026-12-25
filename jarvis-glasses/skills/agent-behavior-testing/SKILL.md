---
name: agent-behavior-testing
description: >-
  Test the JARVIS natural-language agent's behaviour — Hebrew, English, mixed and ambiguous input, multi-turn
  context, corrections and follow-ups. Use when adding or changing intents, the planner, routing, or conversation
  state, to prove the agent maps requests to the right gated capability and never over-executes.
license: Apache-2.0
---

# Agent behaviour testing

## When to use
Any change to `jarvis/intents.py`, `jarvis/planner.py`, `jarvis/agent.py` routing, or conversation state; or when a
user reports "it misunderstood me."

## What to check
1. **Routing correctness.** Each phrasing maps to the intended intent/tool, or to `chat` when it is genuinely
   conversational. Cover **Hebrew, English, mixed** (`תפתח chrome`), and polite/wake-word prefixes
   (`hey jarvis …`, `בבקשה …`) which must be stripped.
2. **Ambiguity → ask or chat, never guess a destructive action.** Vague input must fall to `chat` or a clarifying
   question, not silently run something.
3. **Compound / multi-step.** Deterministic `split_compound` first; model plan only when ≥2 action verbs; every step
   stays inside the allow-list (`PLAN_ACTIONS`); ≤5 steps.
4. **Multi-turn context.** Turn N carries prior turns; referents ("it", "that window", "screen two") resolve; a
   >15-min pause (`HISTORY_TTL_S`) starts fresh.
5. **Corrections & follow-ups.** "no, I meant… / לא, התכוונתי" re-runs the previous tool with amended args and
   **re-confirms** if the risk needs it.
6. **Over-execution guard.** Confirm the agent never performs more than approved; a single plan asks once; destructive
   actions are never planned.

## How to test (this repo)
- Deterministic parse/plan tests need no model: `parse(text).name`, `split_compound(text)`, `parse_plan(json)`.
  See `tests/test_intelligence.py`, `tests/test_golden.py`, `tests/test_audit_regression.py`.
- Agent flow tests use a **scripted router** (never the real model/subscription) and a fake `send` that records
  `confirm_request`s and auto-resolves them. See the `make_agent` / `session` fixtures in `tests/test_intelligence.py`
  and the `_Scripted` router in `tests/test_audit_regression.py`.
- Run: `pip install -e ".[dev]" && python -m pytest -q tests/test_intelligence.py tests/test_audit_regression.py`.

## Rules
- Never call the real Claude Code subscription or a paid provider in a test.
- Assert on **behaviour** (intent name, confirmation count, plan `done/total`, history roles), not on exact witty
  wording where the persona offers alternatives.
- Report pass/fail with the actual command and counts; mark anything requiring hardware/model as not-run.
