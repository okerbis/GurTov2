"""Actionable error reporting.

Every error raised across the system carries:

* a stable machine-readable ``code`` (used by the Android client and tests),
* an English technical ``message`` (logs, developers),
* a Hebrew user-facing ``message_he`` and an optional English ``message_en`` (spoken / shown to the user;
  :mod:`jarvis.persona` supplies British English by code when ``message_en`` is empty),
* an ``action`` telling the user or operator what to do next,
* a ``retryable`` flag that drives automatic retry/reconnect logic.
"""

from __future__ import annotations

from dataclasses import dataclass, field
from typing import Any


@dataclass
class JarvisError(Exception):
    code: str
    message: str
    message_he: str = ""
    action: str = ""
    retryable: bool = False
    details: dict[str, Any] = field(default_factory=dict)
    message_en: str = ""

    def __post_init__(self) -> None:
        super().__init__(self.message)

    def __str__(self) -> str:  # pragma: no cover - trivial
        return f"[{self.code}] {self.message}"

    def to_dict(self) -> dict[str, Any]:
        return {
            "code": self.code,
            "message": self.message,
            "message_he": self.message_he or self.message,
            "message_en": self.message_en,
            "action": self.action,
            "retryable": self.retryable,
            "details": self.details,
        }


# --- AI routing -----------------------------------------------------------------


def paid_provider_blocked(provider: str, reason: str) -> JarvisError:
    return JarvisError(
        code="AI_PAID_BLOCKED",
        message=f"Provider '{provider}' is blocked by the zero-cost policy: {reason}",
        message_he="הספק הזה חסום כי הוא עלול לעלות כסף.",
        action="Use a local (Ollama) or verified free-tier provider. Paid providers can never be enabled.",
        retryable=False,
        details={"provider": provider, "reason": reason},
    )


def quota_exhausted(provider: str, model: str, reset_at: float | None) -> JarvisError:
    return JarvisError(
        code="AI_QUOTA_EXHAUSTED",
        message=f"Free-tier quota exhausted for {provider}/{model}",
        message_he="המכסה החינמית של הספק נגמרה להיום. עובר למודל מקומי אם יש.",
        action="Wait for the quota reset or run a local Ollama model. Do not enable billing.",
        retryable=True,
        details={"provider": provider, "model": model, "reset_at": reset_at},
    )


def no_provider_available(task: str, tried: list[dict[str, Any]]) -> JarvisError:
    return JarvisError(
        code="AI_NO_PROVIDER",
        message=f"No free or local provider could serve task '{task}'",
        message_he="אין כרגע מודל חינמי או מקומי זמין. בדוק ש-Ollama רץ במחשב.",
        action="Start Ollama on the PC (ollama serve) and pull a model, or wait for the free-tier quota to reset.",
        retryable=True,
        details={"task": task, "tried": tried},
    )


# --- Connectivity -----------------------------------------------------------------


def connection_lost(peer: str, cause: str) -> JarvisError:
    return JarvisError(
        code="NET_CONNECTION_LOST",
        message=f"Connection to {peer} lost: {cause}",
        message_he="החיבור למחשב נותק. מנסה להתחבר מחדש.",
        action="Check that the PC agent is running and both devices are on the same network or Tailscale.",
        retryable=True,
        details={"peer": peer, "cause": cause},
    )


def auth_failed(reason: str) -> JarvisError:
    return JarvisError(
        code="AUTH_FAILED",
        message=f"Authentication failed: {reason}",
        message_he="האימות נכשל. צריך לצמד מחדש את הטלפון למחשב.",
        action="Re-pair the phone: run 'python -m jarvis pair' on the PC and scan the new QR code.",
        retryable=False,
        details={"reason": reason},
    )


# --- Permissions -----------------------------------------------------------------


def confirmation_required(action_id: str, summary: str) -> JarvisError:
    return JarvisError(
        code="CONFIRMATION_REQUIRED",
        message=f"Action requires confirmation: {summary}",
        message_he="הפעולה דורשת אישור.",
        action="Approve or reject the pending confirmation on the phone or PC.",
        retryable=False,
        details={"action_id": action_id, "summary": summary},
    )


def permission_denied(what: str, reason: str) -> JarvisError:
    return JarvisError(
        code="PERMISSION_DENIED",
        message=f"Permission denied for {what}: {reason}",
        message_he="אין הרשאה לבצע את הפעולה הזו.",
        action="Adjust the policy in the config file if this action should be allowed.",
        retryable=False,
        details={"what": what, "reason": reason},
    )


# --- Hardware -----------------------------------------------------------------


def capability_unavailable(capability: str, status: str) -> JarvisError:
    return JarvisError(
        code="HW_CAPABILITY_UNAVAILABLE",
        message=f"Capability '{capability}' is not available (status: {status})",
        message_he="היכולת הזו של המשקפיים עוד לא נבדקה או לא נתמכת.",
        action="Run the hardware validation suite (HARDWARE_VALIDATION.md) to verify this capability.",
        retryable=False,
        details={"capability": capability, "status": status},
    )


def device_not_connected(device: str) -> JarvisError:
    return JarvisError(
        code="HW_NOT_CONNECTED",
        message=f"Device '{device}' is not connected",
        message_he="המשקפיים לא מחוברים. בדוק שהם דלוקים ומצומדים בבלוטות'.",
        action="Turn the glasses on, check Android Bluetooth settings, then reconnect from the app.",
        retryable=True,
        details={"device": device},
    )
