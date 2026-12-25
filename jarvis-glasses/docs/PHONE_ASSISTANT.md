# JARVIS Daily 0.6.3

A personal Android trial for an existing paired phone and XK One Pro. Android build command from the
android directory is `gradle -PjarvisDaily=true :app:assembleStaging :app:testStagingUnitTest`.
Use the same private signing key to update Daily. This variant uses the Daily manifest. It has a
narrow, optional listener separate from the Full notification database. Generic staging still has no
listener. Leave Full, the existing phone pairing and the working Lens Lab installed during testing.

## On the phone

* Home provides manual Tools, Video, Timer and Claude buttons. The tools page has 20 actions with
  categories for glasses, shopping, memory, scripts and phone. The compact view retains text entry,
  approvals and navigation. Large system text, split screens, cover launcher eligibility and exact
  layout on Samsung hardware still require manual testing.
* The clock uses one elapsed-time Android alarm, 1 second to 24 hours. It survives normal UI closure.
  It requires normal notification delivery and exact alarm access. If unavailable, open the OS clock
  with a suggested duration and confirm there. Clocks set by other apps are separate. Daily posts
  one notification, subject to sound, lock screen and DND settings. No reboot or force-stop recovery.
* To connect, stop other users of the preview, leave Bluetooth paired, open Tools, select glasses
  and enter the verified Owner ID on the phone for this session only. The existing connection syncs
  the glasses clock. Do not send the identifier or include it in a report.
* Start Video, then tap Start to open the authenticated preview. The timer starts on received frames.
  Stop saves an MP4 in Movies/JARVIS via MediaStore. Check any gallery sync settings. Cancel discards
  the recording. Leaving stops capture and attempts to save a valid clip. A disconnection, an invalid
  stream or process death can lose the clip. Recordings are silent. Bounds are 60 seconds, 16 MiB of
  compressed samples and 3600 pictures, whichever comes first. This copies the existing live preview,
  using the same tested transport path as the lab. Camera orientation, frame rate and encoder output
  on this particular device need field verification. No new device commands or firmware.
* For a background test, first enable the glasses talk gesture while the screen is on, give permission
  for notifications and microphone and keep the foreground service running. Test with the screen locked.
  Stop in that service notification clears the gesture and releases the link. Android can restrict
  background microphones. ACTION_ASSIST opens the home screen only, if the phone offers Daily as a
  digital assistant. No always-on Claude hotword or silent handoff to another app.
* English-only audio can still use George. A mixed sentence goes through the phone TTS engine,
  changing voices at script boundaries. Confirm Hebrew and English voice data are installed. Android
  recognition and TTS engines can have their own network settings.

## Optional notifications and context

In Tools open the message follow-up menu. Try the synthetic examples first. No access is needed for these.
For real notifications, save the exact WhatsApp display name for the spouse and, independently, one group.
Only enable Android notification access if comfortable with its broad scope. Daily discards other packages
before extracting content. A name match is a convenience filter, never proof of identity. Disable duplicate
announcements from Full if needed. The service runs only on new notifications, ignores ongoing notifications,
summaries and self messages when identified, and respects quiet hours. This depends on Android and WhatsApp
providing usable metadata. Removing notification access does not require uninstalling Full.

The phone keeps one description in memory for up to 90 seconds. A second pending alert, a blocked substring,
urgent content, a code, an unknown phrase or an ambiguous group produces no detail. A group can only announce
its name. Simple shopping requests, arrival questions and a callback are recognized. The answer is consumed
once. The follow-up button, or asking what the message was about, does not send a reply. Approve the proposed
shopping addition by button or an explicit voice answer within 30 seconds. Even demos can update the real list
after approval. Clear chosen names and disable the PC option in the same menu. Revoke OS access separately.

