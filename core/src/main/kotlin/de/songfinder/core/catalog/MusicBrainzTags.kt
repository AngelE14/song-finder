package de.songfinder.core.catalog

import de.songfinder.core.GENRES
import de.songfinder.core.Store
import de.songfinder.core.net.*
import de.songfinder.core.normalizeName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.decodeFromString

interface TagSource {
    /** Tag to weight 0..1; empty when the artist is unknown. */
    suspend fun artistTags(artistName: String): Map<String, Double>
    /** Artist names, best match first. */
    suspend fun artistsForTag(tag: String, limit: Int = 40): List<String>
}

/** Names without any letter or digit ("!!!") all normalise to "", so those are compared literally. */
internal fun nameKey(name: String) = normalizeName(name).ifEmpty { name.trim().lowercase() }

private val SYNONYMS = mapOf(
    "rap" to "hip hop", "hip hop/rap" to "hip hop", "german hip hop" to "deutschrap", "german rap" to "deutschrap", "deutscher hip hop" to "deutschrap",
    "rnb" to "r&b", "r'n'b" to "r&b", "rhythm and blues" to "r&b", "contemporary r&b" to "r&b", "alternative r&b" to "r&b",
    "dnb" to "drum and bass", "drum n bass" to "drum and bass", "drum'n'bass" to "drum and bass", "electronica" to "electronic", "electro" to "electronic",
    "elektro" to "electronic", "electronic music" to "electronic", "lofi hip hop" to "lo-fi", "korean pop" to "k-pop", "alternative" to "alternative rock",
    "alt rock" to "alternative rock", "punk rock" to "punk", "heavy metal" to "metal", "classical music" to "classical", "klassik" to "classical",
    "modern classical" to "neoclassical", "contemporary classical" to "neoclassical", "melodic house and techno" to "melodic techno",
    "nu soul" to "neo soul", "latin music" to "latin", "ambient music" to "ambient",
)

internal fun squash(s: String) = s.lowercase().replace("&", "and").filter(Char::isLetterOrDigit)
private val VOCABULARY = GENRES.associateBy(::squash) + SYNONYMS.mapKeys { squash(it.key) }

private val NOISE = setOf(
    "seen live", "favorites", "favourites", "favorite", "favourite", "awesome", "love", "other", "misc", "unknown", "artist", "band", "group", "producer",
    "composer", "dj", "music", "special purpose artist", "special purpose", "fixme", "male", "female", "english", "person", "all", "good", "wishlist",
    "american", "usa", "us", "united states", "uk", "british", "united kingdom", "england", "scottish", "scotland", "welsh", "irish", "ireland",
    "german", "germany", "deutsch", "deutschland", "berlin", "hamburg", "french", "france", "paris", "italian", "italy", "spanish", "spain", "swedish",
    "sweden", "norwegian", "norway", "danish", "denmark", "finnish", "finland", "icelandic", "iceland", "dutch", "netherlands", "belgian", "belgium",
    "swiss", "switzerland", "austrian", "austria", "polish", "poland", "russian", "russia", "turkish", "turkey", "greek", "greece", "ukrainian", "ukraine",
    "canadian", "canada", "australian", "australia", "new zealand", "japanese", "japan", "korean", "south korea", "korea", "chinese", "china", "indian",
    "india", "brazilian", "brazil", "mexican", "mexico", "colombian", "colombia", "argentina", "argentinian", "puerto rico", "puerto rican", "jamaican",
    "jamaica", "nigerian", "nigeria", "south african", "south africa", "european", "europe", "africa", "african", "asia", "london", "manchester", "bristol",
    "new york", "nyc", "brooklyn", "los angeles", "california", "chicago", "detroit", "seattle", "atlanta", "texas", "portuguese", "portugal",
)
private val YEARS = Regex("""\d+(s|er|th century)?|\d{4}\s*[-–]\s*\d{4}""")

/** Tag in the app's vocabulary, or null for places, years and noise. */
fun canonicalTag(raw: String): String? {
    val tag = raw.lowercase().trim().replace(Regex("\\s+"), " ")
    VOCABULARY[squash(tag)]?.let { return it }
    return tag.takeIf { it.length in 2..30 && it !in NOISE && !YEARS.matches(it) && it.any(Char::isLetter) && "http" !in it }
}

