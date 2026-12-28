# Daily + PC integrated assistant release

This supersedes per-feature installation requests. Develop and test internally in small commits. Deliver one matched Daily and PC candidate only when all three journeys below pass automated integration, using a documented model configuration with zero extra spend. Keep the current trial available for rollback. No pairing resets, firmware changes or automatic provider opt-ins.

## What exists and what must connect

The PC has a registry, a one-shot queue, intent parsing, a limited local resolver, plans, confirmations and short chat history. Daily handles several actions and notification follow-ups locally. Explicit Claude questions are isolated single turns. These paths still need one conversation. A working camera or a text answer alone cannot qualify a build.

1. Give each interaction a device-scoped turn ID and each action an ID. Daily reports bounded state (requested, awaiting approval, started, verified, failed, cancelled or unknown) and an allowlisted reason to the same session. Keep images, notification bodies, credentials, paths and raw errors off this channel. Deduplicate retries and reject stale results. Never replay an action after reconnect.
2. Route Hebrew speech and typed input through the same coordinator. Expose model availability and context limits. Let the model propose typed tools and ask for missing details. Validate arguments, permissions and each sensitive step outside the model. Support corrections, cancellation and follow-up questions. Use the latest verified result for explanations. Require explicit opt-in before any external model gets context. Retain direct Claude mode as a separate option.
3. Integrate manual controls, glasses button, voice and camera with those results. Keep private content local. Expire short context, clear on user request and isolate devices. Resume safe pending context after a transient link loss. Require fresh approval when scope changes.
4. Automate the journeys with fake hardware, deterministic model responses, simulated connection loss and the actual phone/PC message schema. Run a separate inference smoke check with an approved available model. A scripted reply cannot establish language quality. Record pending device-only checks separately.

## One acceptance session

| Journey | Expected evidence |
| --- | --- |
| Ask in Hebrew to start a timer and perform a sensitive PC action. Change the request, decline the action and ask what happened. | Bounded listening, usable Hebrew speech, actual timer state, no unapproved second action, explanation grounded in both outcomes. Repeat with model unavailable. |
| Start a shopping list, photograph items by button and ask what is missing. Preview, record motion and ask whether the video saved. Interrupt Bluetooth. | Framing guidance, context-aware still or clarification, playable moving clip, accurate failure reason if injected, safe recovery without duplicate work. |
| Receive repeated upload updates, a new message and a protected message. Ask about it and request a reminder. | No progress spam, one alert per distinct message, private details withheld, reminder once, no replay after reconnect. |

Use one installation and one consolidated field report. Hardware success remains unverified until observed. Longer projects (general browser/Drive automation, open-ended computer control, wake word, duplex conversation and long-term semantic recall) stay visible in the backlog. They are outside this proposed daily-use acceptance scope.
