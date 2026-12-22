from __future__ import annotations

from ...config import ProviderConfig
from ..http import HttpClient
from .base import Provider, QuotaError
from .blocked import PaidApiProvider
from .claude_code import ClaudeCodeProvider
from .gemini import GeminiFreeProvider
from .ollama import OllamaProvider

_KINDS: dict[str, type[Provider]] = {
    "ollama": OllamaProvider,
    "gemini": GeminiFreeProvider,
    "claude-code": ClaudeCodeProvider,
}


def build_provider(config: ProviderConfig, http: HttpClient, secret_lookup) -> Provider:
    """Unknown kinds are treated as paid: we never guess that something is free."""
    cls = _KINDS.get(config.kind, PaidApiProvider)
    return cls(config, http, secret_lookup)


__all__ = ["Provider", "QuotaError", "build_provider", "OllamaProvider", "GeminiFreeProvider", "PaidApiProvider"]
