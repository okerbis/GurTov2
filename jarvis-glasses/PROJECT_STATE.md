# Project state — JARVIS Glasses V1

Updated 2026-12-21. Deadline 2026-12-26. Branch `codex/jarvis-windows-validation`.

Legend: **Implemented** = code exists · **Tested** = automated tests pass (in a Linux container) ·
**Simulated** = exercised only with mocks/simulators · **Unverified** = never run on the real device/OS.

## Phase 1 — Environment audit

The Windows launcher and PowerShell audit ran on the PC. Git was detected. The first desktop
run stopped at package import before any Win32 probes. A clean checkout passed imports and all seven read-only probes.
The Windows extras installed and the original loopback simulation ran on Windows. The corrected color scenario also passed on Windows (4d0a105). No glasses capability has been promoted. Hardware inventory is kept out of the public repository.

| Item | State |
|---|---|
| Container audit (Linux build host: Python 3.13, JDK 21, Gradle 8.14.3, Android SDK 35) | done |
| Windows PC audit script + model recommendations | implemented, tested (report logic); **audit passed on the PC** |
| Existing JARVIS code | none found in the repository; the audit script lists JARVIS folders on the PC |
| Hardware of the PC (CPU/GPU/RAM/VRAM/disk/Windows) | audit completed, details private, benchmarks pending |

## Phase 2 — Core
| Capability | Implemented | Tested | Notes |
|---|---|---|---|
| AI router, local-first, strict zero-cost enforcement, quota tracking, no paid fallback | yes | yes (26 tests) | Ollama and Gemini calls tested against fake HTTP only; **live Ollama/Gemini unverified** |
| Image pipeline: decode, dominant colours, lighting warnings, AI description | yes | yes | AI description depends on a local vision model |
| Colour identification (Hebrew names, Ma-hatzeva vocabulary) | yes (PC + phone offline) | yes, shared golden vectors | |
| Clothing matching + colour-vision-deficiency warnings | yes | yes | user's CVD type still to be chosen |
| Local memory (SQLite + FTS5, Hebrew prefixes, images, soft delete/purge) | yes | yes | |
| Hebrew voice: phone recogniser + TTS | yes | protocol only | **unverified on the phone**; Hebrew availability depends on installed engines |
| Configurable wake word (fuzzy, Hebrew/English) | yes (PC + phone) | yes, shared vectors | continuous listening cost/beeps unverified |
| Glasses HAL, mock adapter, LensMoo SPP port | yes | simulated | **unverified on real glasses** |
| Secure phone↔PC link (QR pairing, pinned TLS, hashed tokens, Keystore storage) | yes | yes, incl. Kotlin↔Python contract test | Keystore storage unverified on device |
| Auto-reconnect, outbox, exactly-once, actionable errors | yes | yes (both sides) | |
| Android app (UI, service, camera, file send) | yes | JVM tests + lint (0 errors) | **not yet installed on the phone** |

## Phase 3 — Desktop control
| Capability | Implemented | Tested | Notes |
|---|---|---|---|
| App launching (Hebrew/English aliases, Start-menu scan) | yes | fake platform | Start menu scan and Chrome resolution passed on Windows. Launch unverified. |
| File search/open | yes | yes (real filesystem) | Windows fixture search passed. Shell open unverified. |
| Screenshot + analysis | yes | fake platform | Per-display capture passed on Windows. Only dimensions checked. Analysis unverified. |
| Mouse/keyboard automation | yes | fake platform | SendInput **unverified** |
| Window management, multi-monitor placement | yes | simulated round trip | Enumeration passed on Windows. U-12 passed for the test window on Windows. Other applications untested. |
| Media keys | yes | fake platform | **unverified** |
| Phone→PC file transfer (gated) | yes | server tests | PC→phone: screenshot previews only |
| Browser presentation / glasses image on a chosen screen | yes (kiosk viewer) | viewer + routing tests | Edge kiosk placement **unverified** |
| Wireless display (Miracast) | capability detection only | parser tests | Windows reported support. Casting untested, Win+K manual. |
| Remote access | Tailscale address in pairing QR | unit | needs the user's Tailscale sign-in |
| Confirmation gates | yes | yes | |

## Phase 4 — Hardware research
| Item | State |
|---|---|
| CyanBridge main (TuneBuds/AB Mate) and PR #32 (LensMoo/XKOENPRO) reviewed | done; see HARDWARE_VALIDATION.md |
| Documented vs untested capabilities | recorded per family in `glasses/hal.py` / `Hal.kt` |
| Hardware validation suite | implemented (app-guided run → `hardware.report` → `jarvis hardware`) |
| Which family the user's "XK One Pro" is | **unknown until the glasses arrive** |
| LensMoo owner ID source | **unknown** (upstream requires it; obtaining it is not documented) |

## Phase 5 — Tests
See TEST_REPORT.md. Python 236 passed and simulation passed on this branch. Android CI passed JVM test task, debug assembly and signature verification at e32d130. Original Android run: 40 passed, lint 0 errors.
