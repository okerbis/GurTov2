"""Hardware validation suite: report schema, evidence promotion, agent command and CLI."""

import json

import pytest

from jarvis.glasses.hal import Evidence
from jarvis.glasses.validation import (CHECKS, ReportError, apply_report, latest_report, render_markdown,
                                       save_report, summary_he, validate_report)


def report(**results):
    return {"schema": 1, "family": "LENSMOO", "device_name": "XKOENPRO-12", "model": "XKOENPRO", "firmware": "1.0.2",
            "phone_model": "SM-F731B", "android_version": "15", "created_at": 1766300000,
            "results": [{"check": k, "status": v, "detail": f"{k} {v}"} for k, v in results.items()]}


def test_only_passed_checks_become_verified():
    caps = apply_report(report(connect="pass", battery="pass", photo_capture="fail", display="absent"))
    assert caps["device_info"].evidence is Evidence.VERIFIED
    assert caps["battery"].evidence is Evidence.VERIFIED
    assert caps["photo_capture"].evidence is Evidence.DOCUMENTED and "FAILED" in caps["photo_capture"].notes
    assert caps["display"].evidence is Evidence.UNSUPPORTED
    assert caps["live_preview"].evidence is Evidence.DOCUMENTED  # untouched
    assert sum(c.evidence is Evidence.VERIFIED for c in caps.values()) == 2


def test_skip_changes_nothing():
    caps = apply_report(report(ai_button="skip"))
    assert caps["physical_ai_button"].evidence is Evidence.DOCUMENTED


@pytest.mark.parametrize("bad", [
    {}, {"schema": 2, "family": "LENSMOO", "results": [{"check": "battery", "status": "pass"}]},
    {"schema": 1, "family": "ALIEN", "results": [{"check": "battery", "status": "pass"}]},
    {"schema": 1, "family": "LENSMOO", "results": []},
    {"schema": 1, "family": "LENSMOO", "results": [{"check": "firmware_flash", "status": "pass"}]},
    {"schema": 1, "family": "LENSMOO", "results": [{"check": "battery", "status": "maybe"}]},
])
def test_bad_reports_rejected(bad):
    with pytest.raises(ReportError):
        validate_report(bad)


def test_save_latest_and_render(tmp_path):
    p = save_report(report(connect="pass"), tmp_path)
    assert p.exists() and latest_report(tmp_path)["device_name"] == "XKOENPRO-12"
    md = render_markdown(latest_report(tmp_path))
    assert "| device_info | verified |" in md and "| display | untested |" in md
    assert "1 בדיקות עברו" in summary_he(report(connect="pass", battery="fail"))


def test_check_ids_unique_and_no_firmware_checks():
    ids = [c.id for c in CHECKS]
    assert len(ids) == len(set(ids))
    assert not any("firmware" in c.id or "ota" in c.id for c in CHECKS)


async def test_agent_saves_report(tmp_path):
    from jarvis.agent import Agent, Session
    from jarvis.desktop import DesktopController, FakePlatform
    from jarvis.memory import MemoryStore
    from jarvis.security import ConfirmationGate
    from jarvis.vision import ImagePipeline

    mem = MemoryStore(tmp_path / "memory.sqlite3")
    agent = Agent(None, mem, ImagePipeline(None), DesktopController(FakePlatform()), ConfirmationGate())
    sent = []

    async def send(m):
        sent.append(m)

    s = agent.session("dev1", send)
    res = await agent.handle(s, {"type": "command", "name": "hardware.report",
                                 "args": {"report": report(connect="pass", photo_capture="pass")}})
    assert res["type"] == "reply" and "2 passed" in res["speech"]
    s.reply_lang = "he"
    res = await agent.handle(s, {"type": "command", "name": "hardware.report",
                                 "args": {"report": report(connect="pass", photo_capture="pass")}})
    assert "2 בדיקות עברו" in res["speech"]
    assert res["data"]["capabilities"]["photo_capture"] == "verified"
    assert (tmp_path / "hardware_reports").exists()
    bad = await agent.handle(s, {"type": "command", "name": "hardware.report", "args": {"report": {"schema": 9}}})
    assert bad["type"] == "error"
    mem.close()


def test_cli_hardware(tmp_path, capsys):
    from jarvis.__main__ import main

    assert main(["--data-dir", str(tmp_path), "hardware"]) == 1
    assert "ai_button" in capsys.readouterr().out
    save_report(report(battery="pass"), tmp_path / "hardware_reports")
    assert main(["--data-dir", str(tmp_path), "hardware"]) == 0
    assert "| battery | verified |" in capsys.readouterr().out
    f = tmp_path / "r.json"
    f.write_text(json.dumps(report(display="absent")), encoding="utf-8")
    assert main(["--data-dir", str(tmp_path), "hardware", str(f)]) == 0
    assert "| display | unsupported |" in capsys.readouterr().out


def test_mock_report_never_promotes():
    r = report(connect="pass", battery="pass")
    r["family"] = "MOCK"
    caps = apply_report(r)
    assert all(c.evidence is not Evidence.VERIFIED for c in caps.values())
