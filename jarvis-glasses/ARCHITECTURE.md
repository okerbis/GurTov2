# Architecture — JARVIS Glasses V1

```
 ┌──────────────┐  Bluetooth SPP / HFP   ┌──────────────────────────┐   WSS (TLS pinned, token)   ┌───────────────────────────┐
 │ XK One Pro   │ ─────────────────────▶ │ Android app (Kotlin)     │ ──────────────────────────▶ │ PC agent (Python, Windows) │
 │ glasses      │  photo, AI button,     │ JarvisCore               │  utterance / image /        │ server/app.py → agent.py   │
 │ (family TBD) │  mic/speaker (untested)│  ├ SpeechIO (he-IL)      │  command / confirm_response │  ├ intents.py (Hebrew)      │
 └──────────────┘                        │  ├ WakeWord              │ ◀────────────────────────── │  ├ ai/ router (zero-cost)   │
                                         │  ├ GlassesAdapter        │  reply / capture_request /  │  ├ vision/ colours, match   │
        phone camera / gallery ────────▶ │  ├ JarvisConnection      │  confirm_request / error    │  ├ memory/ SQLite + FTS5    │
                                         │  └ offline ColorNamer    │                             │  ├ desktop/ Win32 control   │
                                         └──────────────────────────┘                             │  └ security/ gate, pairing  │
                                                                                                  └──────────┬────────────────┘
                                                        loopback HTTP :8766  /viewer (kiosk browser on any monitor/TV/projector)
                                                        local Ollama :11434  (optional Gemini free tier, attested, capped)
```

## Processes and ports
* **PC agent** `python -m jarvis serve`: TLS listener on `server.port` (8765, all interfaces) for the phone;
  plain HTTP on `127.0.0.1:port+1` for the viewer and the pairing page. Data in `%LOCALAPPDATA%\Jarvis`
  (`devices.json`, the memory database and `media/`, `quota.json`, `audit.log`, `hardware_reports/`, `tls/`, `browser-profiles/`).
* **Android app**: single process; `JarvisCore` singleton owns the link, voice, glasses and capture flow;
  `JarvisService` is a foreground service (microphone / connectedDevice) that keeps the process alive.

## Pairing and transport security
1. `serve --pair` creates a one-time 8-character code (5 min TTL, 5 attempts, single use) and shows a QR:
   `{"v":1,"h":[LAN and Tailscale IPs],"p":8765,"fp":<SHA-256 of the PC cert DER>,"c":<code>,"n":<pc>}`.
2. The phone POSTs `/api/pair` over TLS that trusts **only** that fingerprint; it receives a 256-bit token.
   The PC stores only the token's SHA-256 (`devices.json`); the phone stores it AES-GCM-encrypted with an
   Android Keystore key (`SecureStore`), backups disabled.
3. `/ws` requires `Authorization: Bearer <token>`. Revoked or unknown tokens get 401; the phone stops retrying
   and asks to re-pair.
4. Remote access outside the home network: Tailscale (free personal plan). Its 100.x address is included in the
   QR; the cost policy treats 100.64/10 as local.

## WebSocket protocol v1 (JSON)
Every client message: `{"v":1,"type":…,"id":<uuid>,…}`. Replies carry `in_reply_to`.

| Client → PC | Fields |
|---|---|
| `utterance` | `text` |
| `image` | `purpose` (color.identify · color.compare · color.match · outfit.save · vision.describe · glasses.capture · show), `jpeg_b64`, optional `question`, `label`, `screen` |
| `command` | `name`, `args` (desktop.*, window.*, media.key, display.*, slideshow.*, transfer.receive, memory.purge, hardware.report, status, …) |
| `confirm_response` | `confirmation_id`, `approved` — handled inline, never queued behind the action it unblocks |
| `glasses_status` / `glasses_event` | family, name, connected, battery, capabilities / `kind` (ai_button, photo_button) |
| `ping` | |

| PC → client | Meaning |
|---|---|
| `welcome` | after connect: device_id, pc_name, server_version |
| `reply` | `speech` (Hebrew), `data`, optional `silent` |
| `capture_request` | the PC needs a photo: `purpose`, `question`, `label`, `screen` |
| `confirm_request` | `confirmation_id`, `action`, `risk`, `summary_he`, `expires_at` |
| `error` | `error{code,message,message_he,action,retryable}`, `speech` |
| `ack` / `pong` | |

**Reliability.** Both sides keep an outbox; the phone resends unanswered messages after reconnecting; the PC
caches replies by `id` (256 per device) so a resent message is never executed twice. Close code 1012 means
"server restart" (reconnect); 4000 means "replaced by a newer connection" (stop). Phone backoff: exponential
with full jitter (1 s → 30 s), hosts tried in rotation, immediate retry on Android network-available callbacks.
Messages over 12 MiB are refused (OkHttp closes sockets whose queue exceeds 16 MiB).

