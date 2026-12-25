---
name: task-planning-execution
description: >-
  Run a large, autonomous JARVIS brief end to end — plan the workstreams, execute research/review/implementation/
  testing, and hand off honestly — without stopping at a plan and without overclaiming. Use for multi-part overnight
  briefs or any task with several deliverables.
license: Apache-2.0
---

# Task planning & execution

## Mindset
"Do not stop after producing a plan." A plan is step one; the value is in executing research, review, safe
implementation, and tests, then handing off. But **never fabricate** progress or results to look complete.

## Procedure
1. **Reconcile the brief with reality first.** Check versions, branch state and claims in `git` before trusting the
   brief (a brief said "0.6.1 Daily"; the tree was 0.3.1). Record any discrepancy as a finding; work against the real
   state.
2. **Set up the branch exactly as instructed.** Here the audit used a **separate** branch
   (`claude/jarvis-agent-audit`) and must **not** overwrite or merge the dev branch. Confirm base commit.
3. **Break the brief into tracked workstreams** (use the task list). Mark in_progress/completed as you go.
4. **Ground before designing.** Read the actual code paths end to end; map the data flow. Cite `file:line`.
5. **Implement only safe, independently-testable changes.** Prefer server-side; keep diffs small and additive;
   preserve working functionality and every safety guard. Don't touch firmware/pairing/UI/signing.
6. **Test for real.** `pip install -e ".[dev]"`, run `pytest`; run Android unit tests if the SDK is present. Capture
   **actual** counts. Mark hardware/model/Windows paths as not-run.
7. **Research with current sources.** Confirm licences/versions on the web; flag secondary/undated sources; judge
   every option against zero-cost/offline/public-repo constraints.
8. **Write the deliverables** with status markers (VERIFIED / REASONED / RECOMMENDATION) and, for findings, severity,
   reproduction, evidence, fix, status.
9. **Hand off** so the next agent (Codex or Claude) can continue: what changed, where, how to run, what remains,
   and the exact next actions.

## Honesty rules (non-negotiable)
- Distinguish actual test results from simulations and recommendations, every time.
- If something failed or wasn't run, say so with the output; never imply success.
- Report to the user in Hebrew; code, commits and docs in English.
- No secrets / Owner ID / personal data in the repo, commits, or external requests. No PR unless asked.
- Commit to the instructed branch with the required trailer; push with retries.
