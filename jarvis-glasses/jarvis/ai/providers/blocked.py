"""Pay-per-use APIs. They exist only so configuration mistakes fail loudly.

The user's ChatGPT/Codex and Claude subscriptions do **not** include API
access; the OpenAI and Anthropic APIs bill per token. These providers can never
be called – ``generate`` raises even if the router were bypassed.
"""

from __future__ import annotations

from ...errors import paid_provider_blocked
from ..cost_policy import CostTier
from ..types import ChatRequest, ChatResponse
from .base import Provider


class PaidApiProvider(Provider):
    kind = "paid"

    def cost_tier(self, model: str) -> tuple[CostTier, str]:
        return CostTier.PAID, f"{self.config.kind} API is billed per use"

    def egress_urls(self) -> list[str]:
        return []

    async def generate(self, request: ChatRequest, model: str) -> ChatResponse:
        raise paid_provider_blocked(self.name, "pay-per-use API")
