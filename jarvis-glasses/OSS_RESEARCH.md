# JARVIS — Open-Source & Protocol Research (Audit Task 2)

**Date:** 2026-12-24. **Lens:** every option is judged against this project's hard constraints —
**zero added cost**, **local/subscription-only models**, a **public repo** (no secrets, mock data for private info),
and **Windows PC + Android** targets. Licence and version facts were checked on the web during the audit; where a
source was secondary or undated it is flagged. **Nothing below was integrated** — this is evaluation and a
recommendation, per the brief.

> Rule of thumb carried from `DECISIONS.md` D-003: an unknown or pay-per-use dependency is treated as paid and
> rejected. "Free to self-host" must mean *actually* free on the user's own hardware/subscription, not a free tier of
> a hosted service.

---

## 1. Agent capability standards

### Model Context Protocol (MCP)
- **What / licence:** open protocol for exposing tools/resources to agents; current dated spec **2025-11-25** (newer
  drafts exist). Official SDKs (TypeScript, Python, Java, Kotlin, C#, Swift, Rust) are **MIT**.
  ([spec](https://modelcontextprotocol.io/specification/2025-11-25), [TS SDK](https://ts.sdk.modelcontextprotocol.io/))
- **Fit:** **High, with care.** MCP is the natural wire format for the "tool registry" in `AGENT_ARCHITECTURE.md`.
  **But** the current design *deliberately* runs Claude Code with `--strict-mcp-config` and no MCP, precisely so the
  model cannot reach unapproved tools. Recommendation: use MCP only for JARVIS's **own** local tool server
  (desktop/media/memory) behind the existing confirmation gate — never to widen what the cloud model may call.
- **Cost/security:** free (MIT). Risk is scope-creep: an MCP server is a new, powerful surface. Keep it loopback-only
  and gated.

### Anthropic Agent Skills (`SKILL.md`)
- **What / licence:** open standard published **2025-12-18**; a skill is a folder with a `SKILL.md` (YAML
  frontmatter + Markdown). Anthropic's example skills are **Apache-2.0** (the document skills are source-available).
  ([Anthropic blog](https://claude.com/blog/equipping-agents-for-the-real-world-with-agent-skills),
  [spec](https://agentskills.io/specification))
- **Fit:** **High and immediate.** This is exactly the right format for the reusable playbooks the brief asked for.
  **Already applied:** the five SKILL.md files in `skills/` follow this standard and are usable by Claude Code and by
  Codex (via `AGENTS.md`). No code, no cost.

---

## 2. Voice front-end (wake word / STT / TTS)

### openWakeWord
- **Licence (important):** framework code is **Apache-2.0**, but the **pre-trained models are CC-BY-NC-SA-4.0
  (non-commercial)** because their training data had unknown/restrictive licences; models you train yourself inherit
  the same non-commercial limit if they use the same feature data.
  ([awesome.ecosyste.ms](https://awesome.ecosyste.ms/projects/github.com%2Fdscripka%2FopenWakeWord),
  [HF model card](https://huggingface.co/davidscripka/openwakeword))
- **Fit:** **Good for this project specifically** — it is a **personal, non-commercial** assistant, so the NC model
  licence is acceptable *for the user's own use*. It is already an optional dep (`[voice]`). **Caveat for a Hebrew
  wake word:** training relies on synthetic TTS of the phrase, so Hebrew quality depends on the Hebrew TTS voice used
  (unverified end-to-end). Keep the NC restriction documented so the public repo never ships a commercial claim.

### LiveKit Agents / `livekit-wakeword`
- **Licence:** framework **Apache-2.0**; LiveKit's **turn-detection models** use a separate "LiveKit Model License".
  `livekit-wakeword` (built on openWakeWord) lists Hebrew among supported languages.
  ([agents README](https://raw.githubusercontent.com/livekit/agents/HEAD/README.md),
  [livekit-wakeword](https://github.com/livekit/livekit-wakeword))
- **Fit:** **Low for now.** LiveKit Agents is a *realtime WebRTC* agent runtime — heavier than this project needs, and
  it assumes a LiveKit server/cloud for the realtime transport. The phone↔PC path here is a simple authenticated
  WebSocket; adopting LiveKit would be a large architectural change for little gain. Worth revisiting only if true
  full-duplex barge-in voice becomes a goal. (There is **no** separate product called "LiveKit Agent Skills" — the
  brief likely conflated LiveKit Agents with Agent Skills.)

### STT/TTS already chosen (context)
- The repo already uses **faster-whisper** (STT) and **Kokoro-82M** via `kokoro-onnx` (Apache-2.0 weights, MIT
  wrapper) for the British PC voice — both local and licence-clean. No change recommended. **Piper** (a common
  alternative TTS) had its repo archived in Oct 2025, so Kokoro is the better-maintained choice.

---

## 3. Reference assistants (for ideas, not adoption)

| Project | Licence | Status | Takeaway for JARVIS |
|---|---|---|---|
| **Leon** | MIT | active, self-hostable, can run offline | Good reference for a modular skill/brain split; architecture ideas only. |
| **Rhasspy** | MIT | **archived read-only (Oct 2025)** | Mature offline intent/satellite ideas, but unmaintained — don't depend on it. |
| **Home Assistant Assist** | Apache-2.0 (per secondary source) | active | The most active OSS voice stack; relevant if HA integration is ever wanted. |
| Microsoft "JARVIS"/HuggingGPT | — | research demo | Not a fit: orchestrates many hosted models (cost); name overlap only. |

**Verdict:** none should be adopted wholesale. The project's own Hebrew-first, zero-cost, confirmation-gated design
is already more appropriate than any of these. Borrow *patterns* (Leon's skill registry, Rhasspy's satellite model),
not code.

---

## 4. Agent memory / planning / autonomous execution

### Long-term memory layers
- **mem0** (Apache-2.0, free self-host), **Letta/MemGPT** (Apache-2.0), **Zep/Graphiti** (Apache-2.0),
  **Hindsight** (MIT). All permissive and self-hostable.
  ([vectorize comparison](https://vectorize.io/articles/mem0-vs-letta),
  [open-source memory roundup](https://hindsight.vectorize.io/blog/2026/08/11/open-source-agent-memory-systems))
- **Fit:** **Medium — borrow the idea, not the dependency (yet).** The project already has a solid local
  **SQLite + FTS5** memory (`memory/store.py`) with Hebrew-aware indexing, soft-delete and confirmation-gated purge.
  mem0/Letta add semantic recall and "memory extraction," but they generally need an **LLM to extract/embed**, which
  for zero-cost means routing that through the local Ollama model. Recommendation: **keep the SQLite store**, and if
  semantic recall is wanted, add a **local embedding** (e.g. an Ollama embedding model) ranking layer behind the
  existing `MemoryStore.recall` API — not a new hosted service. Letta's "editable memory blocks" is a good UX idea
  for the Memory Vault page.

### Planning / autonomous task execution
- **LangGraph / similar** graph runtimes exist but pull in large dependency trees and encourage multi-model loops
  (cost/complexity). The project's **deterministic split + allow-listed model plan** (`planner.py`) is already the
  right amount of structure for a safety-first assistant. Recommendation: evolve the existing planner (see
  `AGENT_ARCHITECTURE.md`), don't replace it with a framework.
- **Persistent task queue** (brief task 1): no external dependency needed — a local SQLite-backed queue reusing the
  existing `MemoryStore`/data-dir pattern is the zero-cost, offline-safe choice. Designed in `AGENT_ARCHITECTURE.md`.

---

## 5. Agent evaluation / regression testing

- **promptfoo** (MIT): YAML prompt/agent regression evals, deterministic + LLM-graded, CI-friendly.
- **DeepEval** (Apache-2.0): pytest-style LLM unit tests, results stored locally.
- **EvalView**: diffs the full agent **trajectory** (tool calls, args, order, cost) vs. a golden baseline; works
  without API keys for its first layers and supports **local models via Ollama**.
  ([OSS eval roundup](https://resources.rework.com/tools/ai-data-infra/best-open-source-llm-evaluation-frameworks))
- **Fit:** **Medium–High, low cost.** The project already has strong **deterministic** pytest coverage (goldens,
  intents, plans). The gap is **agent-trajectory** regression (did the plan/tool sequence change?). Recommendation:
  keep pytest as the backbone; optionally add **promptfoo** for prompt/persona regressions where a **local Ollama**
  model is the judge (so it stays free and offline). DeepEval/EvalView are reasonable later additions. The new
  `skills/regression-testing/SKILL.md` encodes the workflow regardless of tool choice.

---

## 6. One-line recommendations

| Want | Adopt now | Defer / avoid |
|---|---|---|
| Reusable playbooks | **Agent Skills `SKILL.md`** (done) | — |
| Local tool registry | **MCP for JARVIS's own loopback tools**, gated | MCP into the cloud model |
| Wake word | **openWakeWord** (note NC model licence; personal use OK) | — |
| STT/TTS | keep **faster-whisper + Kokoro** | Piper (archived) |
| Memory | keep **SQLite/FTS5**; add **local-embedding** recall if needed | hosted mem0/Letta/Zep tiers |
| Planning / queue | **evolve `planner.py`**, local **SQLite task queue** | LangGraph-style frameworks |
| Eval | keep **pytest**; add **promptfoo** w/ local judge if wanted | any cloud-judge-by-default setup |
| Realtime voice | — | LiveKit Agents (too heavy for now) |

**Sources:**
[Agent Skills (Anthropic)](https://claude.com/blog/equipping-agents-for-the-real-world-with-agent-skills) ·
[Agent Skills spec](https://agentskills.io/specification) ·
[MCP spec 2025-11-25](https://modelcontextprotocol.io/specification/2025-11-25) ·
[MCP TS SDK (MIT)](https://ts.sdk.modelcontextprotocol.io/) ·
[openWakeWord](https://awesome.ecosyste.ms/projects/github.com%2Fdscripka%2FopenWakeWord) ·
[openWakeWord models (HF)](https://huggingface.co/davidscripka/openwakeword) ·
[LiveKit Agents](https://github.com/livekit/agents) ·
[livekit-wakeword](https://github.com/livekit/livekit-wakeword) ·
[Leon](https://awesome.ecosyste.ms/projects/github.com%2Fleon-ai%2Fleon) ·
[Rhasspy](https://github.com/rhasspy/rhasspy) ·
[mem0 vs Letta](https://vectorize.io/articles/mem0-vs-letta) ·
[OSS agent memory](https://hindsight.vectorize.io/blog/2026/08/11/open-source-agent-memory-systems) ·
[OSS eval frameworks](https://resources.rework.com/tools/ai-data-infra/best-open-source-llm-evaluation-frameworks)
