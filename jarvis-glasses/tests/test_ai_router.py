"""AI routing, quota exhaustion and prevention of paid fallback."""

from __future__ import annotations

import pytest

from jarvis.ai import AIRouter, ChatMessage, ChatRequest, CostTier, QuotaTracker
from jarvis.ai.http import GuardedHttp, HttpResult, unreachable
from jarvis.config import AIConfig, ProviderConfig
from jarvis.errors import JarvisError

OLLAMA_OK = HttpResult(200, {"message": {"content": "שלום מהמודל המקומי"}})
GEMINI_OK = HttpResult(200, {"candidates": [{"content": {"parts": [{"text": "hello from gemini"}]}}]})
GEMINI_429 = HttpResult(429, {"error": {"status": "RESOURCE_EXHAUSTED"}}, {"Retry-After": "30"})


def ollama(**kw) -> ProviderConfig:
    base = dict(name="ollama", kind="ollama", enabled=True, base_url="http://127.0.0.1:11434",
                models={"chat": "gemma3:4b", "vision": "gemma3:4b"})
    base.update(kw)
    return ProviderConfig(**base)


def gemini(**kw) -> ProviderConfig:
    base = dict(name="gemini-free", kind="gemini", enabled=True, models={"chat": "gemini-2.5-flash"},
                allowed_models=["gemini-2.5-flash"], free_tier_attested=True, rpm=2, rpd=3)
    base.update(kw)
    return ProviderConfig(**base)


def paid(name: str, kind: str) -> ProviderConfig:
    return ProviderConfig(name=name, kind=kind, enabled=True, models={"chat": "some-model"},
                          base_url=f"https://api.{kind}.com")


def req(task="chat", personal=False, images=None) -> ChatRequest:
    return ChatRequest(task=task, messages=[ChatMessage("user", "מה שלומך?")], personal_data=personal,
                       images=images or [])


def secrets(name):
    return {"GEMINI_API_KEY": "test-key"}.get(name)


def make_router(providers, routes, http, clock=None, tmp_path=None):
    quota = QuotaTracker(tmp_path / "quota.json" if tmp_path else None, clock=clock or (lambda: 1_766_000_000.0))
    return AIRouter(AIConfig(providers=providers, routes=routes), http, quota=quota, secret_lookup=secrets)


# --- happy paths -----------------------------------------------------------------

async def test_routes_to_local_ollama_first(fake_http):
    fake_http.script("11434", OLLAMA_OK)
    router = make_router([ollama(), gemini()], {"chat": ["ollama", "gemini-free"]}, fake_http)
    res = await router.generate(req())
    assert res.provider == "ollama" and res.text == "שלום מהמודל המקומי"
    assert len(fake_http.calls) == 1


async def test_falls_back_from_dead_ollama_to_free_gemini(fake_http):
    fake_http.script("11434", unreachable("http://127.0.0.1:11434", "ConnectionRefused"))
    fake_http.script("generativelanguage", GEMINI_OK)
    router = make_router([ollama(), gemini()], {"chat": ["ollama", "gemini-free"]}, fake_http)
    res = await router.generate(req())
    assert res.provider == "gemini-free"
    assert [a.get("error") for a in res.attempts][0] == "AI_PROVIDER_UNREACHABLE"
    url, payload, headers = fake_http.calls[1]
    assert headers["x-goog-api-key"] == "test-key"
    assert "gemini-2.5-flash:generateContent" in url


# --- zero-cost enforcement ---------------------------------------------------------

@pytest.mark.parametrize("kind", ["openai", "anthropic", "mistral", "something-new"])
async def test_paid_providers_are_never_called_even_when_enabled_and_first(fake_http, kind):
    fake_http.script("11434", OLLAMA_OK)
    router = make_router([paid("paid", kind), ollama()], {"chat": ["paid", "ollama"]}, fake_http)
    res = await router.generate(req())
    assert res.provider == "ollama"
    assert all("11434" in c[0] for c in fake_http.calls)
    assert any("zero-cost policy" in w for w in router.config_warnings)


async def test_no_paid_fallback_when_all_free_providers_fail(fake_http):
    fake_http.script("11434", unreachable("http://127.0.0.1:11434", "down"))
    fake_http.script("generativelanguage", GEMINI_429)
    router = make_router([ollama(), gemini(), paid("openai-api", "openai"), paid("claude", "anthropic")],
                         {"chat": ["ollama", "gemini-free", "openai-api", "claude"]}, fake_http)
    with pytest.raises(JarvisError) as ei:
        await router.generate(req())
    assert ei.value.code == "AI_NO_PROVIDER"
    hosts = [c[0] for c in fake_http.calls]
    assert not any("openai" in h or "anthropic" in h for h in hosts)
    skipped = {a["provider"]: a.get("skipped", "") for a in ei.value.details["tried"] if "skipped" in a}
    assert skipped["openai-api"].startswith("cost policy") and skipped["claude"].startswith("cost policy")


