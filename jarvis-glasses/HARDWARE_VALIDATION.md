# Hardware validation — XK One Pro glasses

Updated 2026-12-23. LensMoo companion observations are user reports. Lens Lab prefix success observed on the phone. Owner and media access remain unverified.

## Lens Lab first run
1. Stop the official companion, keep the existing Bluetooth bond and open Lens Lab.
2. Select the glasses explicitly. The probe closes after SPP and 0001 / 0002 / 7100.
   This tests the device response, not owner authorization, battery or media.
3. Optionally test the exact existing identifier displayed for your own paired device using
   the identifier-only check. It performs one standard 102E reconnect request and closes.
   Only an affirmative response counts. A timeout or unknown reply is inconclusive.
   Do not try permutations or share identifiers. This does not establish how other devices behave.
4. Only after confirmation, optionally choose battery or local display.
   A full handshake includes clock synchronization. The lab does not persist the ID.
   The viewer uses 5720 and 0x1e per [the upstream implementation](https://github.com/FerSaiyan/Alternative-HeyCyan-App-and-SDK/blob/15ffa4cb459ee4ebce014df273a7708fbdc5306d/android/docs/LENSMOO.md).
   It requests stop on pause, after a minute or decoder timeout, waiting for 5710 idle.
   If stop cannot be confirmed, check the camera indicator and turn the glasses off if needed.
   Video is experimental. No recording or forwarding. Upstream resolution is not confirmed on E13C-3.

## Safety rules (apply to every agent and every run)
* **No firmware changes.** No flashing, no OTA, no "update firmware" button in any app during the sprint. If the
  official app offers an update, decline it and record the offer (version number) in the report.
* **No invented commands.** Only commands documented by an upstream source (below) are sent. An unknown family is
  never probed with guessed opcodes.
* **No assumed capabilities.** Every capability starts as DOCUMENTED, UNTESTED or UNSUPPORTED and becomes
  VERIFIED only from a `pass` in a hardware report (`jarvis/glasses/validation.py`).
* **No account or provider workarounds.** The official app's account, cloud and terms are left alone.

## Sources
| Source | What it covers | Licence | Porting |
|---|---|---|---|
| [CyanBridge `main`](https://github.com/FerSaiyan/Alternative-HeyCyan-App-and-SDK) | HeyCyan SDK glasses and the TuneBuds / AB Mate family (`xk one`, `tunebuds`, `ab mate` names) | Apache-2.0 | allowed, with notice |
| CyanBridge PR #32 (`android/docs/LENSMOO.md`, `LensMoo*.kt`) | LensMoo / XKOENPRO family over Classic Bluetooth SPP | Apache-2.0 | ported (`LensMoo*.kt`), with notice |
| [beneduzi/xk-one-pro-sdk](https://github.com/beneduzi/xk-one-pro-sdk) | Shenju XK One Pro / LensMoo W202 / W20; envelope, CRC, nodes, 102E layout, owner-ID analysis | MIT (© 2026 Gustavo Beneduzi) | allowed, with the MIT notice; nothing ported yet |
| [Zdycomp/p3-companion](https://github.com/Zdycomp/p3-companion) | NovaSight P3 / Shenju XK; live view, mic routes, node map | **no LICENSE file** | **facts only — code not portable** until a licence is confirmed |

A user-supplied second research report (2026-12-23) corroborates the owner-ID and protocol facts and adds the two
microphone routes below. It is third-party research, not vendor fact; its claim that `p3-companion` is "MIT-licensed"
conflicts with our own check (no LICENSE file), so the no-port rule stands. See `docs/OWNER_ID_RESEARCH.md`.

PR #32 was validated upstream on **XKOENPRO-12, firmware 1.0.2, with a Pixel phone on Android 16**. That is the only
real-device evidence we have; our Galaxy Z Flip 5 and the user's unit are untested.

## Which family is the user's "XK One Pro"?
The E13C-3 (1.0.0) uses LensMoo despite its xk one name. The shared classifier is a hint.
Use manual selection. The SPP prefix succeeded on this model. Live media routing remains untested.

| Bluetooth name | Family | JARVIS support today |
|---|---|---|
| contains `lensmoo`, or starts with `xkoenpro` | LENSMOO | implemented (port of PR #32), simulated, **unverified** |
| contains `xk one`, `tunebuds` or `ab mate` | TUNEBUDS | **not implemented**; backlog item 2 in TASKS.md |
| contains `heycyan`, or starts with `O_` / `Q_` | HEYCYAN | not implemented (proprietary SDK AAR) |
| other XK-like names (`XK-O2`, …) | AMBIGUOUS_XK | app offers a LensMoo attempt; the companion app answer decides |
| anything else | UNKNOWN | phone camera fallback only |

## Capability evidence
DOCUMENTED = an upstream source describes it · UNTESTED = plausible, no source · UNSUPPORTED = source says no.

| Capability | LENSMOO (PR #32) | TUNEBUDS (`main`) |
|---|---|---|
| device_info | DOCUMENTED (URN 1001 JSON: `prod_mode`, `soft_ver`) | DOCUMENTED (AB Mate cmd 0x27) |
| battery | DOCUMENTED (URN 1003, byte[1] = percent) | DOCUMENTED (info type 0x01) |
| photo_capture | DOCUMENTED (57B0 → 57B1=1, JPEG via 7200/7310/7300/7500) | DOCUMENTED (Wi-Fi media path) |
| media_download | DOCUMENTED (JPEG only, no video download) | DOCUMENTED (Wi-Fi media sync) |
| live_preview | DOCUMENTED (5720=1, 320×240 H.264; experimental in Lens Lab) | DOCUMENTED (RTSP over P2P Wi-Fi) |
| physical_ai_button | DOCUMENTED (event C001) | UNTESTED |
| photo_button | DOCUMENTED (seen as 5710=0 while streaming) | UNTESTED |
| hfp_microphone | DOCUMENTED (Android 12+ SCO route) — **needs no owner ID** | DOCUMENTED (AI chat over SCO) |
| protocol_microphone (Opus) | DOCUMENTED (5750 act 3, head 0x1F; one source, E13C-5) — needs owner ID | UNTESTED |
| hfp_speaker | DOCUMENTED (app-owned MediaPlayer on SCO) | UNTESTED (standard headset profile) |
| wifi_transfer | UNSUPPORTED (not used by this family) | DOCUMENTED (P2P Wi-Fi + hotspot cleanup) |
| on_device_wake_word | UNSUPPORTED (upstream: not included) | UNTESTED |
| display | UNTESTED — no source mentions a display | UNTESTED — no source mentions a display |

The display row is deliberately not DOCUMENTED: the validation run asks the user whether any visible display exists
and records `absent` (→ UNSUPPORTED) or `pass` (→ VERIFIED).

## LensMoo facts from PR #32 (what the port relies on)
* Transport: Classic Bluetooth SPP, UUID `00001101-0000-1000-8000-00805f9b34fb`. Only one SPP client at a time, so
  the official LensMoo app must be closed while JARVIS is connected.
* Handshake order: `0001`, `0002` (device-auth verify), `7100`, `102E` (owner ID), `7110`, `1007` (clock), `1001`
  (info), `1003` (battery), `5713`. Our simulator test asserts exactly this order.
* Photo: confirm the camera is idle (5720=0, then wait for 5710=0; one `2` is tolerated), shoot with 57B0 and wait for
  57B1=1, confirm idle again, then list (7200), count chunks (7310), fetch chunks (7300) and close (7500). Media frames
  use header `0x4a`.
* **Fresh session per capture.** Upstream opens a new authenticated SPP session before each capture because the media
  list failed intermittently on a long-lived session. `LensMooGlasses.capturePhoto` does the same (on by default,
  `freshSessionPerCapture`). Cost: about one handshake of latency per photo.
* AI button: event `C001`. Button mapping on the tested unit: the upper button **farther from the lens** is AI, the
  **closer** one is photo. Device-specific; record what the user's unit does.
* `C104` was not answered on the tested firmware; JARVIS does not send it.
* Audio: Android must route the glasses as a call device (HFP/SCO, Android 12+). Letting the TTS service play
  straight onto the SCO route made Android expire the route, so upstream synthesises speech to a private WAV and plays
  it with an app-owned `MediaPlayer` (voice-communication attributes, glasses as preferred device). `SpeechIO.kt`
  follows that design when "route audio through the glasses" is on. **Unverified on any device in this project.**
* Not provided upstream: firmware flashing, OTA, native video download, high-resolution preview, on-device wake word.

## Owner ID (LensMoo only)
The `102E` step needs the **owner ID**, which PR #32 defines as "the device authorization ID, not the LensMoo account
password" and leaves to manual configuration: upstream does not document how to obtain it. A wrong value fails the
handshake with an actionable Hebrew error ("Owner ID"), which our simulator test covers.

The About Device field failed in the field. Do not retry it. Only test an already confirmed account
authorization ID locally, if available. Lab 05 restricts input to the 32-hex hypothesis from related models.
This is a lab policy, not a protocol guarantee. No ID is required for gestures or a shared preview crop.

The standalone lab only holds the input in memory. The main client settings store the ID on the phone only, encrypted with an Android Keystore key (`SecureStore.kt`). It is never sent to the
PC and is not part of the hardware report.

## Full validation procedure
1. Charge the glasses and power them on. Do **not** accept any firmware update.
2. Pair them with the Galaxy Z Flip 5 in Android Settings → Connected devices. In the device's settings enable
   **Phone calls** (the calls/HFP profile) as well as media audio.
3. Write down the exact Bluetooth name shown by Android.
4. Install the official companion app the box or manual names (LensMoo, TuneBuds/AB Mate, HeyCyan, other) only to
   identify the family and find the owner ID; note its exact name and version. Fully close it afterwards.
5. LensMoo family: in JARVIS → הגדרות, enter the owner ID.
6. Make sure the phone is paired with the PC agent (`python -m jarvis pair`) so the report reaches the PC.
7. In JARVIS tap **חבר משקפיים** and pick the glasses. Then tap **בדיקת חומרה** and answer the prompts:

   | Check | Kind | What happens |
   |---|---|---|
   | identify | auto | Bluetooth name → family |
   | companion_app | user | which official app works with the glasses |
   | connect | auto | SPP + handshake, model and firmware read (URN 1001) |
   | battery | auto | URN 1003; compare with the official app |
   | photo_capture | auto | shoot + download; the JPEG must decode; resolution recorded |
   | media_download | auto | passes with photo_capture |
   | ai_button | user | press the AI button within 20 s; a C001 event must arrive |
   | hfp_microphone | user | route audio to the glasses and check the recogniser hears you |
   | hfp_speaker | user | confirm a spoken test sentence is heard in the glasses |
   | display | user | is there any visible display? `absent` is a valid answer |
   | reconnect | user | power-cycle the glasses; the app must reconnect by itself within 60 s |

8. The app sends the report to the PC (`hardware.report`). On the PC run `python -m jarvis hardware` to print the
   summary; the JSON is saved under `<data dir>/hardware_reports/hardware-YYYYmmdd-HHMMSS.json`. Share that file with
   the developers (it contains device/phone model and firmware, no secrets).
9. If the family is TUNEBUDS or HEYCYAN, stop after identify/companion_app and report; those paths are not
   implemented yet.

## How a report changes the capability profile
`apply_report` in `jarvis/glasses/validation.py`:
* `pass` → VERIFIED (only from a real-device report; a MOCK family never promotes anything);
* `absent` → UNSUPPORTED;
* `fail` → evidence unchanged, note "FAILED on device";
* `skip` → unchanged.

## What is covered without hardware
* Python: `tests/test_hardware_sim.py` (mock adapter and LensMoo protocol), `tests/test_hardware_validation.py`.
* Android: `GlassesTest` runs the session and the adapter against a device simulator over piped streams: handshake
  order, battery, two-chunk photo download, AI button, wrong owner ID, silent device timeout, link loss, a fresh
  session per capture, a failed reopen, and a missing owner ID. The simulator models the documented flows only, not
  the firmware.
