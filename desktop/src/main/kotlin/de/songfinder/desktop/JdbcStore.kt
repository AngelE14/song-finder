package de.songfinder.desktop

import de.songfinder.core.Feedback
import de.songfinder.core.Origin
import de.songfinder.core.Store
import java.io.File
import java.sql.Connection
import java.sql.DriverManager
import java.sql.ResultSet
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Blocking; call off the main thread. Same tables as SqliteStore on Android. */
class JdbcStore(file: File) : Store {
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }
    private val db: Connection

    init {
        file.absoluteFile.parentFile.mkdirs()
        db = DriverManager.getConnection("jdbc:sqlite:${file.absolutePath}")
        try {
            prepare()
        } catch (e: Throwable) {
            db.close() // Windows can't move an open file
            throw e
        }
    }

    private fun prepare() {
        query("PRAGMA journal_mode = WAL") {}
        // Raise the version and add "if (version < 2) ..." steps here; never drop feedback.
        if (query("PRAGMA user_version") { it.getInt(1) }.single() < 1) transaction {
            run(
                "CREATE TABLE feedback (id INTEGER PRIMARY KEY, track_key TEXT NOT NULL, origin TEXT NOT NULL, " +
                    "reaction TEXT NOT NULL, at_ms INTEGER NOT NULL, json TEXT NOT NULL)",
            )
            run("CREATE INDEX feedback_key ON feedback(track_key, origin)")
            run("CREATE INDEX feedback_origin ON feedback(origin)")
            run("CREATE INDEX feedback_time ON feedback(at_ms)")
            run("CREATE TABLE shown (track_key TEXT PRIMARY KEY, at_ms INTEGER NOT NULL) WITHOUT ROWID")
            run("CREATE TABLE kv (key TEXT PRIMARY KEY, value TEXT NOT NULL, at_ms INTEGER NOT NULL)")
            run("PRAGMA user_version = 1")
        }
    }

    override fun addFeedback(f: Feedback) = addFeedback(listOf(f))

    @Synchronized override fun addFeedback(all: List<Feedback>) = transaction {
        db.prepareStatement("INSERT INTO feedback(track_key, origin, reaction, at_ms, json) VALUES (?,?,?,?,?)").use { s ->
            for (f in all) {
                listOf(f.track.key, f.origin.name, f.reaction.name, f.atMs, json.encodeToString(f))
                    .forEachIndexed { i, v -> s.setObject(i + 1, v) }
                s.executeUpdate()
            }
        }
    }

    // One unreadable row must not cost the user the whole profile.
    @Synchronized override fun allFeedback(): List<Feedback> =
        query("SELECT json FROM feedback ORDER BY at_ms, id") { it.getString(1) }
            .mapNotNull { runCatching { json.decodeFromString<Feedback>(it) }.getOrNull() }

    @Synchronized override fun removeFeedback(origins: Set<Origin>) =
        transaction { origins.forEach { run("DELETE FROM feedback WHERE origin = ?", it.name) } }

    @Synchronized override fun removeAppFeedback(trackKey: String) =
        run("DELETE FROM feedback WHERE track_key = ? AND origin IN (?, ?)", trackKey, Origin.APP.name, Origin.MANUAL.name)

    @Synchronized override fun markShown(trackKey: String, atMs: Long) =
        run("INSERT OR REPLACE INTO shown(track_key, at_ms) VALUES (?,?)", trackKey, atMs)

    @Synchronized override fun shown(): Map<String, Long> =
        query("SELECT track_key, at_ms FROM shown") { it.getString(1) to it.getLong(2) }.toMap()

    @Synchronized override fun clearShown() = run("DELETE FROM shown")

    @Synchronized override fun put(key: String, value: String, atMs: Long) =
        run("INSERT OR REPLACE INTO kv(key, value, at_ms) VALUES (?,?,?)", key, value, atMs)

    @Synchronized override fun get(key: String, maxAgeMs: Long?, nowMs: Long): String? =
        query("SELECT value, at_ms FROM kv WHERE key = ?", key) { it.getString(1) to it.getLong(2) }
            .firstOrNull()?.takeIf { maxAgeMs == null || nowMs - it.second <= maxAgeMs }?.first

    @Synchronized override fun remove(keyPrefix: String) =
        run("DELETE FROM kv WHERE substr(key, 1, length(?1)) = ?1", keyPrefix)

    @Synchronized override fun clearAll() = transaction { listOf("feedback", "shown", "kv").forEach { run("DELETE FROM $it") } }

    private fun run(sql: String, vararg args: Any) {
        db.prepareStatement(sql).use { s ->
            args.forEachIndexed { i, v -> s.setObject(i + 1, v) }
            s.executeUpdate()
        }
    }

    private fun <T> query(sql: String, vararg args: Any, row: (ResultSet) -> T): List<T> = db.prepareStatement(sql).use { s ->
        args.forEachIndexed { i, v -> s.setObject(i + 1, v) }
        s.executeQuery().use { r -> buildList { while (r.next()) add(row(r)) } }
    }

    private fun transaction(block: () -> Unit) {
        db.autoCommit = false
        try {
            block()
            db.commit()
        } catch (e: Throwable) {
            db.rollback()
            throw e
        } finally {
            db.autoCommit = true
        }
    }
}
