import importlib.util
import json
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
spec = importlib.util.spec_from_file_location("audit_report", ROOT / "tools" / "audit_report.py")
audit_report = importlib.util.module_from_spec(spec)
sys.modules["audit_report"] = audit_report  # dataclasses need the module registered
spec.loader.exec_module(audit_report)


def base(**kw):
    a = {"ram_gb": 16, "gpus": [], "tools": {"python": {"version": "Python 3.12.4"}, "git": {"version": "git 2.4"},
                                           "ollama": {"version": "ollama 0.12"}, "tailscale": {"version": "1.80"}},
         "ollama_running": True, "ollama_models": [], "sapi_voices": [{"name": "Asaf", "culture": "he-IL"}],
         "bluetooth": {"radios": [{"name": "Intel Wireless Bluetooth"}]}, "network_profiles": [{"category": "Private"}],
         "disks": [{"drive": "C:", "free_gb": 200}], "monitors": [{"width": 1920, "height": 1080, "primary": True}]}
    a.update(kw)
    return a


def test_tiers_follow_hardware():
    assert audit_report.recommend(base(ram_gb=6)).tier == "minimal"
    assert audit_report.recommend(base(ram_gb=8)).chat_model == "gemma3:1b"
    assert audit_report.recommend(base(ram_gb=16)).tier == "cpu-16gb"
    assert audit_report.recommend(base(gpus=[{"name": "NVIDIA GeForce RTX 3060", "vram_gb": 12}])).chat_model == "gemma3:12b"
    assert audit_report.recommend(base(gpus=[{"name": "NVIDIA GeForce RTX 3050", "vram_gb": 8}])).tier == "gpu-small"
    big = base(ram_gb=64, gpus=[{"name": "NVIDIA GeForce RTX 4090", "vram_gb": 24}])
    assert audit_report.recommend(big).tier == "gpu-large"


def test_integrated_gpu_is_not_treated_as_dedicated():
    rec = audit_report.recommend(base(gpus=[{"name": "Intel(R) UHD Graphics 630", "vram_gb": 8}]))
    assert rec.tier == "cpu-16gb"


def test_actions_and_warnings():
    a = base(tools={"python": {"version": "Python 3.9.1"}}, ollama_models=[{"name": "gpt-oss:120b-cloud"}],
             sapi_voices=[], network_profiles=[{"category": "Public"}], port_8765_in_use=True,
             disks=[{"drive": "C:", "free_gb": 5}], ollama_running=False)
    rec = audit_report.recommend(a)
    text = " ".join(rec.actions + rec.warnings)
    assert "Python 3.11+" in text and "winget install Ollama.Ollama" in text and "ollama pull gemma3:4b" in text
    assert "cloud" in text and "Hebrew SAPI" in text and "Private" in text and "8765" in text and "15 GB" in text
    assert "Tailscale" in text


def test_installed_model_is_not_requested_again():
    rec = audit_report.recommend(base(ollama_models=[{"name": "gemma3:4b"}]))
    assert not any("ollama pull" in a for a in rec.actions)


def test_cli_renders(tmp_path, capsys):
    p = tmp_path / "audit.json"
    p.write_text(json.dumps(base(os={"caption": "Windows 11 Pro", "build": "26100"})), encoding="utf-8")
    assert audit_report.main([str(p)]) == 0
    out = capsys.readouterr().out
    assert "Windows 11 Pro" in out and "Tier: cpu-16gb" in out


def test_no_ollama_setup_when_no_model_selected():
    for tools in ({}, {"ollama": {"version": "local"}}):
        rec = audit_report.recommend(base(ram_gb=7.9, tools=tools, ollama_running=False))
        assert rec.chat_model == "none"
        assert not any("ollama" in line.lower() for line in rec.actions + rec.warnings)
