package de.songfinder.core.data

import de.songfinder.core.*
import de.songfinder.core.net.HttpResponse
import de.songfinder.core.spotify.*
import java.time.ZoneOffset
import kotlin.test.*
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking

private const val TOKEN = "accounts.spotify.com/api/token"
private fun sp(id: String, name: String = "S$id", artist: String = "A$id") =
    """{"id":"$id","type":"track","name":"$name","uri":"spotify:track:$id","duration_ms":1000,"external_ids":{"isrc":"USABC1234567"},"artists":[{"id":"a$id","name":"$artist"}],"album":{"id":"al","name":"Al","release_date":"2020","images":[{"url":"big","width":640},{"url":"mid","width":300}]}}"""

class SpotifyTest {
    private val time = FakeTime()
    private val secrets = FakeSecrets()
    private fun login(http: FakeHttp): SpotifyAuth = SpotifyAuth(http, secrets, { "cid" }, time.clock).also { auth ->
        val state = Regex("state=([^&]+)").find(auth.beginLogin())!!.groupValues[1]
        // A new instance stands for a process restart.
        runBlocking { SpotifyAuth(http, secrets, { "cid" }, time.clock).finishLogin("$SPOTIFY_REDIRECT_URI?code=c%2F1&state=$state") }
    }
    private var tokenNo = 0
    private fun token(refresh: String? = "r") = json("""{"access_token":"t${++tokenNo}","expires_in":3600${refresh?.let { ""","refresh_token":"$it"""" }.orEmpty()}}""")
    private fun api(answer: (Call) -> HttpResponse): Pair<SpotifyApi, FakeHttp> {
        val http = FakeHttp { if (TOKEN in it.url) token() else answer(it) }
        return SpotifyApi(http, login(http), time.clock) to http
    }

