"""Configuration loading.

Configuration lives in a TOML file *outside* the Git repository (default:
``<data dir>/jarvis.toml``). Secrets (API keys) are read from environment
variables or from ``<data dir>/secrets.toml`` – never from the repository.
``config/jarvis.example.toml`` documents every option.
"""

from __future__ import annotations

import os
import sys
import tomllib
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any


def default_data_dir() -> Path:
    override = os.environ.get("JARVIS_DATA_DIR")
    if override:
        return Path(override)
    if sys.platform == "win32":
        base = os.environ.get("LOCALAPPDATA") or str(Path.home() / "AppData" / "Local")
        return Path(base) / "Jarvis"
    return Path(os.environ.get("XDG_DATA_HOME", Path.home() / ".local" / "share")) / "jarvis"


@dataclass
class ProviderConfig:
    """One AI provider entry.

    ``cost_tier`` is *declared* by the operator but the router never trusts a
    declaration alone: provider classes have a hard-coded tier, and the policy
    takes the most expensive of the two.
    """

    name: str
    kind: str  # "ollama" | "gemini" | "openai" | "anthropic" | ...
    enabled: bool = False
    models: dict[str, str] = field(default_factory=dict)  # task -> model id
    base_url: str = ""
    # Gemini free tier: operator must confirm the Google AI Studio project has
    # no billing account attached. Without this attestation the provider is
    # treated as potentially paid and is blocked.
    free_tier_attested: bool = False
    # Model allow-list. Models outside it are refused even if requested.
    allowed_models: list[str] = field(default_factory=list)
    # Conservative self-imposed limits (set them to the values AI Studio shows).
    rpm: int = 5
    rpd: int = 100
    timeout_s: float = 60.0
    # Cloud providers only: may photos / memory excerpts be sent? Off by
    # default because free tiers may use submitted data to improve products.
    allow_personal_data: bool = False
    # kind "claude-code" only: the user confirms Claude Code is signed in with their Claude subscription (not an API
    # key) and that extra usage is switched off on claude.ai. Without it the provider is blocked.
    subscription_attested: bool = False
    # kind "claude-code" only: the CLI to run (default "claude" on PATH).
    command: str = ""
    # Optional operator declaration ("local" | "free" | "paid"). It can only
    # make a provider *more* restricted, never less.
    declared_tier: str = ""


@dataclass
class AIConfig:
    providers: list[ProviderConfig] = field(default_factory=list)
    # task -> ordered provider names
    routes: dict[str, list[str]] = field(default_factory=dict)


@dataclass
class ServerConfig:
    host: str = "0.0.0.0"
    port: int = 8765
    public_host: str = ""  # address the phone should use; auto-detected if empty
    pairing_ttl_s: int = 300


@dataclass
class VoiceConfig:
    language: str = "he-IL"
    wake_words: list[str] = field(default_factory=lambda: ["ג'רוויס", "jarvis"])
    wake_threshold: float = 0.78
    stt_backend: str = "android"  # "android" | "faster-whisper"
    whisper_model: str = "small"
    tts_backend: str = "android"  # "android" | "sapi"
    # Reply voice on the PC, streamed to the phone: "kokoro" (approved voice bm_george) or "off".
    pc_tts: str = "kokoro"
    kokoro_variant: str = "fp16"  # "fp32" | "fp16" | "int8"; fp16 sounds the same as fp32 and loads faster
    kokoro_voice: str = "bm_george"
    kokoro_lang: str = "en-gb"
    kokoro_speed: float = 1.0
    kokoro_threads: int = 0  # 0 = every core
    kokoro_dir: str = ""  # default: <data dir>/models/kokoro
    tts_cache_mb: int = 64


@dataclass
class DesktopConfig:
    search_roots: list[str] = field(default_factory=list)
    app_aliases: dict[str, str] = field(default_factory=dict)
    monitor_aliases: dict[str, int] = field(default_factory=dict)
    browser: str = "msedge"


@dataclass
class PolicyConfig:
    # Seconds before an unanswered confirmation expires (treated as "no").
    confirmation_ttl_s: int = 60
    # Actions the user explicitly allowed without confirmation.
    auto_approve: list[str] = field(default_factory=list)
    # Actions that are always refused.
    deny: list[str] = field(default_factory=list)


