# Decisions

Format: ID — decision. *Why.* Consequences / how to revisit.

**D-001 — Self-contained `jarvis-glasses/` folder in the existing repository.** *The repository's default branch
holds the user's working Pawtrack app; JARVIS must not disturb it.* All JARVIS code, docs and tests live here.

**D-002 — PC agent in Python, phone app in Kotlin.** *Python has the best local-AI, image and Windows-automation
ecosystem with no extra cost; Kotlin is the native, supported way to use Android speech, camera, Bluetooth SPP
and foreground services.* Shared logic is kept identical with golden vectors (D-010).

**D-003 — Zero-cost enforcement in code, not only configuration.** *A config mistake must not cause spending.*
Provider classes have fixed cost tiers, unknown kinds are treated as paid, the HTTP layer refuses paid hosts
and unapproved hosts, and the router never falls back to a paid provider. Tests cover each path.

**D-004 — Gemini only with an explicit free-tier attestation and our own caps.** *Google applies limits per
project, shows the current limits in AI Studio, and a project with billing enabled is no longer on the free
tier; limits also vary by model and change over time.* So JARVIS requires `free_tier_attested = true` (the user
confirms the AI Studio project has no billing account), an allow-listed model, and self-imposed rpm/rpd caps,
and treats 429 as "stop and use local". Gemini is **disabled by default**.
Sources: <https://ai.google.dev/gemini-api/docs/rate-limits>, <https://ai.google.dev/gemini-api/docs/quota>.

**D-005 — Personal images and memories stay local by default.** *They are personal data, and free cloud tiers
may use inputs to improve products.* `allow_personal_data = false` per provider; the router skips cloud providers
for personal requests. Product decision pending with the user (TASKS U-6).

**D-006 — Colour work is deterministic and local.** *A colour-blind user needs consistent answers, offline,
with no model cost.* Naming ports the user's own Ma-hatzeva rules (simple Hebrew vocabulary) plus a beige
rule and two documented refinements; matching uses CIEDE2000 and CVD simulation. AI descriptions are optional extras.

**D-007 — The phone is the glasses' host; the PC never talks Bluetooth to the glasses in V1.** *The glasses pair
with phones, upstream implementations are Android, and the phone is with the user.* The phone camera is the
fallback camera.

**D-008 — LensMoo/XKOENPRO support ports CyanBridge PR #32 (Apache-2.0), unmerged upstream.** *It is the only
public, hardware-validated description of that family; reimplementing from scratch would add risk.* Attribution
in `android/NOTICE` and file headers. Evidence stays DOCUMENTED until our own validation passes. No OTA,
firmware or wake-word features (not in PR #32, and firmware changes are out of bounds).

**D-009 — Capability evidence levels, display never assumed.** *The brief forbids inventing hardware
capabilities.* VERIFIED only from a real-device report; mock reports never promote.

**D-010 — Golden vectors shared across languages.** *Two implementations of colour naming, Hebrew normalisation,
wake word and name classification must not drift.* `tools/gen_golden.py` writes `testdata/`; a Python test
fails when the files are stale and the Kotlin tests read the same files.

**D-011 — Self-signed TLS pinned by fingerprint through the QR code; hashed bearer tokens.** *Free, works on
a LAN and over Tailscale without a CA or domain.* Re-installing the PC agent creates a new certificate, so the
phone must re-pair (the error message says so).

**D-012 — Remote access via Tailscale, not port forwarding.** *Free personal plan, end-to-end encrypted, no
router changes, no public exposure.* Requires the user's sign-in on PC and phone.

**D-013 — Confirmation gates by risk class.** *Desktop control by voice must not do destructive or externally
visible things by mistake.* DESTRUCTIVE/EXTERNAL always ask; only SENSITIVE may be auto-approved; FORBIDDEN never runs.

**D-014 — Phone speech services first; PC speech optional.** *The PC's hardware is unknown; Android's Hebrew
recogniser and TTS cost nothing.* PC faster-whisper is an optional extra, chosen after the Colab benchmark
and the hardware audit.

**D-015 — Displays: extended monitors (incl. TV/projector) are driven by a local kiosk viewer; Miracast is
detected, not automated.** *Casting needs user interaction in Windows (Win+K) and may not be supported by the
adapter; the brief requires capability testing.*

**D-016 — Android minSdk 29 / target 35, no Compose, few dependencies (OkHttp, ZXing embedded, AndroidX core/activity/exifinterface).** *Covers both
phones (Z Flip 5, Note 20), keeps the build small and reproducible from the command line.*

**D-017 — Command Center as a local WebView, state owned by Kotlin.** *The approved design is WebGL + canvas;
re-implementing it natively would change it.* The page is served only from the APK (no network, CSP, origin-bound
bridge) and renders app data with `textContent`; it cannot invent statuses because it has none of its own.

**D-018 — Test builds use a separate applicationId.** *The known-working APK must stay installed.* `staging` =
`com.jarvis.glasses.test`, "JARVIS Test"; it has its own pairing token and data.

**D-019 — Notification content stays on the phone in this version.** *Notifications hold private messages and
codes.* Stored locally with retention; codes hidden; not sent to the PC or any AI. `SensitiveFilter.forAi`
(drop sensitive, redact numbers/links/emails) is the required gate if a future feature sends context, and such
requests must be marked personal (local models only).

**D-020 — Honest outcomes.** *The brief forbids claiming success without confirmation.* SUCCESS needs the PC's
answer to that request; a notification reply is "shown by the app" only when the app re-posts it; inexact alarms
are described as such; unknown label values say "unknown"/"checking".

**D-021 — Reminders, briefing and the notification summary run on the phone.** *They work without the PC, cost
nothing and keep calendar/notification data local.*

