package de.songfinder.core.engine

import de.songfinder.core.*
import kotlin.math.*
import kotlin.random.Random

const val DAY_MS = 86_400_000L
const val NOW = 1_790_000_000_000L
private val AUDIO_DIMS = 5 // energy, brightness, danceability, acousticness, bass

/** A song with its true sound; the app only sees [observed], which may be noisy or incomplete. */
class Song(val track: Track, val tags: Map<String, Double>, val genre: String, val sound: DoubleArray, val observed: TrackFeatures)

/** Songs by genre with audio that varies strongly inside each genre. Independent of any listener. */
class World(seed: Int, perArtist: Int = 5, artistsPerGenre: Int = 150) {
    val genres = listOf("pop", "indie pop", "hip hop", "trap", "deutschrap", "r&b", "house", "techno", "melodic techno",
        "drum and bass", "ambient", "trip hop", "rock", "indie rock", "metal", "jazz", "neoclassical", "folk")
    val moods = listOf("melancholic", "party", "chill", "female vocals", "instrumental", "german")
    val songs: List<Song>
    init {
        val r = Random(seed)
        songs = genres.flatMap { g ->
            val centre = DoubleArray(AUDIO_DIMS) { 0.3 + 0.4 * r.nextDouble() }
            val tempo = 80 + 70 * r.nextDouble()
            (0 until artistsPerGenre).flatMap { a ->
                val fame = r.nextDouble()
                val side = genreNeighbours.getValue(g).filter { it in genres }.randomOrNull(r)
                (0 until perArtist).map { n ->
                    val sound = DoubleArray(AUDIO_DIMS) { (centre[it] + 0.2 * gauss(r)).coerceIn(0.0, 1.0) }
                    val bpm = tempo * (1 + 0.12 * gauss(r)).coerceIn(0.6, 1.5)
                    val tags = buildMap {
                        put(g, 1.0)
                        if (side != null && r.nextDouble() < 0.5) put(side, 0.6)
                        moods.filter { r.nextDouble() < 0.2 }.forEach { put(it, 0.5) }
                    }
                    fun heard(d: Int) = (sound[d] + 0.05 * gauss(r)).coerceIn(0.0, 1.0)
                    val audio = if (r.nextDouble() < 0.25) AudioFeatures()
                        else AudioFeatures(bpm, heard(0), heard(1), heard(2), heard(3), null, heard(4))
                    val artist = "Artist $g $a"
                    Song(Track("sim:$g:$a:$n", "Song $n", artist, "id-$g-$a", popularity = (0.7 * fame + 0.3 * r.nextDouble())),
                        tags, g, sound, TrackFeatures(if (r.nextDouble() < 0.12) emptyMap() else tags, audio))
                }
            }
        }
    }
    val byId = songs.associateBy { it.track.id }
}

/** Two to four genre tastes, each only for a certain sound, plus one hated mood and one hated sound. */
class Listener(private val world: World, seed: Int, private val fixed: List<String>? = null, private val picky: Double = 9.0) {
    private val r = Random(seed)
    class Taste(val genre: String, val dim: Int, val sign: Int)
    val tastes = (fixed ?: world.genres.shuffled(r).take(2 + r.nextInt(3))).map { Taste(it, r.nextInt(AUDIO_DIMS), if (r.nextBoolean()) 1 else -1) }
    private val hatedMood = world.moods.random(r)
    private val hatedDim = r.nextInt(AUDIO_DIMS); private val hatedSign = if (r.nextBoolean()) 1 else -1
    private val artistTaste = world.songs.map { it.track.artist }.distinct().associateWith { 0.5 * gauss(r) }

    fun likes(s: Song): Double {
        val best = tastes.maxOf { t ->
            val match = s.tags[t.genre] ?: if (s.genre in genreNeighbours.getValue(t.genre)) 0.25 else 0.0
            2.6 * match + match * t.sign * picky * (s.sound[t.dim] - 0.5)
        }
        val worst = (if (hatedMood in s.tags) 1.8 else 0.0) + 3 * max(0.0, hatedSign * (s.sound[hatedDim] - 0.5))
        return sigmoid(-2.2 + best - worst + artistTaste.getValue(s.track.artist) + 0.8 * (s.track.popularity!! - 0.5))
    }

    /** Mostly honest, but 8 % absent-minded skips, and lukewarm songs are often skipped instead of rejected. */
    fun react(s: Song, random: Random): Reaction {
        val p = likes(s)
        return when {
            random.nextDouble() < 0.08 -> Reaction.SKIP
            random.nextDouble() < p -> Reaction.LIKE
            random.nextDouble() < 0.6 -> Reaction.DISLIKE
            else -> Reaction.SKIP
        }
    }
}