@dataclass
class UserProfile:
    language: str = "he"
    # Language JARVIS answers in unless the phone asks otherwise ("en-GB" British English, or "he").
    reply_language: str = "en-GB"
    # "protan" | "deutan" | "tritan" | "none" | "unknown"
    color_vision: str = "unknown"


@dataclass
class Config:
    data_dir: Path = field(default_factory=default_data_dir)
    ai: AIConfig = field(default_factory=AIConfig)
    server: ServerConfig = field(default_factory=ServerConfig)
    voice: VoiceConfig = field(default_factory=VoiceConfig)
    desktop: DesktopConfig = field(default_factory=DesktopConfig)
    policy: PolicyConfig = field(default_factory=PolicyConfig)
    user: UserProfile = field(default_factory=UserProfile)
    secrets: dict[str, str] = field(default_factory=dict, repr=False)

    @property
    def memory_db(self) -> Path:
        return self.data_dir / "memory.sqlite3"

    @property
    def media_dir(self) -> Path:
        return self.data_dir / "media"

    def secret(self, name: str) -> str | None:
        env = os.environ.get(name)
        if env:
            return env
        return self.secrets.get(name)


def default_ai_config() -> AIConfig:
    """Local-first defaults. Only Ollama is enabled out of the box."""
    return AIConfig(
        providers=[
            ProviderConfig(
                name="ollama",
                kind="ollama",
                enabled=True,
                base_url="http://127.0.0.1:11434",
                models={"chat": "gemma3:4b", "vision": "gemma3:4b"},
            ),
            ProviderConfig(
                name="gemini-free",
                kind="gemini",
                enabled=False,
                base_url="https://generativelanguage.googleapis.com",
                models={"chat": "gemini-2.5-flash", "vision": "gemini-2.5-flash"},
                allowed_models=["gemini-2.5-flash", "gemini-2.5-flash-lite"],
                rpm=5,
                rpd=100,
            ),
            ProviderConfig(
                name="claude-subscription",
                kind="claude-code",
                enabled=False,  # opt-in: see docs/INTELLIGENCE.md
                models={"chat": "sonnet", "plan": "haiku"},
                rpm=6,
                rpd=150,
                timeout_s=90.0,
            ),
            ProviderConfig(name="openai-api", kind="openai", enabled=False),
            ProviderConfig(name="anthropic-api", kind="anthropic", enabled=False),
        ],
        routes={
            "chat": ["ollama", "claude-subscription", "gemini-free"],
            "plan": ["ollama", "claude-subscription", "gemini-free"],
            "vision": ["ollama", "gemini-free"],
        },
    )


def _provider_from_dict(d: dict[str, Any]) -> ProviderConfig:
    known = {f for f in ProviderConfig.__dataclass_fields__}
    unknown = set(d) - known
    if unknown:
        raise ValueError(f"Unknown provider option(s): {sorted(unknown)}")
    return ProviderConfig(**d)


def _section(cls: type, raw: dict[str, Any] | None) -> Any:
    raw = raw or {}
    known = set(cls.__dataclass_fields__)
    unknown = set(raw) - known
    if unknown:
        raise ValueError(f"Unknown option(s) in [{cls.__name__}]: {sorted(unknown)}")
    return cls(**raw)


def load_config(path: Path | None = None, data_dir: Path | None = None) -> Config:
    data_dir = data_dir or default_data_dir()
    path = path or data_dir / "jarvis.toml"
    raw: dict[str, Any] = {}
    if path.exists():
        with path.open("rb") as fh:
            raw = tomllib.load(fh)

    ai_raw = raw.get("ai", {})
    if ai_raw.get("providers"):
        ai = AIConfig(
            providers=[_provider_from_dict(p) for p in ai_raw["providers"]],
            routes=ai_raw.get("routes", {}),
        )
    else:
        ai = default_ai_config()
        if "routes" in ai_raw:
            ai.routes = ai_raw["routes"]

    secrets: dict[str, str] = {}
    secrets_path = data_dir / "secrets.toml"
    if secrets_path.exists():
        with secrets_path.open("rb") as fh:
            secrets = {k: str(v) for k, v in tomllib.load(fh).items()}

    return Config(
        data_dir=data_dir,
        ai=ai,
        server=_section(ServerConfig, raw.get("server")),
        voice=_section(VoiceConfig, raw.get("voice")),
        desktop=_section(DesktopConfig, raw.get("desktop")),
        policy=_section(PolicyConfig, raw.get("policy")),
        user=_section(UserProfile, raw.get("user")),
        secrets=secrets,
    )
