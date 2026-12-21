from __future__ import annotations

import abc

from ...config import ProviderConfig
from ...errors import JarvisError
from ..cost_policy import CostTier
from ..http import HttpClient
from ..types import ChatRequest, ChatResponse


class QuotaError(JarvisError):
    """Raised by a provider when the remote side reports quota exhaustion."""


class Provider(abc.ABC):
    kind: str = ""

    def __init__(self, config: ProviderConfig, http: HttpClient, secret_lookup=lambda name: None):
        self.config = config
        self.http = http
        self._secret = secret_lookup

    @property
    def name(self) -> str:
        return self.config.name

    def model_for(self, task: str) -> str | None:
        return self.config.models.get(task) or self.config.models.get("chat")

    @abc.abstractmethod
    def cost_tier(self, model: str) -> tuple[CostTier, str]:
        """Return (tier, reason) computed from the code, never from config alone."""

    def supports_personal_data(self) -> bool:
        return True

    def egress_urls(self) -> list[str]:
        return [self.config.base_url] if self.config.base_url else []

    @abc.abstractmethod
    async def generate(self, request: ChatRequest, model: str) -> ChatResponse: ...
