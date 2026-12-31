package de.songfinder.core.spotify

import de.songfinder.core.*
import de.songfinder.core.catalog.canonicalTag
import de.songfinder.core.catalog.nameKey
import de.songfinder.core.net.*
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeParseException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

data class ImportResult(
    val feedback: List<Feedback>,
    /** Top and followed artists, best first, and their most frequent genres. */
    val seeds: SeedPreferences,
    /** German hints about skipped or shortened parts. */
    val warnings: List<String>,
    val displayName: String = "",
) {
    val summary: String get() = "${feedback.distinctBy { it.track.key }.size} Songs und ${seeds.artists.size} Künstler importiert"
}

/** Limits keep the import within Spotify's quota and the taste model fast. */
class SpotifyImporter(
    private val api: SpotifyApi, private val clock: Clock = Clock(), private val zone: ZoneId = ZoneId.systemDefault(),
    private val maxLiked: Int = 3000, private val maxAlbums: Int = 150, private val maxPlaylistSongs: Int = 2000, private val maxPerPlaylist: Int = 200,
) {
    suspend fun import(progress: (String) -> Unit): ImportResult {
        val now = clock.now()
        val feedback = mutableListOf<Feedback>()
        val warnings = mutableListOf<String>()
        val genres = HashMap<String, List<String>>()
        val artists = LinkedHashMap<String, Artist>()
        val artistScore = HashMap<String, Double>()
        var failure: SpotifyException? = null

        suspend fun section(name: String, block: suspend () -> Unit) {
            if (failure?.fatal == true) return
            progress("$name …")
            try { block() } catch (e: SpotifyException) {
                if (failure == null || e.fatal) failure = e
                warnings += "$name: ${e.message}"
            }
        }
        fun add(track: Track?, reaction: Reaction, origin: Origin, at: Long?, strength: Double, hour: Int? = null) {
            if (track != null) feedback += Feedback(track, reaction = reaction, origin = origin, atMs = at ?: now, strength = strength, hour = hour)
        }
        fun addArtist(a: SpArtist?, score: Double) {
            if (a == null || a.name.isEmpty()) return
            artists.putIfAbsent(nameKey(a.name), a.toArtist())
            artistScore.merge(nameKey(a.name), score, Double::plus)
            if (a.id != null && a.genres.isNotEmpty()) genres["spotify:${a.id}"] = a.genres.mapNotNull(::canonicalTag).distinct()
        }

        var userId = ""
        var displayName = ""
        section("Profil") { api.me().let { userId = it.first; displayName = it.second } }

        // Range, weight, and how long ago its typical listening happened.
        for ((range, base, daysAgo) in listOf(Triple("short_term", 1.5, 14), Triple("medium_term", 1.0, 90), Triple("long_term", 0.7, 270))) {
            val label = mapOf("short_term" to "letzte Wochen", "medium_term" to "letzte Monate", "long_term" to "letztes Jahr").getValue(range)
            fun strength(rank: Int) = base * (1 - 0.6 * rank / 50.0).coerceAtLeast(0.4)
            section("Top-Songs ($label)") {
                api.get("/me/top/tracks?time_range=$range&limit=50")["items"].listOf<SpTrack>().forEachIndexed { i, t ->
                    add(t.toTrack(), Reaction.PLAY, Origin.SPOTIFY_TOP, now - daysAgo * DAY_MS, strength(i))
                }
            }
            section("Top-Künstler ($label)") {
                api.get("/me/top/artists?time_range=$range&limit=50")["items"].listOf<SpArtist>().forEachIndexed { i, a -> addArtist(a, strength(i)) }
            }
        }
        section("Zuletzt gehört") {
            api.get("/me/player/recently-played?limit=50")["items"].listOf<JsonObject>().forEach { item ->
                val at = time(item.text("played_at"))
                add(item["track"].read<SpTrack>()?.toTrack(), Reaction.PLAY, Origin.SPOTIFY_RECENT, at, 0.5, at?.let { Instant.ofEpochMilli(it).atZone(zone).hour })
            }
        }
        section("Gefolgte Künstler") {
            var n = 0
            api.pages("/me/following?type=artist&limit=50") { addArtist(it.read<SpArtist>(), 0.6); ++n < 500 }
        }
        section("Lieblingssongs") {
            var n = 0
            api.pages("/me/tracks?limit=50") { item ->
                if (n == maxLiked) { warnings += "Lieblingssongs: nur die neuesten $maxLiked übernommen."; return@pages false }
                add(item["track"].read<SpTrack>()?.toTrack(), Reaction.LIKE, Origin.SPOTIFY_LIKED, time(item.text("added_at")), 1.0)
                if (++n % 50 == 0) progress("Lieblingssongs: $n Songs")
                true
            }
        }
        section("Alben") {
            var n = 0
            api.pages("/me/albums?limit=20") { item ->
                if (n++ == maxAlbums) { warnings += "Alben: nur die neuesten $maxAlbums übernommen."; return@pages false }
                val album = item["album"].read<SpAlbum>()
                val songs = (album?.tracks as? JsonObject)?.get("items").listOf<SpTrack>().mapNotNull { it.toTrack(album) }
                songs.forEach { add(it, Reaction.LIKE, Origin.SPOTIFY_ALBUM, time(item.text("added_at")), 1.0 / songs.size) }
                true
            }
        }
        section("Playlists") { importPlaylists(userId, progress, warnings, ::add) }

        failure?.let { if (feedback.isEmpty() && artists.isEmpty()) throw it }
        val tagged = if (genres.isEmpty()) feedback else feedback.map { f ->
            genres[f.track.artistId]?.let { g -> f.copy(features = TrackFeatures(tags = g.associateWith { 1.0 })) } ?: f
        }
        return ImportResult(
            tagged,
            SeedPreferences(
                artists.entries.sortedByDescending { artistScore[it.key] }.map { it.value },
                genres.values.flatten().groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.take(10).map { it.key },
            ),
            warnings.distinct(), displayName,
        )
    }

    private suspend fun importPlaylists(
        userId: String, progress: (String) -> Unit, warnings: MutableList<String>,
        add: (Track?, Reaction, Origin, Long?, Double, Int?) -> Unit,
    ) {
        val playlists = mutableListOf<JsonObject>()
        api.pages("/me/playlists?limit=50") { playlists += it; playlists.size < 500 }
        // Own playlists say more about taste and must not lose their place to followed ones.
        fun own(p: JsonObject) = userId.isNotEmpty() && (p["owner"] as? JsonObject)?.text("id") == userId
        val seen = HashSet<String>()
        var unreadable = 0
        var shortened = false
        for (playlist in playlists.sortedByDescending(::own)) {
            if (seen.size >= maxPlaylistSongs) { shortened = true; break }
            val id = playlist.text("id") ?: continue
            var n = 0
            try {
                api.pages("/playlists/${enc(id)}/items?limit=50") { item ->
                    if (n == maxPerPlaylist || seen.size >= maxPlaylistSongs) { shortened = true; return@pages false }
                    n++
                    // "track" was renamed "item"; reinstated or older answers may still use the old name.
                    val entry = item["item"] as? JsonObject ?: item["track"] as? JsonObject
                    val track = entry.read<SpTrack>()?.toTrack()?.takeIf { (item["is_local"] as? JsonPrimitive)?.booleanOrNull != true }
                    if (track != null && seen.add(track.key))
                        add(track, Reaction.LIKE, Origin.SPOTIFY_PLAYLIST, time(item.text("added_at")), if (own(playlist)) 0.4 else 0.25, null)
                    true
                }
            } catch (e: SpotifyException) {
                if (e.fatal || e.kind == SpotifyException.Kind.NETWORK) throw e
                unreadable++
            }
            progress("Playlists: ${seen.size} Songs")
        }
        if (shortened) warnings += "Playlists: höchstens $maxPerPlaylist Songs je Playlist und $maxPlaylistSongs insgesamt übernommen."
        if (unreadable > 0) warnings += "Nicht lesbare Playlists: $unreadable"
    }

    private fun time(iso: String?): Long? = try { iso?.let { Instant.parse(it).toEpochMilli() }?.takeIf { it > 0 } } catch (_: DateTimeParseException) { null }
}
