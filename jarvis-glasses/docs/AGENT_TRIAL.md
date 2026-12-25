# PC agent trial 0.6.2 with Android Daily 0.6.1

## Start and roll back

1. Extract the PC archive to its own folder. Keep the previous PC folder. The launcher uses the existing voice Python environment under LocalAppData. It does not install packages or change pairing.
2. Run CHECK_AGENT.cmd for a disposable offline check. It uses a fake desktop, scripted replies, temporary SQLite, a simulated phone and glasses. Nothing is launched on the desktop. The optional command CHECK_AGENT.cmd --ollama also tries three fixed prompts against the configured loopback Ollama and prints each proposed tool without dispatching it. Exit 2 for this optional check can mean a cold, missing or unsuitable local model.
3. Stop the old PC server before starting VOICE_SERVER.cmd in this folder. Keep Daily connected. The app uses protocol v1. No new APK, account credentials or pairing changes are required for this trial. DAILY_CLAUDE.cmd remains the separate opt-in route for Claude questions.
4. To revert, cancel pending tasks, stop this server and run the old launcher. Pending jobs in the new local database may otherwise become due when the new server starts again.

## Field checks

| Say or type | Expected result |
|---|---|
| תזכיר לי בעוד 20 שניות לבדוק את המשקפיים | One numbered acknowledgement, then one reminder on the original phone. Compare screen and speech. |
| תזכיר לי בעוד שתי דקות לקנות חלב | Note the assigned number. Ask רשימת התזכורות and then בטל תזכורת 2 with the actual number. Check that it disappears. |
| פתח כרום בעוד דקה | No launch now. Decline at the deadline. The app must stay closed. |
| תוכל להרים קצת את הווליום | With a responsive local model expect one volume step. An ambiguous or unavailable result requests clarification. |
| הבאתי חלב | No next-track event. |
| תצלם את המסך | A PC screenshot, with no glasses capture request. Use a blank, non-private window. |

Test reminders first with neutral text. The ordinary phone reply UI, local history and audio settings apply. The service cannot promise lock-screen delivery or prove that a person heard a reminder. A phone-local timer remains the better option when the PC may go to sleep.

## Boundaries for maintainers

* The static catalogue in jarvis/tools.py supplies voice rules, UI dispatch, photo and media metadata, 15 planning schemas and the narrower 12-tool resolver list. An existing typed UI command is distinct from a model capability. The model never chooses a Python handler. External, destructive, camera, screenshot, memory-writing and task-scheduling actions are outside the new single-tool resolver.
* Deterministic requests still work without a model. For actionable alternatives, tool_resolve sends only the current text and allowed schemas, with an eight-second ceiling, to Ollama at http://127.0.0.1:11434. A score below 0.85, malformed or duplicate fields, ungrounded targets, unknown names or a missing provider lead to a local clarification. Confidence is model-reported, not a calibrated probability. This trial does not persist clarification context. Ordinary chat and the existing multi-step planner retain their separately configured routes.
* The PC queue is local SQLite next to memory.sqlite3. Only one PC service should own it. Relative time starts at server acceptance. Allow 1 second to 30 days, one duration, one occurrence, 64 pending jobs per device. It does not schedule accounts, network calls, arbitrary strings as commands, recurring routines or unattended desktop automation.
* The app's utterance and structured command routes use the original request ID. Use a fresh ID per distinct submission. All state queries and cancellations are scoped to the paired device. Terminal metadata is retained for up to seven days plus a maintenance interval. The payload column is cleared at termination. This is logical cleanup, not secure deletion. Pending content is stored locally in plain SQLite.
* Offline or busy devices wait up to 24 hours for reminders and read-only results or five minutes for an app launch. A scheduled launch always prompts at execution, even for an auto-approved app. A missing approval expires. An interrupted dispatch becomes uncertain and is never retried. A successful WebSocket send means sent, not played or acknowledged by the OS. There is no exactly-once guarantee across transport loss.
* Local command examples for clients using the existing authenticated channel are below. Only task.remind, desktop.open_app, system.time, system.date and system.status are eligible. Listing with history set to true returns state metadata silently.

```json
{"v":1,"id":"demo-1","type":"command","name":"task.schedule","args":{"tool":"task.remind","args":{"text":"Check the timer"},"delay":20}}
{"v":1,"id":"demo-2","type":"command","name":"task.list","args":{}}
{"v":1,"id":"demo-3","type":"command","name":"task.cancel","args":{"id":1}}
```
