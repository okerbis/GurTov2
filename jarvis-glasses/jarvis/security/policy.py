"""Permission boundaries and confirmation gates.

Risk levels:

* ``SAFE``         – read-only / easily undone (status, recall, media keys, colour analysis)
* ``SENSITIVE``    – changes local state or reveals content (launch apps, open files,
                     keyboard/mouse input, save received files). Confirmed unless the user
                     explicitly auto-approved that action in config.
* ``DESTRUCTIVE``  – can lose data (close windows, delete, purge memory). Always confirmed.
* ``EXTERNAL``     – visible to other people or leaves the machine (show on TV/projector,
                     send messages, upload). Always confirmed.
* ``FORBIDDEN``    – never executed (firmware changes, enabling billing, disabling security).

Unanswered confirmations expire and count as "no". Every decision is audited.
"""

from __future__ import annotations

import asyncio
import enum
import json
import secrets
import time
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any, Awaitable, Callable

from ..errors import JarvisError, permission_denied


class Risk(enum.IntEnum):
    SAFE = 0
    SENSITIVE = 1
    DESTRUCTIVE = 2
    EXTERNAL = 3
    FORBIDDEN = 9


ACTION_RISK: dict[str, Risk] = {
    "task.schedule": Risk.SAFE,
    "task.list": Risk.SAFE,
    "task.cancel": Risk.SAFE,
    "task.remind": Risk.SAFE,
    # Local protocol and read-only capabilities
    "confirm": Risk.SAFE,
    "hardware.report": Risk.SAFE,
    "system.date": Risk.SAFE,
    "system.route": Risk.SAFE,
    "system.time": Risk.SAFE,
    "wireless_display": Risk.SAFE,
    "system.status": Risk.SAFE,
    "message.intent": Risk.SAFE,  # redacted classification only, no action or external egress
    "memory.recall": Risk.SAFE,
    "memory.remember": Risk.SAFE,
    # Only works on a slideshow that display.presentation already confirmed, and only on its exact pictures.
    "display.approved_show": Risk.SAFE,
    "vision.analyze": Risk.SAFE,
    "desktop.list_monitors": Risk.SAFE,
    "desktop.list_windows": Risk.SAFE,
    "desktop.find_file": Risk.SAFE,
    "desktop.screenshot": Risk.SAFE,  # stays local; cloud analysis is blocked for personal data
    "media.key": Risk.SAFE,
    # local state changes
    "desktop.open_app": Risk.SENSITIVE,
    "desktop.open_file": Risk.SENSITIVE,
    "desktop.input": Risk.SENSITIVE,
    "window.move": Risk.SENSITIVE,
    "window.focus": Risk.SENSITIVE,
    "transfer.receive": Risk.SENSITIVE,
    "transfer.send_to_phone": Risk.SENSITIVE,
    # one confirmation for a whole multi-step plan (its steps are SAFE or SENSITIVE only, see planner.py)
    "plan.run": Risk.SENSITIVE,
    # destructive
    "window.close": Risk.DESTRUCTIVE,
    "memory.forget": Risk.DESTRUCTIVE,
    "memory.purge": Risk.DESTRUCTIVE,
    "file.delete": Risk.DESTRUCTIVE,
    "system.shutdown": Risk.DESTRUCTIVE,
    # externally visible
    "display.show": Risk.EXTERNAL,
    "display.presentation": Risk.EXTERNAL,
    "claude.ask": Risk.EXTERNAL,
    "message.send": Risk.EXTERNAL,
    "remote.enable": Risk.EXTERNAL,
    # never
    "glasses.firmware": Risk.FORBIDDEN,
    "billing.enable": Risk.FORBIDDEN,
    "security.disable": Risk.FORBIDDEN,
}


def risk_of(action: str) -> Risk:
    # Unknown actions are treated as sensitive, never as safe.
    return ACTION_RISK.get(action, Risk.SENSITIVE)


@dataclass
class Pending:
    id: str
    action: str
    risk: Risk
    summary_he: str
    params: dict[str, Any]
    device_id: str
    created_at: float
    expires_at: float
    future: asyncio.Future = field(repr=False, default=None)  # type: ignore[assignment]

    def to_message(self) -> dict[str, Any]:
        return {
            "type": "confirm_request",
            "confirmation_id": self.id,
            "action": self.action,
            "risk": self.risk.name,
            # The text is in the session's reply language (British English by default); "summary_he" is kept
            # under its old name for phones built before "summary" existed.
            "summary": self.summary_he,
            "summary_he": self.summary_he,
            "expires_at": self.expires_at,
        }


@dataclass
class PlanGrant:
    """Approval of one plan: each listed action may run once, within the time limit, without asking again."""

    actions: list[str]
    expires_at: float

    def consume(self, action: str, now: float) -> bool:
        if now > self.expires_at or action not in self.actions:
            return False
        self.actions.remove(action)
        return True


