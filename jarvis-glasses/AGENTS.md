# Rules for AI agents working on JARVIS Glasses

Applies to Claude Code, Codex, ChatGPT and any other agent. Read this, then
[PROJECT_STATE.md](PROJECT_STATE.md) and [HANDOFF.md](HANDOFF.md), before changing anything.

## Non-negotiable constraints
1. **Zero additional spending.** Never enable paid APIs, billing, paid tiers or paid fallbacks. The AI
   router must never fall back to a paid provider; `jarvis/ai/cost_policy.py` and `GuardedHttp` enforce
   this and tests prove it. Do not weaken them. Do not add Ollama `-cloud` models.
2. Use only existing subscriptions, officially supported free tiers and local open-source models. Do not
   bypass provider usage limits (no key rotation, no multiple projects to multiply quota).
3. **Do not modify glasses firmware** (no OTA, no flashing). Do not integrate Rola in this sprint.
4. **Do not invent hardware capabilities or Bluetooth commands.** Every capability carries an evidence
   level: VERIFIED (passed our validation on the user's unit), DOCUMENTED (an upstream project validated
   it on its unit), SIMULATED, UNTESTED, UNSUPPORTED. Only `jarvis/glasses/validation.py` may promote
   to VERIFIED, from a real device report. A display is never assumed.
5. **Never store credentials or personal data in Git.** Secrets live in `%LOCALAPPDATA%\Jarvis\secrets.toml`
   or environment variables on the PC, and in the Android Keystore on the phone. The repo is public.
6. Do not install system-wide dependencies or make privileged changes without the user's approval.
7. Preserve working code: small commits on a feature branch; never rewrite others' history.
8. Google Colab only for temporary experiments and benchmarks, never hosting.
9. Wireless display support is capability-tested (`netsh wlan show drivers`), not assumed.

## Working rules
* Mark every claim as implemented / tested / simulated / unverified. Update PROJECT_STATE.md,
  TEST_REPORT.md and HANDOFF.md in the same change.
* Report progress and required user actions to the user **in Hebrew**; keep code and technical docs in English.
* Ask the user only for physical actions, credentials, permissions or significant product decisions.
* Sensitive, destructive and externally visible actions go through `ConfirmationGate`
  (`jarvis/security/policy.py`). New actions must be added to `ACTION_RISK`; unknown actions default to SENSITIVE.

## Commands
```bash
cd jarvis-glasses
pip install -e ".[dev]" && python -m pytest -q          # Python suite
python -m jarvis simulate                               # end-to-end simulation
python tools/gen_golden.py                              # after changing colour naming, Hebrew text or wake word
cd android && ./gradlew :app:testDebugUnitTest :app:assembleDebug
JARVIS_PYTHON=$(which python) ./gradlew :app:testDebugUnitTest   # includes the Kotlin↔Python contract test
```

## Cross-language contracts
* WebSocket protocol v1: `jarvis/server/app.py` ↔ `android/.../protocol/Messages.kt`. Additive changes only;
  bump `v` for breaking changes and keep the contract test green.
* Ports kept in sync by golden vectors in `testdata/`: colour naming (`vision/color.py` ↔ `ColorNamer.kt`),
  Hebrew normalisation and wake word (`voice/hebrew.py`, `voice/wakeword.py` ↔ `Hebrew.kt`, `WakeWord.kt`),
  glasses name classification (`glasses/identify.py` ↔ `Hal.kt`). Change Python, regenerate, make Kotlin pass.
* LensMoo codec: `jarvis/glasses/lensmoo.py` ↔ `LensMooProtocol.kt` / `LensMooSession.kt`; both pinned by the
  PR #32 golden vectors (CRC `0x29b1`, crypt vector).

## Reusable skills (Claude Code & Codex)
* `skills/` holds tool-agnostic `SKILL.md` playbooks: agent behaviour testing, security auditing, architecture
  review, regression testing, task planning/execution. Consult the relevant one before that kind of work; see
  `skills/README.md`. They describe *how to work* and never widen the capability/confirmation gates above.
* Independent audit deliverables (branch `claude/jarvis-agent-audit`): `AUDIT_REPORT.md`, `AGENT_ARCHITECTURE.md`,
  `QA_TEST_RESULTS.md`, `OSS_RESEARCH.md`, `FEATURE_ROADMAP.md`.
