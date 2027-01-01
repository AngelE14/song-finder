package de.songfinder.core.data

import de.songfinder.core.*
import de.songfinder.core.catalog.*
import de.songfinder.core.net.RateLimiter
import java.io.IOException
import kotlin.random.Random
import kotlin.test.*
import kotlinx.coroutines.runBlocking

private fun dzTrack(id: Int, title: String, artist: String, extra: String = "") =
    """{"id":$id,"title":"$title","rank":500000,"duration":200,"preview":"https://p/$id.mp3","new_field":{"x":1},"artist":{"id":${id * 10},"name":"$artist"},"album":{"id":7,"title":"Alb","cover_big":"c"}$extra}"""
private fun data(vararg items: String) = json("""{"data":[${items.joinToString(",")}],"total":9}""")
private fun dzArtist(id: Int, name: String, fans: Int = 1) = """{"id":$id,"name":"$name","nb_fan":$fans,"picture_medium":"pic"}"""
private val unknown = json("""{"error":{"type":"DataException","message":"no data","code":800}}""")

private class FakeTags(val tags: Map<String, Double> = emptyMap(), val artists: List<String> = emptyList(), var down: Boolean = false) : TagSource {
    override suspend fun artistTags(artistName: String) = if (down) throw CatalogException("down") else tags
    override suspend fun artistsForTag(tag: String, limit: Int) = artists
}

class CatalogTest {
    private val time = FakeTime()
    private val store = MemoryStore()
    private fun deezer(http: FakeHttp, tags: TagSource = FakeTags(), analyzer: AudioAnalyzer? = null, similar: SimilarArtists? = null, on: () -> Boolean = { true }) =
        DeezerCatalog(http, store, analyzer, tags, on, similar, clock = time.clock, random = Random(1))

    @Test fun limiterNeverExceedsTheWindow() = runBlocking {
        val limiter = RateLimiter(40, 5_000, time.clock)
        val start = time.now
        val stamps = List(100) { limiter.acquire(); time.now - start }
        assertEquals(10_000, stamps.last())
        assertTrue(stamps.windowed(41).all { it.last() - it.first() >= 5_000 })
    }

    @Test fun limiterSurvivesClockSetBack() = runBlocking {
        val limiter = RateLimiter(1, 1_000, time.clock)
        limiter.acquire(); time.now -= 1_000_000; limiter.acquire()
        assertTrue(time.sleeps.isEmpty())
    }

    @Test fun parsesTracksAndSkipsBrokenOnes() = runBlocking {
        val t = deezer(FakeHttp { data(dzTrack(1, "A", "X"), """{"id":null}""", dzTrack(2, "B", "Y")) }).searchTracks("a b&c")
        assertEquals(listOf("deezer:1", "deezer:2"), t.map { it.id })
        assertEquals("deezer:10", t[0].artistId)
        assertEquals(0.5, t[0].popularity)
        assertEquals(200_000, t[0].durationMs)
    }

    @Test fun retriesOnQuotaThenSucceeds() = runBlocking {
        var n = 0
        val http = FakeHttp { if (n++ < 2) json("""{"error":{"type":"Exception","message":"Quota limit exceeded","code":4}}""") else data(dzTrack(1, "A", "X")) }
        assertEquals(1, deezer(http).searchTracks("a").size)
        assertEquals(listOf(1000L, 2000L), time.sleeps)
    }

    @Test fun givesUpWithCatalogException() {
        for (http in listOf(FakeHttp { json("x", 503) }, FakeHttp { throw IOException("offline") }, FakeHttp { json("<html>") }))
            assertFailsWith<CatalogException> { runBlocking { deezer(http).searchTracks("a") } }
    }

    @Test fun resolvesForeignArtistStrictlyAndCaches() = runBlocking {
        val http = FakeHttp {
            when {
                "/search/artist" in it.url -> data(dzArtist(1, "Beyonce Tribute", 999), dzArtist(2, "Beyoncé", 5), dzArtist(3, "BEYONCE", 50))
                "/artist/3/top" in it.url -> data(dzTrack(9, "Halo", "Beyoncé"))
                else -> unknown
            }
        }
        val c = deezer(http)
        assertEquals("Halo", c.topTracks(Artist("spotify:x", "Beyoncé")).single().title)
        c.topTracks(Artist("", "beyonce"))
        assertEquals(1, http.count("/search/artist"))
        assertEquals(emptyList(), c.topTracks(Artist("", "Nobody")))
    }

