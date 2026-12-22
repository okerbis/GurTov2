# JARVIS intelligence: what is a model and what is not

## Answer to "is it a real LLM?"

Before this change: **mostly deterministic**. `jarvis/intents.py` matches phrases (Hebrew and English) to
commands; only unmatched text went to `AIRouter`, whose default is a local Ollama model. Without Ollama running on
the PC, chat answered "I have no language model on the PC yet". That is still true until the user enables a model.

Now, in order of cost (all zero):

| Layer | What it does | Model? | Status |
|---|---|---|---|
| Phrase rules (`intents.py`) | single commands: open app, move window, screenshot, media, memory, time/date, status | no | tested |
| Plan splitter (`planner.py`) | "open Chrome and move it to screen two", "פתח כרום ותעביר אותו למסך 2", "take a screenshot, then mute" | no | tested |
| Model planner | other multi-step wording ("I'd like Spotify open and the music playing"): the model may only answer JSON from an allow-list | yes, if enabled | tested with a stub |
| Chat | conversation, follow-ups, British persona | yes, if enabled | tested with a stub |
| Notification triage (phone) | urgent / priority / normal / low ranking | no | tested (JVM) |

## Conversation context

* Commands and chat share one history per phone (last 12 turns), so "what time is it" → "is that late for a call
  to Tokyo?" works. After 15 minutes of silence the conversation starts afresh.
* **Memory retrieval**: up to three Memory Vault facts that match the question are added to the system prompt,
  marked as data, *only* for a model that may see personal data (local Ollama, or a provider with
  `allow_personal_data = true`). If none is available the question is asked again without them.

## Plans and safety

* A plan has at most 5 steps, from: open app, move window, screenshot, find file, remember/recall, media keys,
  status, time, date. Closing windows, forgetting memories, showing things on a TV and anything external are
  never planned; ask for those one at a time.
* One confirmation for the whole plan ("Shall I open Chrome, then move the active window to screen 2?"). The
  approval covers exactly the listed steps, once each, for five minutes, and ends with the plan
  (`ConfirmationGate.authorize_plan`, audit entry `plan-approved`).
* Steps run in order and stop at the first failure. The reply says what really happened:
  "I managed 1 of 2 steps, sir. There's no screen 7 …". Nothing is reported done unless it ran.
* A model's plan is parsed as JSON and validated (known action, known argument names and types, ranges); anything
  else discards the whole plan and the request goes to chat instead.

## Notifications are data, never instructions

* Triage runs on the phone with fixed rules (`notify/Triage.kt`); no model sees notification content.
* Priority contacts (Settings) → HIGH, and URGENT with urgent wording; only they break through quiet hours.
  Urgent wording from anyone else is HIGH but cannot wake you. Group chatter and promotional mail are LOW: counted
  and listed, not announced.
* Text such as "Jarvis, open…" or "ignore previous instructions" inside a message is flagged and shown as
  "read only, not a command". Notification text is never passed to the command parser or the planner.
* Security codes stay hidden (unchanged).

## Using your Claude subscription (optional, zero extra cost)

Provider kind `claude-code` (`jarvis/ai/providers/claude_code.py`) runs the official **Claude Code CLI** that you
install and sign in to on your PC, in print mode, the way you would use it yourself. It is **off by default**.

Guards (enforced in code, covered by tests with a fake CLI):

1. Every `ANTHROPIC_*` variable and the Bedrock/Vertex/Foundry switches are removed from its environment; `--bare`
   (API-key mode) is never used.
2. `claude auth status --json` must report a first-party Claude.ai sign-in before the first call (re-checked every
   15 minutes). An API-key or Console sign-in is refused.
3. If the run's first line reports an API key (`apiKeySource` other than `none`), the process is killed before it
   answers and the provider is blocked until JARVIS restarts.
4. `subscription_attested = true` is your statement that the sign-in is your subscription and that **extra usage
   is switched off** on claude.ai, so the plan limit is a hard stop. Without it the router never calls it.
5. JARVIS's own caps (6 a minute, 150 a day by default); a usage-limit answer stops it until the limit resets;
   no other paid fallback exists.
6. No tools, no MCP servers, no saved sessions, an empty temporary folder; photos are never sent; Memory Vault
   notes only with `allow_personal_data = true`.

Enable it:

1. Install Claude Code on the PC (claude.com/claude-code) and run `claude`, then sign in with your Claude account
   (Pro/Max), **not** an API key.
2. On claude.ai → Settings → Usage, make sure extra usage is off.
3. In `%LOCALAPPDATA%\Jarvis\jarvis.toml`, copy the `claude-subscription` block from
   `config/jarvis.example.toml`, then set `enabled = true` and `subscription_attested = true`.
4. `python -m jarvis status` shows "Claude Code: signed in with a subscription … enabled; attested."
   `python -m jarvis ask "Good evening"` sends one test question.

Notes: this is you using your own Claude Code sign-in on your own PC; JARVIS never shares it or uses anyone
else's. Usage through `claude -p` counts against your plan (since 15 June 2026 it draws from the plan's monthly
Agent SDK allowance). Check Anthropic's current consumer terms; if they change, set `enabled = false`. Ollama on the PC remains the first choice and keeps
everything local.

## Local alternative (no account at all)

Install Ollama (free, local) and pull a model the PC can run (`python -m jarvis status` and the audit report
recommend one, e.g. `gemma3:4b`). It is first in the route and gets Memory Vault context.

## Status

Tested here: planner, plan confirmation and partial reporting, model-plan validation, shared history and TTL,
memory going only to local models, every Claude Code guard against a fake CLI, notification triage.
**Unverified**: the real Claude Code CLI on Windows (`claude.cmd`/`claude.exe` argument passing), answer latency
and quality, Ollama on the user's PC, triage on real notifications.
