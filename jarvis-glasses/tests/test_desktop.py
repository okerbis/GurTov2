"""Desktop command execution and multiple displays (fake platform; Windows smoke test is separate)."""

from __future__ import annotations

import os
import time

import pytest
from aiohttp import web
from aiohttp.test_utils import TestClient, TestServer

from jarvis.desktop import AppCatalog, DesktopController, FakePlatform, FileIndex, Monitor
from jarvis.desktop.screens import half_rect, monitor_of_window, pick_monitor, relocate
from jarvis.desktop.wireless import parse_wireless_display
from jarvis.errors import JarvisError


@pytest.fixture
def platform():
    return FakePlatform()


@pytest.fixture
def files(tmp_path):
    docs = tmp_path / "Documents"
    (docs / "חשבונות").mkdir(parents=True)
    (docs / "חשבונות" / "חשבונית_ארנונה_2026.pdf").write_bytes(b"x")
    (docs / "קורות חיים.docx").write_bytes(b"x")
    (docs / "notes.txt").write_bytes(b"x")
    (tmp_path / "node_modules").mkdir()
    (tmp_path / "node_modules" / "ארנונה.js").write_bytes(b"x")
    old = docs / "ארנונה_ישן.pdf"
    old.write_bytes(b"x")
    t = time.time() - 400 * 86400
    os.utime(old, (t, t))
    return FileIndex([tmp_path])


@pytest.fixture
def desk(platform, files):
    return DesktopController(platform, AppCatalog({"הדפדפן שלי": "firefox"}, shortcut_dirs=[]), files,
                             monitor_aliases={"טלוויזיה": 2})


# --- apps ---------------------------------------------------------------------------------------------------

@pytest.mark.parametrize("spoken,target", [("כרום", "chrome"), ("גוגל כרום", "chrome"), ("וורד", "winword"),
                                           ("notepad", "notepad"), ("מחשבון", "calc"), ("הדפדפן שלי", "firefox"),
                                           ("ספוטיפיי", "spotify:")])
def test_app_resolution(desk, platform, spoken, target):
    desk.open_app(spoken)
    assert platform.calls[-1] == ("launch", target, ())


def test_unknown_app_is_never_executed_raw(desk, platform):
    with pytest.raises(JarvisError) as ei:
        desk.open_app("rm -rf / && calc")
    assert ei.value.code == "DESKTOP_APP_UNKNOWN"
    assert platform.calls == []


def test_start_menu_shortcuts_are_discovered(tmp_path):
    d = tmp_path / "Programs" / "VLC"
    d.mkdir(parents=True)
    (d / "VLC media player.lnk").write_bytes(b"")
    (d / "Uninstall VLC.lnk").write_bytes(b"")
    cat = AppCatalog(shortcut_dirs=[tmp_path / "Programs"])
    m = cat.resolve("vlc media player")
    assert m and m.source == "start_menu" and m.target.endswith("VLC media player.lnk")
    assert cat.resolve("uninstall vlc") is None or "Uninstall" not in cat.resolve("uninstall vlc").target


# --- files --------------------------------------------------------------------------------------------------

def test_file_search_hebrew_and_recency(desk):
    res = desk.find_files("ארנונה")
    names = [f["name"] for f in res["files"]]
    assert names[0] == "חשבונית_ארנונה_2026.pdf"  # newer file wins
    assert "ארנונה_ישן.pdf" in names
    assert "ארנונה.js" not in names  # node_modules skipped


def test_open_file_by_result_number(desk, platform):
    desk.find_files("קורות חיים")
    res = desk.open_file(result_index=1)
    assert platform.calls[-1][0] == "open_path" and res["path"].endswith("קורות חיים.docx")
    with pytest.raises(JarvisError):
        desk.open_file(result_index=9)


# --- windows, input, media -------------------------------------------------------------------------------------

def test_move_window_to_second_monitor_maximized(desk, platform):
    res = desk.move_window(2, title="word")
    assert res["screen"] == 2
    assert platform.calls[-1] == ("move_window", 101, 1920, 0, 2560, 1440, True)


def test_move_window_keeps_relative_geometry(desk, platform):
    desk.move_window(2, handle=101, maximize=False)
    _, _, x, y, w, h, _ = platform.calls[-1]
    assert 1920 <= x and x + w <= 1920 + 2560 and h <= 1440


def test_close_window_and_missing_window(desk, platform):
    desk.close_window(title="youtube")
    assert platform.calls[-1] == ("close_window", 102)
    with pytest.raises(JarvisError):
        desk.close_window(title="does not exist")


def test_click_outside_monitors_is_refused(desk, platform):
    with pytest.raises(JarvisError):
        desk.click(99999, 5)
    desk.click(100, 100)
    assert platform.calls[-1] == ("mouse_click", 100, 100, "left", False)