async def test_gemini_without_free_tier_attestation_is_blocked(fake_http):
    router = make_router([gemini(free_tier_attested=False)], {"chat": ["gemini-free"]}, fake_http)
    with pytest.raises(JarvisError) as ei:
        await router.generate(req())
    assert ei.value.code == "AI_NO_PROVIDER"
    assert fake_http.calls == []


async def test_gemini_model_outside_allow_list_is_blocked(fake_http):
    router = make_router([gemini(models={"chat": "gemini-3-pro"})], {"chat": ["gemini-free"]}, fake_http)
    with pytest.raises(JarvisError):
        await router.generate(req())
    assert fake_http.calls == []


async def test_vertex_endpoint_is_blocked(fake_http):
    cfg = gemini(base_url="https://us-central1-aiplatform.googleapis.com")
    router = make_router([cfg], {"chat": ["gemini-free"]}, fake_http)
    tier, _ = router.tier_of(router.providers["gemini-free"], "gemini-2.5-flash")
    assert tier is CostTier.UNKNOWN
    with pytest.raises(JarvisError):
        await router.generate(req())
    assert fake_http.calls == []


async def test_declared_tier_can_only_restrict(fake_http):
    router = make_router([ollama(declared_tier="paid")], {"chat": ["ollama"]}, fake_http)
    with pytest.raises(JarvisError):
        await router.generate(req())
    assert fake_http.calls == []
    router2 = make_router([gemini(free_tier_attested=False, declared_tier="free")], {"chat": ["gemini-free"]},
                          fake_http)
    tier, _ = router2.tier_of(router2.providers["gemini-free"], "gemini-2.5-flash")
    assert tier is CostTier.UNKNOWN


@pytest.mark.parametrize("model", ["gpt-oss:120b-cloud", "qwen3-coder:480b-cloud", "deepseek-v3.1:671b-cloud"])
async def test_ollama_cloud_models_are_blocked(fake_http, model):
    router = make_router([ollama(models={"chat": model})], {"chat": ["ollama"]}, fake_http)
    with pytest.raises(JarvisError):
        await router.generate(req())
    assert fake_http.calls == []


async def test_remote_ollama_host_is_not_local(fake_http):
    router = make_router([ollama(base_url="https://ollama.com")], {"chat": ["ollama"]}, fake_http)
    with pytest.raises(JarvisError):
        await router.generate(req())
    assert fake_http.calls == []


async def test_tailscale_ollama_host_counts_as_local(fake_http):
    fake_http.script("100.101.102.103", OLLAMA_OK)
    router = make_router([ollama(base_url="http://100.101.102.103:11434")], {"chat": ["ollama"]}, fake_http)
    res = await router.generate(req())
    assert res.provider == "ollama"


async def test_guarded_http_blocks_paid_hosts_even_if_provider_misbehaves(fake_http):
    guard = GuardedHttp(fake_http)
    with pytest.raises(JarvisError) as ei:
        await guard.post_json("https://api.openai.com/v1/chat/completions", {}, {}, 5)
    assert ei.value.code == "AI_PAID_BLOCKED"
    with pytest.raises(JarvisError) as ei:
        await guard.post_json("https://example.com/x", {}, {}, 5)
    assert ei.value.code == "AI_EGRESS_BLOCKED"
    with pytest.raises(JarvisError):
        guard.approve_host("https://api.anthropic.com")
    assert fake_http.calls == []


async def test_cost_violation_is_raised(fake_http, monkeypatch):
    fake_http.script("11434", OLLAMA_OK)
    router = make_router([ollama()], {"chat": ["ollama"]}, fake_http)
    provider = router.providers["ollama"]
    original = provider.generate

    async def costly(request, model):
        r = await original(request, model)
        r.cost_usd = 0.01
        return r

    monkeypatch.setattr(provider, "generate", costly)
    with pytest.raises(JarvisError) as ei:
        await router.generate(req())
    assert ei.value.code == "AI_COST_VIOLATION"


# --- quota ------------------------------------------------------------------------

