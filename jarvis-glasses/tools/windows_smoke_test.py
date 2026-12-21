"""Run the desktop probes on Windows. No screenshots are saved.

python tools/windows_smoke_test.py
python tools/windows_smoke_test.py --interactive

The optional move check owns a temporary Tk window. No global keystrokes,
Notepad sessions or user documents are involved. Input remains unverified.
"""
from __future__ import annotations

import argparse
import io
import json
import sys
import tempfile
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT))

from jarvis.desktop.apps import AppCatalog
from jarvis.desktop.files import FileIndex
from jarvis.desktop.platform import order_monitors


def monitors(platform):
    displays = order_monitors(platform.monitors())
    if not displays or any(min(m.width, m.height) <= 0 for m in displays):
        raise RuntimeError("No valid desktop displays")
    return displays


def screenshots(platform):
    from PIL import Image

    sizes = []
    for m in monitors(platform):
        with Image.open(io.BytesIO(platform.screenshot(m)), formats=["PNG"]) as img:
            if img.size != (m.width, m.height):
                raise ValueError("Unexpected screenshot size")
            img.load()
            sizes.append(list(img.size))
    return sizes


def file_search():
    # A known fixture tests the index even on a PC with no personal documents.
    with tempfile.TemporaryDirectory(prefix="jarvis-search-") as folder:
        root = Path(folder)
        target = root / "jarvis_probe.txt"
        target.write_text("test", encoding="ascii")
        hits = FileIndex(roots=[root]).search("probe")
        if len(hits) != 1 or Path(hits[0].path) != target:
            raise RuntimeError("Search probe failed")
    return "fixture found"


def move_probe(platform):
    import ctypes
    import tkinter as tk
    from ctypes import wintypes as wt

    target = monitors(platform)[-1]
    root = tk.Tk()
    try:
        root.title("JARVIS display check")
        tk.Label(root, text="Moving this test window only").pack()
        root.update()
        # Tk's HWND is the client area. GA_ROOT returns its own top-level frame.
        get_root = ctypes.windll.user32.GetAncestor
        get_root.argtypes = (wt.HWND, wt.UINT)
        get_root.restype = wt.HWND
        handle = get_root(root.winfo_id(), 2)
        if not handle or not any(w.handle == handle for w in platform.windows()):
            raise RuntimeError("Test window not found")
        platform.move_window(handle, target.x + 40, target.y + 40, 480, 180)
        root.update()
        time.sleep(0.5)
        window = next((w for w in platform.windows() if w.handle == handle), None)
        if not window or not target.contains(window.x + window.width // 2, window.y + window.height // 2):
            raise RuntimeError("Window did not reach requested display")
        return {"display": target.index}
    finally:
        root.destroy()


def run_checks(platform, find_browser, interactive=False):
    results = []

    def check(name, fn):
        start = time.perf_counter()
        try:
            detail = fn()
            ok = True
        except Exception as exc:
            # No exception messages or traces in shared results: paths and titles can be private.
            ok = False
            detail = {"error": type(exc).__name__}
            if isinstance(exc, ModuleNotFoundError) and exc.name == "PIL":
                detail["missing"] = "Pillow"
            if isinstance(getattr(exc, "winerror", None), int):
                detail["winerror"] = exc.winerror
        results.append({"check": name, "ok": ok, "detail": detail,
                        "ms": round((time.perf_counter() - start) * 1000)})

    def alias():
        if not AppCatalog().resolve("כרום"):
            raise RuntimeError("Missing alias")
        return "matched"

    check("monitors", lambda: [[m.width, m.height, m.primary] for m in monitors(platform)])
    check("windows", lambda: len(platform.windows()))
    check("screenshots", lambda: screenshots(platform))
    check("start_menu_apps", lambda: sum(e[2] == "start_menu" for e in AppCatalog().entries))
    check("app_resolve_chrome", alias)
    check("file_search", file_search)
    check("browser", lambda: {name: bool(find_browser(name)) for name in ("msedge", "chrome")})
    check("wireless_display", lambda: platform.wireless_display_report().get("supported"))
    if interactive:
        check("interactive_move", lambda: move_probe(platform))
    return results


def summary(results):
    for row in results:
        if row["check"] == "wireless_display" and row["ok"]:
            label = {None: "UNKNOWN", False: "UNSUPPORTED", True: "REPORTED"}[row["detail"]]
        elif row["check"] == "browser" and row["ok"] and not any(row["detail"].values()):
            label = "UNAVAILABLE"
        else:
            label = "PASS" if row["ok"] else "FAIL"
        yield f'{label} {row["check"]}: {json.dumps(row["detail"])}'


def main(argv: list[str]) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--interactive", action="store_true")
    parser.add_argument("--report-dir", type=Path, default=Path(__file__).resolve().parent)
    args = parser.parse_args(argv)
    if sys.platform != "win32":
        print("This smoke test must run on Windows.")
        return 2
    from jarvis.desktop.windows_platform import WindowsPlatform, find_browser

    results = run_checks(WindowsPlatform(), find_browser, args.interactive)
    args.report_dir.mkdir(parents=True, exist_ok=True)
    target = args.report_dir / f"smoke-{time.strftime('%Y%m%d-%H%M%S')}.json"
    target.write_text(json.dumps(results, indent=1), encoding="utf-8")
    print("Python", sys.version.split()[0])
    print(*summary(results), sep="\n")
    print("Local report:", target.name)
    return int(any(not row["ok"] for row in results))


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))
