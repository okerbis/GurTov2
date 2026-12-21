"""File search across user folders (names only; contents are never read)."""

from __future__ import annotations

import os
import time
from dataclasses import dataclass
from pathlib import Path

from ..voice.hebrew import index_terms, normalize

SKIP_DIRS = {"node_modules", ".git", "__pycache__", "AppData", "$Recycle.Bin", ".venv", "venv", "site-packages",
             "OneDriveTemp", ".cache"}


def default_roots() -> list[Path]:
    home = Path.home()
    return [p for p in (home / "Desktop", home / "Documents", home / "Downloads", home / "Pictures",
                        home / "OneDrive") if p.exists()]


@dataclass
class FileHit:
    path: str
    name: str
    size: int
    modified: float
    score: float

    def to_dict(self) -> dict:
        return {"path": self.path, "name": self.name, "size": self.size, "modified": self.modified,
                "score": round(self.score, 3)}


class FileIndex:
    def __init__(self, roots: list[Path] | None = None, max_entries: int = 200_000, max_depth: int = 7,
                 ttl_s: float = 600, clock=time.time):
        self.roots = [Path(r) for r in roots] if roots is not None else default_roots()
        self.max_entries = max_entries
        self.max_depth = max_depth
        self.ttl_s = ttl_s
        self._clock = clock
        self._entries: list[tuple[str, str, set[str], int, float]] = []
        self._built_at = 0.0

    def _walk(self, root: Path, depth: int):
        if depth > self.max_depth:
            return
        try:
            with os.scandir(root) as it:
                for e in it:
                    if e.name.startswith((".", "~$")):
                        continue
                    try:
                        if e.is_dir(follow_symlinks=False):
                            if e.name not in SKIP_DIRS:
                                yield from self._walk(Path(e.path), depth + 1)
                        elif e.is_file(follow_symlinks=False):
                            st = e.stat()
                            yield e.path, e.name, st.st_size, st.st_mtime
                    except OSError:
                        continue
        except OSError:
            return

    def build(self) -> int:
        entries = []
        for root in self.roots:
            for path, name, size, mtime in self._walk(root, 0):
                stem = os.path.splitext(name)[0].replace("_", " ").replace("-", " ").replace(".", " ")
                entries.append((path, name, set(index_terms(stem)), size, mtime))
                if len(entries) >= self.max_entries:
                    break
        self._entries = entries
        self._built_at = self._clock()
        return len(entries)

    def search(self, query: str, limit: int = 10) -> list[FileHit]:
        if not self._entries or self._clock() - self._built_at > self.ttl_s:
            self.build()
        q_terms = [t for t in index_terms(query) if len(t) >= 2]
        q_full = normalize(query, finals=True)
        if not q_terms:
            return []
        hits: list[FileHit] = []
        now = self._clock()
        for path, name, terms, size, mtime in self._entries:
            matched = sum(1 for t in q_terms if t in terms or any(term.startswith(t) for term in terms))
            if matched == 0:
                continue
            score = matched / len(q_terms)
            if q_full and q_full in normalize(name, finals=True):
                score += 0.5
            age_days = max(0.0, (now - mtime) / 86400)
            score += 0.2 / (1 + age_days / 30)  # prefer recent files
            hits.append(FileHit(path, name, size, mtime, score))
        hits.sort(key=lambda h: h.score, reverse=True)
        return hits[:limit]