async def test_local_rpm_limit_prevents_calls_before_provider_limit(fake_http, clock):
    for _ in range(5):
        fake_http.script("generativelanguage", GEMINI_OK)
    router = make_router([gemini(rpm=2, rpd=100)], {"chat": ["gemini-free"]}, fake_http, clock)
    await router.generate(req())
    await router.generate(req())
    with pytest.raises(JarvisError) as ei:
        await router.generate(req())
    assert ei.value.code == "AI_NO_PROVIDER"
    assert len(fake_http.calls) == 2
    clock.advance(61)
    await router.generate(req())
    assert len(fake_http.calls) == 3


async def test_daily_limit_and_reset_at_pacific_midnight(fake_http, clock):
    for _ in range(10):
        fake_http.script("generativelanguage", GEMINI_OK)
    router = make_router([gemini(rpm=100, rpd=3)], {"chat": ["gemini-free"]}, fake_http, clock)
    for _ in range(3):
        await router.generate(req())
        clock.advance(1)
    with pytest.raises(JarvisError):
        await router.generate(req())
    clock.advance(24 * 3600)
    await router.generate(req())
    assert len(fake_http.calls) == 4


async def test_429_marks_model_exhausted_and_falls_back_to_local(fake_http, clock):
    fake_http.script("generativelanguage", GEMINI_429)
    fake_http.script("11434", OLLAMA_OK, OLLAMA_OK)
    router = make_router([gemini(rpm=100, rpd=100), ollama()], {"chat": ["gemini-free", "ollama"]}, fake_http,
                         clock)
    res = await router.generate(req())
    assert res.provider == "ollama"
    # Within the retry-after window Gemini is not even attempted.
    res = await router.generate(req())
    assert res.provider == "ollama"
    assert sum("generativelanguage" in c[0] for c in fake_http.calls) == 1


async def test_quota_state_persists_across_restarts(fake_http, clock, tmp_path):
    fake_http.script("generativelanguage", GEMINI_OK, GEMINI_OK)
    r1 = make_router([gemini(rpm=100, rpd=2)], {"chat": ["gemini-free"]}, fake_http, clock, tmp_path)
    await r1.generate(req())
    await r1.generate(req())
    r2 = make_router([gemini(rpm=100, rpd=2)], {"chat": ["gemini-free"]}, fake_http, clock, tmp_path)
    with pytest.raises(JarvisError):
        await r2.generate(req())
    assert len(fake_http.calls) == 2


# --- privacy ------------------------------------------------------------------------

async def test_personal_images_never_go_to_cloud_by_default(fake_http):
    fake_http.script("11434", unreachable("http://127.0.0.1:11434", "down"))
    router = make_router([ollama(), gemini()], {"vision": ["ollama", "gemini-free"]}, fake_http)
    with pytest.raises(JarvisError):
        await router.generate(req(task="vision", personal=True, images=[b"\xff\xd8\xff\xd9"]))
    assert not any("generativelanguage" in c[0] for c in fake_http.calls)


async def test_personal_images_go_to_cloud_only_when_allowed(fake_http):
    fake_http.script("generativelanguage", GEMINI_OK)
    cfg = gemini(allow_personal_data=True, models={"vision": "gemini-2.5-flash"})
    router = make_router([cfg], {"vision": ["gemini-free"]}, fake_http)
    res = await router.generate(req(task="vision", personal=True, images=[b"\xff\xd8\xff\xd9"]))
    assert res.provider == "gemini-free"
    parts = fake_http.calls[0][1]["contents"][0]["parts"]
    assert parts[1]["inline_data"]["mime_type"] == "image/jpeg"


async def test_missing_ollama_model_gives_actionable_error(fake_http):
    fake_http.script("11434", HttpResult(404, {"error": "model not found"}))
    router = make_router([ollama()], {"chat": ["ollama"]}, fake_http)
    with pytest.raises(JarvisError) as ei:
        await router.generate(req())
    assert ei.value.details["tried"][0]["error"] == "AI_MODEL_MISSING"


def test_status_reports_tiers(fake_http):
    router = make_router([ollama(), gemini(free_tier_attested=False), paid("openai-api", "openai")],
                         {"chat": ["ollama"]}, fake_http)
    st = router.status()
    assert st["providers"]["ollama"]["models"]["chat"]["tier"] == "LOCAL"
    assert st["providers"]["gemini-free"]["models"]["chat"]["tier"] == "UNKNOWN"
    assert st["providers"]["openai-api"]["models"]["chat"]["tier"] == "PAID"
