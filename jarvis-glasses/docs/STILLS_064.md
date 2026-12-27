# Daily 0.6.4 · Still photos and event albums

Planning only, 2026-12-28. Companion to CAMERA_064.md. Preserve CAM-01 P0 diagnosis
and CAM-02 framing. Start CAM-03 after the video regression harness, share the camera
reservation with CAM-02, then CAM-04 and CAM-05. Deliver independently testable commits.
No release overwrite, firmware, pairing, signing, paid tools or new Bluetooth commands.

## CAM-03 · P1 · One shutter and one pending image

* Add a prominent home Photo button next to Video, a Tools entry and Hebrew voice
  triggers "צלם תמונה" / "צלם סטילס". No mandatory name. Support the same path from CAM-04.
  Retain existing named memory and existing single-purpose vision requests.
* Inspect JarvisCore.dailyAction, GlassesColour.Mode.PHOTO (one preview frame) versus
  LensMooGlasses.capturePhoto and LensMooSession.capture (still JPEG, fresh session
  by default). Test real quality, availability, latency and failure recovery. Prefer a
  validated native still when supported. Label a preview snapshot as such and make it an
  explicit fallback. Do not change fresh-session behaviour without evidence. Do not
  silently substitute the phone camera, the last successful photo or a second exposure.
* Use a single exclusive camera reservation across video, framing, still, colour and scan.
  Respect vision off, service stop, cancellation and disconnect. Release on all exits.
  Indicate shutter accepted, transfer, ready, saved or failed separately. Signal ready for
  the next shot. Do not delay a shutter tap into an unexpected photo later.
* A successful capture enters Daily locally with an opaque capture ID and bounded private
  temporary storage. Do not use unconditional JarvisCore.deliverImage, which can upload
  or queue for the PC. No cloud, PC upload, gallery write or saved history by default.
  Validate JPEG, bound bytes, strip location metadata on export, handle orientation.
  Give preview, Save to gallery, Add to album, Describe, Identify colour, Show, Retake,
  and Discard controls with Hebrew speech equivalents. Use the exact captured image for
  subsequent work. Explicitly identify destinations and ask before any external transfer.
  Keep local colour processing local. If an analysis service is unavailable, preserve choice.
* Implement a testable state machine. Bind each action to the originating capture ID and
  session. Never reuse a bare yes or stale UI response. Keep any PC confirmation separate.
  - Before: "את התמונה הבאה שמור בגלריה" arms one action with a visible countdown,
    consumed once. A valid photo-specific conversation may provide a purpose. An unrelated
    ongoing conversation or notification is never a photo instruction.
  - During: while the image transfers, accept "שמור באלבום נובי גוד", "מה הצבע של זה?"
    or "בטל". Allow voice and touch without waiting for JPEG completion. Keep the latest
    explicit instruction for that shot. Cancel invalidates late callbacks. No action
    before bytes are validated. If speech is in progress when bytes arrive, wait for
    its final result before asking or saving. Resolve once despite racing callbacks.
  - After: without a valid instruction ask once "צילמתי. מה לעשות עם התמונה?" after receipt.
    Provide a short, indicated response window using the existing permitted voice flow,
    plus accessible buttons. No continuous microphone. If unable to listen, offer tap.
    Show timeout and discard unclaimed private temporary data on expiry or restart.
    Before replacing a pending image resolve it or explicitly discard it.
  - Precedence: cancel/permission loss, explicit instruction for this shot, one-shot
    purpose, active album, ask once. Clear expired and failed one-shot bindings.
    A one-shot override does not silently end or change an active album.
* CAM-02 framing is opt-in. Ordinary shutter presses capture immediately without a
  mandatory alignment question. Use distinct text, sound and haptics, never colour alone.

## CAM-04 · P1 · Optional shutter on the music control

* In Settings add a key test and learn mode without taking pictures. Inspect
  MediaButtonClaim, MediaGestures, JarvisCore.onGlassesKey/applyGesturePrefs,
  JarvisService and the existing AiButton path. Daily currently learns a talk signal.
  The LensMoo adapter emits AiButton. The generic PhotoButton type is not evidence of
  a separate hardware shutter event on E13C-3. Do not assume double-tap or long-press.
