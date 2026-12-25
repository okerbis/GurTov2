# JARVIS — Agent Architecture & Capability Design (Audit Tasks 1 & 3)

## 2026-12-25 · PC trial 0.6.2 with Android Daily 0.6.1

This is a historical audit snapshot. See [current status](PROJECT_STATE.md), [latest results](TEST_REPORT.md) and [implementation boundaries](docs/AGENT_TRIAL.md) for the subsequent trial.

**Date:** 2026-12-24. **Status: DESIGN / RECOMMENDATION.** Nothing here is implemented except where it says
"IMPLEMENTED" (only the two audit fixes are). This document proposes how to grow JARVIS from a rule-based command
router into a **general-purpose, autonomous natural-language agent** *without* weakening any of the safety guards the
audit verified. Every proposal states how it **preserves** the zero-cost policy and the confirmation gate.

Design rule throughout: **the model proposes, deterministic code disposes.** A model may choose *which* capability to
use and with *what* arguments; it never gains the ability to execute anything that is not already a registered,
risk-classified, confirmation-gated capability.

---

## 1. Where the agent is today (grounded in the code)

```
phone utterance ─▶ intents.parse (regex, HE/EN)  ─▶ Intent
                 ├─ split_compound (deterministic plan)         ─┐
                 └─ chat? + looks_like_actions ─▶ model_plan ────┤ allow-listed plan (≤5 steps)
Intent ─▶ run_intent ─▶ ConfirmationGate.authorize(risk) ─▶ DesktopController / MemoryStore / AIRouter
AIRouter ─▶ cost_policy + GuardedHttp egress ─▶ Ollama (local) / Claude Code (subscription) / Gemini (free)
```

**Strengths to keep:** deterministic first pass (offline, instant, free); a fixed **action allow-list** for anything
the model plans; a risk ladder (`SAFE/SENSITIVE/DESTRUCTIVE/EXTERNAL/FORBIDDEN`) with one confirmation per plan; a
local SQLite+FTS5 memory; strict cost enforcement. **Limits:** intents are hand-written regexes; "tools" are a
`if/elif` ladder inside `agent.run_intent`/`command`; there is no capability *registry* the model can discover; plans
are one-shot and synchronous (no long-running/background tasks); context is a 12-turn deque with no durable
per-user profile beyond explicit `memory.remember`.

---

## 2. Target design in four layers

### Layer A — Capability (Tool) Registry  *(replaces the if/elif ladder; enables discovery)*

Introduce a single declarative registry so capabilities are **data**, not control flow. Every capability already has
an implicit risk (in `policy.ACTION_RISK`); the registry makes the whole contract explicit and machine-readable.

```python
@dataclass(frozen=True)
class ToolSpec:
    name: str                       # "desktop.open_app"  (matches policy.ACTION_RISK keys)
    risk: Risk                      # reuse security.policy.Risk — single source of truth
    summary_en: str                 # one line the model sees when choosing
    args: dict[str, ArgSpec]        # typed, validated (reuse planner's typed-arg validation)
    needs_photo: bool = False
    plannable: bool = False         # may appear in a multi-step plan (today's PLAN_ACTIONS)
    handler: Callable[[Session, dict, PlanGrant | None], Awaitable[dict]]
```

- `intents.py`, `planner.PLAN_ACTIONS`, and the dispatch in `agent.run_intent`/`command` all become **views over
  one registry** instead of three parallel lists that can drift (the audit noted they are currently kept in sync by
  hand). The registry *is* the allow-list.
- **Discovery:** the registry renders a compact capability catalogue for the model's system prompt (name + summary +
  args), so a general NL request can be mapped to a tool the user never scripted. The model still only ever returns a
  `name` from the registry — unknown names are rejected exactly as `parse_plan` rejects them today.
- **Safety preserved:** `risk` comes straight from `security.policy`; FORBIDDEN tools are simply never registered as
  callable. No new privilege path.

