package de.songfinder.core

import kotlinx.serialization.Serializable

/** Platform-neutral song. [id] is "source:sourceId", e.g. "deezer:3135556" or "spotify:4uLU6h". */
@Serializable
data class Track(
    val id: String,
    val title: String,
    val artist: String,
    val artistId: String = "",
    val album: String = "",
    val albumId: String = "",
    val coverUrl: String = "",
    val previewUrl: String = "",
    val isrc: String = "",
    val durationMs: Long = 0,
    val releaseYear: Int? = null,
    /** 0..1, null = unknown. */
    val popularity: Double? = null,
    val spotifyUri: String = "",
) {
    /** Same song across sources and re-releases: normalised artist + title. */
    val key: String get() = songKey(artist, title)
}

fun normalizeName(s: String): String =
    java.text.Normalizer.normalize(s.lowercase(), java.text.Normalizer.Form.NFKD)
        .replace(Regex("\\p{M}+"), "").replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

private val versionSuffix = Regex("""\s*[\(\[](feat|ft|with|remaster|deluxe|bonus|explicit|radio edit|album version|single version)[^\)\]]*[\)\]]|\s+-\s+.*(remaster|radio edit|single version|album version).*$""", RegexOption.IGNORE_CASE)
fun songKey(artist: String, title: String): String =
    normalizeName(artist.split(",", " feat", " & ")[0]) + "|" + normalizeName(title.replace(versionSuffix, ""))

@Serializable
data class Artist(
    val id: String,
    val name: String,
    val imageUrl: String = "",
    val fans: Long? = null,
)

/** Measured from 30 s of audio. Every value is 0..1 except [bpm]. Null = not measured. */
@Serializable
data class AudioFeatures(
    val bpm: Double? = null,
    val energy: Double? = null,
    /** Spectral brightness: dark/warm = 0, bright = 1. */
    val brightness: Double? = null,
    /** Regularity and strength of the beat. */
    val danceability: Double? = null,
    /** 1 = acoustic/soft timbre (few high transients, low flatness). */
    val acousticness: Double? = null,
    /** Loudness variation. */
    val dynamics: Double? = null,
    /** Energy share below 150 Hz. */
    val bass: Double? = null,
)

/** Everything the engine knows about a song. Tags are lower-case genres/moods/instruments/languages, weight 0..1. */
@Serializable
data class TrackFeatures(
    val tags: Map<String, Double> = emptyMap(),
    val audio: AudioFeatures = AudioFeatures(),
)

@Serializable
enum class Reaction { LIKE, DISLIKE, SKIP, SAVE, KNOWN, PLAY, REPLAY }

/** Where a taste signal came from. Imports are signals too, but weaker than an explicit reaction. */
@Serializable
enum class Origin { APP, MANUAL, SPOTIFY_LIKED, SPOTIFY_PLAYLIST, SPOTIFY_ALBUM, SPOTIFY_TOP, SPOTIFY_RECENT, SPOTIFY_EXPORT }

@Serializable
data class Feedback(
    val track: Track,
    val features: TrackFeatures = TrackFeatures(),
    val reaction: Reaction,
    val origin: Origin,
    val atMs: Long,
    /** Extra multiplier for imports, e.g. derived from play count. */
    val strength: Double = 1.0,
    /** Local hour 0..23 when it happened, null for imports without a known time. */
    val hour: Int? = null,
    /** Component values at the time of recommending; lets the ranker learn. Empty when not recommended by us. */
    val signals: Map<String, Double> = emptyMap(),
    val predicted: Double? = null,
    /** "app-artist", "similar-song", "explore" ... see [Candidate.strategy]. */
    val strategy: String = "",
)

/** How a song got into the pool. */
@Serializable
enum class Strategy { SIMILAR_SONG, SIMILAR_ARTIST, COLLABORATIVE, GENRE, BRIDGE, EXPLORE }

data class Candidate(
    val track: Track,
    val features: TrackFeatures,
    val strategy: Strategy,
    /** 0..1 strength of the collaborative link that produced it (rank in "related artists"). */
    val collaborative: Double = 0.0,
    /** Human-readable seed, e.g. an artist name. */
    val seed: String = "",
)

data class Recommendation(
    val track: Track,
    val features: TrackFeatures,
    /** 0..1 predicted chance of a like. */
    val score: Double,
    /** Named components 0..1, see SignalNames. */
    val signals: Map<String, Double>,
    val strategy: Strategy,
    /** Short German explanation, e.g. "Passt zu Bonobo, Tycho". */
    val reason: String,
)

/** Artist and genre picks from onboarding. */
@Serializable
data class SeedPreferences(
    val artists: List<Artist> = emptyList(),
    val genres: List<String> = emptyList(),
)

data class TasteCluster(
    val label: String,
    val share: Double,
    val topTags: List<String>,
    val topArtists: List<String>,
    /** Typical hours, if a clear pattern exists, e.g. "abends". */
    val whenLabel: String? = null,
)

data class Pattern(val text: String, val positive: Boolean, val evidence: Int)

data class ProfileSnapshot(
    val likes: Int,
    val dislikes: Int,
    val genres: List<Pair<String, Double>>,
    val artists: List<Pair<String, Double>>,
    /** e.g. "Energie" to 0.7; only dimensions with enough data. */
    val audio: List<Pair<String, Double>>,
    val clusters: List<TasteCluster>,
    val patterns: List<Pattern>,
    /** Month label "2026-12" to genre shares, oldest first. */
    val evolution: List<Pair<String, Map<String, Double>>>,
    /** Weight of each signal the ranker has learned. */
    val weights: List<Pair<String, Double>>,
    /** Share of likes among like+dislike+skip in each block of 20 recommendations, oldest first. */
    val hitRate: List<Double>,
)
