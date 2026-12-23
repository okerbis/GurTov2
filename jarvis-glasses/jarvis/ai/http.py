"""HTTP transport for AI providers with an egress guard."""

from __future__ import annotations

import asyncio
from dataclasses import dataclass, field
from typing import Any, Protocol

from ..errors import JarvisError
from .cost_policy import CostPolicy, host_of


@dataclass
class HttpResult:
    status: int
    body: Any
    headers: dict[str, str] = field(default_factory=dict)


class HttpClient(Protocol):
    async def post_json(
        self, url: str, payload: dict, headers: dict[str, str], timeout_s: float
    ) -> HttpResult: ...


class ProviderUnreachable(JarvisError):
    pass


def unreachable(url: str, cause: str) -> ProviderUnreachable:
    return ProviderUnreachable(
        code="AI_PROVIDER_UNREACHABLE",
        message=f"Could not reach {host_of(url)}: {cause}",
        message_he="לא הצלחתי להגיע לשירות הבינה המלאכותית.",
        action="Check that the service is running and the network is available.",
        retryable=True,
        details={"host": host_of(url)},
    )


class AiohttpClient:
    """Default client. Imported lazily so the core stays importable without aiohttp."""

    def __init__(self) -> None:
        self._session = None

    async def _get(self):
        import aiohttp

        if self._session is None or self._session.closed:
            self._session = aiohttp.ClientSession()
        return self._session

    async def post_json(self, url, payload, headers, timeout_s):
        import aiohttp

        session = await self._get()
        try:
            async with session.post(
                url, json=payload, headers=headers, timeout=aiohttp.ClientTimeout(total=timeout_s)
            ) as resp:
                try:
                    body = await resp.json(content_type=None)
                except Exception:
                    body = {"raw": await resp.text()}
                return HttpResult(resp.status, body, dict(resp.headers))
        except (aiohttp.ClientError, asyncio.TimeoutError, OSError) as exc:
            raise unreachable(url, type(exc).__name__) from exc

    async def close(self) -> None:
        if self._session is not None:
            await self._session.close()


class GuardedHttp:
    """Refuses any request to a host that is not on the approved list.

    The approved list is built by the router from providers that passed the
    cost policy, so a buggy or misconfigured provider still cannot reach a
    pay-per-use API.
    """

    def __init__(self, inner: HttpClient, policy: CostPolicy | None = None):
        self._inner = inner
        self._policy = policy or CostPolicy()
        self._approved: set[str] = set()
        self.blocked_attempts: list[str] = []

    def approve_host(self, url: str) -> None:
        self._policy.check_host(url)
        self._approved.add(host_of(url))

    async def post_json(self, url, payload, headers, timeout_s):
        host = host_of(url)
        try:
            self._policy.check_host(url)
        except JarvisError:
            self.blocked_attempts.append(host)
            raise
        if host not in self._approved:
            self.blocked_attempts.append(host)
            raise JarvisError(
                code="AI_EGRESS_BLOCKED",
                message=f"Host {host} is not on the approved AI egress list",
                message_he="ניסיון פנייה לשירות שלא אושר נחסם.",
                action="Only providers that pass the zero-cost policy can be contacted.",
            )
        return await self._inner.post_json(url, payload, headers, timeout_s)