## Confirmation gate (`security/policy.py`)
Risk per action: SAFE (run), SENSITIVE (ask; may be auto-approved in config), DESTRUCTIVE and EXTERNAL
(always ask), FORBIDDEN (never: firmware, billing, disabling security). Unknown actions are SENSITIVE.
Confirmations are per device, expire to "no" after 60 s, and are audited without
typed text or keys (`audit.log`, JSON lines). The phone shows a dialog and also accepts spoken "כן"/"לא" (resolved only when exactly
one confirmation is pending for that device).
A multi-step plan (`planner.py`) asks once (`plan.run`, SENSITIVE): `authorize_plan` refuses any DESTRUCTIVE,
EXTERNAL or FORBIDDEN step, and the resulting `PlanGrant` lets each listed action run once, within 5 minutes,
for that plan only (audited as `plan-approved`).

## AI router (`ai/`)
* Providers: `ollama` (LOCAL only when the URL is loopback/private/Tailscale **and** the model is not a
  `-cloud`/`:cloud` model), `gemini` (FREE only with `free_tier_attested`, an allow-listed model, and
  rpm/rpd caps), `claude-code` (FREE only with `subscription_attested`; runs the user's own signed-in Claude Code
  CLI without API-key variables, checks `claude auth status` and the run's `apiKeySource`, see
  docs/INTELLIGENCE.md), anything else → `PaidApiProvider` (always blocked).
* Tasks: `chat` and `plan` (JSON plan from an allow-list, validated by `planner.parse_plan`); routes in config.
* `CostPolicy` takes the stricter of computed and declared tier; only LOCAL and FREE are allowed.
* `GuardedHttp` refuses known paid API hosts and any host not explicitly approved for an allowed provider.
* `QuotaTracker` enforces our own per-minute/per-day caps (reset at Pacific midnight) and backs off on 429.
  On exhaustion the router moves to the next **free/local** provider or returns `AI_NO_PROVIDER`; it never
  escalates to a paid one.
* Personal data (photos, memory) is sent only to local providers unless `allow_personal_data = true`.

## Vision (`vision/`)
Deterministic and local: sRGB→Lab, CIEDE2000, k-means++ dominant colours with a centre focus, lighting
report (dark/clipped/colour cast), Hebrew naming ported from the user's Ma-hatzeva app, Machado-2009
colour-vision-deficiency simulation for confusable-pair warnings, and garment matching rules
(neutrals, analogous, complementary, clashes, near-misses). An AI description is optional and only adds
to the local result.

## Memory (`memory/store.py`)
SQLite with FTS5 (fallback LIKE index), Hebrew prefix stripping for recall, images stored by SHA-256 under
`media/YYYY/MM/`, soft delete + restore, purge (gated), export.

## Glasses (`glasses/`, `android/.../glasses/`)
`GlassesAdapter` interface; adapters: `MockGlasses` (simulated), `LensMooGlasses` (SPP UUID 0x1101, owner-ID
handshake, battery 1003, photo 57B0 + media download 7200/7310/7300/7500, AI button C001). As upstream PR #32
does, the Android adapter opens a fresh authenticated SPP session before every capture; it takes a transport
factory, so tests drive it against a device simulator. TuneBuds/AB Mate is identified but not implemented. Capability evidence is explicit (see HARDWARE_VALIDATION.md). The phone camera
is the fallback whenever no glasses camera is connected.

## Desktop (`desktop/`)
`DesktopPlatform` abstraction with `WindowsPlatform` (ctypes Win32: DPI awareness, EnumDisplayMonitors,
EnumWindows, SetWindowPos, SendInput, media keys, ImageGrab) and `FakePlatform` for tests. `DesktopController`
adds app aliases and Start-menu discovery, a file index, monitor numbering left-to-right (1-based) with
aliases ("טלוויזיה" = 2), and `show_on_screen`, which pushes content to a loopback viewer page or opens it in an
Edge/Chrome kiosk window on the chosen monitor. Miracast is detected (`netsh wlan show drivers`), not driven.

## Voice
Phone: Android `SpeechRecognizer` (he-IL, optional offline preference) and `TextToSpeech` (he-IL), push-to-talk,
hands-free wake word on transcripts, glasses AI button as a trigger. With "audio through the glasses" on (Android
12+), the phone selects the Bluetooth SCO device and plays speech as a private WAV through an app-owned
`MediaPlayer` (voice-communication usage), as PR #32 does; the TTS service never drives the SCO route itself. PC (optional): faster-whisper and SAPI;
benchmark models on Colab first (`colab/hebrew_stt_benchmark.ipynb`).

