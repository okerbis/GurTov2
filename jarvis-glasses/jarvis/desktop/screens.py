"""Multi-monitor selection and window placement maths."""

from __future__ import annotations

from ..errors import JarvisError
from .platform import Monitor


def pick_monitor(monitors: list[Monitor], index: int | None = None, alias: str = "",
                 aliases: dict[str, int] | None = None) -> Monitor:
    if not monitors:
        raise JarvisError(code="DESKTOP_NO_MONITORS", message="No monitors detected",
                          message_he="לא זוהו מסכים.", action="Check the display connections.")
    if alias and aliases:
        for name, idx in aliases.items():
            if name and name in alias:
                index = idx
                break
    if index is None:
        return next((m for m in monitors if m.primary), monitors[0])
    for m in monitors:
        if m.index == index:
            return m
    raise JarvisError(
        code="DESKTOP_NO_SUCH_MONITOR",
        message=f"Monitor {index} does not exist ({len(monitors)} connected)",
        message_he=f"אין מסך מספר {index}. מחוברים {len(monitors)} מסכים.",
        action="Say a monitor number that exists, or connect/cast to the TV first (Win+K).",
        details={"requested": index, "available": [m.index for m in monitors], "index": index,
                 "count": len(monitors)},
    )


def maximized_rect(m: Monitor) -> tuple[int, int, int, int]:
    return m.x, m.y, m.width, m.height


def half_rect(m: Monitor, side: str) -> tuple[int, int, int, int]:
    w = m.width // 2
    return (m.x, m.y, w, m.height) if side == "left" else (m.x + w, m.y, m.width - w, m.height)


def monitor_of_window(monitors: list[Monitor], x: int, y: int, width: int, height: int) -> Monitor | None:
    cx, cy = x + width // 2, y + height // 2
    return next((m for m in monitors if m.contains(cx, cy)), None)


def relocate(rect: tuple[int, int, int, int], src: Monitor, dst: Monitor) -> tuple[int, int, int, int]:
    """Keep the window's relative position/size when moving between monitors of different sizes."""
    x, y, w, h = rect
    sx, sy = dst.width / src.width, dst.height / src.height
    nw, nh = max(200, int(w * sx)), max(150, int(h * sy))
    nx = dst.x + int((x - src.x) * sx)
    ny = dst.y + int((y - src.y) * sy)
    nx = min(max(nx, dst.x), dst.x + dst.width - nw)
    ny = min(max(ny, dst.y), dst.y + dst.height - nh)
    return nx, ny, min(nw, dst.width), min(nh, dst.height)