    @Test fun relatedMergesBothSourcesAndSurvivesOneFailure() = runBlocking {
        var dzDown = false
        val http = FakeHttp {
            when {
                "/related" in it.url -> if (dzDown) json("", 400) else data(dzArtist(1, "One"), dzArtist(2, "Both"))
                "q=New" in it.url -> data(dzArtist(3, "New"))
                else -> data()
            }
        }
        var lbDown = false
        val c = deezer(http, similar = { _, _ -> if (lbDown) throw CatalogException("x") else listOf("Both" to 1.0, "New" to 0.5, "Missing" to 0.4) })
        val seed = Artist("deezer:5", "Seed")
        assertEquals(listOf("Both", "One", "New"), c.relatedArtists(seed).map { it.name })
        lbDown = true
        assertEquals(listOf("One", "Both"), c.relatedArtists(seed).map { it.name })
        dzDown = true
        assertFailsWith<CatalogException> { c.relatedArtists(seed) }
        lbDown = false
        assertEquals("New", c.relatedArtists(seed).single().name)
    }

    @Test fun tagSongsAlternateBetweenArtists() = runBlocking {
        val http = FakeHttp {
            when {
                "/search/artist" in it.url -> if ("q=A" in it.url) data(dzArtist(1, "A")) else data(dzArtist(2, "B"))
                "/artist/1/" in it.url -> data(dzTrack(1, "a1", "A"), dzTrack(2, "a2", "A"))
                else -> data(dzTrack(3, "b1", "B"), dzTrack(4, "b2", "B"))
            }
        }
        val t = deezer(http, FakeTags(artists = listOf("A", "B"))).tracksForTag("trip hop", 4)
        assertEquals(setOf("A", "B"), t.take(2).map { it.artist }.toSet())
        assertEquals(4, t.size)
    }

    @Test fun tagFallbackTakesOnlyPlaylistsNamedAfterTheTag() = runBlocking {
        val http = FakeHttp {
            when {
                "/search/playlist" in it.url -> json("""{"data":[{"id":1,"title":"Party Mix"},{"id":2,"title":"Deutsch-Rap 2026"}]}""")
                "/playlist/2/" in it.url -> data(dzTrack(1, "a", "A"))
                else -> data(dzTrack(2, "Schlager", "B"))
            }
        }
        assertEquals(listOf("A"), deezer(http).tracksForTag("deutsch rap", 4).map { it.artist })
    }

    @Test fun relatedDoesNotWaitForSlowListenerData() = runBlocking {
        val http = FakeHttp { data(dzArtist(1, "One")) }
        val c = deezer(http, similar = { _, _ -> kotlinx.coroutines.delay(60_000); emptyList() })
        val start = System.currentTimeMillis()
        assertEquals(listOf("One"), c.relatedArtists(Artist("deezer:5", "Seed")).map { it.name })
        assertTrue(System.currentTimeMillis() - start < 20_000)
    }

    private fun featureHttp(bpm: String = "0") = FakeHttp {
        when {
            "/album/7" in it.url -> json("""{"id":7,"release_date":"2015-03-01","genres":{"data":[{"name":"Rap/Hip Hop"},{"name":"Electro"}]}}""")
            "/track/" in it.url -> json(dzTrack(1, "Song", "X", ""","bpm":$bpm"""))
            else -> unknown
        }
    }
    private val song = Track("deezer:1", "Song", "X")

    @Test fun featuresMergeTagsAlbumAndAudio() = runBlocking {
        val http = featureHttp("120.5")
        val c = deezer(http, FakeTags(mapOf("trap" to 1.0, "hip hop" to 0.8)), object : AudioAnalyzer { override suspend fun analyze(previewUrl: String) = AudioFeatures(bpm = 60.0, energy = 0.7) })
        val f = c.features(song)
        assertEquals(mapOf("trap" to 1.0, "hip hop" to 0.8, "electronic" to 0.4, "2010s" to 0.3), f.tags)
        assertEquals(AudioFeatures(bpm = 120.5, energy = 0.7), f.audio)
        val calls = http.calls.size
        assertEquals(f, c.features(song))
        assertEquals(calls, http.calls.size)
    }

    @Test fun partialFeaturesAreRetriedSoon() = runBlocking {
        val tags = FakeTags(mapOf("trap" to 1.0), down = true)
        val c = deezer(featureHttp(), tags)
        assertEquals(setOf("hip hop", "electronic", "2010s"), c.features(song).tags.keys)
        tags.down = false
        time.now += 7 * 3_600_000L
        assertTrue("trap" in c.features(song).tags)
        // Later failure must not replace the complete result.
        time.now += 80 * 86_400_000L
        tags.down = true
        assertTrue("trap" in c.features(song).tags)
    }