class ConfirmationGate:
    def __init__(self, ttl_s: int = 60, auto_approve: list[str] | None = None, deny: list[str] | None = None,
                 audit_path: Path | None = None, clock=time.time):
        self.ttl_s = ttl_s
        self.auto_approve = set(auto_approve or [])
        self.deny = set(deny or [])
        self._audit_path = audit_path
        self._clock = clock
        self.pending: dict[str, Pending] = {}
        self.audit: list[dict[str, Any]] = []

    def needs_confirmation(self, action: str) -> bool:
        r = risk_of(action)
        if r is Risk.SAFE:
            return False
        if r is Risk.SENSITIVE and action in self.auto_approve:
            return False
        return True

    def check_allowed(self, action: str) -> None:
        if risk_of(action) is Risk.FORBIDDEN or action in self.deny:
            self._log(action, "denied", "", {})
            raise permission_denied(action, "forbidden by policy")

    async def authorize(self, action: str, summary_he: str, params: dict[str, Any], device_id: str,
                        ask: Callable[[dict[str, Any]], Awaitable[None]], grant: PlanGrant | None = None,
                        *, force_prompt: bool = False) -> None:
        """Return when allowed; raise PERMISSION_DENIED when refused, expired or forbidden."""
        self.check_allowed(action)
        if not force_prompt and not self.needs_confirmation(action):
            self._log(action, "auto", device_id, params)
            return
        if not force_prompt and grant is not None and grant.consume(action, self._clock()):
            self._log(action, "plan-approved", device_id, params)
            return
        loop = asyncio.get_running_loop()
        now = self._clock()
        p = Pending(
            id="cf_" + secrets.token_hex(6), action=action, risk=risk_of(action), summary_he=summary_he,
            params=params, device_id=device_id, created_at=now, expires_at=now + self.ttl_s,
            future=loop.create_future(),
        )
        self.pending[p.id] = p
        try:
            await ask(p.to_message())
            approved = await asyncio.wait_for(asyncio.shield(p.future), timeout=self.ttl_s)
        except asyncio.TimeoutError:
            approved = None
        finally:
            self.pending.pop(p.id, None)
        decision = {True: "approved", False: "rejected", None: "expired"}[approved]
        self._log(action, decision, device_id, params)
        if approved is not True:
            raise JarvisError(
                code="CONFIRMATION_" + decision.upper(),
                message=f"Action {action} was {decision}",
                message_he="הפעולה בוטלה." if approved is False else "לא התקבל אישור בזמן, הפעולה בוטלה.",
                action="Ask again and approve the confirmation if you want it to run.",
                details={"action": action, "confirmation_id": p.id},
            )

    async def authorize_plan(self, actions: list[str], summary: str, device_id: str,
                             ask: Callable[[dict[str, Any]], Awaitable[None]]) -> PlanGrant:
        """One question for the whole plan; only SAFE and SENSITIVE steps can be granted this way."""
        for a in actions:
            self.check_allowed(a)
            if risk_of(a) > Risk.SENSITIVE:
                raise permission_denied(a, "destructive or external actions are confirmed one at a time")
        needs = [a for a in actions if self.needs_confirmation(a)]
        if needs:
            await self.authorize("plan.run", summary, {"steps": ",".join(actions)}, device_id, ask)
        return PlanGrant(list(needs), self._clock() + 300)

    def resolve(self, confirmation_id: str, approved: bool, device_id: str = "") -> bool:
        p = self.pending.get(confirmation_id)
        if p is None or p.future.done() or device_id != p.device_id or type(approved) is not bool:
            return False
        if self._clock() >= p.expires_at:
            p.future.set_result(None)
            return False
        p.future.set_result(approved)
        return True

    def resolve_latest(self, approved: bool, device_id: str) -> bool:
        """Voice 'yes'/'no': applies only when exactly one confirmation is pending for this device."""
        mine = [p for p in self.pending.values() if p.device_id == device_id and not p.future.done()]
        if len(mine) != 1:
            return False
        return self.resolve(mine[0].id, approved, device_id)

    def _log(self, action: str, decision: str, device_id: str, params: dict[str, Any]) -> None:
        entry = {
            "ts": self._clock(), "action": action, "risk": risk_of(action).name, "decision": decision,
            "device": device_id, "params": {k: str(v)[:80] for k, v in params.items() if k not in ("text", "keys")},
        }
        self.audit.append(entry)
        if self._audit_path:
            self._audit_path.parent.mkdir(parents=True, exist_ok=True)
            with self._audit_path.open("a", encoding="utf-8") as fh:
                fh.write(json.dumps(entry, ensure_ascii=False) + "\n")