## Command Center (Android, Sprint 1)
* `ui/CommandCenterActivity` (launcher) hosts `assets/cc/index.html` at `https://appassets.androidplatform.net/assets/cc/`
  through `WebViewAssetLoader`; `blockNetworkLoads`, no file/content access, CSP `default-src 'none'`, navigation
  refused. The page never decides what is true: Kotlin pushes JSON snapshots with `JarvisCC.apply` (partial
  updates allowed), `level`, `reveal`, `pause`, `layout`; the page posts `{type: core|send|label|action|tab|switch|row|rowAction|back|ready}`
  through `JarvisBridge` (`addWebMessageListener` restricted to that origin; a JS interface only on old WebViews).
* `core/Assistant.kt` turns events into phases. Request ids from `JarvisConnection.send` are tracked:
  THINKING until the PC answers, EXECUTING for commands/captures/approved actions, SUCCESS only when the answer
  to that id arrives, ERROR on PC errors or time-outs ("no confirmation"), NOTICE for approvals and notifications.
* `JarvisCore.Observer` (many) complements the single `JarvisCore.Ui` (visible activity: dialogs, camera).
  Background PC queries (`desktop.list_monitors`, `memory.list`) are answered silently into labels.
* `ui/CcModel` builds labels and pages off the main thread from app state, SQLite, the Calendar Provider and PC data.
* `MainActivity` is unchanged and reachable as "Advanced tools".

## Notification Hub (Android, Sprint 2)
`notify/JarvisNotificationService` → `RawNotifications.from` (plain data) → `NotificationParser` (pure) →
`NotificationHub` (dedupe by stable message id, dismiss on removal, reconcile on reconnect, retention) →
`store/NotificationStore` (SQLite `jarvis-local.db`, app-private, no backup). Reply actions live only in memory
for notifications still showing. Replies go through the app's own RemoteInput after a confirmation dialog;
`ReplyTracker` reports "shown by the app" only when the app re-posts the user's message. `SensitiveFilter`
flags codes; nothing from notifications is sent to the PC or any AI in this version.

## Personal assistant (Android, Sprint 3)
`assist/ReminderParser` (pure; Hebrew/English) → `ReminderStore` (SQLite) → `ReminderAlarms` (exact alarms only if
allowed, otherwise a 10-minute window) → `ReminderReceiver`; `RescheduleReceiver` re-arms after boot, update or
clock change. `CalendarSource` reads `CalendarContract.Instances` (READ_CALENDAR). `Briefing` composes text from
those plus waiting notifications (senders only) and link state. `store/Prefs` holds alert policy (quiet hours,
priority contacts, proactive alerts) evaluated by `AlertPolicy`.

### PC voice (Sprint 5, docs/VOICE.md)
`voice/kokoro_tts.py` (Kokoro-82M ONNX, `bm_george`, en-GB) and `voice/speech_out.py` (`SpeechService`: one job
per phone, newer `speak` replaces older, sentence streaming, LRU disk cache for stock phrases only). Protocol:
`speak` / `speak_cancel` → `speech` frames (24 kHz s16le PCM, base64) → `speech_end`; never queued in the outbox.
Phone: `voice/VoiceRouter.kt` picks PC or phone per line, holds phone TTS while PC audio plays, falls back once
after 5 s without audio; `voice/AudioTrackSink.kt` streams to AudioTrack (assistant usage, or the SCO route).

## Persona (PC, Sprint 4–5)
The default reply language is British English (`[user] reply_language`, overridable per utterance with
`reply_lang`). Every fixed reply, error and confirmation has en-GB text (`persona.py` PHRASES, `message_en`,
`Pending.summary`); `chat_system` adds the no-humour rule for serious topics (`is_serious`).

## Conversation and planning (PC, Sprint 5, docs/INTELLIGENCE.md)
`Agent.utterance`: deterministic plan split → phrase intent → model plan (only if 2+ command verbs and a model is
configured) → chat. Commands and chat share a 12-turn history that resets after 15 minutes. Memory Vault facts
are attached for local models only (`personal_data=True`, retried without them on `AI_NO_PROVIDER`).

## Notification triage (Android, Sprint 5)
`notify/Triage.kt`: fixed rules rank new items URGENT/HIGH/NORMAL/LOW; only priority contacts break quiet hours;
LOW (group chatter, promotional mail) is counted, not announced; text addressing JARVIS is flagged, never run.

## Error model
`JarvisError(code, message, message_he, action, retryable)` on the PC; error messages carry `message_en`, and the
phone shows the English or Hebrew text by its language setting and logs `code` + `action`. Common codes: AI_PAID_BLOCKED, AI_EGRESS_BLOCKED, AI_NO_PROVIDER, AI_MODEL_MISSING,
AI_MISSING_KEY, AUTH_FAILED, PAIRING_FAILED, CONFIRMATION_REJECTED / _EXPIRED, PERMISSION_DENIED,
HW_NOT_CONNECTED, HW_CAPABILITY_UNAVAILABLE, IMG_INVALID, DESKTOP_NO_SUCH_MONITOR, PROTO_*.
