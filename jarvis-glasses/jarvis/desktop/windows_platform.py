"""Windows implementation using only ctypes + Pillow (no pywin32/pyautogui).

Status: written against documented Win32 APIs but NOT yet executed on the
user's PC (this sprint's build machine is Linux). Run
``python tools/windows_smoke_test.py`` on the PC before relying on it; the
smoke test only performs read-only calls unless ``--interactive`` is given.
"""

from __future__ import annotations

import ctypes
import io
import os
import re
import shutil
import subprocess
import sys
from ctypes import wintypes as wt

from .platform import MEDIA_KEYS, DesktopPlatform, Monitor, WindowInfo, order_monitors

if sys.platform != "win32":  # pragma: no cover - imported only on Windows
    raise ImportError("WindowsPlatform is only available on Windows")

user32 = ctypes.WinDLL("user32", use_last_error=True)
kernel32 = ctypes.WinDLL("kernel32", use_last_error=True)
try:
    dwmapi = ctypes.WinDLL("dwmapi")
except OSError:  # pragma: no cover
    dwmapi = None


def _enable_dpi_awareness() -> None:
    # Physical pixel coordinates across mixed-DPI monitors.
    try:
        if user32.SetProcessDpiAwarenessContext(ctypes.c_void_p(-4)):  # PER_MONITOR_AWARE_V2
            return
    except AttributeError:
        pass
    try:
        ctypes.WinDLL("shcore").SetProcessDpiAwareness(2)
    except (AttributeError, OSError):
        user32.SetProcessDPIAware()


_enable_dpi_awareness()


class RECT(ctypes.Structure):
    _fields_ = [("left", wt.LONG), ("top", wt.LONG), ("right", wt.LONG), ("bottom", wt.LONG)]


class MONITORINFOEXW(ctypes.Structure):
    _fields_ = [("cbSize", wt.DWORD), ("rcMonitor", RECT), ("rcWork", RECT), ("dwFlags", wt.DWORD),
                ("szDevice", wt.WCHAR * 32)]


class KEYBDINPUT(ctypes.Structure):
    _fields_ = [("wVk", wt.WORD), ("wScan", wt.WORD), ("dwFlags", wt.DWORD), ("time", wt.DWORD),
                ("dwExtraInfo", ctypes.c_size_t)]


class MOUSEINPUT(ctypes.Structure):
    _fields_ = [("dx", wt.LONG), ("dy", wt.LONG), ("mouseData", wt.DWORD), ("dwFlags", wt.DWORD),
                ("time", wt.DWORD), ("dwExtraInfo", ctypes.c_size_t)]


class HARDWAREINPUT(ctypes.Structure):
    _fields_ = [("uMsg", wt.DWORD), ("wParamL", wt.WORD), ("wParamH", wt.WORD)]


class _INPUTUNION(ctypes.Union):
    _fields_ = [("ki", KEYBDINPUT), ("mi", MOUSEINPUT), ("hi", HARDWAREINPUT)]


class INPUT(ctypes.Structure):
    _fields_ = [("type", wt.DWORD), ("u", _INPUTUNION)]


MonitorEnumProc = ctypes.WINFUNCTYPE(wt.BOOL, wt.HMONITOR, wt.HDC, ctypes.POINTER(RECT), wt.LPARAM)
EnumWindowsProc = ctypes.WINFUNCTYPE(wt.BOOL, wt.HWND, wt.LPARAM)

user32.SendInput.argtypes = [wt.UINT, ctypes.POINTER(INPUT), ctypes.c_int]
user32.SendInput.restype = wt.UINT
user32.SetWindowPos.argtypes = [wt.HWND, wt.HWND, ctypes.c_int, ctypes.c_int, ctypes.c_int, ctypes.c_int, wt.UINT]
user32.PostMessageW.argtypes = [wt.HWND, wt.UINT, wt.WPARAM, wt.LPARAM]
user32.GetWindowTextW.argtypes = [wt.HWND, wt.LPWSTR, ctypes.c_int]
user32.GetWindowLongW.argtypes = [wt.HWND, ctypes.c_int]
kernel32.OpenProcess.restype = wt.HANDLE
kernel32.QueryFullProcessImageNameW.argtypes = [wt.HANDLE, wt.DWORD, wt.LPWSTR, ctypes.POINTER(wt.DWORD)]

INPUT_MOUSE, INPUT_KEYBOARD = 0, 1
KEYEVENTF_EXTENDEDKEY, KEYEVENTF_KEYUP, KEYEVENTF_UNICODE = 0x1, 0x2, 0x4
SWP_NOZORDER, SWP_NOACTIVATE = 0x4, 0x10
SW_RESTORE, SW_MAXIMIZE = 9, 3
WM_CLOSE = 0x0010
GWL_EXSTYLE, WS_EX_TOOLWINDOW = -20, 0x80
DWMWA_CLOAKED = 14
PROCESS_QUERY_LIMITED_INFORMATION = 0x1000

