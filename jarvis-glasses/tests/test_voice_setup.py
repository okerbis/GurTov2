import sys
from types import SimpleNamespace

import pytest

from tools import voice_setup, tts_benchmark


@pytest.mark.parametrize("version", [(3, 15), (3, 12)])
def test_voice_env(monkeypatch, tmp_path, version):
    calls = []
    monkeypatch.setattr(voice_setup, "run", lambda *a, **k: calls.append(list(map(str, a))))
    monkeypatch.setattr(sys, "version_info", version)
    target = voice_setup.prepare(tmp_path)
    assert target == tmp_path / "voice-py312" / "Scripts" / "python.exe"
    assert calls[-1][0] == str(target)
    if version == (3, 15):
        assert any("--managed-python" in a and "3.12" in a for a in calls)
    else:
        assert calls[0][-1] == str(target.parents[1])
    target.parent.mkdir(parents=True)
    target.touch()
    calls.clear()
    assert voice_setup.prepare(tmp_path) == target
    assert len(calls) == 1


@pytest.mark.parametrize("pcm", [None, b"", bytes(16), b"\x01\x00" * 16])
def test_setup_requires_audio(monkeypatch, tmp_path, pcm):
    out = tmp_path / "test.wav"
    fake = SimpleNamespace(variant="fp16", load=lambda: SimpleNamespace(
        available=pcm is not None, reason="unavailable", load_s=0), synthesize=lambda text: pcm)
    monkeypatch.setattr(tts_benchmark, "KokoroEngine", lambda *a, **k: fake)
    monkeypatch.setattr(sys, "argv", ["bench", "--variant", "fp16", "--wav", str(out),
                                     "--out", str(tmp_path / "report.txt")])
    ok = bool(pcm and any(pcm))
    assert (tts_benchmark.main() == 0) == ok
    assert out.exists() == ok
