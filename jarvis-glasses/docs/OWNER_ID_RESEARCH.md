# Owner ID and camera access: research workstream

Written 2026-12-23. This is a research document: it changes no code and gives no instructions to send anything new
to the glasses. Each statement has a label:

* **CONFIRMED (field)**: the user observed it on their own phone and glasses.
* **DOCUMENTED**: a public source states it. It has not been reproduced on the user's unit.
* **INFERRED**: our reading of documented facts, not stated in any source.
* **HYPOTHESIS**: plausible, but no source states it.

Rules for every step below: no contact with the vendor or the developers, no guessing credentials, no firmware
changes, no change to the working pairing, and no credential values in Git, chat, screenshots or reports.

## 1. What we know on the user's hardware

| Fact | Status |
|---|---|
| The model is E13C-3 on firmware 1.0.0, uses the LensMoo companion and has an `xk one` style Bluetooth name. | CONFIRMED (field) |
| The SPP prefix `0001` / `0002` / `7100` passes before any owner step (Lens Lab 0.1.0 and later). | CONFIRMED (field) |
| The Device ID shown by the official app was not accepted as the owner ID. | CONFIRMED (field) |
| The official app's live preview works with the phone offline. | CONFIRMED (field) |
| The Lens Lab 0.3.0 button test worked. In the earlier test, gestures had started music in another app. | CONFIRMED (field) |
| Exact key codes, gesture mapping and locked-screen delivery are still unknown. Lens Lab 04 measures them. | open |
| JARVIS has never opened the glasses camera directly. | open |

## 2. Sources compared