    @Test fun rfc7636Vector() = assertEquals("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM", codeChallenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"))

    @Test fun loginSurvivesRestartAndUsesPkce() {
        val http = FakeHttp { token() }
        val auth = login(http)
        assertTrue(auth.connected)
        val body = http.calls.single().body!!
        assertTrue("code=c%2F1&" in body && "code_verifier=" in body && "secret" !in body)
        assertNull(secrets.load("spotify.pending"))
    }

    @Test fun foreignCallbackIsRejectedAndDoesNotEndLogin() {
        val auth = SpotifyAuth(FakeHttp { token() }, secrets, { "cid" }, time.clock)
        auth.beginLogin()
        assertFailsWith<SpotifyException> { runBlocking { auth.finishLogin("$SPOTIFY_REDIRECT_URI?code=x&state=evil") } }
        assertNotNull(secrets.load("spotify.pending"))
        assertFalse(auth.connected)
    }

    @Test fun tabFromAnEarlierClickAndSlashBeforeQueryStillWork() = runBlocking {
        val auth = SpotifyAuth(FakeHttp { token() }, secrets, { "cid" }, time.clock)
        val state = Regex("state=([^&]+)").find(auth.beginLogin())!!.groupValues[1]
        auth.beginLogin()
        auth.finishLogin("$SPOTIFY_REDIRECT_URI/?code=c&state=$state")
        assertTrue(auth.connected)
    }

    @Test fun refreshRunsOnceAndKeepsOldRefreshToken() = runBlocking {
        val http = FakeHttp { token(if ("authorization_code" in it.body!!) "first" else null) }
        val auth = login(http)
        time.now += 3_600_000
        assertEquals(setOf("t2"), List(10) { async { auth.accessToken() } }.awaitAll().toSet())
        assertEquals("t3", auth.accessToken(rejected = "t2"))
        assertTrue("refresh_token=first" in http.calls.last().body!!)
        assertEquals(3, http.calls.size)
    }

    @Test fun invalidGrantDisconnectsButOutageDoesNot() {
        var answer = json("oops", 503)
        val http = FakeHttp { if ("authorization_code" in it.body!!) token() else answer }
        val auth = login(http)
        time.now += 3_600_000
        assertFailsWith<SpotifyException> { runBlocking { auth.accessToken() } }
        assertTrue(auth.connected)
        answer = json("""{"error":"invalid_grant"}""", 400)
        assertEquals(SpotifyException.Kind.DISCONNECTED, assertFailsWith<SpotifyException> { runBlocking { auth.accessToken() } }.kind)
        assertFalse(auth.connected)
    }

    @Test fun refreshesOnceOn401() = runBlocking {
        val (api, http) = api { if (it.headers["Authorization"] == "Bearer t1") json("", 401) else json("""{"id":"me","display_name":null}""") }
        assertEquals("me" to "me", api.me())
        assertEquals(2, http.count(TOKEN))
        val (bad, _) = api { json("", 401) }
        assertEquals(SpotifyException.Kind.DISCONNECTED, assertFailsWith<SpotifyException> { bad.me() }.kind)
    }

    @Test fun waitsOn429ButStopsOnQuota() = runBlocking {
        var n = 0
        val (api, _) = api { if (n++ == 0) json("""{"error":{"status":429}}""", 429, "retry-after" to "3") else json("""{"id":"me"}""") }
        api.me()
        assertEquals(listOf(3000L), time.sleeps)
        val (quota, http) = api { json("""{"error":{"status":429,"reason":"QUOTA_EXCEEDED"}}""", 429, "retry-after" to "1") }
        assertEquals(SpotifyException.Kind.QUOTA, assertFailsWith<SpotifyException> { quota.me() }.kind)
        assertEquals(1, http.count("/me"))
        val (denied, _) = api { json("", 403) }
        assertTrue("User Management" in assertFailsWith<SpotifyException> { denied.me() }.message!!)
    }

    @Test fun findUriIsStrict() = runBlocking {
        val (api, http) = api {
            if ("isrc:" in it.url) json("""{"tracks":{"items":[]}}""")
            else json("""{"tracks":{"items":[${sp("1", "Song", "Cover Band")},${sp("2", "Song - Remastered 2011", "X")}]}}""")
        }
        assertEquals("spotify:track:2", api.findUri(Track("deezer:1", "Song", "X", isrc = "USABC1234567")))
        assertNull(api.findUri(Track("deezer:1", "Other", "X")))
        assertTrue("artist:\"X\"" in http.calls.last().url)
    }

    @Test fun savesInChunksWithQueryParameter() = runBlocking {
        val (api, http) = api { json("") }
        api.save(List(41) { "spotify:track:$it" })
        val puts = http.calls.filter { it.method == "PUT" }
        assertEquals(2, puts.size)
        assertTrue(puts[0].url.startsWith("https://api.spotify.com/v1/me/library?uris=spotify:track:0,spotify:track:1,"))
    }

    private fun library(override: (Call) -> HttpResponse?) = api { c ->
        override(c) ?: when {
            c.url.endsWith("/v1/me") -> json("""{"id":"me","display_name":"Max"}""")
            "/me/top/tracks" in c.url && "short" in c.url -> json("""{"items":[${sp("1")},${sp("2")}]}""")
            "/me/top/artists" in c.url && "short" in c.url -> json("""{"items":[{"id":"a1","name":"A1","genres":["Hip-Hop"]}]}""")
            "recently-played" in c.url -> json("""{"items":[{"played_at":"2026-12-30T21:15:00.000Z","track":${sp("3")}}]}""")
            "/me/following" in c.url -> json("""{"artists":{"items":[{"id":"f","name":"Followed"}],"next":null}}""")
            "/me/tracks" in c.url && "offset" !in c.url -> json("""{"items":[{"added_at":"2026-01-01T00:00:00Z","track":${sp("4")}}],"next":"https://api.spotify.com/v1/me/tracks?offset=50"}""")
            "/me/tracks" in c.url -> json("""{"items":[{"added_at":"2025-01-01T00:00:00Z","track":${sp("5")}}],"next":"https://evil.example/x"}""")
            "/me/albums" in c.url -> json("""{"items":[{"added_at":"2026-01-01T00:00:00Z","album":{"id":"al","name":"Al","images":[],"tracks":{"items":[{"id":"6","name":"T6","artists":[{"name":"Z"}]},{"id":"7","name":"T7","artists":[{"name":"Z"}]}]}}}]}""")
            "/me/playlists" in c.url -> json("""{"items":[{"id":"foreign","owner":{"id":"x"}},{"id":"locked","owner":{"id":"x"}},{"id":"own","owner":{"id":"me"}}]}""")
            "/playlists/own/items" in c.url -> json("""{"items":[{"added_at":"2026-01-01T00:00:00Z","item":${sp("8")}},{"item":{"id":"e","type":"episode","name":"Podcast","artists":[{"name":"p"}]}},{"item":null}]}""")
            "/playlists/foreign/items" in c.url -> json("""{"items":[{"added_at":"1970-01-01T00:00:00Z","track":${sp("9")}},{"track":${sp("8")}}]}""")
            "/playlists/locked" in c.url -> json("", 403)
            else -> json("""{"items":[]}""")
        }
    }

    @Test fun importsAllSections() = runBlocking {
        val (api, http) = library { null }
        val r = SpotifyImporter(api, time.clock, ZoneOffset.UTC).import {}
        fun of(o: Origin) = r.feedback.filter { it.origin == o }
        assertEquals("Max", r.displayName)
        assertEquals(listOf(1.5, 1.482), of(Origin.SPOTIFY_TOP).map { it.strength })
        assertEquals(mapOf("hip hop" to 1.0), of(Origin.SPOTIFY_TOP)[0].features.tags)
        assertEquals(21, of(Origin.SPOTIFY_RECENT).single().hour)
        assertEquals(listOf("S4", "S5"), of(Origin.SPOTIFY_LIKED).map { it.track.title })
        assertEquals(listOf(0.5 to "Al", 0.5 to "Al"), of(Origin.SPOTIFY_ALBUM).map { it.strength to it.track.album })
        assertEquals(listOf("S8" to 0.4, "S9" to 0.25), of(Origin.SPOTIFY_PLAYLIST).map { it.track.title to it.strength })
        assertEquals(time.now, of(Origin.SPOTIFY_PLAYLIST)[1].atMs)
        assertEquals(listOf("A1", "Followed"), r.seeds.artists.map { it.name })
        assertEquals("mid", of(Origin.SPOTIFY_LIKED)[0].track.coverUrl)
        assertEquals(listOf("Nicht lesbare Playlists: 1"), r.warnings)
        assertEquals(0, http.count("evil.example"))
    }

    @Test fun oneFailingSectionKeepsTheRest() = runBlocking {
        val (api, _) = library { if ("/me/albums" in it.url || "offset=50" in it.url) json("", 400) else null }
        val r = SpotifyImporter(api, time.clock).import {}
        assertEquals(1, r.feedback.count { it.origin == Origin.SPOTIFY_LIKED })
        assertTrue(r.feedback.any { it.origin == Origin.SPOTIFY_PLAYLIST })
        assertEquals(3, r.warnings.size)
    }

    @Test fun quotaStopsButKeepsWhatWasLoaded() = runBlocking {
        val (api, http) = library { if ("/me/tracks" in it.url) json("QUOTA_EXCEEDED", 429) else null }
        val r = SpotifyImporter(api, time.clock).import {}
        assertEquals(3, r.feedback.size)
        assertEquals(0, http.count("/playlists"))
        val (dead, _) = api { json("", 403) }
        assertEquals(SpotifyException.Kind.FORBIDDEN, assertFailsWith<SpotifyException> { SpotifyImporter(dead, time.clock).import {} }.kind)
    }

    @Test fun capsPlaylistSongsAndSaysSo() = runBlocking {
        val (api, _) = library { null }
        val r = SpotifyImporter(api, time.clock, maxPlaylistSongs = 1, maxLiked = 1).import {}
        assertEquals("S8", r.feedback.single { it.origin == Origin.SPOTIFY_PLAYLIST }.track.title)
        assertTrue(r.warnings.any { "insgesamt" in it } && r.warnings.any { "Lieblingssongs" in it })
    }
}
