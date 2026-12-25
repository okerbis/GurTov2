"""Local persistent personal and visual memory (SQLite + FTS5).

* Lives in the user's data directory, never in Git.
* Hebrew-aware search: words are indexed with prefix-stripped variants
  (``החולצה`` is found by ``חולצה``) and final letters are unified.
* Images are stored as files next to the database; rows keep the caption,
  colour analysis and a SHA-256 for de-duplication.
* Deletion is soft by default; ``purge`` is the irreversible step and is
  confirmation-gated by the agent.
"""

from __future__ import annotations

import hashlib
import json
import sqlite3
import threading
import time
from dataclasses import dataclass
from pathlib import Path
from typing import Any

from ..voice.hebrew import index_terms

SCHEMA = """
CREATE TABLE IF NOT EXISTS items (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    kind TEXT NOT NULL,
    text TEXT NOT NULL,
    data TEXT NOT NULL DEFAULT '{}',
    image_path TEXT,
    sha256 TEXT,
    source TEXT NOT NULL DEFAULT '',
    created_at REAL NOT NULL,
    deleted INTEGER NOT NULL DEFAULT 0
);
CREATE INDEX IF NOT EXISTS items_kind ON items(kind, deleted, created_at);
CREATE UNIQUE INDEX IF NOT EXISTS items_sha ON items(sha256) WHERE sha256 IS NOT NULL;
"""


@dataclass
class MemoryItem:
    id: int
    kind: str
    text: str
    data: dict[str, Any]
    image_path: str | None
    source: str
    created_at: float
    score: float = 0.0

    def to_dict(self) -> dict[str, Any]:
        return {
            "id": self.id, "kind": self.kind, "text": self.text, "data": self.data,
            "image_path": self.image_path, "source": self.source, "created_at": self.created_at,
            "score": round(self.score, 3),
        }