VK = {
    "ctrl": 0x11, "control": 0x11, "alt": 0x12, "shift": 0x10, "win": 0x5B, "enter": 0x0D, "tab": 0x09,
    "esc": 0x1B, "escape": 0x1B, "space": 0x20, "backspace": 0x08, "delete": 0x2E, "left": 0x25, "up": 0x26,
    "right": 0x27, "down": 0x28, "home": 0x24, "end": 0x23, "pageup": 0x21, "pagedown": 0x22,
    **{f"f{i}": 0x6F + i for i in range(1, 13)},
}
MEDIA_VK = {"play_pause": 0xB3, "next": 0xB0, "previous": 0xB1, "stop": 0xB2, "volume_up": 0xAF,
            "volume_down": 0xAE, "mute": 0xAD}
EXTENDED = {0x25, 0x26, 0x27, 0x28, 0x24, 0x23, 0x21, 0x22, 0x2E, *MEDIA_VK.values()}


def _vk(key: str) -> int:
    k = key.lower()
    if k in VK:
        return VK[k]
    if len(k) == 1 and (k.isalpha() or k.isdigit()):
        return ord(k.upper())
    raise ValueError(f"unknown key {key!r}")


def _key_input(vk: int = 0, scan: int = 0, flags: int = 0) -> INPUT:
    if vk in EXTENDED:
        flags |= KEYEVENTF_EXTENDEDKEY
    return INPUT(type=INPUT_KEYBOARD, u=_INPUTUNION(ki=KEYBDINPUT(vk, scan, flags, 0, 0)))


def _send(inputs: list[INPUT]) -> None:
    arr = (INPUT * len(inputs))(*inputs)
    sent = user32.SendInput(len(inputs), arr, ctypes.sizeof(INPUT))
    if sent != len(inputs):
        raise OSError(f"SendInput sent {sent}/{len(inputs)} events (blocked by UIPI or a secure desktop?)")


