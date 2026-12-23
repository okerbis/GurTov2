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

**D-022 — George's voice is made on the PC and streamed.** *The approved voice is Kokoro `bm_george`; Android has
no such voice and no free cloud TTS is allowed.* Kokoro-82M (Apache-2.0) runs on the PC CPU, sentence by sentence,
as raw PCM over the existing pinned-TLS link. The phone arbitrates one voice per line and falls back to its own
English voice (configurable) after 5 s without audio. Hebrew never goes to Kokoro.

**D-023 — British English by default, Hebrew understood.** *The user speaks Hebrew but wants JARVIS's replies in
British English.* `reply_language = "en-GB"` on the PC and "Always English" on the phone; every fixed phrase,
error and confirmation has an English text; no sarcasm when `is_serious` matches.

**D-024 — Notification access ships as a separate ADB-installed build.** *Play Protect blocks sideloaded apps that
request the notification listener in some markets; disabling Play Protect or hiding the permission is not
acceptable.* `full` = `com.jarvis.glasses.full`, installed with `adb install` (Google's guidance names browsers,
messaging apps and file managers as the blocked install sources). The staging build stays without the listener.
KDE Connect was evaluated and not adopted (no documented Windows notification CLI). Play Console is excluded
(registration fee).

**D-025 — Plans before models; models only from an allow-list.** *Multi-step requests must not depend on a model
and must never widen what JARVIS may do.* A deterministic splitter handles chained commands; a model plan is JSON
validated against `PLAN_ACTIONS` (no destructive or external steps); one confirmation covers exactly the listed
steps; results are reported step by step.

**D-026 — Claude only through the user's own subscription sign-in, opt-in and verified.** *Zero additional cost;
API keys are paid.* The `claude-code` provider strips API-key variables, checks `claude auth status`, kills a run
whose init line reports an API key, requires `subscription_attested` (extra usage off), and keeps JARVIS's own
caps. Ollama stays first in the route.

**D-027 — Notification triage is rules on the phone; notification text is never an instruction.** *Notifications
are written by third parties.* Fixed rules rank them; only priority contacts break quiet hours; text addressing
JARVIS is flagged and shown, never parsed as a command.

**D-028 — Glasses taps reach JARVIS through a claimed media session, opt-in and default off.** *The firmware counts
taps and sends standard Android media keys over AVRCP; the keys go to whichever app last played audio. The user's
Lens Lab 0.3.0 test confirmed the keys reach a session on this phone, but earlier they started a music app instead.*
"Glasses tap talks to JARVIS" is off until the user turns it on and teaches one gesture; while on, JARVIS holds a
MediaSession (plus a short silent `USAGE_MEDIA` clip) and the learned gesture calls `pushToTalk()`. A music app that
starts playing takes the keys back; JARVIS re-claims only when music stops and the app is reopened, never by force.
No key is taken while the setting is off. Gesture work is proven in the lab (`com.jarvis.glasses.lenslab04`) first.

**D-029 — The "Owner ID" is the user's LensMoo account id, not a device code; JARVIS never derives, guesses or
captures it.** *Two independent public sources, and a second user-supplied report, show the `102E` bind takes a
32-hex LensMoo account id validated offline by the firmware. This explains the field result that the Device ID was
rejected.* JARVIS sends only the exact value the user enters (one documented reconnect, bindType 2), never a variant;
after a rejection it only hints at the 32-hex format. It never binds, unbinds or powers off, so the official pairing
is untouched. The id is a credential: Keystore-encrypted on the phone, never in Git, logs, chat or a screenshot, and
never sent to the PC. The Bluetooth-snoop-log route to read one's own account id is documented as a user decision in
`docs/OWNER_ID_RESEARCH.md`; this project builds and commits no extractor, and the repo is public.

**D-030 — Voice through the glasses needs no owner ID; the camera does.** *The microphone works as a standard
Bluetooth headset (HFP/SCO) and the speaker over A2DP, with no bind; photo and live view over SPP require the owner
id.* So voice-first JARVIS-through-the-glasses is the unblocked path (it reuses the existing SCO routing in
`SpeechIO.kt`); camera over SPP waits on the owner-id decision, with a consented MediaProjection one-frame test as a
no-owner-id alternative to investigate first.

**D-031 — Port only from clearly licensed sources.** *`beneduzi/xk-one-pro-sdk` is MIT; `p3-companion` has no LICENSE
file.* Facts from any public source may inform our own code, but code is ported only from the Apache-2.0 CyanBridge
work and the MIT SDK, each with its notice. `p3-companion` contributes facts only until its licence is confirmed,
whatever a third-party report claims about it.