| Source | Devices and firmware | Licence | What we may use |
|---|---|---|---|
| [CyanBridge](https://github.com/FerSaiyan/Alternative-HeyCyan-App-and-SDK) PR #32 (`android/docs/LENSMOO.md`) | XKOENPRO-12, firmware 1.0.2, Pixel on Android 16 | Apache-2.0 | Already ported (`LensMoo*.kt`), with notice |
| [beneduzi/xk-one-pro-sdk](https://github.com/beneduzi/xk-one-pro-sdk) | Shenju XK One Pro / XK-W202, LensMoo W202 / W20; `prod_mode` E13C-1, firmware 1.0.1 / 1.0.2; one unit | MIT (Copyright 2026 Gustavo Beneduzi) | Facts. Code too, with the MIT notice. Nothing ported yet. |
| [Zdycomp/p3-companion](https://github.com/Zdycomp/p3-companion) | NovaSight P3 and the Shenju XK family; Android 11+ | **No licence file** | Facts only. Its code must not be copied. |
| Android documentation: [media buttons](https://developer.android.com/media/legacy/media-buttons), [MediaProjection](https://developer.android.com/media/grow/media-projection), [app screen sharing (Android 14)](https://developer.android.com/about/versions/14/features/app-screen-sharing) | Platform features | Documentation | Facts |

Compatibility notes:

* The E13C-3 is a different variant. Matching firmware version numbers across variants do not establish compatibility. The SPP prefix result
  shows that the framing and the first three nodes match. Nothing confirms that the rest matches.
* The SDK and p3-companion describe the same envelope as PR #32: a 16-byte header with CRC-16/CCITT-FALSE, head
  `0x30` for control, `0x4A` for media and `0x1E` for live view, on RFCOMM channel 8 (channel 1 is HFP).
* One credential value appears in the SDK's documentation. It is not reproduced here and must never be tried. It
  belongs to someone else's account.

## 3. The owner ID: ranked hypotheses

### H1 · The owner ID is the LensMoo account's user ID, not a hardware ID. Strongest.
* DOCUMENTED twice, independently:
  * The SDK: `userId` is a 32-character lowercase hexadecimal **vendor account ID**. The firmware checks it offline.
  * p3-companion: "sign in with the owner's own LensMoo account id". Its check accepts 32 hexadecimal characters only.
* This fits the field result: the Device ID is a hardware identifier, so its rejection is what H1 predicts.
* Not yet confirmed on E13C-3 / 1.0.0.
* Lab 05 checks only the candidate format offline before allowing the user to request one reconnect.
  Passing the shape check establishes neither provenance nor authorization.

### H2 · Reconnect compatibility remains unverified.
* Code review: the JVM simulator is a model of our client. It cannot confirm the device's wire semantics.
  The previous report confused the action argument with the separate node format. Do not infer a device
  rejection reason from that description. No wire changes have been made.

### H3 · The firmware accepts exactly the account ID stored at the last official bind. Medium.
* DOCUMENTED (SDK): the ID is checked offline.
* HYPOTHESIS: the comparison is against the account that last bound the glasses with SCAN_QR or DISCOVERY. If so,
  only the account that paired through LensMoo works, and a second phone with another LensMoo account would fail.
* **Not to be tested by binding from JARVIS.** A bindType 0 or 1 request would make JARVIS the owner. That could
  break the official app's pairing, which must stay intact.

### H4 · The official app shows the account ID somewhere. Low, unknown.
* No source says so. A read-only look through the app's own account or profile screens by the user is harmless.
* A matching shape does not prove that a field is an account authorization ID.

## 4. Owner provisioning status

No supported self-service source for this unit has been confirmed. Only consider a credential already
identified by an official account interface or documented export. Never ask the user to share the value.
Skip the test if unavailable. No log extraction, app storage access, guessing, rebinding, or vendor contact.

## 5. Camera and voice, with and without the owner ID

The important split: **voice through the glasses needs no owner ID**; the **camera does**.

| # | Route | Needs owner ID? | Status | Notes |
|---|---|---|---|---|
| V1 | Glasses **microphone** as a standard Bluetooth headset (HFP/SCO), and **speaker** replies over A2DP/SCO | **No** | DOCUMENTED; JARVIS already attempts this | `SpeechIO.kt` already routes audio through the glasses as a call device when the setting is on. The second report (section 8) confirms HFP/SCO mic + A2DP speaker work on this family with no bind. **Unverified on any device here**, but this is the voice-first path and it is not gated. |
| V2 | Glasses microphone as an in-protocol Opus stream (`5750` act 3 `[01]`, head `0x1F`) | Yes | DOCUMENTED (one source, E13C-5) | Richer, but needs the owner ID and a new SPP command JARVIS does not send today. Not implemented. |
| C1 | **User-consented screen capture** (MediaProjection) of the official app's live preview, e.g. split screen on the Flip 5 | No | HYPOTHESIS, legitimate | Android 14 lets the user share a single app. Consent is asked every session and needs a `mediaProjection` foreground service. Unknowns: whether LensMoo sets `FLAG_SECURE` (frames would be black), the preview resolution, and whether frames stop when LensMoo is not visible. **Reversible test:** a lab screen captures one frame, reports the share of non-black pixels and its size, and saves nothing. Implemented in Lab 05 with an estimated upper-left crop, untested on hardware. |
| C2 | Photo over SPP (`57B0` → `57B1`, then `7200` / `7310` / `7300` / `7500`) | Yes | DOCUMENTED, implemented, simulated | JPEG about 640×480 per the SDK. |
| C3 | Live view over SPP (`5720`, head `0x1E` H.264) | Yes | DOCUMENTED, experimental in Lens Lab | The SDK says the preview is 160×120 and the other sources say 320×240–640×480; unverified on E13C-3. |
| C4 | Phone camera | No | implemented, field-tested earlier | Always available as the fallback. |

Recommended order for the user: ship voice first on V1 (no owner ID, no new protocol), then try the independent shared preview with explicit consent.

## 6. Gestures (related workstream)

| Path | Status | Where it is tested |
|---|---|---|
| Standard media keys over AVRCP, received by a media session | DOCUMENTED (SDK hardware notes: presses arrive as standard key events). CONFIRMED that keys reach a session on this phone (Lab 0.3.0). | Lens Lab 04 sections 1 to 3. Main app opt-in "Glasses tap talks to JARVIS". |
| Headset voice-recognition request (`ACTION_VOICE_COMMAND`, often a long press) | HYPOTHESIS for this unit | Lens Lab 04 section 5 |
| Proprietary SPP events: `C001` (PR #32: AI button), `C101` / `C107` (SDK: touch and voice actions pushed unsolicited) | DOCUMENTED. Unknown whether they are sent before owner authorization. | Lens Lab 04 "SPP listen": prefix only, then listen; it shows node names and payload lengths only |

Open question: the SDK acknowledges `C101` / `C107` with a specific ACK. JARVIS sends only the envelope
acknowledgement it already sends for every pushed frame. If the glasses repeat the event or stop sending, the ACK
format has to be verified against the SDK before anything else is added.

## 7. Next validation steps

See HANDOFF.md for the Lab 05 one-frame test (C1) and independent gesture report.
Keep the working installation and normal pairing. Do not ask for logs or device/account values.

## 8. Second external report (2026-12-23, user-supplied)

The user supplied a separate research report on the same hardware. It is third-party research: its claims are data to
verify, not vendor fact, and it says itself that the E13C-3 variant is undocumented. Where it corroborates and where
it conflicts with what we had already checked:

**Corroborated (raises confidence):**
* The report supports H1 on related devices: a 32-hex account authorization ID, sent verbatim in the
  `102E` bind (bindType 2, 16 zero bytes), validated offline. A second, independent reading of the sources agrees,
  and it reports the account id cannot be synthesised (mutation tests on real hardware, including after factory
  reset). This matches the field result that the Device ID failed.
* The envelope, CRC-16/CCITT-FALSE, channel 8 and the photo / preview nodes match what PR #32 documents.
* **New and useful:** the glasses microphone works as a plain Bluetooth headset (HFP/SCO) with no owner ID, and the
  speaker plays over A2DP. This is route V1 above and makes voice-first JARVIS-through-the-glasses not owner-gated.
* It adds an in-protocol Opus mic (`5750` / head `0x1F`) and names more relatives (E13C-1 fw 1.0.2, E13C-5 fw 1.0.0
  branded "NovaSight P3", the W600 sibling with a different auth chip). The user's E13C-3 is still not among the
  tested units.

**Conflict — not resolved in the report's favour:**
* The report calls `p3-companion` "MIT-licensed" and recommends lifting its `XkProtocol.kt` / `XkGlasses.kt`. Our own
  earlier check of that repository found **no LICENSE file**. Until that is re-verified, `p3-companion` code is
  **not portable**; only its documented facts may be used, and `beneduzi/xk-one-pro-sdk` (MIT, with its notice) stays
  the only code reference. Do not port `p3-companion` on the strength of this report.

**Scope:** No credential acquisition tools or new device commands. Voice and user-consented sharing
are independent of the direct SPP camera path. No E13C-3 owner ID has been established.
