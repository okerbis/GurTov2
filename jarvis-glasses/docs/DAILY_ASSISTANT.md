# Everyday assistant scenarios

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
