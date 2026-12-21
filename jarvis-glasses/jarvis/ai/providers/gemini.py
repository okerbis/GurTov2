"""Google Gemini API – free tier only.

The Gemini API is free only while the Google AI Studio project has **no
billing account** attached ("Free" tier). Once billing is linked the same key
is billed per token. The API does not tell a client which tier it is on, so
this provider is blocked unless the operator attests, in config, that billing
is disabled (``free_tier_attested = true``) and the model is on an explicit
allow-list. Limits differ per project and change over time: copy the values
shown in AI Studio into ``rpm``/``rpd``.
"""

from __future__ import annotations

import base64
import time

from ...errors import JarvisError
from ..cost_policy import CostTier
from ..types import ChatRequest, ChatResponse
from .base import Provider, QuotaError

GEMINI_HOST = "https://generativelanguage.googleapis.com"


class GeminiFreeProvider(Provider):
    kind = "gemini"

    def egress_urls(self) -> list[str]:
        return [GEMINI_HOST]

    def cost_tier(self, model: str) -> tuple[CostTier, str]:
        base = (self.config.base_url or GEMINI_HOST).rstrip("/")
        if base != GEMINI_HOST:
            return CostTier.UNKNOWN, "non-standard Gemini endpoint (Vertex AI is always billed)"
        if not self.config.free_tier_attested:
            return CostTier.UNKNOWN, "free_tier_attested is false: billing status of the project is unverified"
        if model not in self.config.allowed_models:
            return CostTier.UNKNOWN, f"model '{model}' is not in allowed_models"
        if self.config.rpd <= 0 or self.config.rpm <= 0:
            return CostTier.UNKNOWN, "rpm/rpd must be finite for a free-tier provider"
        return CostTier.FREE, "attested free tier, allow-listed model"

    def supports_personal_data(self) -> bool:
        return self.config.allow_personal_data

    async def generate(self, request: ChatRequest, model: str) -> ChatResponse:
        key = self._secret("GEMINI_API_KEY")
        if not key:
            raise JarvisError(
                code="AI_MISSING_KEY",
                message="GEMINI_API_KEY is not set",
                message_he="חסר מפתח לשירות Gemini.",
                action="Create a key in Google AI Studio (project WITHOUT billing) and put it in secrets.toml on the PC.",
                retryable=False,
            )
        contents = []
        for i, m in enumerate(request.messages):
            parts: list[dict] = [{"text": m.content}]
            if request.images and i == len(request.messages) - 1 and m.role == "user":
                for img in request.images:
                    parts.append(
                        {"inline_data": {"mime_type": _mime(img), "data": base64.b64encode(img).decode("ascii")}}
                    )
            contents.append({"role": "model" if m.role == "assistant" else "user", "parts": parts})
        payload: dict = {
            "contents": contents,
            "generationConfig": {"maxOutputTokens": request.max_tokens, "temperature": request.temperature},
        }
        if request.system:
            payload["systemInstruction"] = {"parts": [{"text": request.system}]}
        url = f"{GEMINI_HOST}/v1beta/models/{model}:generateContent"
        started = time.monotonic()
        res = await self.http.post_json(url, payload, {"x-goog-api-key": key}, self.config.timeout_s)
        if res.status == 429:
            retry_after = _retry_after(res.headers)
            raise QuotaError(
                code="AI_QUOTA_EXHAUSTED",
                message="Gemini free-tier quota exhausted (HTTP 429)",
                message_he="המכסה החינמית של Gemini נגמרה.",
                action="Wait for the reset. Never enable billing to get around this.",
                retryable=True,
                details={"retry_after_s": retry_after},
            )
        if res.status != 200:
            raise JarvisError(
                code="AI_PROVIDER_ERROR",
                message=f"Gemini returned HTTP {res.status}",
                message_he="שירות Gemini החזיר שגיאה.",
                action="Check the API key and that the AI Studio project is on the free tier.",
                retryable=res.status >= 500,
                details={"status": res.status},
            )
        texts = []
        for cand in (res.body or {}).get("candidates", [])[:1]:
            for part in (cand.get("content") or {}).get("parts", []):
                if "text" in part:
                    texts.append(part["text"])
        return ChatResponse(
            text="".join(texts).strip(), provider=self.name, model=model, latency_s=time.monotonic() - started
        )


def _mime(data: bytes) -> str:
    return "image/png" if data[:8] == b"\x89PNG\r\n\x1a\n" else "image/jpeg"


def _retry_after(headers: dict[str, str]) -> float | None:
    value = {k.lower(): v for k, v in (headers or {}).items()}.get("retry-after")
    try:
        return float(value) if value else None
    except ValueError:
        return None
