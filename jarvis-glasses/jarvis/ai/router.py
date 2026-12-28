"""AI provider router with strict zero-additional-cost enforcement.

Routing algorithm for a request of task T:

1. Take the configured route for T (ordered provider names).
2. Drop providers that are disabled, unknown, or whose *effective* cost tier is
   not LOCAL/FREE (these are never contacted – not even for a health check).
3. Drop cloud providers when the request carries personal data and the
   provider is not explicitly allowed to receive it.
4. Skip providers whose local quota bookkeeping says the free allowance is
   used up.
5. Try the remaining providers in order. Quota errors mark the model as
   exhausted; connectivity errors move on to the next candidate.
6. If nothing succeeds, raise ``AI_NO_PROVIDER`` with every attempt recorded.
   There is no paid fallback, by construction.
"""

from __future__ import annotations

import logging
from typing import Any

from ..config import AIConfig
from ..errors import JarvisError, no_provider_available
from .cost_policy import CostPolicy, CostTier, parse_tier
from .http import GuardedHttp, HttpClient
from .providers import Provider, QuotaError, build_provider
from .quota import QuotaTracker
from .types import ChatRequest, ChatResponse

log = logging.getLogger(__name__)


class AIRouter:
    def __init__(
        self,
        config: AIConfig,
        http: HttpClient,
        quota: QuotaTracker | None = None,
        secret_lookup=lambda name: None,
        policy: CostPolicy | None = None,
    ):
        self.policy = policy or CostPolicy()
        self.http = GuardedHttp(http, self.policy)
        self.quota = quota or QuotaTracker()
        self.providers: dict[str, Provider] = {}
        self.config_warnings: list[str] = []
        self.routes = {task: list(names) for task, names in config.routes.items()}
        for pc in config.providers:
            if pc.name in self.providers:
                raise ValueError(f"Duplicate provider name: {pc.name}")
            provider = build_provider(pc, self.http, secret_lookup)
            self.providers[pc.name] = provider
            if pc.enabled:
                for model in set(pc.models.values()) or {""}:
                    tier, reason = self.tier_of(provider, model)
                    if tier.allowed:
                        for url in provider.egress_urls():
                            self.http.approve_host(url)
                    else:
                        self.config_warnings.append(
                            f"{pc.name}/{model or '-'} is enabled but blocked by the zero-cost policy: {reason}"
                        )
        for task, names in self.routes.items():
            for n in names:
                if n not in self.providers:
                    self.config_warnings.append(f"Route '{task}' references unknown provider '{n}'")
        for w in self.config_warnings:
            log.warning(w)

    def tier_of(self, provider: Provider, model: str) -> tuple[CostTier, str]:
        computed, reason = provider.cost_tier(model)
        declared = parse_tier(provider.config.declared_tier)
        effective = self.policy.effective_tier(computed, declared)
        if effective != computed:
            reason = f"declared tier {provider.config.declared_tier!r}"
        return effective, reason

    def candidates(self, request: ChatRequest) -> tuple[list[tuple[Provider, str]], list[dict[str, Any]]]:
        route = self.routes.get(request.task) or self.routes.get("chat", [])
        if request.task == "claude_direct":
            # Never route a named request to a different model service.
            route = [n for n in route if getattr(self.providers.get(n), "kind", None) == "claude-code"]
        ok: list[tuple[Provider, str]] = []
        skipped: list[dict[str, Any]] = []
        for name in route:
            provider = self.providers.get(name)
            if provider is None:
                skipped.append({"provider": name, "skipped": "unknown provider"})
                continue
            if not provider.config.enabled:
                skipped.append({"provider": name, "skipped": "disabled"})
                continue
            model = provider.model_for(request.task)
            if not model:
                skipped.append({"provider": name, "skipped": f"no model for task {request.task}"})
                continue
            tier, reason = self.tier_of(provider, model)
            private_chat = request.task == "chat" and request.personal_data
            if (private_chat or request.task in {"message_intent", "tool_resolve"}) and (
                tier is not CostTier.LOCAL or provider.kind != "ollama" or
                provider.config.base_url.rstrip("/") != "http://127.0.0.1:11434"
            ):
                skipped.append({"provider": name, "skipped": "private context requires loopback Ollama"})
                continue
            if not tier.allowed:
                skipped.append({"provider": name, "model": model, "skipped": f"cost policy: {reason}"})
                continue
            if request.personal_data and tier is not CostTier.LOCAL and not provider.supports_personal_data():
                skipped.append({"provider": name, "model": model, "skipped": "personal data not allowed for cloud"})
                continue
            rpm, rpd = (0, 0) if tier is CostTier.LOCAL else (provider.config.rpm, provider.config.rpd)
            available, reset_at = self.quota.available(name, model, rpm, rpd)
            if not available:
                skipped.append({"provider": name, "model": model, "skipped": "quota exhausted", "reset_at": reset_at})
                continue
            ok.append((provider, model))
        return ok, skipped

    async def generate(self, request: ChatRequest) -> ChatResponse:
        candidates, attempts = self.candidates(request)
        for provider, model in candidates:
            tier, reason = self.tier_of(provider, model)
            # Re-check immediately before the call (defence in depth).
            self.policy.check(provider.name, tier, reason)
            if tier is not CostTier.LOCAL:
                self.quota.record(provider.name, model)
            try:
                response = await provider.generate(request, model)
            except QuotaError as exc:
                until = self.quota.mark_exhausted(provider.name, model, exc.details.get("retry_after_s"))
                attempts.append({"provider": provider.name, "model": model, "error": exc.code, "until": until})
                continue
            except JarvisError as exc:
                attempts.append({"provider": provider.name, "model": model, "error": exc.code})
                if exc.code in ("AI_PAID_BLOCKED", "AI_EGRESS_BLOCKED"):
                    log.error("Provider %s attempted a blocked call: %s", provider.name, exc)
                continue
            if response.cost_usd != 0:
                # A provider reporting a cost is a policy violation; never return it silently.
                raise JarvisError(
                    code="AI_COST_VIOLATION",
                    message=f"{provider.name} reported a non-zero cost",
                    message_he="זוהתה עלות לא צפויה. הספק הושבת.",
                    action="Disable this provider and review its configuration.",
                )
            if not response.text:
                attempts.append({"provider": provider.name, "model": model, "error": "EMPTY_RESPONSE"})
                continue
            attempts.append({"provider": provider.name, "model": model, "ok": True})
            response.attempts = attempts
            return response
        raise no_provider_available(request.task, attempts)

    def status(self) -> dict[str, Any]:
        out: dict[str, Any] = {"providers": {}, "warnings": self.config_warnings, "quota": self.quota.snapshot()}
        for name, p in self.providers.items():
            models = {}
            for task, model in p.config.models.items():
                tier, reason = self.tier_of(p, model)
                models[task] = {"model": model, "tier": tier.name, "reason": reason}
            out["providers"][name] = {"kind": p.config.kind, "enabled": p.config.enabled, "models": models}
        return out
