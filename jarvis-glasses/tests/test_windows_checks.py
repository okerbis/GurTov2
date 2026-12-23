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


def test_clean_preflight_without_site_packages(tmp_path):
    import subprocess
    import sys

    proc = subprocess.run([sys.executable, "-I", "-S", "-B", str(smoke.ROOT / "tools/windows_smoke_test.py"),
                           "--preflight", "--report-dir", str(tmp_path)], cwd=tmp_path,
                          capture_output=True, text=True, timeout=15)
    assert proc.returncode == 0, proc.stderr
    assert "PASS layout and desktop imports" in proc.stdout
    assert "No Windows probes executed" in proc.stdout
    assert not list(tmp_path.iterdir())


def test_wrong_package_initializer_is_reported_before_import(tmp_path):
    import shutil
    import subprocess
    import sys

    root = tmp_path / "private-directory"
    shutil.copytree(smoke.ROOT / "jarvis", root / "jarvis", ignore=shutil.ignore_patterns("__pycache__"))
    (root / "tools").mkdir()
    script = root / "tools/windows_smoke_test.py"
    shutil.copyfile(smoke.__file__, script)
    shutil.copyfile(root / "jarvis/ai/__init__.py", root / "jarvis/__init__.py")
    proc = subprocess.run([sys.executable, "-I", "-S", "-B", str(script)], cwd=root,
                          capture_output=True, text=True, timeout=15)
    assert proc.returncode == 1
    assert "FAIL layout: MisplacedInitializer" in proc.stdout
    assert "private-directory" not in proc.stdout
    assert "Traceback" in proc.stderr
    assert "ModuleNotFoundError" not in proc.stderr


def test_partial_tree_is_reported_without_paths(monkeypatch, tmp_path, capsys):
    monkeypatch.setattr(smoke, "ROOT", tmp_path)
    assert smoke.main(["--preflight"]) == 1
    output = capsys.readouterr().out
    assert "FAIL layout: FileNotFoundError" in output
    assert str(tmp_path) not in output


def test_backend_failure_keeps_traceback_private(monkeypatch, capsys):
    def broken_backend():
        raise OSError("private details")
    monkeypatch.setattr(smoke.sys, "platform", "win32")
    monkeypatch.setattr(smoke, "windows_backend", broken_backend)
    assert smoke.main([]) == 1
    out = capsys.readouterr()
    assert "PASS layout" in out.out and "FAIL win32_backend: OSError" in out.out
    assert "private details" in out.err and "private details" not in out.out


def test_completed_probes_are_visible_before_later_interruption(monkeypatch):
    events = []
    p = desktop()
    def crash():
        raise KeyboardInterrupt()
    p.windows = crash
    with pytest.raises(KeyboardInterrupt):
        smoke.run_checks(p, lambda _: None, progress=events.append)
    assert events[1].startswith("PASS monitors")
    assert events[-1] == "BEGIN windows"


def test_round_trip_primary_last_with_negative_origin():
    p = desktop()
    original = vars(p._windows[1]).copy()
    route = smoke.display_route(smoke.monitors(p))
    result = smoke.round_trip(p, route, lambda: 101, lambda *_: None, lambda: None)
    assert result == {"route": [2, 1, 2], "returned_to_primary": True}
    assert len(p.calls) == 3
    assert all(call[:2] == ("move_window", 101) for call in p.calls)
    assert vars(p._windows[1]) == original


def test_stationary_window_cannot_pass_on_primary(monkeypatch):
    p = FakePlatform()
    monkeypatch.setattr(p, "move_window", lambda *_: None)
    with pytest.raises(smoke.WrongDisplay):
        smoke.round_trip(p, smoke.display_route(smoke.monitors(p)), lambda: 101,
                         lambda *_: None, lambda: None)


def test_single_screen_cannot_claim_round_trip():
    with pytest.raises(smoke.NeedExtendedDesktop):
        smoke.display_route([Monitor(1, "one", 0, 0, 1080, 1920, True)])


def test_stale_window_handle_aborts_before_move():
    p = desktop()
    handles = iter([101, 102])
    with pytest.raises(smoke.WrongDisplay):
        smoke.round_trip(p, smoke.display_route(smoke.monitors(p)), lambda: next(handles),
                         lambda *_: None, lambda: None)
    assert not p.calls


def test_move_only_has_no_read_only_probes(monkeypatch):
    p = desktop()
    monkeypatch.setattr(smoke, "move_probe", lambda platform: {"route": [2, 1, 2]})
    results = smoke.run_checks(p, lambda name: pytest.fail("browser probe"), move_only=True)
    assert [r["check"] for r in results] == ["interactive_move"]
    assert results[0]["ok"] and not p.calls
