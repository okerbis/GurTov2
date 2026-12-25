---
name: architecture-review
description: >-
  Review a proposed design or refactor of the JARVIS agent against the project's non-negotiable safety invariants and
  zero-cost/offline constraints before it is built. Use when someone proposes a new capability, a routing change, a
  framework/dependency, or a change to how the model drives actions.
license: Apache-2.0
---

# Architecture review

## The invariants a design must preserve
A change is acceptable only if **all** of these still hold afterwards:

1. **Model proposes, code disposes.** Model output is data: it may select a registered capability name + validated
   args, nothing more. No path lets model text execute directly.
2. **Every action is registered, risk-classified and confirmation-gated** (`security/policy.py`). DESTRUCTIVE/EXTERNAL
   are confirmed one at a time and never planned; FORBIDDEN (firmware, billing, security-disable) is refused in code.
3. **Zero added cost.** Only LOCAL/FREE tiers callable; PAID/UNKNOWN blocked with no override; egress allow-list in
   `GuardedHttp`; new provider kinds default to UNKNOWN.
4. **Personal data stays local.** `personal_data=True` is skipped for non-local providers lacking
   `supports_personal_data()`.
5. **Approvals are explicit and scoped.** `PlanGrant` passed by value, never shared session state (AUDIT-1).
6. **Public repo hygiene.** No secrets / Owner ID / personal data committed; mock data for private info.
7. **Out of bounds:** firmware, pairing protocol, Android UI, signing config, and the official app's account/cloud.

## What to evaluate for a new dependency or framework
- **Licence** (must be permissive *and* genuinely free to self-host; a free *hosted tier* is not enough).
- **Cost at runtime** (does it require an LLM/embedding call? route it to local Ollama or reject).
- **Offline behaviour** (must degrade gracefully with no network).
- **Attack surface added** (new network egress? new tool surface? keep loopback-only and gated).
- **Maintenance** (archived/unmaintained upstream is a red flag — e.g. Rhasspy/Piper archived Oct 2025).
See `OSS_RESEARCH.md` for worked examples.

## Method
- Draw the data flow the change touches; mark where a model output becomes an action and confirm the gate sits
  between them.
- Prefer **evolving existing structure** (registry/planner/router/memory) over importing a framework that encourages
  multi-model loops.
- Deliver a **phased** plan where each phase is independently testable and keeps the invariants green; call out
  which regression tests each phase needs.
- Mark the whole output clearly as DESIGN/RECOMMENDATION unless code was actually written.
