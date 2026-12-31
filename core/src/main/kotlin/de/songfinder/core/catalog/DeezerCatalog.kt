package de.songfinder.core.catalog

import de.songfinder.core.*
import de.songfinder.core.net.*
import kotlin.random.Random
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.intOrNull

private const val BASE = "https://api.deezer.com"
private const val PREFIX = "deezer:"
/** Deezer error code for "no data". */
private const val NOT_FOUND = 800

/** Deezer's public API (no login) plus tags and similar artists from MusicBrainz/ListenBrainz. */
class DeezerCatalog(
    private val http: Http,
    private val store: Store,
    private val analyzer: AudioAnalyzer?,
    private val tagSource: TagSource,
    private val analysisEnabled: () -> Boolean = { true },
    private val similar: SimilarArtists? = null,
    private val adventurous: () -> Double = { 0.35 },
    private val clock: Clock = Clock(),
    private val random: Random = Random.Default,
) : Catalog {
    @Serializable private data class DzArtist(
        val id: Long, val name: String = "", @SerialName("picture_big") val pictureBig: String? = null,
        @SerialName("picture_medium") val pictureMedium: String? = null, @SerialName("nb_fan") val fans: Long? = null,
    ) {
        fun toArtist() = Artist("$PREFIX$id", name, pictureBig ?: pictureMedium.orEmpty(), fans)
    }
    @Serializable private data class DzList(val id: Long, val title: String = "")
    @Serializable private data class DzAlbum(
        val id: Long = 0, val title: String = "", @SerialName("cover_big") val coverBig: String? = null, @SerialName("cover_medium") val coverMedium: String? = null,
    )
    @Serializable private data class DzTrack(
        val id: Long, val title: String, val artist: DzArtist, val album: DzAlbum? = null, val preview: String? = null, val isrc: String? = null,
        val duration: Long? = null, val rank: Long? = null, val bpm: Double? = null, @SerialName("release_date") val releaseDate: String? = null,
    ) {
        fun toTrack() = Track(
            id = "$PREFIX$id", title = title, artist = artist.name, artistId = "$PREFIX${artist.id}",
            album = album?.title.orEmpty(), albumId = album?.id?.takeIf { it > 0 }?.let { "$PREFIX$it" }.orEmpty(),
            coverUrl = album?.let { it.coverBig ?: it.coverMedium }.orEmpty(), previewUrl = preview.orEmpty(), isrc = isrc.orEmpty(),
            durationMs = (duration ?: 0) * 1000, releaseYear = year(releaseDate), popularity = rank?.let { (it / 1_000_000.0).coerceIn(0.0, 1.0) },
        )
    }
    @Serializable private data class DzGenre(val name: String = "")
    @Serializable private data class Cached(val features: TrackFeatures, val complete: Boolean, val analyzed: Boolean)

    private val limiter = RateLimiter(40, 5_000, clock)

    override suspend fun searchTracks(query: String, limit: Int): List<Track> =
        if (query.isBlank()) emptyList() else tracks("/search?q=${enc(query.trim())}&limit=$limit").take(limit)

    override suspend fun searchArtists(query: String, limit: Int): List<Artist> =
        if (query.isBlank()) emptyList() else artists("/search/artist?q=${enc(query.trim())}&limit=$limit").take(limit)

    override suspend fun relatedArtists(artist: Artist, limit: Int): List<Artist> = coroutineScope {
        var failure: Exception? = null
        suspend fun <T> source(block: suspend () -> List<T>): List<T>? = try { block() } catch (e: CatalogException) { failure = e; null }
        val fromDeezer = async { source { artistId(artist)?.let { artists("/artist/$it/related?limit=$limit") }.orEmpty() } }
        // The listener data waits in MusicBrainz's one-per-second queue; past this Deezer's list has to do.
        val fromListeners = async { similar?.let { s -> withTimeoutOrNull(4_000) { source { s.similarArtists(artist.name, adventurous()) } } } }
        val deezer = fromDeezer.await()
        val listeners = fromListeners.await()
        failure?.let { if (deezer.isNullOrEmpty() && listeners.isNullOrEmpty()) throw it }

        // Reciprocal rank fusion: the two sources' scores aren't comparable, their ranks are.
        val score = LinkedHashMap<String, Double>()
        val names = HashMap<String, String>()
        fun vote(ranked: List<String>) = ranked.distinctBy(::nameKey).forEachIndexed { i, name ->
            score.merge(nameKey(name), 1.0 / (60 + i), Double::plus)
            names.putIfAbsent(nameKey(name), name)
        }
        vote(deezer.orEmpty().map { it.name })
        vote(listeners.orEmpty().map { it.first })
        score.remove(nameKey(artist.name))
        val known = deezer.orEmpty().associateBy { nameKey(it.name) }
        score.entries.sortedByDescending { it.value }.take(limit)
            .map { (key, _) -> async { known[key] ?: attempt { resolve(names.getValue(key)) } } }.awaitAll().filterNotNull().distinctBy { it.id }
    }

    override suspend fun topTracks(artist: Artist, limit: Int): List<Track> =
        artistId(artist)?.let { tracks("/artist/$it/top?limit=$limit").take(limit) }.orEmpty()

    override suspend fun artistRadio(artist: Artist, limit: Int): List<Track> =
        artistId(artist)?.let { tracks("/artist/$it/radio?limit=$limit").take(limit) }.orEmpty()

    /** Songs of typical artists for the tag; a random part of them, so repeated calls bring new songs. */
    override suspend fun tracksForTag(tag: String, limit: Int): List<Track> = coroutineScope {
        // MusicBrainz is often overloaded, then public Deezer playlists for the tag stand in.
        val tagged = try { withTimeoutOrNull(4_000) { tagSource.artistsForTag(tag, 40) } } catch (e: CatalogException) { null }
        if (tagged.isNullOrEmpty()) return@coroutineScope playlistTracks(tag, limit)
        val names = tagged.shuffled(random).take((limit / 2).coerceIn(4, 15))
        var failure: CatalogException? = null
        val perArtist = names.map { name ->
            async { try { resolve(name)?.let { topTracks(it, 6) } } catch (e: CatalogException) { failure = e; null } }
        }.awaitAll().filterNotNull()
        failure?.let { if (perArtist.isEmpty()) throw it }
        // One song per artist in turn, so no artist fills the front of the list.
        (0 until 6).flatMap { i -> perArtist.mapNotNull { it.getOrNull(i) } }.distinctBy { it.key }.take(limit)
    }

    private suspend fun playlistTracks(tag: String, limit: Int): List<Track> {
        val lists = api("/search/playlist?q=${enc(tag)}&limit=5")?.get("data").listOf<DzList>()
        // The search also returns mixed playlists (schlager under "deutschrap"), so the title has to name the tag.
        val list = lists.filter { squash(tag) in squash(it.title) }.randomOrNull(random) ?: return emptyList()
        return tracks("/playlist/${list.id}/tracks?limit=100").shuffled(random).distinctBy { it.artistId }.take(limit)
    }

    override suspend fun refresh(track: Track): Track {
        val fresh = lookup(track)?.toTrack() ?: throw CatalogException("\"${track.title}\" wurde bei Deezer nicht gefunden.")
        // Songs from imports keep their own id, so ratings and the UI still recognise them.
        return track.copy(
            previewUrl = fresh.previewUrl, coverUrl = fresh.coverUrl.ifEmpty { track.coverUrl }, isrc = track.isrc.ifEmpty { fresh.isrc },
            artistId = fresh.artistId, album = track.album.ifEmpty { fresh.album }, albumId = track.albumId.ifEmpty { fresh.albumId },
            durationMs = track.durationMs.takeIf { it > 0 } ?: fresh.durationMs, releaseYear = track.releaseYear ?: fresh.releaseYear,
            popularity = fresh.popularity ?: track.popularity,
        )
    }

    override suspend fun features(track: Track): TrackFeatures = coroutineScope {
        val key = "features.${track.key}"
        val analyze = analyzer != null && analysisEnabled()
        val old = store.get(key, 90 * DAY_MS, clock.now())?.let { attemptParse { tolerantJson.decodeFromString<Cached>(it) } }
        // Incomplete results are retried after a few hours, unanalysed ones as soon as analysis is switched on.
        if (old != null && (old.analyzed || !analyze) && (old.complete || store.get(key, 6 * 3_600_000L, clock.now()) != null)) return@coroutineScope old.features

        var complete = true
        suspend fun <T> part(block: suspend () -> T?): T? = try { block() } catch (e: CatalogException) { complete = false; null }

        val artistTags = async { part { tagSource.artistTags(track.artist) } }
        val song = part { lookup(track) }
        val tags = HashMap<String, Double>()
        fun tag(name: String, weight: Double) { tags.merge(name, weight, ::maxOf) }
        var date = song?.releaseDate
        song?.album?.id?.takeIf { it > 0 }?.let { id -> part { api("/album/$id") } }?.let { album ->
            (album["genres"] as? JsonObject)?.get("data").listOf<DzGenre>()
                .flatMap { it.name.split("/") }.mapNotNull(::canonicalTag).forEach { tag(it, 0.4) }
            date = date ?: (album["release_date"] as? JsonPrimitive)?.content
        }
        (year(date) ?: track.releaseYear)?.let { tag("${it / 10 * 10}s", 0.3) }
        val measured = song?.preview?.takeIf { analyze && it.isNotEmpty() }?.let { url ->
            attempt { analyzer?.analyze(url) }.also { if (it == null) complete = false }
        }
        artistTags.await()?.forEach { (name, weight) -> tag(name, weight.coerceIn(0.0, 1.0)) }

        val audio = (measured ?: AudioFeatures()).let { a -> song?.bpm?.takeIf { it > 0 }?.let { a.copy(bpm = it) } ?: a }
        val result = TrackFeatures(tags, audio)
        if (!complete && old?.complete == true) return@coroutineScope old.features
        store.put(key, tolerantJson.encodeToString(Cached(result, complete, analyze)), clock.now())
        result
    }

    /** The song on Deezer: by id, by ISRC, or by an exact artist and title match. */
    private suspend fun lookup(track: Track): DzTrack? {
        if (track.id.startsWith(PREFIX)) return track("/track/${enc(track.id.removePrefix(PREFIX))}")
        if (Regex("[A-Za-z0-9]{12}").matches(track.isrc)) track("/track/isrc:${track.isrc}")?.let { return it }
        val hit = api("/search?q=${enc("${track.artist} ${track.title}")}&limit=10")?.get("data").listOf<DzTrack>()
            .firstOrNull { it.toTrack().key == track.key } ?: return null
        // Search hits lack bpm and release date.
        return track("/track/${hit.id}") ?: hit
    }

    private suspend fun track(path: String) = api(path)?.let { attemptParse { tolerantJson.decodeFromJsonElement<DzTrack>(it) } }
    private suspend fun tracks(path: String) = api(path)?.get("data").listOf<DzTrack>().map { it.toTrack() }
    private suspend fun artists(path: String) = api(path)?.get("data").listOf<DzArtist>().filter { it.name.isNotEmpty() }.map { it.toArtist() }

    private suspend fun artistId(artist: Artist): String? =
        if (artist.id.startsWith(PREFIX)) artist.id.removePrefix(PREFIX) else resolve(artist.name)?.id?.removePrefix(PREFIX)

    /** Deezer artist with exactly this name. Only data is cached, never the picture itself. */
    private suspend fun resolve(name: String): Artist? {
        val key = nameKey(name).ifEmpty { return null }
        val cacheKey = "dz.artist.$key"
        store.get(cacheKey, 60 * DAY_MS, clock.now())?.let { hit ->
            if (hit.isNotEmpty()) attemptParse { tolerantJson.decodeFromString<Artist>(hit) }?.let { return it }
            else if (store.get(cacheKey, 7 * DAY_MS, clock.now()) != null) return null
        }
        // Namesakes exist; the one with the most fans is almost always meant.
        val found = searchArtists(name, 10).filter { nameKey(it.name) == key }.maxByOrNull { it.fans ?: 0 }
        store.put(cacheKey, found?.let { tolerantJson.encodeToString(it) }.orEmpty(), clock.now())
        return found
    }

    /** Null when Deezer has no such entry. Deezer reports errors with HTTP 200. */
    private suspend fun api(path: String): JsonObject? {
        fun errorCode(json: JsonObject?) = (json?.get("error") as? JsonObject)?.let { (it["code"] as? JsonPrimitive)?.intOrNull ?: -1 }
        // English genre names whatever the phone's language is.
        val body = http.fetch("Deezer", BASE + path, limiter, clock, mapOf("Accept-Language" to "en")) { r, n ->
            val quota = r.ok && "\"error\"" in r.body && errorCode(attemptParse { tolerantJson.parseToJsonElement(r.body) as? JsonObject }) == 4
            if (quota || r.code == 429 || r.code >= 500) backoff(n) else null
        }
        val json = parseObject("Deezer", body)
        return when (val code = errorCode(json)) {
            null -> json
            NOT_FOUND -> null
            else -> throw CatalogException("Deezer meldet Fehler $code.")
        }
    }
}

private fun year(date: String?) = date?.take(4)?.toIntOrNull()?.takeIf { it in 1900..2100 }
