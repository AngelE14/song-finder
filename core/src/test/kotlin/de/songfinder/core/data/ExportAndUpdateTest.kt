package de.songfinder.core.data

import de.songfinder.core.*
import de.songfinder.core.importer.*
import de.songfinder.core.update.*
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.*
import kotlinx.coroutines.runBlocking

class ExportAndUpdateTest {
    private val now = 1_800_000_000_000
    private fun zip(vararg files: Pair<String, ByteArray>) = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { z -> files.forEach { (n, b) -> z.putNextEntry(ZipEntry(n)); z.write(b); z.closeEntry() } }
    }.toByteArray()
    private fun parse(bytes: ByteArray, max: Int = 3000, maxBytes: Long = 1_000_000_000) =
        runBlocking { ExportParser(ZoneOffset.UTC, { now }, max, maxBytes).parse(ByteArrayInputStream(bytes)) }
    private fun basic(artist: String, title: String, ms: Int, end: String = "2025-03-01 21:10") = """{"endTime":"$end","artistName":"$artist","trackName":"$title","msPlayed":$ms}"""
    private fun ext(title: String?, ms: Int, reason: String = "trackdone", uri: String = "spotify:track:$title") =
        """{"ts":"2024-05-01T08:00:00Z","ms_played":$ms,"master_metadata_track_name":${title?.let { "\"$it\"" }},"master_metadata_album_artist_name":"Ext","master_metadata_album_album_name":"Al","spotify_track_uri":"$uri","reason_end":"$reason","skipped":null,"offline_timestamp":1}"""

    @Test fun readsZipWithAllFormats() {
        val plays = List(15) { basic("X", "Loved", 200_000) } + List(4) { basic("X", "Nope", 5_000) } + basic("X", "Loved - Remastered 2011", 200_000, "2025-04-01 21:10")
        val r = parse(zip(
            "MyData/StreamingHistory_music_0.json" to "[${plays.joinToString(",")}]".toByteArray(),
            "MyData/StreamingHistory_podcast_0.json" to "[${basic("P", "Pod", 900_000)}]".toByteArray(),
            "Ext/Streaming_History_Audio_2024_1.json" to "[${ext("E", 1000 * 40)},${ext(null, 99_999)},${ext("Pod", 99_999, uri = "spotify:episode:1")},${ext("Err", 2_000, "trackerror")}]".toByteArray(),
            "MyData/YourLibrary.json" to """{"tracks":[{"artist":"L","album":"LA","track":"Lib","uri":"spotify:track:lib"},{"artist":"X","track":"Nope"}],"albums":[{"artist":"q"}],"shows":[]}""".toByteArray(),
            "MyData/Playlist1.json" to """{"playlists":[{"name":"p","items":[{"track":{"trackName":"Pl","artistName":"P","trackUri":"spotify:track:pl"},"episode":null,"addedDate":"2023-01-02"},{"track":null}]}]}""".toByteArray(),
            "MyData/Payments.json" to "{{{".toByteArray(),
        ))
        val f = r.feedback.associateBy { it.track.title.substringBefore(" -") }
        assertEquals(setOf("Loved", "Nope", "E", "Lib", "Pl"), f.keys)
        val loved = f.getValue("Loved")
        assertEquals(Reaction.PLAY, loved.reaction)
        assertEquals(2.0, loved.strength)
        assertEquals(21, loved.hour)
        assertEquals(Instant.parse("2025-04-01T21:10:00Z").toEpochMilli(), loved.atMs)
        assertEquals(Reaction.LIKE to 0.5, f.getValue("Nope").let { it.reaction to it.strength })
        assertEquals("spotify:E" to 0.5, f.getValue("E").let { it.track.id to it.strength })
        assertEquals(Reaction.LIKE to 1.0, f.getValue("Lib").let { it.reaction to it.strength })
        assertEquals(Instant.parse("2023-01-02T00:00:00Z").toEpochMilli(), f.getValue("Pl").atMs)
        assertEquals(17, r.plays)
        assertTrue(r.warnings.isEmpty())
    }

    @Test fun singleFileSkipsAndCap() {
        val r = parse("  [${List(3) { basic("X", "Nope", 5_000) }.joinToString(",")}]".toByteArray())
        assertEquals(Reaction.SKIP, r.feedback.single().reaction)
        val capped = parse("[${(1..5).joinToString(",") { basic("X", "T$it", 40_000) }},${basic("X", "T3", 40_000)}]".toByteArray(), max = 2)
        assertEquals("T3", capped.feedback.first().track.title)
        assertEquals(2, capped.feedback.size)
        assertTrue("wichtigsten" in capped.warnings.single())
    }

    @Test fun brokenFileKeepsEarlierRowsAndOtherFiles() {
        val r = parse(zip("StreamingHistory0.json" to "[${basic("X", "One", 40_000)},{\"endTime\":".toByteArray(), "StreamingHistory1.json" to "[${basic("X", "Two", 40_000)}]".toByteArray()))
        assertEquals(setOf("One", "Two"), r.feedback.map { it.track.title }.toSet())
        assertEquals(1, r.warnings.size)
    }

    @Test fun rejectsForeignFilesAndBombs() {
        assertFailsWith<ExportException> { parse("hello".toByteArray()) }
        assertFailsWith<ExportException> { parse(ByteArray(0)) }
        assertFailsWith<ExportException> { parse(zip("a.txt" to ByteArray(3))) }
        val bomb = zip("junk.bin" to ByteArray(40_000_000), "StreamingHistory0.json" to "[${basic("X", "One", 40_000)}]".toByteArray())
        assertTrue("zu groß" in assertFailsWith<ExportException> { parse(bomb) }.message!!)
        assertFailsWith<ExportException> { parse("[${List(100) { basic("X", "One", 40_000) }.joinToString(",")}]".toByteArray(), maxBytes = 1000) }
    }

    @Test fun largeHistoryStaysFast() {
        val rows = (0 until 200_000).joinToString(",") { basic("Artist ${it % 500}", "Song ${it % 5000}", 40_000) }
        val start = System.nanoTime()
        assertEquals(5000, parse("[$rows]".toByteArray()).songs)
        assertTrue(System.nanoTime() - start < 10_000_000_000)
    }

    private val hash = "a".repeat(64)
    private fun check(url: String, code: Int = 5, sha: String = hash, base: String = "https://github.com/me/repo/releases/latest/download") = runBlocking {
        UpdateChecker(FakeHttp { assertEquals("$base/version.json", it.url); json("""{"versionCode":$code,"versionName":"1.1","notes":"n","apkUrl":"$url","sha256":"$sha","extra":1}""") }, base).check(4)
    }

    @Test fun updateOnlyFromOwnRepository() {
        val good = "https://github.com/me/repo/releases/download/v5/app.apk"
        assertEquals("1.1", check(good)?.versionName)
        assertNull(check(good, code = 4))
        for (bad in listOf("http://github.com/me/repo/a.apk", "https://evil.com/me/repo/a.apk", "https://github.com/me/repo2/a.apk", "https://github.com/me/repo/../../evil/r/a.apk",
            "https://github.com/me/repo/%2e%2e/%2e%2e/evil/a.apk", "https://github.com@evil.com/me/repo/a.apk", "not a url"))
            assertFailsWith<UpdateException>(bad) { check(bad) }
        assertFailsWith<UpdateException> { check(good, sha = "") }
        assertFailsWith<UpdateException> { check(good, base = "http://github.com/me/repo") }
    }

    @Test fun checksum() {
        val f = File.createTempFile("songfinder", ".apk").apply { deleteOnExit(); writeText("abc") }
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", sha256(f))
        assertTrue(UpdateInfo(1, apkUrl = "", sha256 = sha256(f).uppercase()).matches(f))
        assertFalse(UpdateInfo(1, apkUrl = "", sha256 = hash).matches(f))
    }
}
