# JARVIS Glasses V1

A personal, zero-cost AI assistant for **XK One Pro** smart glasses, an Android phone (Galaxy Z Flip 5)
and a Windows PC. Hebrew voice, colour identification and clothing matching for a colour-blind user,
local memory, and voice-controlled desktop actions, all behind confirmation gates.

> This folder is self-contained. The repository root holds an unrelated project (Pawtrack), which is
> left untouched.

## Status at a glance (2026-12-22)

| | |
|---|---|
| PC agent (Python) | implemented; 318 tests pass in the container (incl. the real Kokoro voice model); simulation passes; Windows read-only checks, test-window placement and corrected simulation passed |
| Android app (Kotlin) | JARVIS Test 0.2.2 installed and paired on the Z Flip 5 (user-confirmed: UI, pairing, Hebrew speech input). 0.3.0 (George voice, English replies, triage) and JARVIS Full (notification access, ADB install) are **unverified on the phone** |
| Voice | George (Kokoro `bm_george`) on the PC, streamed to the phone: [docs/VOICE.md](docs/VOICE.md) |
| Intelligence | phrase rules + plan splitter (no model); optional local Ollama or your own Claude subscription: [docs/INTELLIGENCE.md](docs/INTELLIGENCE.md) |
| Glasses | **not yet available**. LensMoo/XKOENPRO protocol ported from CyanBridge PR #32 and tested against a simulator; which family the user's unit is remains **unverified** |
| Cost | local models first (Ollama); optional Gemini free tier only with explicit attestation; paid APIs are hard-blocked in code |

Full matrix: [PROJECT_STATE.md](PROJECT_STATE.md). Next steps: [HANDOFF.md](HANDOFF.md).

## Quick start

### Windows diagnostics after a package import failure

If the root initializer imports `.cost_policy`, the local files do not match the project.
Keep that directory intact. In PowerShell, use a new checkout and run the diagnostic there:

```powershell
$dest = Join-Path $HOME ("JARVIS-" + [guid]::NewGuid().ToString("N").Substring(0,8))
git clone --depth 1 --single-branch --branch codex/jarvis-windows-validation https://github.com/okerbis/GurTov2.git $dest
if ($LASTEXITCODE -eq 0) { & "$dest\jarvis-glasses\CHECK_WINDOWS.cmd" }
```

For an isolated import check only, run `python -I tools/windows_smoke_test.py --preflight` inside
jarvis-glasses. To prepare missing Pillow, optionally run `.\CHECK_WINDOWS.cmd --prepare`.
This downloads a Pillow wheel only when needed, into a new project-local .venv. It never replaces an
existing environment. No full agent setup is needed for smoke tests. If setup fails, other probes
continue. Each probe emits a BEGIN line so an interruption can be localized without sharing logs.

### Default Windows check (no Git required)

Extract the entire branch ZIP, open `jarvis-glasses` and double-click **CHECK_WINDOWS.cmd**.
Close private windows before pressing a key. No administrator rights, installs, model calls or uploads.
This probes the desktop, not the phone or XK glasses. Open the selected **SHARE.txt**, review it and
share only that summary privately. Never post the raw diagnostics to GitHub. Each run creates a fresh
folder under `%LOCALAPPDATA%\Jarvis\checks`. If Explorer does not open, see the console for its path.

* The launcher runs `tools\windows_audit.ps1` under the current PowerShell policy. If unavailable it
  marks the audit incomplete and tries a limited hardware summary. Do not weaken system security settings.
* The smoke test needs Python 3.11+ and tries the project venv, then `py -3`, then `python`.
  Missing Python leaves the hardware report usable. Pillow is needed for in-memory screen capture.
  If missing, complete the venv install below and rerun the launcher. No model or Ollama required.
* A successful probe is not proof of device support. Miracast is reported separately. No casting,
  key injection or input automation is performed. The optional `--interactive` check uses Tk to
  move its own window. For placement alone run `CHECK_WINDOWS.cmd --move-only` on an extended
  desktop with Python and Tk. Watch the numbered window return to primary. Esc cancels.
  This mode skips the audit, screenshots and installs.
