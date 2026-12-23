"""Claude through the user's own Claude Code sign-in (their Pro/Max subscription), never through a paid API key.

Opt-in and personal: JARVIS runs the official ``claude`` CLI that the user installed and signed in to on this PC,
in print mode, the way an individual uses Claude Code. Nothing here is a third-party service using someone else's
credentials. Guards, all enforced in code:

1. **No API keys.** The child process gets an environment without ``ANTHROPIC_*`` variables and without the
   Bedrock/Vertex/Foundry switches, so it cannot bill an API account through them. ``--bare`` is never used (it
   forces API-key auth).
2. **Subscription sign-in only.** Before first use (and every 15 minutes) ``claude auth status --json`` must say
   ``loggedIn`` with a first-party Claude.ai/OAuth sign-in. Anything else is refused with the method it reported.
3. **The run itself is checked.** The stream-json ``init`` line must report ``apiKeySource: "none"``; otherwise the
   process is killed before an answer is used and the provider is blocked until restart.
4. **Operator attestation.** ``subscription_attested = true`` in jarvis.toml means the user confirms the sign-in is
   their subscription and that *extra usage* (pay-as-you-go beyond the plan) is switched off on claude.ai.
   Without it the tier is UNKNOWN and the router never calls this provider.
5. **Bounded use.** The router's rpm/rpd caps apply; a usage-limit answer marks the provider exhausted (no retry,
   no other paid fallback); one request at a time; a hard timeout kills the process.
6. **Nothing personal by default.** Memory excerpts, photos and notifications are never sent unless
   ``allow_personal_data`` is set; tools are disabled (``--tools ""``), MCP servers are not loaded and sessions are
   not saved; it runs in an empty temporary folder.

The CLI reports a notional ``total_cost_usd`` even on a subscription; that is not a charge, so the response's
``cost_usd`` is 0 (guard 4 is what makes that true). UNVERIFIED on the user's PC until they enable it.
"""

from __future__ import annotations

import asyncio
import json
import os
import re
import shutil
import tempfile
import time
from typing import Any

from ...errors import JarvisError
from ..cost_policy import CostTier
from ..types import ChatRequest, ChatResponse
from .base import Provider, QuotaError

# Sign-in methods accepted as "the user's own subscription". Unknown methods are refused, never guessed.
SUBSCRIPTION_METHODS = ("claude.ai", "claudeai", "oauth", "oauth_token", "subscription")
_STRIP_PREFIXES = ("ANTHROPIC_",)
_STRIP_EXACT = {"CLAUDE_CODE_USE_BEDROCK", "CLAUDE_CODE_USE_VERTEX", "CLAUDE_CODE_USE_FOUNDRY",
                "CLAUDE_CODE_SIMPLE", "AWS_BEARER_TOKEN_BEDROCK"}
_LIMIT = re.compile(r"usage limit|rate limit|limit reached|out of (?:extra )?usage|credit", re.I)
_BATCH_UNSAFE = re.compile(r'["%^&|<>!\r\n]')


def child_env(base: dict[str, str] | None = None) -> dict[str, str]:
    env = dict(os.environ if base is None else base)
    for k in list(env):
        if k.startswith(_STRIP_PREFIXES) or k in _STRIP_EXACT:
            del env[k]
    return env


def transcript(request: ChatRequest) -> str:
    """The conversation as one prompt (the CLI takes one message per run)."""
    turns = list(request.messages)
    last = turns.pop() if turns and turns[-1].role == "user" else None
    lines = []
    if turns:
        lines.append("Conversation so far (oldest first):")
        lines += [f"{'User' if m.role == 'user' else 'Jarvis'}: {m.content}" for m in turns]
        lines.append("")
    lines.append("The user now says:" if last else "")
    if last:
        lines.append(last.content)
    return "\n".join(lines).strip()


