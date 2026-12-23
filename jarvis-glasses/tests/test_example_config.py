import shutil
from pathlib import Path

from jarvis.config import load_config

ROOT = Path(__file__).resolve().parent.parent


def test_example_config_loads_and_is_safe(tmp_path):
    shutil.copy(ROOT / "config" / "jarvis.example.toml", tmp_path / "jarvis.toml")
    cfg = load_config(None, tmp_path)
    providers = {p.name: p for p in cfg.ai.providers}
    assert providers["ollama"].enabled and providers["ollama"].base_url.startswith("http://127.0.0.1")
    gem = providers["gemini-free"]
    assert not gem.enabled and not gem.free_tier_attested and not gem.allow_personal_data
    assert cfg.policy.auto_approve == [] and cfg.user.color_vision == "unknown"
    assert not cfg.secrets  # no secrets ship with the example


def test_no_secret_values_in_repo_configs():
    text = (ROOT / "config" / "jarvis.example.toml").read_text(encoding="utf-8")
    assert "AIza" not in text and "sk-" not in text