class MemoryStore:
    def __init__(self, db_path: Path | str, media_dir: Path | str | None = None, clock=time.time):
        self.db_path = Path(db_path)
        self.media_dir = Path(media_dir) if media_dir else self.db_path.parent / "media"
        self._clock = clock
        self._lock = threading.RLock()
        if str(db_path) != ":memory:":
            self.db_path.parent.mkdir(parents=True, exist_ok=True)
        self._db = sqlite3.connect(str(db_path), check_same_thread=False)
        self._db.row_factory = sqlite3.Row
        self._db.executescript(SCHEMA)
        self.fts = self._init_fts()

    def _init_fts(self) -> bool:
        try:
            self._db.execute(
                "CREATE VIRTUAL TABLE IF NOT EXISTS items_fts USING fts5(terms, tokenize='unicode61 remove_diacritics 2')"
            )
            return True
        except sqlite3.OperationalError:
            self._db.execute("CREATE TABLE IF NOT EXISTS items_terms (rowid INTEGER PRIMARY KEY, terms TEXT)")
            return False

    def close(self) -> None:
        self._db.close()

    # -- writes ----------------------------------------------------------------------------
    def remember(self, text: str, kind: str = "fact", data: dict | None = None, source: str = "",
                 image_path: str | None = None, sha256: str | None = None) -> int:
        text = (text or "").strip()
        if not text:
            raise ValueError("empty memory text")
        payload = json.dumps(data or {}, ensure_ascii=False)
        terms = " ".join(index_terms(text + " " + _searchable(data or {})))
        with self._lock, self._db:
            cur = self._db.execute(
                "INSERT INTO items(kind, text, data, image_path, sha256, source, created_at) VALUES (?,?,?,?,?,?,?)",
                (kind, text, payload, image_path, sha256, source, self._clock()),
            )
            rowid = cur.lastrowid
            table = "items_fts" if self.fts else "items_terms"
            self._db.execute(f"INSERT INTO {table}(rowid, terms) VALUES (?, ?)", (rowid, terms))
            return int(rowid)

    def add_image(self, jpeg: bytes, caption: str, data: dict | None = None, source: str = "glasses") -> int:
        with self._lock:
            return self._add_image(jpeg, caption, data, source)

    def _add_image(self, jpeg: bytes, caption: str, data: dict | None, source: str) -> int:
        sha = hashlib.sha256(jpeg).hexdigest()
        existing = self._db.execute("SELECT id FROM items WHERE sha256=?", (sha,)).fetchone()
        if existing:
            return int(existing["id"])
        ts = time.gmtime(self._clock())
        folder = self.media_dir / f"{ts.tm_year:04d}" / f"{ts.tm_mon:02d}"
        folder.mkdir(parents=True, exist_ok=True)
        path = folder / f"{sha[:16]}.jpg"
        # Publish a complete file even if a different process also saw a cache miss.
        from tempfile import NamedTemporaryFile
        with NamedTemporaryFile(dir=folder, delete=False) as tmp:
            pending = Path(tmp.name)
            try:
                tmp.write(jpeg)
                tmp.close()
                pending.replace(path)
            finally:
                tmp.close()
                pending.unlink(missing_ok=True)
        try:
            return self.remember(caption or "תמונה", kind="image", data=data, source=source,
                                 image_path=str(path), sha256=sha)
        except sqlite3.IntegrityError:
            row = self._db.execute("SELECT id, image_path FROM items WHERE sha256=?", (sha,)).fetchone()
            if row is None:
                raise
            if row["image_path"] and row["image_path"] != str(path):
                path.unlink(missing_ok=True)
            return int(row["id"])

    def forget(self, item_id: int) -> bool:
        with self._lock, self._db:
            cur = self._db.execute("UPDATE items SET deleted=1 WHERE id=? AND deleted=0", (item_id,))
            return cur.rowcount == 1

    def restore(self, item_id: int) -> bool:
        with self._lock, self._db:
            return self._db.execute("UPDATE items SET deleted=0 WHERE id=?", (item_id,)).rowcount == 1

    def purge(self) -> int:
        """Irreversibly remove soft-deleted rows and their image files."""
        with self._lock, self._db:
            rows = self._db.execute("SELECT id, image_path FROM items WHERE deleted=1").fetchall()
            for r in rows:
                if r["image_path"]:
                    Path(r["image_path"]).unlink(missing_ok=True)
                table = "items_fts" if self.fts else "items_terms"
                self._db.execute(f"DELETE FROM {table} WHERE rowid=?", (r["id"],))
                self._db.execute("DELETE FROM items WHERE id=?", (r["id"],))
            return len(rows)

    # -- reads -----------------------------------------------------------------------------
    def get(self, item_id: int) -> MemoryItem | None:
        row = self._db.execute("SELECT * FROM items WHERE id=? AND deleted=0", (item_id,)).fetchone()
        return _item(row) if row else None

    def recent(self, limit: int = 10, kinds: list[str] | None = None) -> list[MemoryItem]:
        q = "SELECT * FROM items WHERE deleted=0"
        args: list[Any] = []
        if kinds:
            q += f" AND kind IN ({','.join('?' * len(kinds))})"
            args += kinds
        q += " ORDER BY created_at DESC, id DESC LIMIT ?"
        return [_item(r) for r in self._db.execute(q, (*args, limit)).fetchall()]

    def recall(self, query: str, limit: int = 5, kinds: list[str] | None = None) -> list[MemoryItem]:
        terms = [t for t in index_terms(query) if len(t) >= 2 and t not in _STOPWORDS]
        if not terms:
            return []
        if self.fts:
            match = " OR ".join('"' + t.replace('"', "") + '"' for t in terms)
            q = ("SELECT items.*, bm25(items_fts) AS rank FROM items_fts JOIN items ON items.id = items_fts.rowid "
                 "WHERE items_fts MATCH ? AND items.deleted=0")
            args: list[Any] = [match]
        else:
            q = ("SELECT items.*, 0 AS rank FROM items_terms JOIN items ON items.id = items_terms.rowid "
                 "WHERE items.deleted=0 AND (" + " OR ".join("items_terms.terms LIKE ?" for _ in terms) + ")")
            args = [f"%{t}%" for t in terms]
        if kinds:
            q += f" AND items.kind IN ({','.join('?' * len(kinds))})"
            args += kinds
        q += " ORDER BY rank, items.created_at DESC LIMIT ?"
        rows = self._db.execute(q, (*args, limit)).fetchall()
        out = []
        for r in rows:
            item = _item(r)
            item.score = -float(r["rank"])
            out.append(item)
        return out

    def stats(self) -> dict[str, int]:
        rows = self._db.execute("SELECT kind, COUNT(*) AS n FROM items WHERE deleted=0 GROUP BY kind").fetchall()
        return {r["kind"]: r["n"] for r in rows}

    def export(self) -> list[dict[str, Any]]:
        return [_item(r).to_dict() for r in self._db.execute("SELECT * FROM items WHERE deleted=0").fetchall()]


_STOPWORDS = {
    "מה", "את", "על", "של", "זה", "זאת", "אני", "אתה", "לי", "יש", "אם", "גם", "כל", "the", "a", "an", "of",
    "is", "what", "do", "you", "about", "זוכר", "זכרת", "תזכור",
}


def _searchable(data: dict) -> str:
    words: list[str] = []
    for key in ("tags", "colors_he", "label", "caption"):
        v = data.get(key)
        if isinstance(v, str):
            words.append(v)
        elif isinstance(v, list):
            words.extend(str(x) for x in v)
    return " ".join(words)


def _item(row: sqlite3.Row) -> MemoryItem:
    return MemoryItem(
        id=int(row["id"]), kind=row["kind"], text=row["text"], data=json.loads(row["data"] or "{}"),
        image_path=row["image_path"], source=row["source"], created_at=float(row["created_at"]),
    )
