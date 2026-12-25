# JARVIS reusable skills

Process playbooks for working on this repo, in the open [Agent Skills](https://agentskills.io/specification)
`SKILL.md` format (YAML frontmatter + Markdown). They are **tool-agnostic**: usable by Claude Code (which can
auto-discover skills) and by Codex or any other agent that reads `AGENTS.md`. They encode *how to work*, not what the
model may execute — they never widen the capability/confirmation gates described in `AGENTS.md`.

| Skill | Use when |
|---|---|
| [`agent-behavior-testing`](agent-behavior-testing/SKILL.md) | Verifying the NL agent does the right thing across Hebrew/English/mixed/ambiguous/multi-turn input. |
| [`security-auditing`](security-auditing/SKILL.md) | Reviewing for cost blow-outs, injection, privilege, leakage, loops, recovery. |
| [`architecture-review`](architecture-review/SKILL.md) | Judging a design change against the project's safety invariants. |
| [`regression-testing`](regression-testing/SKILL.md) | Turning any confirmed bug into a test that fails on the old code. |
| [`task-planning-execution`](task-planning-execution/SKILL.md) | Running a large autonomous brief end to end, honestly. |

**Golden rule for all of them:** report *actual* results, mark simulations/recommendations as such, and never
weaken `cost_policy`, the confirmation gate, firmware/pairing/signing, or commit secrets to this public repo.