### Layer B — General NL understanding  *(model-assisted intent, deterministic guardrails)*

Keep `intents.parse` as the **fast, free, offline** first pass (it handles the common Hebrew/English commands in
microseconds). Add a **fallback resolver** for anything that currently falls to `chat`:

1. `intents.parse` → concrete intent? run it (unchanged).
2. Else, if a router is available and the text "looks actionable," ask the model to map the request to **one
   registered tool + args** (a single-tool generalisation of today's `model_plan`), returned as strict JSON.
3. Validate against the registry (types, ranges, allow-list) exactly like `parse_plan`. Invalid → fall back to chat.
4. Confidence/ambiguity: if the model returns `ask` instead of a tool (or low confidence), JARVIS asks a short
   clarifying question rather than guessing — this is the **"corrections & follow-ups"** path (Layer C).

This gives "no predefined script per action" while keeping the property that **execution is always a validated,
risk-gated registry call**, never free-form model output.

### Layer C — Conversation state: multi-turn, context, corrections

Today: `Session.history` (deque, 12, 15-min TTL) feeds the chat model. Extend to a small **DialogueState**:

- **Referents / slots:** remember the last entities ("it", "that window", "screen two", the last app opened) so
  "and move it to the other screen" or "actually, screen three" resolves without re-stating. (The planner already
  special-cases `open_app → window.move`; generalise this into named referents on the session.)
- **Corrections:** detect "no, I meant… / actually… / לא, התכוונתי" and re-run the *previous* tool with amended args,
  re-confirming if the risk requires it. A correction never bypasses the gate.
- **Follow-ups:** a pending clarifying question is first-class state; the user's next utterance answers it.
- **Durability:** persist DialogueState per device so a reconnect (the audit's `ReplyCache`/reconnect path) resumes
  mid-conversation.

### Layer D — Persistent task queue  *(long-running & scheduled work, offline-safe, zero-cost)*

A local, SQLite-backed queue reusing the existing data-dir pattern (no new dependency, survives restarts like
`QuotaTracker` and `MemoryStore` already do):

```
tasks(id, kind, args_json, state, risk, grant_json, run_at, attempts, max_attempts,
      created_at, updated_at, result_json, device_id)
state ∈ {pending, awaiting_confirmation, running, done, failed, cancelled}
```

- **Producers:** reminders/timers ("remind me in 20 minutes"), scheduled routines ("every morning brief me"),
  and any capability the user asks to run later or that takes a while.
- **Worker:** a single async worker drains due tasks **one at a time** (mirrors the Claude Code single-flight lock),
  with the same quota/timeout discipline, so background work can never cause runaway model usage.
- **Confirmation for deferred actions:** a task that needs confirmation enters `awaiting_confirmation` and prompts
  the user when it is due (or was pre-approved at creation with a bounded `PlanGrant` — reusing the AUDIT-1 fix:
  grants are explicit and scoped, never shared session state).
- **Crash safety:** `attempts/max_attempts` + idempotency keys prevent the "duplicate action" and "infinite retry"
  failure modes the audit watched for.

---

## 3. Local-vs-cloud routing (extends the existing router)

The router already picks LOCAL → FREE and blocks PAID/UNKNOWN. Add an explicit **complexity/sensitivity router** in
front of model use, so simple things never touch a model at all and sensitive things never leave the machine:

| Request shape | Route | Why |
|---|---|---|
| Matches a deterministic intent | **No model** (run directly) | Free, instant, offline. |
| Simple one-tool NL, low ambiguity | **Local model** (Ollama) to map → tool | Free, private; good enough for mapping. |
| Open conversation / reasoning | Router chain: local → Claude Code (subscription) → Gemini free | Existing `routes`; cost-safe. |
| Anything carrying personal data (notifications, memory, screenshots) | **Local only** (`personal_data=True` already forces this) | Verified in audit §3. |
| Multi-step actionable | `planner` (deterministic split first, model plan second) | Cheapest-first, allow-listed. |

No change to `cost_policy`/`GuardedHttp`. The router gains a *pre-filter*, not a new provider class.

---

## 4. Personal-assistant capabilities (Task 3) — design, with privacy guards

All of these are **new registry tools** behind the existing gate; none is implemented yet. Private data uses **mock
data in the public repo** and real data only from the user's own device at runtime.

1. **Background operation (Android):** the foreground services already exist (mediaPlayback/microphone/
   connectedDevice). A persistent task worker (Layer D) and the notification listener give always-available behaviour
   without new permissions. *Guard:* no new background network; respects battery/quiet-hours policy.
2. **Timers / reminders / calendar:** reminders & timers are local tasks (Layer D). Calendar read is already in the
   notification/briefing path; two-way calendar write would be `EXTERNAL` risk → always confirmed, and only via a
   connector the user explicitly links (no account workaround — the official app's account is left alone).
3. **Notification understanding + contextual follow-ups:** `Triage` already ranks and flags; add "would you like me
   to …" follow-ups (reply/snooze/remind) as gated tools. *Guard:* notification text stays **data** (never a command,
   verified), and `SensitiveFilter` keeps codes/secrets out of any model prompt.
4. **Privacy-aware summaries:** `SensitiveFilter.forAi` already drops sensitive items and redacts the rest, and marks
   the batch `personal_data` → local model only. Summaries reuse that path.
5. **Computer tasks via Claude Code:** the subscription provider is for *text reasoning only* today (`--tools ""`).
   If JARVIS is ever to *act* on the PC through it, that must go through the **registry + gate**, not through
   enabling Claude Code's own tools. Keep the current hard separation.
6. **Persistent personal memory:** keep SQLite/FTS5; optionally add local-embedding semantic recall (see
   `OSS_RESEARCH.md §4`). Profile facts ("I prefer tea without milk") are `memory.remember` items the model may read
   as **data, not instructions** (the existing `<memory>` wrapper).
7. **Proactive assistance & routines:** scheduled tasks (Layer D) — morning brief, "it's 18:00, shall I …". *Guard:*
   proactive actions that change state or are externally visible still confirm; proactive *speech* is SAFE.
8. **Preference learning without hardcoding every command:** Layers A+B mean new phrasings map to existing tools via
   the model, and learned referents/corrections (Layer C) adapt to the user — without a regex per phrase.

---

## 5. Phased, safety-preserving rollout

| Phase | Deliverable | Risk | Notes |
|---|---|---|---|
| **1** | Tool Registry (Layer A) as the single source for intents/planner/dispatch | Low | Pure refactor; behaviour identical; removes the hand-sync drift the audit flagged. |
| **2** | Model→single-tool resolver (Layer B) behind the registry validator | Low–Med | Generalises `model_plan`; same allow-list discipline. |
| **3** | DialogueState: referents, corrections, follow-ups (Layer C) | Med | Needs regression tests for mis-reference and correction re-confirm. |
| **4** | Persistent task queue + worker (Layer D) | Med | Reminders/routines; strict single-flight + quota; idempotent. |
| **5** | Optional: local-embedding recall; promptfoo trajectory evals | Low | See `OSS_RESEARCH.md`. |

Each phase ships with regression tests (see `skills/regression-testing/SKILL.md`) and must keep the audit's verified
defences green: **no paid path, no ungated action, no secret in the repo, notifications never executed as commands.**

---

## 6. Invariants that must never regress (contract for future work)

1. Execution is always a **registered, risk-classified, confirmation-gated** capability call.
2. The model's output is **data**: it may select a capability name + validated args, nothing more.
3. PAID/UNKNOWN providers are unreachable; personal data stays on local models.
4. Plan/task approvals are **explicit and scoped** (`PlanGrant` passed by value — the AUDIT-1 contract), never shared
   mutable session state.
5. Firmware, pairing, signing and the official app account are out of bounds.
