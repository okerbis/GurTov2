"""Synthetic inputs only. Passing these tests is not Windows verification."""
from __future__ import annotations

import io
import json
import os

import pytest
from PIL import Image

from jarvis.desktop.platform import FakePlatform, Monitor
from tools import audit_report, windows_smoke_test as smoke


class ProbeDesktop(FakePlatform):
    def screenshot(self, monitor=None):
        stream = io.BytesIO()
        Image.new("RGB", (monitor.width, monitor.height)).save(stream, format="PNG")
        return stream.getvalue()


def desktop():
    return ProbeDesktop(_monitors=[Monitor(2, "private", 0, 0, 72, 44, True),
                                   Monitor(1, "private", -40, 0, 40, 60)])


def test_cli_newest_powershell_glob_with_bom(tmp_path, capsys):
    for i in (1, 2):
        p = tmp_path / f"audit-{i}.json"
        p.write_text(json.dumps({"ram_gb": 8*i, "os": {"caption": "Windows"},
                                 "jarvis_folders": "private-folder"}), encoding="utf-8-sig")
        os.utime(p, (100+i, 100+i))
    assert audit_report.main([str(tmp_path / "audit-*.json")]) == 0
    text = capsys.readouterr().out
    assert "cpu-16gb" in text and "private-folder" not in text
    assert "folders detected: 1" in text


def test_cli_rejects_bad_report(tmp_path):
    assert audit_report.main([str(tmp_path / "audit-*.json")]) == 2
    p = tmp_path / "audit-1.json"
    for value in ("{", "{}", "null"):
        p.write_text(value)
        assert audit_report.main([str(p)]) == 2


def test_negative_monitor_coordinates_and_private_output(tmp_path, monkeypatch):
    monkeypatch.chdir(tmp_path)
    p = desktop()
    p._windows[0].title = "private-document.docx"
    p.wireless_display_report = lambda: {"supported": None, "raw": ["private SSID"]}
    rows = smoke.run_checks(p, lambda name: "private/browser.exe")
    assert len(rows) == 8 and all(row["ok"] for row in rows)
    assert rows[2]["detail"] == [[40, 60], [72, 44]]
    assert "UNKNOWN wireless_display" in "\n".join(smoke.summary(rows))
    assert not p.calls and not list(tmp_path.iterdir())
    assert "private" not in json.dumps(rows)


def test_empty_displays_cannot_pass_vacuously():
    rows = smoke.run_checks(ProbeDesktop(_monitors=[]), lambda name: None)
    assert {row["check"] for row in rows if not row["ok"]} == {"monitors", "screenshots"}
    output = "\n".join(smoke.summary(rows))
    assert "UNAVAILABLE browser" in output
    assert "UNSUPPORTED wireless_display" in output


def test_scaled_screenshot_fails():
    with pytest.raises(ValueError):
        smoke.screenshots(FakePlatform())


def test_probe_error_does_not_expose_message_or_stop_later_checks():
    p = desktop()
    def fail(m):
        raise PermissionError("private-path")
    p.screenshot = fail
    rows = smoke.run_checks(p, lambda name: None)
    assert rows[2]["detail"] == {"error": "PermissionError"}
    assert "private" not in json.dumps(rows) and rows[-1]["ok"]


def test_move_probe_requires_opt_in(monkeypatch):
    called = []
    monkeypatch.setattr(smoke, "move_probe", lambda p: called.append(p))
    p = desktop()
    smoke.run_checks(p, lambda name: None)
    assert not called
    smoke.run_checks(p, lambda name: None, interactive=True)
    assert called == [p]


def test_mandatory_windows_guard(monkeypatch):
    monkeypatch.setattr(smoke.sys, "platform", "linux")
    assert smoke.main(["--interactive"]) == 2
