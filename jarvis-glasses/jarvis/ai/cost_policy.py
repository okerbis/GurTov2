"""Zero-additional-cost enforcement.

Rules (non-negotiable, see DECISIONS.md D-003):

1. Only ``LOCAL`` and ``FREE`` tiers may ever be called.
2. ``PAID`` and ``UNKNOWN`` tiers are blocked – there is no override flag.
3. A provider's effective tier is the *most expensive* of the tier its class
   computes from its configuration and the tier declared in config.
4. Network egress of the AI layer is restricted to hosts belonging to
   providers that passed the policy (defence in depth, see ``GuardedHttp``).
5. Fallback chains can only contain LOCAL/FREE providers; a failed free
   provider never escalates to a paid one.
"""

from __future__ import annotations

import enum
import ipaddress
from urllib.parse import urlparse

from ..errors import paid_provider_blocked

# Hosts that must never be contacted by the AI layer: their APIs are billed per
# use and are not covered by the user's ChatGPT / Claude subscriptions.
PAID_API_HOSTS = frozenset(
    {
        "api.openai.com",
        "api.anthropic.com",
        "api.mistral.ai",
        "api.cohere.ai",
        "api.cohere.com",
        "api.together.xyz",
        "api.perplexity.ai",
        "openrouter.ai",
        "aiplatform.googleapis.com",  # Vertex AI is always billed
        "ollama.com",  # Ollama cloud models
    }
)


class CostTier(enum.IntEnum):
    LOCAL = 0
    FREE = 1
    PAID = 2
    UNKNOWN = 3

    @property
    def allowed(self) -> bool:
        return self in (CostTier.LOCAL, CostTier.FREE)


def parse_tier(value: str | None) -> CostTier | None:
    if not value:
        return None
    try:
        return CostTier[value.upper()]
    except KeyError:
        return CostTier.UNKNOWN


def is_local_host(url: str) -> bool:
    host = urlparse(url).hostname or ""
    if host in ("localhost",):
        return True
    try:
        ip = ipaddress.ip_address(host)
    except ValueError:
        return False
    # 100.64.0.0/10 is Tailscale's CGNAT range: still the user's own machine.
    return ip.is_loopback or ip.is_private or ip in ipaddress.ip_network("100.64.0.0/10")


def host_of(url: str) -> str:
    return (urlparse(url).hostname or "").lower()


class CostPolicy:
    """Decides whether a (provider, model) pair may be called."""

    def effective_tier(self, computed: CostTier, declared: CostTier | None) -> CostTier:
        if declared is None:
            return computed
        return max(computed, declared)

    def check(self, provider: str, tier: CostTier, reason: str = "") -> None:
        if not tier.allowed:
            raise paid_provider_blocked(provider, reason or f"cost tier {tier.name}")

    def check_host(self, url: str) -> None:
        host = host_of(url)
        if host in PAID_API_HOSTS or any(host.endswith("." + h) for h in PAID_API_HOSTS):
            raise paid_provider_blocked(host, "host belongs to a pay-per-use API")
