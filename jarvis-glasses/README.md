# JARVIS Glasses V1

A personal, zero-cost AI assistant for **XK One Pro** smart glasses, an Android phone (Galaxy Z Flip 5)
and a Windows PC. Hebrew voice, colour identification and clothing matching for a colour-blind user,
local memory, and voice-controlled desktop actions, all behind confirmation gates.

> This folder is self-contained. The repository root holds an unrelated project (Pawtrack), which is
> left untouched.

## Status at a glance (2026-12-21)

| | |
|---|---|
| PC agent (Python) | implemented; 215 tests pass; end-to-end simulation passes; **Windows-specific code not yet run on the real PC** |
| Android app (Kotlin) | implemented; 40 JVM tests pass (incl. a contract test against the real PC server); APK builds; **not yet run on the phone** |
| Glasses | **not yet available**. LensMoo/XKOENPRO protocol ported from CyanBridge PR #32 and tested against a simulator; which family the user's unit is remains **unverified** |
| Cost | local models first (Ollama); optional Gemini free tier only with explicit attestation; paid APIs are hard-blocked in code |

Full matrix: [PROJECT_STATE.md](PROJECT_STATE.md). Next steps: [HANDOFF.md](HANDOFF.md).

## Quick start

### PC (Windows 10/11)
```powershell
# 1. Audit (read-only) and get model recommendations
powershell -ExecutionPolicy Bypass -File tools\windows_audit.ps1
python tools\audit_report.py tools\audit-*.json

# 2. Install (Python 3.11+)
py -3.12 -m venv .venv ; .venv\Scripts\activate
pip install -e ".[windows]"
winget install Ollama.Ollama ; ollama pull gemma3:4b      # or the model the report recommends

# 3. Run and pair
python -m jarvis serve --pair        # prints a QR code; also http://127.0.0.1:8766/pair
```
Allow Python through Windows Firewall on **Private** networks when asked.

### Phone
Install `android/app/build/outputs/apk/debug/app-debug.apk` (build: `cd android && ./gradlew :app:assembleDebug`),
tap **סריקת קוד צימוד** and scan the QR code. Then try "מה הצבע?" (uses the phone camera until the glasses
are connected).

### Try everything without hardware
```bash
pip install -e ".[dev]"
python -m pytest -q                 # 215 tests
python -m jarvis simulate           # full stack: mock glasses + simulated phone + server
cd android && ./gradlew :app:testDebugUnitTest
```

## CLI
| Command | Purpose |
|---|---|
| `python -m jarvis serve [--pair]` | start the PC agent (TLS on 8765, local viewer on 8766) |
| `python -m jarvis pair` | how to show a new pairing QR |
| `python -m jarvis devices [revoke <id>]` | list or revoke paired phones |
| `python -m jarvis status` | AI providers, cost tiers, quotas, Ollama models |
| `python -m jarvis hardware [report.json]` | glasses validation result (capability evidence) |
| `python -m jarvis simulate` | end-to-end simulation |

## Layout
```
jarvis/            PC agent: ai/ (router, cost policy, quota), vision/, memory/, voice/, glasses/,
                   desktop/, security/, server/, agent.py, intents.py, runtime.py
android/           Kotlin app (see android/README.md)
tests/             pytest suite          testdata/  golden vectors shared with the Android tests
tools/             windows_audit.ps1, audit_report.py, windows_smoke_test.py, gen_golden.py, contract_server.py
config/            jarvis.example.toml   colab/  temporary STT benchmark notebook
```

## Documents
[ARCHITECTURE](ARCHITECTURE.md) · [DECISIONS](DECISIONS.md) · [TASKS](TASKS.md) ·
[HARDWARE_VALIDATION](HARDWARE_VALIDATION.md) · [TEST_REPORT](TEST_REPORT.md) · [HANDOFF](HANDOFF.md) ·
[AGENTS](AGENTS.md) (rules for every AI agent) · [CLAUDE](CLAUDE.md)

## Licences
Own code: Apache-2.0. The LensMoo protocol port derives from CyanBridge (Apache-2.0); see `android/NOTICE`
and the file headers in `jarvis/glasses/lensmoo.py`.
