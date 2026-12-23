package com.jarvis.glasses.store

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.jarvis.glasses.notify.NotificationItem
import com.jarvis.glasses.notify.NotificationRepo

/**
 * App-private SQLite database (excluded from backup and device transfer by the manifest).
 * Holds notification history, the conversation log and reminders. Nothing here is sent anywhere by itself.
 */
class LocalDb(context: Context) : SQLiteOpenHelper(context, "jarvis-local.db", null, 2) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE notifications (id TEXT PRIMARY KEY, nkey TEXT NOT NULL, pkg TEXT NOT NULL, app TEXT NOT NULL,
            sender TEXT, title TEXT, body TEXT NOT NULL, ts INTEGER NOT NULL, conv TEXT, sensitive INTEGER NOT NULL,
            replyable INTEGER NOT NULL, self INTEGER NOT NULL, dismissed INTEGER NOT NULL DEFAULT 0, read INTEGER NOT NULL DEFAULT 0)""")
        db.execSQL("CREATE INDEX notifications_ts ON notifications(ts)")
        db.execSQL("CREATE INDEX notifications_key ON notifications(nkey)")
        db.execSQL("""CREATE TABLE conversation (id INTEGER PRIMARY KEY AUTOINCREMENT, ts INTEGER NOT NULL, role TEXT NOT NULL,
            body TEXT NOT NULL)""")
        db.execSQL("""CREATE TABLE reminders (id INTEGER PRIMARY KEY AUTOINCREMENT, title TEXT NOT NULL, due INTEGER,
            created INTEGER NOT NULL, done INTEGER NOT NULL DEFAULT 0, kind TEXT NOT NULL DEFAULT 'reminder', posted INTEGER NOT NULL DEFAULT 0)""")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE reminders ADD COLUMN posted INTEGER NOT NULL DEFAULT 0")
            db.execSQL("DELETE FROM notifications WHERE sensitive != 0")
        }
    }
}

class NotificationStore(private val db: LocalDb) : NotificationRepo {
    private fun Cursor.item() = NotificationItem(
        id = getString(0), key = getString(1), pkg = getString(2), app = getString(3), sender = getString(4), title = getString(5),
        text = getString(6), timestamp = getLong(7), conversation = getString(8), sensitive = getInt(9) != 0,
        replyable = getInt(10) != 0, fromSelf = getInt(11) != 0, dismissed = getInt(12) != 0, read = getInt(13) != 0)

    private val cols = "id, nkey, pkg, app, sender, title, body, ts, conv, sensitive, replyable, self, dismissed, read"

    override fun insertIfNew(item: NotificationItem): Boolean {
        if (item.sensitive) return false
        val v = ContentValues().apply {
            put("id", item.id); put("nkey", item.key); put("pkg", item.pkg); put("app", item.app); put("sender", item.sender)
            put("title", item.title); put("body", item.text); put("ts", item.timestamp); put("conv", item.conversation)
            put("sensitive", if (item.sensitive) 1 else 0); put("replyable", if (item.replyable) 1 else 0)
            put("self", if (item.fromSelf) 1 else 0)
        }
        return db.writableDatabase.insertWithOnConflict("notifications", null, v, SQLiteDatabase.CONFLICT_IGNORE) != -1L
    }

    override fun dismissKey(key: String): Int =
        db.writableDatabase.update("notifications", ContentValues().apply { put("dismissed", 1) }, "nkey = ? AND dismissed = 0", arrayOf(key))

    override fun markRead(id: String) {
        db.writableDatabase.update("notifications", ContentValues().apply { put("read", 1) }, "id = ?", arrayOf(id))
    }

    override fun recent(limit: Int, includeDismissed: Boolean): List<NotificationItem> =
        db.readableDatabase.rawQuery("SELECT $cols FROM notifications WHERE self = 0 ${if (includeDismissed) "" else "AND dismissed = 0"} " +
            "ORDER BY ts DESC LIMIT ?", arrayOf(limit.toString())).use { c -> generateSequence { if (c.moveToNext()) c.item() else null }.toList() }

    override fun get(id: String): NotificationItem? =
        db.readableDatabase.rawQuery("SELECT $cols FROM notifications WHERE id = ?", arrayOf(id)).use { c -> if (c.moveToFirst()) c.item() else null }

    override fun waitingCount(): Int =
        db.readableDatabase.rawQuery("SELECT COUNT(*) FROM notifications WHERE dismissed = 0 AND read = 0 AND self = 0", null)
            .use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }

    override fun activeKeys(): Set<String> =
        db.readableDatabase.rawQuery("SELECT DISTINCT nkey FROM notifications WHERE dismissed = 0", null)
            .use { c -> generateSequence { if (c.moveToNext()) c.getString(0) else null }.toSet() }

    override fun purgeOlderThan(cutoffMs: Long): Int =
        db.writableDatabase.delete("notifications", "ts < ?", arrayOf(cutoffMs.toString()))

    override fun deleteAll() { db.writableDatabase.delete("notifications", null, null) }
}

/** Typed and spoken exchanges, newest last. Kept locally; trimmed to the newest [MAX] turns. */
class ConversationLog(private val db: LocalDb) {
    data class Turn(val ts: Long, val role: String, val text: String)

    fun add(role: String, text: String, ts: Long = System.currentTimeMillis()) {
        if (text.isBlank()) return
        val w = db.writableDatabase
        w.insert("conversation", null, ContentValues().apply { put("ts", ts); put("role", role); put("body", text.take(4_000)) })
        w.execSQL("DELETE FROM conversation WHERE id NOT IN (SELECT id FROM conversation ORDER BY id DESC LIMIT $MAX)")
    }

    fun recent(limit: Int): List<Turn> =
        db.readableDatabase.rawQuery("SELECT ts, role, body FROM conversation ORDER BY id DESC LIMIT ?", arrayOf(limit.toString()))
            .use { c -> generateSequence { if (c.moveToNext()) Turn(c.getLong(0), c.getString(1), c.getString(2)) else null }.toList() }

    fun clear() { db.writableDatabase.delete("conversation", null, null) }

    companion object { const val MAX = 500 }
}
