package de.songfinder.app.platform

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import de.songfinder.core.Feedback
import de.songfinder.core.Origin
import de.songfinder.core.Store
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Blocking; call off the main thread. */
class SqliteStore(context: Context) : Store {
    private val helper = object : SQLiteOpenHelper(context.applicationContext, "songfinder.db", null, 1) {
        init { setWriteAheadLoggingEnabled(true) }

        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE feedback (id INTEGER PRIMARY KEY, track_key TEXT NOT NULL, origin TEXT NOT NULL, " +
                    "reaction TEXT NOT NULL, at_ms INTEGER NOT NULL, json TEXT NOT NULL)",
            )
            db.execSQL("CREATE INDEX feedback_key ON feedback(track_key, origin)")
            db.execSQL("CREATE INDEX feedback_origin ON feedback(origin)")
            db.execSQL("CREATE INDEX feedback_time ON feedback(at_ms)")
            db.execSQL("CREATE TABLE shown (track_key TEXT PRIMARY KEY, at_ms INTEGER NOT NULL) WITHOUT ROWID")
            db.execSQL("CREATE TABLE kv (key TEXT PRIMARY KEY, value TEXT NOT NULL, at_ms INTEGER NOT NULL)")
        }

        // Raise the version above and add "if (old < 2) ..." steps here; never drop feedback.
        override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) = Unit
    }
    private val db get() = helper.writableDatabase
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }

    // SQLite itself is thread-safe, but a long read refills its cursor in several queries: a write in between
    // would shift rows. So everything on the feedback table takes the lock.
    private val feedbackLock = Any()

    override fun addFeedback(f: Feedback) = addFeedback(listOf(f))

    override fun addFeedback(all: List<Feedback>) = synchronized(feedbackLock) {
        transaction {
            compileStatement("INSERT INTO feedback(track_key, origin, reaction, at_ms, json) VALUES (?,?,?,?,?)").use { s ->
                for (f in all) {
                    s.bindString(1, f.track.key)
                    s.bindString(2, f.origin.name)
                    s.bindString(3, f.reaction.name)
                    s.bindLong(4, f.atMs)
                    s.bindString(5, json.encodeToString(f))
                    s.executeInsert()
                }
            }
        }
    }

    override fun allFeedback(): List<Feedback> = synchronized(feedbackLock) {
        db.rawQuery("SELECT json FROM feedback ORDER BY at_ms, id", null).use { c ->
            buildList {
                // One unreadable row must not cost the user the whole profile.
                while (c.moveToNext()) runCatching { json.decodeFromString<Feedback>(c.getString(0)) }.onSuccess(::add)
            }
        }
    }

    override fun removeFeedback(origins: Set<Origin>) = synchronized(feedbackLock) {
        transaction { origins.forEach { execSQL("DELETE FROM feedback WHERE origin = ?", arrayOf(it.name)) } }
    }

    override fun removeAppFeedback(trackKey: String) = synchronized(feedbackLock) {
        db.execSQL(
            "DELETE FROM feedback WHERE track_key = ? AND origin IN (?, ?)",
            arrayOf(trackKey, Origin.APP.name, Origin.MANUAL.name),
        )
    }

    override fun markShown(trackKey: String, atMs: Long) =
        db.execSQL("INSERT OR REPLACE INTO shown(track_key, at_ms) VALUES (?,?)", arrayOf(trackKey, atMs))

    override fun shown(): Map<String, Long> = db.rawQuery("SELECT track_key, at_ms FROM shown", null).use { c ->
        buildMap { while (c.moveToNext()) put(c.getString(0), c.getLong(1)) }
    }

    override fun clearShown() = db.execSQL("DELETE FROM shown")

    override fun put(key: String, value: String, atMs: Long) =
        db.execSQL("INSERT OR REPLACE INTO kv(key, value, at_ms) VALUES (?,?,?)", arrayOf(key, value, atMs))

    override fun get(key: String, maxAgeMs: Long?, nowMs: Long): String? =
        db.rawQuery("SELECT value, at_ms FROM kv WHERE key = ?", arrayOf(key)).use { c ->
            if (c.moveToFirst() && (maxAgeMs == null || nowMs - c.getLong(1) <= maxAgeMs)) c.getString(0) else null
        }

    override fun remove(keyPrefix: String) =
        db.execSQL("DELETE FROM kv WHERE substr(key, 1, length(?1)) = ?1", arrayOf(keyPrefix))

    override fun clearAll() = synchronized(feedbackLock) {
        transaction { listOf("feedback", "shown", "kv").forEach { execSQL("DELETE FROM $it") } }
    }

    private fun transaction(block: SQLiteDatabase.() -> Unit) {
        val db = db
        db.beginTransactionNonExclusive()
        try {
            db.block()
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }
}
