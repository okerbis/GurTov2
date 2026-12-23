from jarvis import simulate
from jarvis.glasses.mock import MockGlasses


async def test_scripted_journey():
    assert await simulate.run_simulation() == 0


async def test_old_rotating_scenes_fail_despite_nine_replies(monkeypatch, capsys):
    monkeypatch.setattr(simulate, "MockGlasses", lambda scenes: MockGlasses(
        scenes=["navy_shirt", "beige_pants", "navy_vs_purple"]
    ))
    assert await simulate.run_simulation(verbose=True) == 1
    output = capsys.readouterr().out
    assert "Failed: save shirt" in output
    assert "Failed: compare split image" in output
