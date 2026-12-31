package de.songfinder.desktop

import de.songfinder.core.Feedback
import de.songfinder.core.Origin
import de.songfinder.core.Reaction
import de.songfinder.core.Track
import java.io.File
import java.nio.file.Files
import java.sql.DriverManager
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.assertNull

class StoreTest {
    private val dir = Files.createTempDirectory("store").toFile()
    private val file = File(dir, "neu/songfinder.db")
    private val store = JdbcStore(file)

    // Windows keeps the open database until the JVM ends.
    @AfterTest fun cleanUp() { dir.walkBottomUp().forEach { if (!it.delete()) it.deleteOnExit() } }

    private fun fb(id: String, origin: Origin = Origin.APP, at: Long = 1) =
        Feedback(Track(id, "Titel $id", "Künstler"), reaction = Reaction.LIKE, origin = origin, atMs = at)

    private fun ids(s: JdbcStore = store) = s.allFeedback().map { it.track.id }

    @Test fun `everything survives a reopen`() {
        store.addFeedback(listOf(fb("b", at = 2), fb("a", at = 1)))
        store.markShown("x", 5)
        store.put("k", "wert ä", 7)
        val again = JdbcStore(file)
        assertEquals(listOf(fb("a", at = 1), fb("b", at = 2)), again.allFeedback())
        assertEquals(mapOf("x" to 5L), again.shown())
        assertEquals("wert ä", again.get("k"))
        DriverManager.getConnection("jdbc:sqlite:$file").use { c ->
            fun pragma(name: String) = c.createStatement().use { s -> s.executeQuery("PRAGMA $name").use { it.getString(1) } }
            assertEquals("1", pragma("user_version"))
            assertEquals("wal", pragma("journal_mode"))
        }
    }

    @Test fun `feedback is removed by origin or by song`() {
        store.addFeedback(listOf(fb("a"), fb("a", Origin.MANUAL), fb("a", Origin.SPOTIFY_LIKED), fb("b"), fb("c", Origin.SPOTIFY_TOP)))
        store.removeAppFeedback(fb("a").track.key)
        assertEquals(listOf("a", "b", "c"), ids())
        store.removeFeedback(setOf(Origin.SPOTIFY_LIKED, Origin.SPOTIFY_TOP))
        assertEquals(listOf("b"), ids())
    }

    @Test fun `shown and values`() {
        store.markShown("x", 1); store.markShown("x", 2)
        assertEquals(mapOf("x" to 2L), store.shown())
        store.clearShown()
        assertEquals(emptyMap(), store.shown())
        store.put("a%1", "1", 100); store.put("a%1", "2", 100); store.put("ab", "3", 100)
        assertEquals("2", store.get("a%1", maxAgeMs = 10, nowMs = 110))
        assertNull(store.get("a%1", maxAgeMs = 10, nowMs = 111))
        store.remove("a%")
        assertNull(store.get("a%1"))
        assertEquals("3", store.get("ab"))
        store.addFeedback(fb("a")); store.markShown("x", 1)
        store.clearAll()
        assertEquals(Triple(emptyList(), emptyMap(), null), Triple(ids(), store.shown(), store.get("ab")))
    }

    @Test fun `one broken row does not lose the rest`() {
        store.addFeedback(listOf(fb("a"), fb("b"), fb("c")))
        DriverManager.getConnection("jdbc:sqlite:$file").use { c ->
            c.createStatement().use { it.executeUpdate("UPDATE feedback SET json = '{kaputt' WHERE id = 2") }
        }
        assertEquals(listOf("a", "c"), ids())
    }

    @Test fun `threads can share the store`() {
        List(8) { t -> thread { repeat(25) { store.addFeedback(listOf(fb("$t-$it"))); store.put("k$t", "$it", 1); store.allFeedback() } } }
            .forEach { it.join() }
        assertEquals(200, ids().toSet().size)
        assertEquals("24", store.get("k7"))
    }

    @Test fun `a damaged database is set aside`() {
        val file = File(kotlin.io.path.createTempDirectory("sf").toFile(), "songfinder.db").apply { writeText("not a database ".repeat(500)) }
        val store = openStore(file)
        store.put("a", "1", 1)
        assertEquals("1", store.get("a"))
        assertTrue(File(file.path + ".damaged").exists())
    }
}
