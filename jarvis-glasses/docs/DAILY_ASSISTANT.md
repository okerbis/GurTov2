# Everyday assistant scenarios

## 2026-12-24 · JARVIS Daily 0.6.1

See [Phone assistant](PHONE_ASSISTANT.md) for the updated 20-tool layout, recording, optional
notifications and subscription controls. The home Tools shortcut opens the prior Daily page.
The video tool, unlike the older analysis tools, deliberately publishes a user-requested clip.

## 2026-12-24 · JARVIS Daily 0.5.0

Open Workspace / Daily. Use the keyboard or spoken commands. Hebrew responses depend on the phone's
speech engine. The system speech recogniser can use connectivity. The features below need no PC
service. The existing voice router may use the separately paired PC to speak supported English text.

| Scenario | Example | Expected behaviour |
| --- | --- | --- |
| Parking | חניתי בקומה מינוס שתיים ליד המעלית / איפה חניתי | Recall the newest spoken note with its time. No GPS. |
| Object | תזכור ששמתי את המטען במגירה / איפה שמתי את המטען | The same object label retrieves the latest note. |
| Price | השווה מחירים 500 גרם ב־12 מול 750 גרם ב־15 | Compare numeric prices in matching dimensions. Use digits, no OCR. |
| Cue sheet | התחל תסריט / השורה הבאה / חזור על השורה / השורה הקודמת | Edit one line per cue. The position survives a restart. |
| Retail | סרוק ברקוד | Hold a UPC-A, EAN-8 or EAN-13 label facing the lens. Open product details, link an existing list name, confirm before checking. |
| Colour | שמור צבע / זה אותו צבע | Compare a session reference with a second target in the same lighting. Report colour names and relative brightness. |
| Camera journal | שמור תמונה בשם מטען / הצג זיכרון מטען | Save a single preview JPEG. Reopen with the label, or select and delete from the local journal. |
| Battery | כמה סוללה נשארה במשקפיים | Refresh the reading over the existing session. |

The local journal accepts up to 60 entries. New entries do not silently overwrite old ones.
Stored frames live in the app's no-backup directory. Other preview modes leave frames in memory only.
Motion, focus and resolution can prevent optical decoding. The phone barcode scanner is a separate
manual choice. Codes are matched locally against user-assigned product names. Unknown codes never
mark the list or trigger external lookups. The list represents user confirmations, not visual proof
that an item is physically in a cart.

Sample a reference before comparing. Name and brightness are approximate. A match is not guaranteed
under different lighting. A saved image is a visual reminder without automatic object or text recognition.

## Available for field testing in Vision 0.4.0

* Direct LensMoo colour request. Pair in Android first. Close competing clients. Open Settings,
  LensMoo glasses. Connect with the previously verified account identifier. The masked native dialog
  passes it to the local connection factory in memory. Disconnect to drop that factory. The initial
  handshake checks owner acceptance before clock sync. It does not try new IDs.
* After the battery appears, open that row again and select What colour? Aim at a single matte object.
  The phone decodes a brief authenticated preview, samples the central region and requests camera idle.
  Frames stay in memory. This local path can send the answer text to the paired PC for George.
  The existing PC-initiated image, describe and still-photo paths are separate and may send images.
* Workspace / Shopping list. Edit one product per line, use checks to mark or undo. Local Hebrew
  phrases include `תוסיף חלב לרשימת הקניות`, `שמתי בעגלה חלב`, `מה נשאר לקנות?`.
  Add one product per command. Checks require a matching name. Re-adding a checked item restores it.
  Replies report unchecked entries only. Standard conversation history and system speech recognition
  still apply. Speech engines and Bluetooth microphone routing need device testing.

## Proposed next experiments (not enabled)

1. **Cart comparison**. Reuse the explicit short capture. Pass a selected frame to a local barcode,
   OCR or vision pipeline with permission. Match evidence to the list. Distinguish a possible sighting
   from a user-confirmed item. An absent detection is inconclusive. Test hidden items, near-identical
   packaging, quantities and two views of the same cart before proposing changes.
2. **Visual reminders**. Read the parking floor and pillar on request. Save a short location note
   and timestamp after the user checks the text. Prefer the last observed location with its time.
3. **Desktop work**. Keep the current tool-free Claude Code provider separate from any executor.
   Design a persistent queue with progress, cancel, bounded retries and a pause on sign-in challenges.
   Limit each job to approved inputs, tools, output folder and duration. Treat pages, emails and files
   as data. Never let their content broaden permissions. Enforce ConfirmationGate and cost policy.
4. **Job shortlist**. Start from opted-in job-alert mail, supplied posts and authorized company career
   sources. Deduplicate by role, employer and link. Rank up to ten open roles using explicit criteria.
   Explain each score with evidence and gaps. Read a designated CV, prepare separate draft copies and
   a change summary. Preserve the original and never fabricate experience. Confirm the batch and
   destination before upload. Sending or submitting applications requires its own approval.
   Test with fixtures before live connectors. No automated LinkedIn browsing.

## References

* [Meta on parking and shopping prompts](https://about.fb.com/news/2024/09/ray-ban-meta-glasses-new-ai-features-and-partner-integrations/)
* [MentraOS examples](https://github.com/Mentra-Community/MentraOS)
* [Claude Cowork scheduled tasks](https://support.claude.com/en/articles/13854387-schedule-recurring-tasks-in-claude-cowork)
* [Claude Code print mode](https://code.claude.com/docs/en/headless)
* [LinkedIn alerts](https://www.linkedin.com/help/linkedin/answer/a511279) and [automation restrictions](https://www.linkedin.com/help/linkedin/answer/a1341387)
