package de.songfinder.core.catalog

import de.songfinder.core.Store
import de.songfinder.core.net.*
import kotlin.math.ln
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull

fun interface SimilarArtists {
    /** Names with weight 0..1, best first. [adventurous] 0 = close, 1 = far away. */
    suspend fun similarArtists(artistName: String, adventurous: Double): List<Pair<String, Double>>
}

/** Artists that real listeners play together, from ListenBrainz' open listening data. */
class ListenBrainz(
    private val http: Http, private val store: Store, private val musicBrainz: MusicBrainzTags, private val clock: Clock = Clock(),
) : SimilarArtists {
    @Serializable private data class Entry(val name: String, val weight: Double)

    private val limiter = RateLimiter(1, 1_000, clock)

    override suspend fun similarArtists(artistName: String, adventurous: Double): List<Pair<String, Double>> {
        val mbid = musicBrainz.mbid(artistName) ?: return emptyList()
        val mode = when { adventurous < 0.4 -> "easy"; adventurous < 0.75 -> "medium"; else -> "hard" }
        val cacheKey = "lb.similar.$mode.$mbid"
        store.get(cacheKey, 30 * DAY_MS, clock.now())
            ?.let { attemptParse { tolerantJson.decodeFromString<List<Entry>>(it) } }?.let { hit -> return hit.map { it.name to it.weight } }

        val url = "https://api.listenbrainz.org/1/lb-radio/artist/${enc(mbid)}?mode=$mode&max_similar_artists=30&max_recordings_per_artist=3&pop_begin=0&pop_end=100"
        val body = http.fetch("ListenBrainz", url, limiter, clock) { r, n ->
            when (r.code) {
                429 -> ((r.headers["x-ratelimit-reset-in"]?.toDoubleOrNull() ?: 2.0) * 1000).toLong().coerceIn(500, 30_000)
                in 500..599 -> backoff(n)
                else -> null
            }
        }
        val json = attemptParse { tolerantJson.parseToJsonElement(body) } ?: throw de.songfinder.core.CatalogException("ListenBrainz hat eine unlesbare Antwort geschickt.")
        val listens = LinkedHashMap<String, Double>()
        collect(json) { id, name, count ->
            if (id != mbid && nameKey(name) != nameKey(artistName)) listens[name] = maxOf(listens[name] ?: 0.0, count)
        }
        // The answer carries no similarity value and no guaranteed order: "mode" picks the similarity band, listens order it.
        val max = listens.values.maxOrNull() ?: 0.0
        val result = listens.map { (name, n) -> Entry(name, if (max > 0) ln(1 + n) / ln(1 + max) else 0.5) }.sortedByDescending { it.weight }
        if (result.isNotEmpty()) store.put(cacheKey, tolerantJson.encodeToString(result), clock.now())
        return result.map { it.name to it.weight }
    }

    // The outer structure is undocumented, so rows are accepted at any depth.
    private fun collect(e: JsonElement, row: (String, String, Double) -> Unit) {
        when (e) {
            is JsonArray -> e.forEach { collect(it, row) }
            is JsonObject -> {
                fun field(name: String) = e[name] as? JsonPrimitive
                val name = field("similar_artist_name")?.contentOrNull
                if (name.isNullOrBlank()) e.values.forEach { collect(it, row) }
                else row(field("similar_artist_mbid")?.contentOrNull.orEmpty(), name, field("total_listen_count")?.doubleOrNull?.coerceAtLeast(0.0) ?: 0.0)
            }
            else -> Unit
        }
    }
}
