# Daily 0.6.4 camera work order

2026-12-28 | Planning only | Base Daily 0.6.3 (11), df79663 | Android, XK One Pro E13C-3

Work on an isolated branch from this handoff. Read AGENTS.md. Keep 0.6.3 available for comparison.
Ship small independent commits in the order below. No changes to pairing, firmware, signing identity,
server, Bluetooth commands or paid services. Keep one camera owner and the existing vision switch.
No identifiers, images, raw streams or per-frame fingerprints in logs, commits or reports.

## CAM-01 · P0 · Recording shows one still

Field report: starting video yields a single frame instead of moving video. Unknown whether the live
surface, exported MP4, or both freeze. File existence, elapsed counter, duration and cause are unknown.
A previously smooth vendor preview is a useful control, not proof of the current stream.

### Investigate before changing the codec

Paths below are relative to android/app/src/main/java/com/jarvis/glasses.

1. Trace glasses/LensMooSession.runPreview and handle through LensMooVideo.accept, LensMooGlasses.samplePreview,
   vision/GlassesClip.record, vision/AvcClip.append, MediaMuxer, MediaStore and ui/GlassesVideoActivity.
   Compare the working preview and recording paths sequentially. Never open two simultaneous streams.
2. Add local, opt-in end-of-run diagnostics. Count incoming chunks, complete packets, queue peak and drops,
   accepted pictures, decoder inputs/outputs, actual frame-render callbacks when available, muxed samples,
   first/last timestamps, maximum inter-frame gap, elapsed time and exact stop reason. Show a short copyable
   summary even on failure. Replace silent error collapse with a safe stage and reason, no exception payload.
3. Trace where progress stops. If packets stop, inspect reassembly, acknowledgement timing and camera reuse.
   If pictures stop, verify the one-access-unit-per-packet assumption, SPS/PPS changes, IDR and slice boundaries.
   If decode stops, check codec config, surface lifetime, output draining, input backpressure and queue overflow.
   Currently append waits for a decoder input slot. A stalled preview can stall capture too. If arrival continues,
   isolate mux input from preview backpressure with bounded memory. If only playback freezes, inspect NAL framing,
   sync flags, track dimensions and monotonic presentation times. Treat these as hypotheses.
4. AvcClip.ready currently accepts two samples spanning 250 ms. GlassesClip probes only time zero with
   OPTION_CLOSEST_SYNC. Neither proves motion. Before publishing, verify multiple timed video samples and
   decodability beyond the first frame. Avoid repeated nearest-keyframe probes. A still scene is valid video.
   Do not fabricate motion or repair missing frames by duplication. Detect stalled progress and show a clear
   Hebrew retry or partial-save message. Never report a one-frame file as success. Preserve cleanup on error,
   cancel and permission loss. Retain silent MP4, 60 s / 16 MiB / 3600 frame limits and Movies/JARVIS.

### Regression and exit criteria

* First add failing tests for a single frame, a stream stalled after the first picture, invalid later data,
  multiple slices, timestamp jitter, backpressure, cancellation and recovery. Keep a stable scene positive case.
* Feed a local synthetic moving marker through the production path. Test actual Android mux and decode on a
  device or emulator where available. Inspect track duration, PTS and decoded frames at 10%, 50% and 90%.
  The marker must change position. A byte count, a thumbnail or the existing optional AvcClip fixture alone
  cannot pass this test. If Android is unavailable, report exactly what the JVM tests cover.
* Physical C06–C12: record a moving hand or clock for 10 s. Note preview motion, counter and gallery playback
  separately. Target 9–11 s from first moving frame, visible motion throughout and correct orientation.
  Repeat three times without reconnecting. Test cancel, disconnect, bounds and a subsequent colour request.
  No stuck camera, orphaned pending item or false success. Keep hardware status open until retested.

## CAM-02 · P1 · Wearer looks at a target outside the camera centre

Field report: camera points slightly left relative to the wearer's intended view. No measured angle or
eye tracking. A target can be missing entirely. A crop cannot recover it. Never assume a fixed direction.

### Minimum implementation for the next trial

1. Add an optional Hebrew framing check in Tools > Glasses and before recording, photo, colour and barcode.
   Keep direct capture available. Use a short explicit local preview with a visible stop control and timeout.
   Show the whole frame, camera centre and intended sampling region with text and distinct shapes, not colour
   alone. No save or upload during alignment. Keep preview and recording states distinct. Release resources
   on pause, timeout, cancellation, disconnect or permission loss. No all-day capture.
2. Support hands-free confirmation. For an explicitly selected, locally detectable target (e.g. barcode or
   printed calibration marker), report centre / left / right / high / low and a short head movement cue.
   Example: "המטרה מימין בפריים, סובב מעט ימינה". Check orientation first. Require stable detections,
   suppress repeated speech and use a dead band. When missing, stale, ambiguous or too dark say
   "לא זיהיתי את המטרה, נסה לכוון מחדש". Do not guess which way to turn outside the frame.
   For arbitrary objects show the actual preview and ask for user confirmation. Never infer gaze or invent
   an object label. If semantic recognition is unavailable, disclose that limit. No cloud fallback.
3. Offer confirm, retry and cancel by button and voice, scoped to this capture only. A generic yes must
   never approve an unrelated PC action. Invalidate on timeout, new request or pending PC confirmation.
   Recheck freshness immediately before capture. For video the elapsed clock starts only after recording begins.
4. Optional calibration after the above works: have the wearer look at a fixed target and tap its displayed
   position. Store only normalized offsets locally, default off, resettable. Map through rotation, mirror,
   letterboxing and crop. Check near/far parallax. Apply to vision/GlassesColour and ColourProbe.Frame.centre
   for colour and comparison, clamp the entire sample grid and invalidate stale reference samples.
   Preserve full-frame photo/video and full barcode search. Recheck still/preview alignment separately.

### Regression and exit criteria

* Synthetic targets at centre, four edges, corners, missing, multiple, rotated, mirrored and low light.
  Test jitter, expiry, duplicate answers, approval isolation, reset, disabled mode and no storage on cancel.
* Physical C13–C16: aim at a printed target at arm's length and across the room. Move across left/centre/right
  and outside the view. Compare the spoken cue, preview and saved framing. Repeat with the phone in a pocket
  using a supported target. Run five attempts per distance with assistance off and on. Report hit counts,
  incorrect confirmations, latency and comfort. No false centred cue for an absent target.

## Delivery

Run Daily JVM tests with -PjarvisDaily=true :app:testStagingUnitTest, node tools/check_daily_ui.cjs and
available media fixtures. Extend UI checks for framing, cancellation and error states. Build only with the
authorized project setup. Do not replace the signing key or publish over 0.6.3. Document missing tools.
Update HANDOFF.md, PROJECT_STATE.md, TEST_REPORT.md and QA_TEST_RESULTS.md with evidence per ticket,
remaining hypotheses, rollback and a short Hebrew retest list. Push the feature branch only. No merge.
