"""Smoke test of the Windows desktop layer on the real PC (Phase 3 verification).

    python tools/windows_smoke_test.py               # read-only checks
    python tools/windows_smoke_test.py --interactive # also opens Notepad, types, moves and closes it

Read-only mode lists monitors and windows, takes a screenshot of each monitor into a temporary folder,
scans Start-menu apps, searches files, and reads the Miracast driver report. Nothing is clicked,
typed, moved or closed unless --interactive is given, and then only in a Notepad window this script
opened itself. Results are printed and written to smoke-<timestamp>.json next to this script.
"""

from __future__ import annotations

import json
import subprocess
import sys
import tempfile
import time
import traceback
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT))


def main(argv: list[str]) -> int:
    if sys.platform != "win32":
        print("This smoke test must run on Windows.")
        return 2
    sys.stdout.reconfigure(encoding="utf-8")  # type: ignore[attr-defined]
    from jarvis.desktop.apps import AppCatalog
    from jarvis.desktop.files import FileIndex
    from jarvis.desktop.platform import order_monitors
    from jarvis.desktop.windows_platform import WindowsPlatform, find_browser

    interactive = "--interactive" in argv
    p = WindowsPlatform()
    results: list[dict] = []

    def check(name: str, fn):
        t0 = time.perf_counter()
        try:
            detail = fn()
            results.append({"check": name, "ok": True, "detail": detail, "ms": round((time.perf_counter() - t0) * 1000)})
            print(f"PASS {name}: {detail}")
        except Exception as exc:  # report and continue
            results.append({"check": name, "ok": False, "detail": f"{type(exc).__name__}: {exc}",
                            "trace": traceback.format_exc(limit=3)})
            print(f"FAIL {name}: {type(exc).__name__}: {exc}")

    out_dir = Path(tempfile.mkdtemp(prefix="jarvis-smoke-"))
    check("monitors", lambda: [f"{m.index}:{m.width}x{m.height}@{m.x},{m.y}{' primary' if m.primary else ''}"
                               for m in order_monitors(p.monitors())])
    check("windows", lambda: f"{len(p.windows())} windows; e.g. " + ", ".join(w.title[:30] for w in p.windows()[:5]))

    def shots():
        files = []
        for m in order_monitors(p.monitors()):
            png = p.screenshot(m)
            f = out_dir / f"monitor{m.index}.png"
            f.write_bytes(png)
            files.append(f"{f} ({len(png) // 1024} KB)")
        return files

    check("screenshots", shots)
    check("start_menu_apps", lambda: f"{sum(1 for e in AppCatalog().entries if e[2] == 'start_menu')} shortcuts")
    check("app_resolve_chrome", lambda: str(AppCatalog().resolve("כרום")))
    check("file_search", lambda: [h.path for h in FileIndex().search("pdf", limit=3)])
    check("browser", lambda: {"msedge": find_browser("msedge"), "chrome": find_browser("chrome")})
    check("wireless_display", lambda: p.wireless_display_report())

    if interactive:
        def notepad():
            proc = subprocess.Popen(["notepad.exe"])
            time.sleep(1.5)
            mine = [w for w in p.windows() if w.process.lower() == "notepad.exe"]
            if not mine:
                raise RuntimeError("Notepad window not found")
            w = mine[-1]
            p.focus_window(w.handle)
            p.send_text("JARVIS בדיקה 123")
            mons = order_monitors(p.monitors())
            target = mons[-1]
            p.move_window(w.handle, target.x + 50, target.y + 50, 800, 500)
            time.sleep(0.5)
            moved = [x for x in p.windows() if x.handle == w.handle]
            p.send_hotkey(["ctrl", "a"])
            p.send_text(" ")
            p.close_window(w.handle)
            time.sleep(0.8)
            # Notepad may ask to save; leave that dialog to the user rather than clicking anything.
            return {"moved_to_monitor": target.index, "geometry": moved and (moved[0].x, moved[0].y), "pid": proc.pid}

        check("interactive_notepad", notepad)

    report = out_dir.parent / f"smoke-{time.strftime('%Y%m%d-%H%M%S')}.json"
    target = Path(__file__).resolve().parent / report.name
    target.write_text(json.dumps(results, ensure_ascii=False, indent=1), encoding="utf-8")
    failed = [r["check"] for r in results if not r["ok"]]
    print(f"\n{len(results) - len(failed)}/{len(results)} passed. Report: {target}. Screenshots: {out_dir}")
    return 1 if failed else 0


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))
