"""Use the Android schema and compare-and-update predicate in an isolated SQLite database."""
from pathlib import Path
import re
import sqlite3
import tempfile

SOURCE = Path(__file__).resolve().parents[1] / "android/app/src/main/java/com/jarvis/glasses"


def verify():
    schema = (SOURCE / "store/LocalDb.kt").read_text(encoding="utf8")
    edits = (SOURCE / "assist/Assist.kt").read_text(encoding="utf8")
    ddl = re.search(r'"""(CREATE TABLE reminders .+?)"""', schema, re.S)[1]
    condition = re.search(r'"(id = \? AND due = \? AND [^"]+)"', edits)[1]
    with tempfile.TemporaryDirectory() as root:
        p = Path(root) / "local.db"
        db = sqlite3.connect(p)
        try:
            db.execute(ddl)
            db.execute("INSERT INTO reminders(title,due,created,kind) VALUES ('demo',100,1,'followup')")
            db.commit()
            update = f"UPDATE reminders SET due = ? WHERE {condition}"
            assert db.execute(update, (200, 1, 100)).rowcount == 1
            assert db.execute(update, (300, 1, 100)).rowcount == 0
            db.commit()
            assert db.execute(update, (400, 1, 200)).rowcount == 1
            db.rollback()  # the equivalent of an alarm scheduler failure
        finally:
            db.close()
        db = sqlite3.connect(p)
        try:
            assert db.execute("SELECT id, due FROM reminders").fetchall() == [(1, 200)]
            for state in ("posted", "done"):
                db.execute(f"UPDATE reminders SET {state}=1")
                assert db.execute(update, (300, 1, 200)).rowcount == 0
                db.rollback()
            assert db.execute(f"UPDATE reminders SET done=1 WHERE {condition}", (1, 200)).rowcount == 1
            assert db.execute(f"UPDATE reminders SET done=1 WHERE {condition}", (1, 200)).rowcount == 0
            assert db.execute("SELECT count(*) FROM reminders WHERE done=0").fetchone()[0] == 0
        finally:
            db.close()
    print("PASS: Android SQLite schema, one-row edit, stale deadline, rollback, reopen, fired, done, cancellation")


if __name__ == "__main__":
    verify()
