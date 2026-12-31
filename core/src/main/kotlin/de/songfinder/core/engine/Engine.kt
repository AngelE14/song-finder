package de.songfinder.core.engine

import de.songfinder.core.*

/** Names of the scoring components stored in [Recommendation.signals]. Every value is 0..1, 0.5 = neutral. */
object SignalNames {
    const val PROFILE = "profile"          // best-matching taste cluster
    const val FAVORITES = "favorites"      // nearest liked songs minus nearest disliked songs
    const val ARTIST = "artist"
    const val GENRE = "genre"              // per-tag likes vs dislikes
    const val AUDIO = "audio"
    const val CURRENT = "current"          // last days/weeks
    const val COLLABORATIVE = "collaborative"
    const val NOVELTY = "novelty"
    const val REACTIONS = "reactions"      // reactions to similar recommendations of ours
    const val CONTEXT = "context"          // time of day
    val ALL = listOf(PROFILE, FAVORITES, ARTIST, GENRE, AUDIO, CURRENT, COLLABORATIVE, NOVELTY, REACTIONS, CONTEXT)
}

data class RankRequest(
    val candidates: List<Candidate>,
    val limit: Int = 20,
    /** 0 = safe, 1 = very adventurous. */
    val exploration: Double = 0.35,
    val nowMs: Long,
    val hour: Int,
    /** Track keys never to return (already shown). Rated and known songs are excluded by the model itself. */
    val exclude: Set<String> = emptySet(),
    val seed: Long = nowMs,
)

/** Immutable model of one listener, computed from the full feedback log. */
interface TasteModel {
    fun rank(request: RankRequest): List<Recommendation>
    fun profile(): ProfileSnapshot
    /** Best seeds for fetching candidates: artists with positive weight, best first, spread over all clusters. */
    fun seedArtists(limit: Int): List<Pair<Artist, Double>>
    fun seedTags(limit: Int): List<Pair<String, Double>>
    /** Pairs of tags from different clusters, for finding songs between two tastes. */
    fun bridgeTags(limit: Int): List<Pair<String, String>>
    /** Related but not yet explored tags, for the discovery mode. */
    fun frontierTags(limit: Int): List<String>
}

interface TasteEngine {
    /** Pure function: same input, same model. Must stay below ~300 ms on a phone for 5,000 entries. */
    fun fit(feedback: List<Feedback>, seeds: SeedPreferences, nowMs: Long): TasteModel
}
