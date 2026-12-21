# CLAUDE.md

Follow [AGENTS.md](AGENTS.md); it is the single rule set for all agents. Notes specific to Claude Code:

* The project lives in `jarvis-glasses/`; the repository root is the unrelated Pawtrack app. Do not edit it.
* Development branch for this sprint: `claude/happy-cannon-oelf0x`. Do not open pull requests unless asked.
* Cloud sessions are Linux containers without the user's PC or phone. Windows code (`desktop/windows_platform.py`,
  `tools/*.ps1`) cannot run here: mark it unverified and hand verification to the user via
  `tools/windows_smoke_test.py`.
* Android builds here need the SDK (platform 35, build-tools 35). Point `local.properties` `sdk.dir` at it;
  never commit `local.properties`.
* Before finishing a session, update HANDOFF.md (progress, files, commands, test results, bugs, blockers,
  next actions) and give the user a short Hebrew summary with the actions only they can take.
