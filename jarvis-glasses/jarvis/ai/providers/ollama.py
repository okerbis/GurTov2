"""Local Ollama provider (http://127.0.0.1:11434).

Only models served from the user's own machine / LAN / Tailscale are LOCAL.
Ollama "cloud" models (``*-cloud`` tags) run on ollama.com and are blocked.
"""

from __future__ import annotations

import base64
import time

from ...errors import JarvisError
from ..cost_policy import CostTier, is_local_host
from ..types import ChatRequest, ChatResponse
from .base import Provider


class OllamaProvider(Provider):
    kind = "ollama"

    def cost_tier(self, model: str) -> tuple[CostTier, str]:
        if not is_local_host(self.config.base_url or "http://127.0.0.1:11434"):
            return CostTier.UNKNOWN, "Ollama endpoint is not on this machine or LAN"
        lowered = model.lower()
        if lowered.endswith("-cloud") or ":cloud" in lowered or "-cloud:" in lowered:
            return CostTier.UNKNOWN, "Ollama cloud models run remotely and may be billed"
        return CostTier.LOCAL, "local model"

    async def generate(self, request: ChatRequest, model: str) -> ChatResponse:
        messages = []
        if request.system:
            messages.append({"role": "system", "content": request.system})
        for i, m in enumerate(request.messages):
            entry: dict = {"role": m.role, "content": m.content}
            if request.images and i == len(request.messages) - 1 and m.role == "user":
                entry["images"] = [base64.b64encode(img).decode("ascii") for img in request.images]
            messages.append(entry)
        payload = {
            "model": model,
            "messages": messages,
            "stream": False,
            "options": {"temperature": request.temperature, "num_predict": request.max_tokens},
        }
        if request.task == "tool_resolve":
            payload["format"] = "json"
        started = time.monotonic()
        url = self.config.base_url.rstrip("/") + "/api/chat"
        res = await self.http.post_json(url, payload, {}, self.config.timeout_s)
        if res.status == 404:
            raise JarvisError(
                code="AI_MODEL_MISSING",
                message=f"Ollama model '{model}' is not installed",
                message_he="המודל המקומי לא מותקן במחשב.",
                action=f"Run on the PC: ollama pull {model}",
                retryable=False,
                details={"model": model},
            )
        if res.status != 200:
            raise JarvisError(
                code="AI_PROVIDER_ERROR",
                message=f"Ollama returned HTTP {res.status}: {str(res.body)[:200]}",
                message_he="המודל המקומי החזיר שגיאה.",
                action="Check the Ollama logs on the PC.",
                retryable=True,
            )
        text = ((res.body or {}).get("message") or {}).get("content", "").strip()
        return ChatResponse(text=text, provider=self.name, model=model, latency_s=time.monotonic() - started)