class WindowsPlatform(DesktopPlatform):
    name = "windows"

    def monitors(self) -> list[Monitor]:
        found: list[Monitor] = []

        def cb(hmon, hdc, rect, data):
            info = MONITORINFOEXW()
            info.cbSize = ctypes.sizeof(MONITORINFOEXW)
            if user32.GetMonitorInfoW(hmon, ctypes.byref(info)):
                r = info.rcMonitor
                found.append(Monitor(0, info.szDevice, r.left, r.top, r.right - r.left, r.bottom - r.top,
                                     bool(info.dwFlags & 1)))
            return True

        user32.EnumDisplayMonitors(None, None, MonitorEnumProc(cb), 0)
        return order_monitors(found)

    def screenshot(self, monitor: Monitor | None = None) -> bytes:
        from PIL import ImageGrab

        bbox = (monitor.x, monitor.y, monitor.x + monitor.width, monitor.y + monitor.height) if monitor else None
        img = ImageGrab.grab(bbox=bbox, all_screens=True)
        buf = io.BytesIO()
        img.save(buf, format="PNG")
        return buf.getvalue()

    def launch(self, target: str, args: list[str] | None = None) -> None:
        if re.match(r"^[a-z][a-z0-9+.-]*:", target, re.I) and not re.match(r"^[a-z]:\\", target, re.I):
            os.startfile(target)  # URL or URI scheme (ms-settings:, spotify:)
            return
        if target.lower().endswith((".lnk", ".url")) or os.path.exists(target):
            if args:
                subprocess.Popen([target, *args], close_fds=True)
            else:
                os.startfile(target)
            return
        exe = shutil.which(target)
        if exe:
            subprocess.Popen([exe, *(args or [])], close_fds=True,
                             creationflags=getattr(subprocess, "DETACHED_PROCESS", 0))
            return
        os.startfile(target)  # App Paths registry (e.g. "winword")

    def open_path(self, path: str) -> None:
        os.startfile(path)

    def _process_name(self, hwnd) -> str:
        pid = wt.DWORD()
        user32.GetWindowThreadProcessId(hwnd, ctypes.byref(pid))
        h = kernel32.OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, False, pid.value)
        if not h:
            return ""
        try:
            buf = ctypes.create_unicode_buffer(1024)
            size = wt.DWORD(1024)
            if kernel32.QueryFullProcessImageNameW(h, 0, buf, ctypes.byref(size)):
                return os.path.basename(buf.value)
            return ""
        finally:
            kernel32.CloseHandle(h)

    def _cloaked(self, hwnd) -> bool:
        if dwmapi is None:
            return False
        val = ctypes.c_int(0)
        dwmapi.DwmGetWindowAttribute(hwnd, DWMWA_CLOAKED, ctypes.byref(val), ctypes.sizeof(val))
        return bool(val.value)

    def windows(self) -> list[WindowInfo]:
        result: list[WindowInfo] = []

        def cb(hwnd, lparam):
            if not user32.IsWindowVisible(hwnd) or self._cloaked(hwnd):
                return True
            if user32.GetWindowLongW(hwnd, GWL_EXSTYLE) & WS_EX_TOOLWINDOW:
                return True
            length = user32.GetWindowTextLengthW(hwnd)
            if length == 0:
                return True
            buf = ctypes.create_unicode_buffer(length + 1)
            user32.GetWindowTextW(hwnd, buf, length + 1)
            r = RECT()
            user32.GetWindowRect(hwnd, ctypes.byref(r))
            result.append(WindowInfo(int(hwnd), buf.value, self._process_name(hwnd), r.left, r.top,
                                     r.right - r.left, r.bottom - r.top, bool(user32.IsIconic(hwnd))))
            return True

        user32.EnumWindows(EnumWindowsProc(cb), 0)
        return result

    def move_window(self, handle, x, y, width, height, maximize=False):
        user32.ShowWindow(handle, SW_RESTORE)
        if not user32.SetWindowPos(handle, None, x, y, width, height, SWP_NOZORDER | SWP_NOACTIVATE):
            raise ctypes.WinError(ctypes.get_last_error())
        if maximize:
            user32.ShowWindow(handle, SW_MAXIMIZE)

    def focus_window(self, handle):
        if user32.IsIconic(handle):
            user32.ShowWindow(handle, SW_RESTORE)
        # A synthetic Alt tap lets SetForegroundWindow succeed from a background process.
        _send([_key_input(VK["alt"]), _key_input(VK["alt"], flags=KEYEVENTF_KEYUP)])
        user32.SetForegroundWindow(handle)

    def close_window(self, handle):
        if not user32.PostMessageW(handle, WM_CLOSE, 0, 0):
            raise ctypes.WinError(ctypes.get_last_error())

    def send_text(self, text):
        inputs: list[INPUT] = []
        data = text.encode("utf-16-le")
        for i in range(0, len(data), 2):
            unit = int.from_bytes(data[i:i + 2], "little")
            inputs.append(_key_input(0, unit, KEYEVENTF_UNICODE))
            inputs.append(_key_input(0, unit, KEYEVENTF_UNICODE | KEYEVENTF_KEYUP))
        if inputs:
            _send(inputs)

    def send_hotkey(self, keys):
        codes = [_vk(k) for k in keys]
        _send([_key_input(c) for c in codes] + [_key_input(c, flags=KEYEVENTF_KEYUP) for c in reversed(codes)])

    def mouse_click(self, x, y, button="left", double=False):
        flags = {"left": (0x2, 0x4), "right": (0x8, 0x10), "middle": (0x20, 0x40)}[button]
        user32.SetCursorPos(x, y)
        events = []
        for _ in range(2 if double else 1):
            for f in flags:
                events.append(INPUT(type=INPUT_MOUSE, u=_INPUTUNION(mi=MOUSEINPUT(0, 0, 0, f, 0, 0))))
        _send(events)

    def media_key(self, key):
        if key not in MEDIA_KEYS:
            raise ValueError(key)
        vk = MEDIA_VK[key]
        _send([_key_input(vk), _key_input(vk, flags=KEYEVENTF_KEYUP)])

    def open_browser(self, url, monitor, fullscreen=True, browser="msedge", profile_dir=None):
        exe = find_browser(browser)
        if not exe:
            raise FileNotFoundError(f"{browser} not found")
        args = [exe, "--no-first-run", "--no-default-browser-check",
                f"--window-position={monitor.x},{monitor.y}", f"--window-size={monitor.width},{monitor.height}"]
        if profile_dir:  # a separate profile forces a new process that honours the position
            args.append(f"--user-data-dir={profile_dir}")
        if fullscreen:
            args.append("--kiosk")
        args.append(f"--app={url}")
        subprocess.Popen(args, close_fds=True)

    def wireless_display_report(self):
        try:
            out = subprocess.run(["netsh", "wlan", "show", "drivers"], capture_output=True, text=True, timeout=20,
                                 encoding="utf-8", errors="replace").stdout
        except (OSError, subprocess.TimeoutExpired) as exc:
            return {"supported": None, "detail": f"netsh failed: {exc}"}
        return parse_wireless_display(out)


def find_browser(browser: str) -> str | None:
    names = {"msedge": [r"Microsoft\Edge\Application\msedge.exe"],
             "chrome": [r"Google\Chrome\Application\chrome.exe"]}.get(browser, [])
    roots = [os.environ.get(k, "") for k in ("ProgramFiles(x86)", "ProgramFiles", "LOCALAPPDATA")]
    for rel in names:
        for root in roots:
            p = os.path.join(root, rel)
            if root and os.path.exists(p):
                return p
    return shutil.which(browser)


def parse_wireless_display(netsh_output: str) -> dict:
    from .wireless import parse_wireless_display as _parse

    return _parse(netsh_output)
