package de.songfinder.core

import de.songfinder.core.engine.RankRequest
import de.songfinder.core.engine.TasteModel
import java.util.Calendar
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull

/** Collects candidates from the catalogue and lets the taste model rank them in two passes. */
class Recommender(
    private val catalog: Catalog,
    private val store: Store,
    private val now: () -> Long = System::currentTimeMillis,
    /** How long slow lookups (tags at 1 request/s, clip analysis) may improve a batch. */
    private val featureBudgetMs: Long = 4_000,
    /** Lookups that miss the budget finish here and are cached for the next batch. */
    private val background: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) {
    suspend fun recommend(
        model: TasteModel, limit: Int, exploration: Double, discovery: Boolean, exclude: Set<String> = emptySet(),
    ): List<Recommendation> {
        val time = now()
        val effective = if (discovery) maxOf(exploration, 0.65) else exploration
        val hidden = store.shown().keys + exclude
        val pool = collect(model, effective, discovery, Random(time)).filter { it.track.key !in hidden }
        val request = RankRequest(
            pool, limit = maxOf(limit * 2, 24), exploration = effective, nowMs = time, hour = hourOf(time), exclude = hidden,
        )
        // Pass 1 uses what is known for free, so the slow lookups are only spent on promising songs.
        val shortlist = model.rank(request).map { it.track.id }.toSet()
        val byId = pool.associateBy { it.track.id }
        val detailed = shortlist.mapNotNull(byId::get).withFeatures()
        return model.rank(request.copy(candidates = detailed, limit = limit))
    }

    private suspend fun List<Candidate>.withFeatures(): List<Candidate> {
        val found = java.util.concurrent.ConcurrentHashMap<String, TrackFeatures>()
        val lookups = map { c -> background.async { attempt { catalog.features(c.track) }?.let { found[c.track.id] = it } } }
        withTimeoutOrNull(featureBudgetMs) { lookups.awaitAll() }
        return map { c ->
            val f = found[c.track.id] ?: return@map c
            c.copy(features = f.copy(tags = f.tags.ifEmpty { c.features.tags }))
        }
    }

    private suspend fun collect(model: TasteModel, exploration: Double, discovery: Boolean, random: Random): List<Candidate> = coroutineScope {
        val errors = java.util.concurrent.atomic.AtomicReference<CatalogException>()
        suspend fun <T> tryGet(block: suspend () -> List<T>): List<T> =
            try { block() } catch (e: CatalogException) { errors.set(e); emptyList() }

        // Rotate through the seeds, otherwise every batch would start from the same favourites.
        val seeds = model.seedArtists(24).let { all -> (all.take(2) + all.drop(2).shuffled(random)).take(if (discovery) 5 else 6) }
        val jobs = buildList {
            seeds.forEach { (artist, _) ->
                if (!discovery) add(async {
                    tryGet { catalog.artistRadio(artist) }.map { Candidate(it, TrackFeatures(), Strategy.SIMILAR_SONG, 0.5, artist.name) }
                })
                add(async {
                    val related = tryGet { catalog.relatedArtists(artist) }
                    // The far end of the list is less obvious but still shares listeners.
                    val near = related.take(6).shuffled(random).take(if (discovery) 1 else 3)
                    val far = related.drop(6).shuffled(random).take(if (discovery) 4 else 1 + (exploration * 2).toInt())
                    (near + far).map { other ->
                        async {
                            val closeness = 1.0 - related.indexOf(other).toDouble() / related.size
                            val strategy = if (other in far) Strategy.COLLABORATIVE else Strategy.SIMILAR_ARTIST
                            tryGet { catalog.topTracks(other) }.shuffled(random).take(4)
                                .map { Candidate(it, TrackFeatures(), strategy, closeness, artist.name) }
                        }
                    }.awaitAll().flatten()
                })
            }
            fun tagJob(tag: String, strategy: Strategy, seed: String = tag) = async {
                tryGet { catalog.tracksForTag(tag) }.map { Candidate(it, TrackFeatures(mapOf(tag to 1.0)), strategy, 0.0, seed) }
            }
            model.seedTags(8).shuffled(random).take(if (discovery) 1 else 2).forEach { (tag, _) -> add(tagJob(tag, Strategy.GENRE)) }
            if (discovery || exploration > 0.3) {
                model.bridgeTags(4).shuffled(random).take(1).forEach { (a, b) -> add(tagJob(listOf(a, b).random(random), Strategy.BRIDGE, "$a und $b")) }
                model.frontierTags(8).shuffled(random).take(if (discovery) 2 else 1).forEach { add(tagJob(it, Strategy.EXPLORE)) }
            }
            // Nothing known yet: a spread of genres teaches the most.
            if (seeds.isEmpty()) GENRES.shuffled(random).take(5).forEach { add(tagJob(it, Strategy.EXPLORE)) }
        }
        val all = jobs.awaitAll().flatten()
        if (all.isEmpty()) errors.get()?.let { throw it }
        all.groupBy { it.track.key }.map { (_, same) ->
            same.maxBy { it.collaborative }.let { best -> best.copy(features = same.maxBy { it.features.tags.size }.features) }
        }
    }

    private suspend fun <T> attempt(block: suspend () -> T): T? =
        try { block() } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
}

fun hourOf(ms: Long): Int = Calendar.getInstance().apply { timeInMillis = ms }.get(Calendar.HOUR_OF_DAY)