/** Genre knowledge from MusicBrainz, maintained by its community. */
class MusicBrainzTags(private val http: Http, private val store: Store, private val clock: Clock = Clock()) : TagSource {
    @Serializable private data class MbTag(val count: Int = 0, val name: String = "")
    @Serializable private data class MbAlias(val name: String = "")
    @Serializable private data class MbArtist(
        val id: String = "", val name: String = "", val score: Int = 0, val tags: List<MbTag> = emptyList(), val aliases: List<MbAlias> = emptyList(),
    )
    @Serializable private data class Known(val mbid: String = "", val tags: Map<String, Double> = emptyMap())

    // A little over one second: MusicBrainz blocks clients that exceed 1 request/s.
    private val limiter = RateLimiter(1, 1_100, clock)

    override suspend fun artistTags(artistName: String) = known(artistName).tags

    /** MusicBrainz id, or null when no artist has exactly this name. */
    suspend fun mbid(artistName: String): String? = known(artistName).mbid.ifEmpty { null }

    private suspend fun known(name: String): Known {
        val key = nameKey(name)
        if (key.isEmpty()) return Known()
        val cacheKey = "mb.artist.$key"
        cached(cacheKey, 180)?.let { hit ->
            attemptParse { tolerantJson.decodeFromString<Known>(hit) }
                // New artists get added, so "unknown" is asked again sooner.
                ?.takeIf { it.mbid.isNotEmpty() || cached(cacheKey, 14) != null }?.let { return it }
        }
        val best = search("artist:${quote(name)}", 5)
            .filter { a -> nameKey(a.name) == key || a.aliases.any { nameKey(it.name) == key } }
            .maxWithOrNull(compareBy({ nameKey(it.name) == key }, { it.score }, { a -> a.tags.sumOf { it.count } }))
        val known = if (best == null) Known() else Known(best.id, weights(best.tags))
        store.put(cacheKey, tolerantJson.encodeToString(known), clock.now())
        return known
    }

    override suspend fun artistsForTag(tag: String, limit: Int): List<String> {
        val wanted = canonicalTag(tag) ?: return emptyList()
        val cacheKey = "mb.tag.$wanted"
        val names = cached(cacheKey, 180)?.let { attemptParse { tolerantJson.decodeFromString<List<String>>(it) } } ?: run {
            val spellings = listOf(wanted) + SYNONYMS.filterValues { it == wanted }.keys.take(4)
            // The search score favours artists with few tags; the number of votes says more about how typical an artist is.
            search(spellings.joinToString(" OR ") { "tag:${quote(it)}" }, 100)
                .filter { it.name.isNotEmpty() && !it.name.startsWith("[") && it.name != "Various Artists" }
                .sortedByDescending { a -> a.tags.filter { canonicalTag(it.name) == wanted }.sumOf { it.count } }
                .map { it.name }.distinct()
                .also { if (it.isNotEmpty()) store.put(cacheKey, tolerantJson.encodeToString(it), clock.now()) }
        }
        return names.take(limit)
    }

    private fun weights(tags: List<MbTag>): Map<String, Double> {
        val counts = HashMap<String, Int>()
        tags.filter { it.count > 0 }.forEach { t -> canonicalTag(t.name)?.let { counts[it] = maxOf(counts[it] ?: 0, t.count) } }
        val max = counts.values.maxOrNull() ?: return emptyMap()
        return counts.entries.sortedByDescending { it.value }.take(15).associate { it.key to it.value.toDouble() / max }
    }

    private suspend fun search(query: String, limit: Int): List<MbArtist> {
        val body = http.fetch("MusicBrainz", "https://musicbrainz.org/ws/2/artist?query=${enc(query)}&fmt=json&limit=$limit", limiter, clock) { r, n ->
            if (r.code == 503 || r.code == 429) backoff(n + 1) else null
        }
        return parseObject("MusicBrainz", body)["artists"].listOf()
    }

    private fun cached(key: String, days: Int) = store.get(key, days * DAY_MS, clock.now())
}

/** Inside a quoted Lucene phrase only backslash and quote are special. */
internal fun quote(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