class Request(val pool: List<Candidate>, val history: List<Feedback>, val seeds: SeedPreferences, val nowMs: Long, val seed: Int)
fun interface Policy { fun choose(q: Request): List<Recommendation> }

private fun List<Candidate>.plain(by: (Candidate) -> Double) = sortedByDescending(by).take(10)
    .map { Recommendation(it.track, it.features, 0.5, emptyMap(), it.strategy, "") }

/** Same limits as the engine (one song per artist, at most 6 of 10 from one genre), to separate learning from variety. */
fun varied(policy: Policy) = Policy { q ->
    val artists = HashSet<String>(); val genres = HashMap<String, Int>(); val out = ArrayList<Recommendation>()
    val left = q.pool.toMutableList()
    while (out.size < 10) {
        for (r in policy.choose(Request(left, q.history, q.seeds, q.nowMs, q.seed))) {
            left.removeAll { it.track.id == r.track.id }
            val g = r.features.tags.maxByOrNull { it.value }?.key ?: ""
            if (out.size < 10 && (genres[g] ?: 0) < 6 && artists.add(r.track.artist)) { out += r; genres.merge(g, 1, Int::plus) }
        }
    }
    out
}

val randomPolicy = Policy { q -> q.pool.shuffled(Random(q.seed)).plain { 0.0 } }
val popularPolicy = Policy { q -> q.pool.plain { it.track.popularity ?: 0.0 } }

/** Counts liked genres and artists; with [net] rejections are subtracted, which makes it a tougher opponent. */
fun lookupPolicy(net: Boolean) = Policy { q ->
    val genre = HashMap<String, Double>(); val artist = HashMap<String, Double>()
    q.seeds.genres.forEach { genre.merge(it, 1.0, Double::plus) }
    for (f in q.history) {
        val v = when (f.reaction) { Reaction.LIKE -> 1.0; Reaction.DISLIKE -> if (net) -1.0 else 0.0; else -> 0.0 }
        f.features.tags.maxByOrNull { it.value }?.let { genre.merge(it.key, v, Double::plus) }
        artist.merge(f.track.artist, v, Double::plus)
    }
    val top = genre.values.maxOrNull()?.takeIf { it > 0 } ?: 1.0
    q.pool.plain { c -> (c.features.tags.maxByOrNull { it.value }?.let { genre[it.key] } ?: 0.0) / top + 0.5 * (artist[c.track.artist] ?: 0.0) + 0.01 * c.track.popularity!! }
}

fun enginePolicy(engine: TasteEngine = HybridEngine(), exploration: Double = 0.35) = Policy { q ->
    engine.fit(q.history, q.seeds, q.nowMs).rank(RankRequest(q.pool, 10, exploration, q.nowMs, 20, seed = q.seed.toLong()))
}

class Run(val hitRates: List<Double>, val feedback: List<Feedback>, val calibration: List<Pair<Double, Boolean>>) {
    val total get() = hitRates.average()
    fun part(from: Int, to: Int) = hitRates.subList(from, to).average()
}

/** Online loop, two days per round: random fresh pool of 300, choose 10, react, learn. All policies face the same rules. */
fun simulate(world: World, listener: (Int) -> Listener, policy: Policy, seed: Int, rounds: Int = 20, seeds: SeedPreferences? = null, imported: List<Feedback> = emptyList()): Run {
    val poolRandom = Random(seed); val moodRandom = Random(seed + 1)
    val history = ArrayList(imported); val seen = HashSet<String>()
    imported.mapTo(seen) { it.track.id }
    val hits = ArrayList<Double>(); val calibration = ArrayList<Pair<Double, Boolean>>()
    val start = seeds ?: SeedPreferences(genres = listener(0).tastes.dropLast(1).map { it.genre })
    for (round in 0 until rounds) {
        val now = NOW + round * 2 * DAY_MS
        val pool = world.songs.shuffled(poolRandom).filter { it.track.id !in seen }.take(300)
        val chosen = policy.choose(Request(pool.map { candidate(it) }, history, start, now, seed * 1000 + round))
        val l = listener(round)
        hits += chosen.count { rec ->
            val s = world.byId.getValue(rec.track.id)
            seen += rec.track.id
            val reaction = l.react(s, moodRandom)
            history += Feedback(rec.track, rec.features, reaction, Origin.APP, now, hour = 20, signals = rec.signals, predicted = rec.score, strategy = rec.strategy.name)
            calibration += rec.score to (reaction == Reaction.LIKE)
            reaction == Reaction.LIKE
        } / 10.0
    }
    return Run(hits, history, calibration)
}

fun candidate(s: Song, strategy: Strategy = Strategy.GENRE) = Candidate(s.track, s.observed, strategy)