* To get local recommendations, run `python tools\audit_report.py "FULL_PATH_TO_AUDIT_JSON"`.
  The log files, recommendation text and JSON are private. The launcher does not commit anything.

### PC (Windows 10/11)
```powershell
# 1. Audit (read-only) and get model recommendations
powershell -NoProfile -File tools\windows_audit.ps1
python tools\audit_report.py tools\audit-*.json

# 2. Install (Python 3.11+)
py -3 -m venv .venv
.\.venv\Scripts\python.exe -m pip install -e ".[windows]"
# Optional after model selection: install Ollama and pull the recommended local model.

# 3. Run and pair
.\.venv\Scripts\python.exe -m jarvis serve --pair        # prints a QR code; also http://127.0.0.1:8766/pair
```
Allow Python through Windows Firewall on **Private** networks when asked.

### Phone

Keep the original JARVIS installed. CI on the validation branch now publishes a staging APK
for three days, signed with an ephemeral debug key. It installs separately as JARVIS Test.
If an older Test build has a conflicting signature, preserve its data before considering removal.
Keep pairing codes private.

Install the staging APK (local build: `cd android && ./gradlew :app:assembleStaging`).
Notification access lives in the separate **JARVIS Full** build, installed over USB/Wi-Fi debugging with
`adb install`: see [docs/NOTIFICATION_ACCESS.md](docs/NOTIFICATION_ACCESS.md).

For George's voice run `VOICE_SETUP.cmd` once on the PC and start with `VOICE_SERVER.cmd --pair` ([docs/VOICE.md](docs/VOICE.md)).
Open JARVIS Test → Settings → Advanced tools, tap **סריקת קוד צימוד** and scan the QR code. Then try "מה הצבע?" (uses the phone camera until the glasses
are connected).

### Try everything without hardware
```bash
pip install -e ".[dev]"
python -m pytest -q                 # 318 tests
python -m jarvis simulate           # full stack: mock glasses + simulated phone + server
cd android && ./gradlew :app:testDebugUnitTest
```

## CLI
| Command | Purpose |
|---|---|
| `python -m jarvis serve [--pair]` | start the PC agent (TLS on 8765, local viewer on 8766) |
| `python -m jarvis pair` | how to show a new pairing QR |
| `python -m jarvis devices [revoke <id>]` | list or revoke paired phones |
| `python -m jarvis status` | AI providers, cost tiers, quotas, Ollama models, Claude Code sign-in (no model call) |
| `python -m jarvis ask "…"` | one question through the configured free/local AI route |
| `python -m jarvis hardware [report.json]` | glasses validation result (capability evidence) |
| `python -m jarvis simulate` | end-to-end simulation |

## Layout
```
jarvis/            PC agent: ai/ (router, cost policy, quota), vision/, memory/, voice/, glasses/,
                   desktop/, security/, server/, agent.py, intents.py, runtime.py
android/           Kotlin app (see android/README.md)
tests/             pytest suite          testdata/  golden vectors shared with the Android tests
tools/             windows_audit.ps1, audit_report.py, windows_smoke_test.py, gen_golden.py, contract_server.py,
                   fetch_kokoro.py, tts_benchmark.py
config/            jarvis.example.toml   colab/  temporary STT benchmark notebook
```

## Documents
[ARCHITECTURE](ARCHITECTURE.md) · [DECISIONS](DECISIONS.md) · [TASKS](TASKS.md) ·
[HARDWARE_VALIDATION](HARDWARE_VALIDATION.md) · [TEST_REPORT](TEST_REPORT.md) · [HANDOFF](HANDOFF.md) ·
[AGENTS](AGENTS.md) (rules for every AI agent) · [CLAUDE](CLAUDE.md) · [VOICE](docs/VOICE.md) ·
[INTELLIGENCE](docs/INTELLIGENCE.md) · [NOTIFICATION_ACCESS](docs/NOTIFICATION_ACCESS.md)

## Licences
Own code: Apache-2.0. The LensMoo protocol port derives from CyanBridge (Apache-2.0); see `android/NOTICE`
and the file headers in `jarvis/glasses/lensmoo.py`.