Optional indirect shopping inference is off by default. After a follow-up question, only eligible short
phrases entirely within a grocery vocabulary are passed to the paired PC with the product replaced by
a generic word. The PC validates this again. Only an enabled local Ollama chat model on the default loopback
endpoint may classify this hint. The default local model is gemma3:4b. No tool calls, history or hosted
fallback. Any failure, timeout or output other than the exact accepted category leads to a private response.
This does not provide open-ended summarization. Never depend on the heuristic filter for perfect detection.
The earlier Full notification archive remains a separate app.

## Local follow-up and correction trial

1. The synthetic milk demo is in Tools, Phone, על מה ההודעה?. It needs neither notification access nor
   a PC. Ask מה היא כתבה לי? or press על מה זה?. The proposal is local. As in the shopping demo, choosing
   an action really does change local data. Use בטל תזכורת on the result card to cancel during testing.
2. Within 30 seconds choose הוסף חלב or בעוד שעה. Alternatively say תזכיר לי בעוד חצי שעה. The offer
   is consumed once. A separate request with an explicit title always uses that title.
3. For two minutes after scheduling, say בעצם בעוד שעתיים or תבטל את התזכורת. Time is relative to
   the correction. Repeated edits use the same database row and alarm identity. The previous
   deadline is checked again. An unrelated turn, competing alert, lost access or a process restart
   can end this conversational shortcut. The saved reminder remains on the phone.
4. Outside the short editing window, open Reminders and expand a future row. שינוי זמן offers 10,
   30, 60 or 120 minutes from now. The local list is separate from PC jobs. Asking to cancel a
   numbered reminder routes to phone list management instead of guessing a PC task number.
5. Android channel settings, alarm permissions, sleep and vendor background restrictions affect timing.
   Without exact alarm permission the OS may defer delivery. When notifications are blocked the phone
   reports the saved reminder and the limitation. It is not a guarantee of delivery.

For a message-derived reminder, the local title contains only a fixed action and a known grocery,
for example להביא חלב. No notification text, contact or conversation ID is copied into the reminder.
The new alert, automatic speech, home label and briefing use generic wording. Open the reminders list
for details. Original alert summaries are still shown and may be spoken when explicitly requested.
The app does not forward these reminder requests to the PC. Speech services have their own privacy
settings. The existing optional indirect classifier is unchanged.

## Optional PC server on Windows

1. Extract into a new directory. Keep the working copy intact. Use the existing voice Python environment.
   Stop the old server before starting another on the same port. Normal startup is VOICE_SERVER.cmd --pair.
2. To try named Claude questions instead, confirm that official Claude Code is already signed in to an
   existing eligible subscription and extra usage is disabled. Run DAILY_CLAUDE.cmd and type YES only if
   both statements are true. Otherwise exit. This changes no configuration files. It removes Claude Code
   from ordinary chat and planning routes for that process only. The subscription check uses the configured
   Claude Code executable or claude on PATH. Explicit uses count against subscription limits.
3. In Daily open Settings / Advanced tools and pair this app if necessary via the fresh code shown on the
   PC at http://127.0.0.1:8766/pair. Regular phone features do not depend on a PC.
4. Try a harmless question. The typed or spoken question goes to the linked PC. The PC asks for explicit
   confirmation before sending the single question to Claude Code. Reject first. Then ask again and approve.
   This uses the existing provider without tools, MCP servers, notification data or previous conversation.
   There is no automatic resend of an offline question. The Claude phone shortcut only opens the official app.
   End this server and restart the original one to go back.

## Platform references

* https://support.claude.com/en/articles/11869629-use-claude-with-android-apps
* https://support.claude.com/en/articles/15036540-use-the-claude-agent-sdk-with-your-claude-plan
* https://developer.android.com/develop/background-work/services/alarms/schedule
* https://developer.android.com/reference/android/service/notification/NotificationListenerService
* https://developer.android.com/reference/android/media/MediaMuxer
* https://developer.android.com/training/data-storage/shared/media
* https://developer.android.com/reference/android/speech/SpeechRecognizer
