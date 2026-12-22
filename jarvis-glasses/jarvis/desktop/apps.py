"""Application catalogue: only resolved catalogue entries are ever launched.

Spoken names (Hebrew or English) are fuzzy-matched against built-in aliases,
config aliases and Start-menu shortcuts. Raw command lines from speech are
never executed, which rules out command injection through voice.
"""

from __future__ import annotations

import os
import sys
from dataclasses import dataclass
from pathlib import Path

from ..voice.hebrew import normalize, similarity

BUILTIN_ALIASES: dict[str, str] = {
    "כרום": "chrome", "גוגל כרום": "chrome", "chrome": "chrome",
    "אדג'": "msedge", "edge": "msedge", "דפדפן": "msedge",
    "וורד": "winword", "word": "winword",
    "אקסל": "excel", "excel": "excel",
    "פאוורפוינט": "powerpnt", "powerpoint": "powerpnt",
    "פנקס רשימות": "notepad", "נוטפד": "notepad", "notepad": "notepad",
    "מחשבון": "calc", "calculator": "calc",
    "סייר הקבצים": "explorer", "סייר קבצים": "explorer", "explorer": "explorer",
    "הגדרות": "ms-settings:", "settings": "ms-settings:",
    "ספוטיפיי": "spotify:", "spotify": "spotify:",
    "יוטיוב": "https://www.youtube.com", "youtube": "https://www.youtube.com",
    "ג'ימייל": "https://mail.google.com", "gmail": "https://mail.google.com",
    "וואטסאפ": "whatsapp:", "whatsapp": "whatsapp:",
}

# English display names for built-in targets, so a Hebrew request still gets "Open Chrome on the PC?".
DISPLAY_EN: dict[str, str] = {
    "chrome": "Chrome", "msedge": "Edge", "winword": "Word", "excel": "Excel", "powerpnt": "PowerPoint",
    "notepad": "Notepad", "calc": "Calculator", "explorer": "File Explorer", "ms-settings:": "Settings",
    "spotify:": "Spotify", "https://www.youtube.com": "YouTube", "https://mail.google.com": "Gmail",
    "whatsapp:": "WhatsApp",
}


@dataclass
class AppMatch:
    name: str
    target: str
    score: float
    source: str  # "alias" | "config" | "start_menu"

    @property
    def display_en(self) -> str:
        return DISPLAY_EN.get(self.target, self.name)


def start_menu_dirs() -> list[Path]:
    if sys.platform != "win32":
        return []
    dirs = []
    for env in ("ProgramData", "APPDATA"):
        base = os.environ.get(env)
        if base:
            dirs.append(Path(base) / "Microsoft" / "Windows" / "Start Menu" / "Programs")
    return dirs


class AppCatalog:
    def __init__(self, config_aliases: dict[str, str] | None = None, shortcut_dirs: list[Path] | None = None):
        self.entries: list[tuple[str, str, str]] = []
        for k, v in BUILTIN_ALIASES.items():
            self.entries.append((k, v, "alias"))
        for k, v in (config_aliases or {}).items():
            self.entries.append((k, v, "config"))
        for d in shortcut_dirs if shortcut_dirs is not None else start_menu_dirs():
            if d.exists():
                for p in d.rglob("*.lnk"):
                    name = p.stem
                    if "uninstall" in name.lower() or "הסרת" in name:
                        continue
                    self.entries.append((name, str(p), "start_menu"))

    def resolve(self, spoken: str, threshold: float = 0.72) -> AppMatch | None:
        query = normalize(spoken)
        best: AppMatch | None = None
        for name, target, source in self.entries:
            n = normalize(name)
            score = 1.0 if n == query else similarity(query, name)
            if query and len(query) >= 3 and (query in n.split() or n.startswith(query)):
                score = max(score, 0.85)
            # Config aliases beat built-ins, built-ins beat shortcuts on ties.
            score += {"config": 0.02, "alias": 0.01, "start_menu": 0.0}[source]
            if best is None or score > best.score:
                best = AppMatch(name, target, score, source)
        return best if best and best.score >= threshold else None