    @Test fun analysisRunsOnceSwitchedOn() = runBlocking {
        var on = false
        val c = deezer(featureHttp(), analyzer = object : AudioAnalyzer { override suspend fun analyze(previewUrl: String) = AudioFeatures(energy = 0.7) }, on = { on })
        assertNull(c.features(song).audio.energy)
        on = true
        assertEquals(0.7, c.features(song).audio.energy)
    }

    @Test fun refreshFindsImportedSongByNameAndKeepsItsId() = runBlocking {
        val http = FakeHttp {
            when {
                "/search?" in it.url -> data(dzTrack(1, "Song (Live)", "X"), dzTrack(2, "Song (Remastered 2011)", "X"))
                "/track/2" in it.url -> json(dzTrack(2, "Song", "X"))
                else -> unknown
            }
        }
        val t = deezer(http).refresh(Track("spotify:z", "Song", "X", isrc = "USABC1234567"))
        assertEquals("spotify:z", t.id)
        assertEquals("https://p/2.mp3", t.previewUrl)
        assertEquals(1, http.count("/track/isrc:USABC1234567"))
    }

    @Test fun tagCleaning() {
        assertEquals("hip hop", canonicalTag("Hip-Hop"))
        assertEquals("drum and bass", canonicalTag("Drum & Bass"))
        assertEquals("r&b", canonicalTag("RnB"))
        assertEquals("lo-fi", canonicalTag("lofi"))
        assertEquals("dream pop", canonicalTag("dream pop"))
        for (bad in listOf("seen live", "British", "1990s", "80s", "2004", "")) assertNull(canonicalTag(bad), bad)
        // Every onboarding genre must stay itself.
        GENRES.forEach { assertEquals(it, canonicalTag(it)) }
    }

    @Test fun musicBrainzTagsBackoffAndCache() = runBlocking {
        var n = 0
        val http = FakeHttp {
            if (n++ == 0) json("", 503) else json("""{"artists":[{"id":"w","name":"AC/DC Tribute","score":100},
              {"id":"m","name":"AC/DC","score":99,"tags":[{"count":10,"name":"hard rock"},{"count":5,"name":"rock"},{"count":9,"name":"australian"},{"count":-1,"name":"pop"}]}]}""")
        }
        val mb = MusicBrainzTags(http, store, time.clock)
        assertEquals(mapOf("hard rock" to 1.0, "rock" to 0.5), mb.artistTags("AC/DC"))
        assertEquals("m", mb.mbid("AC/DC"))
        assertEquals(2, http.calls.size)
        assertTrue("artist:\"AC/DC\"" in http.calls[0].url)
        assertEquals("\"a\\\"b\\\\\"", quote("a\"b\\"))
    }

    @Test fun musicBrainzOrdersTagArtistsByVotes() = runBlocking {
        val http = FakeHttp { json("""{"artists":[{"id":"1","name":"Small","score":100,"tags":[{"count":1,"name":"trip-hop"}]},{"id":"2","name":"Portishead","score":60,"tags":[{"count":20,"name":"trip hop"}]}]}""") }
        assertEquals(listOf("Portishead", "Small"), MusicBrainzTags(http, store, time.clock).artistsForTag("trip hop"))
    }

    @Test fun listenBrainzParsesAnyNestingAndWaitsOn429() = runBlocking {
        fun row(id: String, name: String, n: Int) = """{"recording_mbid":"r","similar_artist_mbid":"$id","similar_artist_name":"$name","total_listen_count":$n}"""
        for (body in listOf("""{"a":[${row("a", "A", 10)}],"b":[${row("b", "B", 1000)}],"seed":[${row("seed", "S", 5)}]}""",
            """{"payload":{"artists":[[${row("a", "A", 10)},${row("b", "B", 1000)}]]}}""")) {
            val time = FakeTime(); var limited = true
            val http = FakeHttp {
                if ("musicbrainz" in it.url) json("""{"artists":[{"id":"seed","name":"S","score":100}]}""")
                else if (limited) { limited = false; json("", 429, "x-ratelimit-reset-in" to "7") } else json(body)
            }
            val store = MemoryStore()
            val result = ListenBrainz(http, store, MusicBrainzTags(http, store, time.clock), time.clock).similarArtists("S", 0.9)
            assertEquals(listOf("B", "A"), result.map { it.first })
            assertEquals(1.0, result[0].second)
            assertTrue(7000L in time.sleeps)
            assertEquals(2, http.count("mode=hard"))
        }
    }
}