def test_type_hebrew_text_and_hotkeys(desk, platform):
    desk.type_text("שלום עולם")
    desk.hotkey(["ctrl", "s"])
    assert platform.calls[-2:] == [("send_text", "שלום עולם"), ("send_hotkey", ("ctrl", "s"))]


@pytest.mark.parametrize("key", ["play_pause", "next", "previous", "volume_up", "volume_down", "mute"])
def test_media_keys(desk, platform, key):
    desk.media(key)
    assert platform.calls[-1] == ("media_key", key)


def test_bad_media_key(desk):
    with pytest.raises(JarvisError):
        desk.media("self_destruct")


def test_platform_failure_surfaces(desk, platform):
    platform.fail.add("launch")
    with pytest.raises(OSError):
        desk.open_app("כרום")


def test_screenshot_single_and_all(desk, platform):
    png, meta = desk.screenshot(2)
    assert png[:8] == b"\x89PNG\r\n\x1a\n" and meta["screen"] == 2
    _, meta = desk.screenshot()
    assert meta["screen"] == "all"


# --- multiple displays --------------------------------------------------------------------------------------------

def test_monitors_are_ordered_left_to_right(platform):
    platform._monitors = [Monitor(0, "B", 1920, 0, 1920, 1080), Monitor(0, "A", -1280, 0, 1280, 1024),
                          Monitor(0, "C", 0, 0, 1920, 1080, primary=True)]
    assert [m.name for m in platform.monitors()] == ["A", "C", "B"]
    assert [m.index for m in platform.monitors()] == [1, 2, 3]


def test_pick_monitor_by_index_alias_and_default(platform):
    ms = platform.monitors()
    assert pick_monitor(ms).primary
    assert pick_monitor(ms, alias="בטלוויזיה", aliases={"טלוויזיה": 2}).index == 2
    with pytest.raises(JarvisError) as ei:
        pick_monitor(ms, 3)
    assert ei.value.details["available"] == [1, 2]


def test_geometry_helpers():
    a = Monitor(1, "A", 0, 0, 1920, 1080)
    b = Monitor(2, "B", 1920, 0, 3840, 2160)
    assert half_rect(a, "right") == (960, 0, 960, 1080)
    assert monitor_of_window([a, b], 2500, 100, 800, 600) is b
    x, y, w, h = relocate((100, 100, 960, 540), a, b)
    assert (w, h) == (1920, 1080) and x >= 1920


async def test_show_image_opens_viewer_on_requested_monitor_then_pushes(desk, platform):
    res = await desk.show_image(2, b"\xff\xd8jpeg\xff\xd9", caption="חולצה")
    assert res["opened_viewer"] is True
    url, monitor_index = platform.calls[-1][1], platform.calls[-1][2]
    assert monitor_index == 2 and url.endswith("/viewer?screen=2")
    assert desk.display.content[2]["kind"] == "image"

    async def push(screen, item):
        return 1  # a viewer is connected now

    desk._push = push
    res = await desk.show_image(2, b"\xff\xd8jpeg2\xff\xd9")
    assert res["opened_viewer"] is False
    assert sum(1 for c in platform.calls if c[0] == "open_browser") == 1


async def test_viewer_is_loopback_only_and_receives_content(tmp_path):
    from jarvis.config import Config, default_ai_config
    from jarvis.runtime import build_runtime

    rt = build_runtime(Config(data_dir=tmp_path, ai=default_ai_config()), platform=FakePlatform())
    client = TestClient(TestServer(rt.server.make_viewer_app()))
    await client.start_server()
    try:
        page = await client.get("/viewer?screen=2")
        assert page.status == 200 and "JARVIS" in await page.text()
        ws = await client.ws_connect("/viewer/ws?screen=2")
        await rt.agent.desktop.show_image(2, b"\xff\xd8x\xff\xd9", caption="מבחן")
        item = await ws.receive_json(timeout=2)
        assert item["kind"] == "image" and item["caption"] == "מבחן"
        await ws.close()
    finally:
        await client.close()
        rt.agent.memory.close()

    class Req:
        remote = "192.168.1.20"

    with pytest.raises(web.HTTPForbidden):
        rt.server._loopback_only(Req())


# --- wireless display capability test --------------------------------------------------------------------------------

def test_wireless_display_parsing():
    yes = "    Wireless Display Supported: Yes (Graphics Driver: Yes, Wi-Fi Driver: Yes)\n"
    assert parse_wireless_display(yes)["supported"] is True
    no = "Wireless Display Supported: No (Graphics Driver: Yes, Wi-Fi Driver: No)"
    r = parse_wireless_display(no)
    assert r["supported"] is False and r["wifi_driver"] is False
    hebrew = "תמיכה בתצוגה אלחוטית : כן"
    r = parse_wireless_display(hebrew)
    assert r["supported"] is None and r["raw"]