* Map a verified distinct gesture to Photo or Talk and allow unmapping. Detect conflicts,
  preserve talk on another gesture when possible, never run both. Show current binding,
  distinct physical vs touch signals if measurable, and whether music took media control.
  No firmware remapping. Keep opt-in, visible, temporary and reversible. Do not steal
  active playback. Release on Stop, disconnect, mode expiry and privacy disable.
* Generic Android media transport callbacks can lack source identity. Do not treat
  every Play/Pause event as a shutter. Require reliable attribution for unattended
  capture. If ambiguous, require an explicit local capture confirmation or use
  on-screen/voice fallback. No background capture from unrelated headsets or keyboards.
  Track repeat, DOWN/UP and duplicate transport events. One intentional press, one
  shot. Preserve music outside the mode. Test screen lock separately, no platform bypass.

## CAM-05 · P1 · Collect now, present later

* "שמור תמונות כרגע כדי לשדר בטלוויזיה" or "התחל אלבום נובי גוד" opens a local
  collection session. Give it a default name if needed. Announce once that photos
  will be saved locally for later. No automatic display. One accepted press per image,
  no per-shot question or AI call. Use short feedback and a visible count. Provide
  count, review, remove last from selection, pause, resume and finish by voice and UI.
  "סיים איסוף" returns to ask mode without deleting the album. Show an inactivity limit,
  stop automatic collection on restart or disconnect. Retain successfully saved items.
* Store separately from named memories, using private, durable ordered records with
  opaque IDs and atomic writes. Handle near-full storage, duplicate names, interrupted
  transfer and app restart. Never increment on failure. No implicit gallery sync.
  Offline collection must work. Reconnection must not trigger upload or presentation.
* "תציג את אלבום נובי גוד בטלוויזיה" opens review and destination selection. Use a
  paired PC and a verified connected monitor or TV, never assume a second screen.
  Before sending or displaying, require a scoped confirmation for the exact ordered
  selection, count and destination. Freeze that snapshot, invalidate on changes.
  Reuse ConfirmationGate and desktop display checks. Agent.show_last_image uses
  a mutable last_image and can request capture when empty. Do not use it as an album.
  Use bounded explicit IDs, no surprise capture and no unrelated previous PC image.
  Keep protocol changes additive, handle 0.6.3 peers gracefully. No silent retries.
* Slideshow controls: previous, next, pause, resume, stop. Clear the presentation on
  stop and timeout, remove temporary PC copies. On missing display, denied approval
  or lost link, fail closed and retain the local album. No fallback to the primary
  monitor. If PC support is incomplete, ship local collection separately, clearly
  showing that TV presentation is unavailable. Do not claim direct casting.

## Required evidence and field retest

Automate state transitions with fake clock, slow JPEG, duplicate completion, cancel,
timeout, revoked vision, overlapping PC prompts, ambiguous key sources, music, repeated
presses, disabled mode, conflicting bindings, wrong image, stale approval, storage failure,
offline restart and lost display. Assert zero unsolicited network or capture calls.
Extend UI and protocol tests. Run existing suites per CAMERA_064.md. Keep hardware claims open.

| ID | Physical test | Expected result |
| --- | --- | --- |
| C17 | Tap Photo with no context | One fresh image, one question, save or discard |
| C18 | Set next-shot purpose, take two shots | First obeys, second asks |
| C19 | Speak while transferring, then repeat with cancel | Same image used exactly once, cancelled shot never saved |
| C20 | Learn side control, then try music, other headset and screen lock | No surprise shutter, report event availability per state |
| C21 | Collect ten numbered cards offline, one press per ready cue | Ten ordered photos, no questions, no upload |
| C22 | End collection, restart and reconnect | Album remains local, next shot asks, no presentation |
| C23 | Reject show, then approve selected subset on verified TV | Nothing on rejection, only selected images in order after approval |
| C24 | Stop slideshow, unplug TV and try an old confirmation | No unintended display, local originals preserved |
| C25 | Switch video, still, colour, still and disconnect mid-transfer | Exclusive ownership, no stale picture, recovery possible |