class ClaudeCodeProvider(Provider):
    kind = "claude-code"

    def __init__(self, config, http, secret_lookup=lambda name: None):
        super().__init__(config, http, secret_lookup)
        self._lock = asyncio.Lock()
        self._auth_ok_at: float | None = None
        self.blocked_reason = ""
        self.last: dict[str, Any] = {}

    # -- policy ----------------------------------------------------------------------------------------------
    def cost_tier(self, model: str) -> tuple[CostTier, str]:
        if self.blocked_reason:
            return CostTier.UNKNOWN, self.blocked_reason
        if not self.config.subscription_attested:
            return CostTier.UNKNOWN, ("set subscription_attested = true after checking that Claude Code is signed in "
                                      "with your subscription and extra usage is off")
        return CostTier.FREE, "covered by your existing Claude subscription (attested, verified per run)"

    def supports_personal_data(self) -> bool:
        return self.config.allow_personal_data

    def egress_urls(self) -> list[str]:
        return []  # the CLI talks to Anthropic itself; our own HTTP client is never used

    def executable(self) -> str:
        cmd = self.config.command or "claude"
        found = shutil.which(cmd)
        if not found:
            raise JarvisError(code="AI_PROVIDER_UNAVAILABLE", message=f"Claude Code CLI '{cmd}' not found",
                              message_he="Claude Code לא מותקן במחשב.",
                              action="Install Claude Code on the PC and sign in with `claude` (subscription login).")
        return found

    # -- calls -----------------------------------------------------------------------------------------------
    async def _run(self, argv: list[str], stdin: bytes, timeout: float, cwd: str) -> tuple[int, bytes, bytes]:
        proc = await asyncio.create_subprocess_exec(*argv, stdin=asyncio.subprocess.PIPE, stdout=asyncio.subprocess.PIPE,
                                                    stderr=asyncio.subprocess.PIPE, env=child_env(), cwd=cwd)
        try:
            out, err = await asyncio.wait_for(proc.communicate(stdin), timeout)
        except asyncio.TimeoutError:
            proc.kill()
            await proc.wait()
            raise JarvisError(code="AI_TIMEOUT", message="Claude Code did not answer in time",
                              message_he="Claude Code לא ענה בזמן.", action="Try again, or raise timeout_s.",
                              retryable=True)
        return proc.returncode or 0, out, err

    async def _stream(self, argv: list[str], stdin: bytes, timeout: float, cwd: str) -> tuple[int, str, bytes]:
        """Runs the CLI and reads its JSON lines as they come, so a wrong key source stops it before any request."""
        proc = await asyncio.create_subprocess_exec(*argv, stdin=asyncio.subprocess.PIPE, stdout=asyncio.subprocess.PIPE,
                                                    stderr=asyncio.subprocess.PIPE, env=child_env(), cwd=cwd,
                                                    limit=4 * 1024 * 1024)
        lines: list[str] = []

        async def pump() -> bytes:
            assert proc.stdin and proc.stdout and proc.stderr
            errors = asyncio.ensure_future(proc.stderr.read())   # drained alongside, so a chatty stderr never blocks
            try:
                proc.stdin.write(stdin)
                await proc.stdin.drain()
                proc.stdin.close()
                while raw := await proc.stdout.readline():
                    line = raw.decode("utf-8", "replace")
                    lines.append(line)
                    if '"init"' in line:
                        self.check_init(line)   # raises on an API key: the process is killed below
                return await errors
            finally:
                if not errors.done():
                    errors.cancel()

        try:
            err = await asyncio.wait_for(pump(), timeout)
            await proc.wait()
        except BaseException as exc:
            if proc.returncode is None:
                proc.kill()
                await proc.wait()
            if isinstance(exc, asyncio.TimeoutError):
                raise JarvisError(code="AI_TIMEOUT", message="Claude Code did not answer in time",
                                  message_he="Claude Code לא ענה בזמן.", action="Try again, or raise timeout_s.",
                                  retryable=True)
            raise
        return proc.returncode or 0, "".join(lines), err

    def check_init(self, line: str) -> None:
        try:
            ev = json.loads(line)
        except json.JSONDecodeError:
            return
        if ev.get("type") == "system" and ev.get("subtype") == "init" and ev.get("apiKeySource") != "none":
            self.blocked_reason = (f"Claude Code used key source {ev.get('apiKeySource')!r} instead of the "
                                   "subscription sign-in")
            raise JarvisError(code="AI_PAID_BLOCKED", message=self.blocked_reason,
                              message_he="Claude Code השתמש במפתח API. החסימה בתוקף עד הפעלה מחדש.",
                              action="Remove API keys from Claude Code's settings and sign in with your subscription.")

    async def check_auth(self, exe: str, cwd: str) -> None:
        if self._auth_ok_at is not None and time.monotonic() - self._auth_ok_at < 900:
            return
        code, out, err = await self._run([exe, "auth", "status", "--json"], b"", 20, cwd)
        try:
            st = json.loads(out.decode("utf-8", "replace") or "{}")
        except json.JSONDecodeError:
            st = {}
        method = str(st.get("authMethod", "")).lower()
        provider = str(st.get("apiProvider", "firstParty"))
        if not st.get("loggedIn"):
            raise JarvisError(code="AI_PROVIDER_UNAVAILABLE", message="Claude Code is not signed in",
                              message_he="Claude Code לא מחובר לחשבון.",
                              action="Run `claude` on the PC and sign in with your Claude subscription.")
        if provider != "firstParty" or not any(method == m or method.startswith(m) for m in SUBSCRIPTION_METHODS):
            self.blocked_reason = f"Claude Code sign-in is '{method or 'unknown'}' via {provider}, not a subscription"
            raise JarvisError(code="AI_PAID_BLOCKED", message=self.blocked_reason,
                              message_he="Claude Code מחובר בשיטה שעלולה לחייב תשלום. החסימה בתוקף.",
                              action="Sign in with `claude /login` using your Claude subscription, not an API key.")
        self._auth_ok_at = time.monotonic()

    async def generate(self, request: ChatRequest, model: str) -> ChatResponse:
        if request.images:
            raise JarvisError(code="AI_UNSUPPORTED", message="Images are not sent through Claude Code",
                              message_he="תמונות לא נשלחות דרך Claude Code.", action="Use a local vision model.")
        exe = self.executable()
        system = request.system or "You are Jarvis, a concise personal assistant."
        if exe.lower().endswith((".cmd", ".bat")):
            # Windows batch launchers re-parse arguments; keep the system prompt free of characters cmd.exe treats
            # specially (it is our own text, never user input, which goes through stdin).
            system = _BATCH_UNSAFE.sub(" ", system.replace('"', "'"))
        argv = [exe, "-p", "--output-format", "stream-json", "--verbose", "--model", model,
                "--system-prompt", system, "--tools", "", "--no-session-persistence", "--strict-mcp-config",
                "--disable-slash-commands"]
        started = time.monotonic()
        async with self._lock:
            with tempfile.TemporaryDirectory(prefix="jarvis-claude-") as cwd:
                await self.check_auth(exe, cwd)
                code, out, err = await self._stream(argv, transcript(request).encode("utf-8"),
                                                    self.config.timeout_s, cwd)
        text, result, init = self.parse_stream(out)
        self.last = {"exit": code, "api_key_source": init.get("apiKeySource"), "model": init.get("model"),
                     "notional_usd": result.get("total_cost_usd"), "at": time.time()}
        if not init:
            raise JarvisError(code="AI_PROVIDER_ERROR", message=f"Claude Code gave no session info (exit {code}): "
                              f"{err.decode('utf-8', 'replace')[-200:]}", message_he="Claude Code לא החזיר תשובה תקינה.",
                              action="Run `claude` on the PC to check it.", retryable=True)
        if result.get("is_error") or code != 0:
            message = str(result.get("result") or err.decode("utf-8", "replace")[-300:] or f"exit {code}")
            if _LIMIT.search(message):
                raise QuotaError(code="AI_SUBSCRIPTION_LIMIT", message=message[:300],
                                 message_he="הגעת למגבלת השימוש של המנוי. אין חיוב נוסף.",
                                 action="Wait for the subscription limit to reset.", retryable=False,
                                 details={"retry_after_s": 3600})
            raise JarvisError(code="AI_PROVIDER_ERROR", message=f"Claude Code failed: {message[:300]}",
                              message_he="Claude Code החזיר שגיאה.", action="Run `claude` on the PC to check it.",
                              retryable=True)
        return ChatResponse(text=text.strip(), provider=self.name, model=model, cost_usd=0.0,
                            latency_s=time.monotonic() - started)

    def parse_stream(self, raw: str) -> tuple[str, dict[str, Any], dict[str, Any]]:
        """Returns (answer, result line, init line); refuses the run if the init line shows an API key."""
        init: dict[str, Any] = {}
        result: dict[str, Any] = {}
        parts: list[str] = []
        for line in raw.splitlines():
            line = line.strip()
            if not line.startswith("{"):
                continue
            try:
                ev = json.loads(line)
            except json.JSONDecodeError:
                continue
            if ev.get("type") == "system" and ev.get("subtype") == "init":
                init = ev
            elif ev.get("type") == "assistant":
                for block in (ev.get("message") or {}).get("content") or []:
                    if isinstance(block, dict) and block.get("type") == "text":
                        parts.append(block.get("text", ""))
            elif ev.get("type") == "result":
                result = ev
        if init:
            self.check_init(json.dumps(init))
        text = str(result.get("result") or "") or "".join(parts)
        return text, result, init
