package de.songfinder.core.engine

import de.songfinder.core.*
import kotlin.math.*

private const val DAY = 86_400_000.0

/** All signals about one song, merged. Seeds from onboarding are items without a [track]. */
internal class Item(
    val track: Track?,
    val key: String,
    val tags: Map<String, Double>,
    val audio: DoubleArray?,
    /** Signed strength -1..1.3 before ageing. */
    val value: Double,
    /** [value] after long-term and short-term ageing. */
    val mass: Double,
    val fresh: Double,
    val reaction: Reaction?,
    val atMs: Long,
    val hour: Int?,
    /** Strategy when we recommended it ourselves. */
    val strategy: String?,
) {
    val artistKey = key.substringBefore('|')
    /** Weak hints such as skips never count as evidence in texts. */
    val liked get() = track != null && value >= 0.25
    val rejected get() = reaction == Reaction.DISLIKE
    lateinit var vector: TagVector
    var sound: DoubleArray? = null
    var cluster = -1
}

private fun value(r: Reaction) = when (r) {
    Reaction.LIKE, Reaction.SAVE -> 1.0
    Reaction.DISLIKE -> -1.0
    Reaction.SKIP -> -0.2
    Reaction.KNOWN -> 0.05
    Reaction.PLAY -> 0.2
    Reaction.REPLAY -> 0.5
}

private fun trust(o: Origin) = when (o) {
    Origin.APP, Origin.MANUAL -> 1.0
    Origin.SPOTIFY_TOP -> 0.7
    Origin.SPOTIFY_LIKED -> 0.6
    Origin.SPOTIFY_PLAYLIST, Origin.SPOTIFY_ALBUM, Origin.SPOTIFY_EXPORT -> 0.4
    Origin.SPOTIFY_RECENT -> 0.3
}

internal val Feedback.inApp get() = origin == Origin.APP || origin == Origin.MANUAL
internal val Feedback.verdict get() = inApp && (reaction == Reaction.LIKE || reaction == Reaction.SAVE || reaction == Reaction.DISLIKE)

private fun halfLife(ageMs: Long, days: Double) = 2.0.pow(-max(0L, ageMs) / DAY / days)
/** The floor keeps a library imported from years ago usable while nothing newer contradicts it. */
internal fun longDecay(ageMs: Long) = 0.12 + 0.88 * halfLife(ageMs, 180.0)

/** One item per song, oldest first. The latest in-app verdict beats everything else said about the song. */
internal fun mergeFeedback(feedback: List<Feedback>, keys: (Track) -> String, nowMs: Long): List<Item> {
    val groups = LinkedHashMap<String, MutableList<Feedback>>()
    for (f in feedback) groups.getOrPut(keys(f.track)) { ArrayList(1) } += f
    return groups.map { (key, all) ->
        val verdict = all.filter { it.verdict }.maxByOrNull { it.atMs }
        val used = if (verdict != null) listOf(verdict) else all
        val values = used.map { value(it.reaction) * trust(it.origin) * it.strength.coerceIn(0.0, 3.0) }
        fun total(decay: (Long) -> Double) = used.indices.sumOf { values[it] * decay(nowMs - used[it].atMs) }.coerceIn(-1.0, 1.3)
        val last = verdict ?: all.maxByOrNull { it.atMs }!!
        val own = all.lastOrNull { it.strategy.isNotBlank() || it.signals.isNotEmpty() }
        Item(
            last.track, key,
            all.maxByOrNull { it.features.tags.size }!!.let { cleanTags(it.features) },
            all.firstNotNullOfOrNull { audioVector(it.features.audio) },
            total { 1.0 }, total(::longDecay), total { halfLife(it, 14.0) },
            last.reaction, last.atMs, last.hour, own?.strategy,
        )
    }.sortedBy { it.atMs }
}

/** Counts for one property: aged masses for scoring, whole songs for texts. */
internal class Cell { var p = 0.0; var n = 0.0; var likes = 0; var rejects = 0 }

/** Human-readable audio ranges that can be combined with tags. */
internal enum class Range(val dim: Int, val low: Double, val high: Double, val text: String) {
    SLOW(BPM, 0.0, 95.0, "langsamem Tempo"),
    MEDIUM(BPM, 95.0, 135.0, "mittlerem Tempo"),
    FAST(BPM, 135.0, 999.0, "hohem Tempo"),
    CALM(1, 0.0, 0.38, "wenig Energie"),
    ENERGETIC(1, 0.62, 2.0, "viel Energie"),
    DARK(2, 0.0, 0.35, "dunklem Klang"),
    BRIGHT(2, 0.65, 2.0, "hellem Klang"),
    ELECTRIC(4, 0.0, 0.3, "elektronischem Klang"),
    ACOUSTIC(4, 0.65, 2.0, "akustischem Klang"),
    LIGHT_BASS(6, 0.0, 0.33, "wenig Bass"),
    HEAVY_BASS(6, 0.67, 2.0, "viel Bass");

    fun matches(a: DoubleArray) = a[dim] >= low && a[dim] < high
}

/** Like/reject statistics for tags, sound ranges and their combinations. */
internal class Properties(items: List<Item>, private val vocabulary: Vocabulary, private val odds: Odds) {
    private val tags = Array(vocabulary.size) { Cell() }
    val ranges = Array(Range.entries.size) { Cell() }
    private val pairs = HashMap<Int, Cell>()
    private val tagOdds: DoubleArray
    private val neighbours: Array<IntArray>

    init {
        for (it in items) {
            for (id in it.vector.ids) tags[id].add(it)
            if (it.track == null) continue
            val r = rangesOf(it.audio); for (x in r) ranges[x].add(it)
            forPairs(it.vector, r) { pairs.getOrPut(it) { Cell() } }.forEach { c -> c.add(it) }
        }
        neighbours = Array(vocabulary.size) { id -> genreNeighbours[vocabulary.names[id]].orEmpty().mapNotNull(vocabulary::id).toIntArray() }
        val raw = DoubleArray(vocabulary.size) { odds.log(tags[it].p, tags[it].n, PRIOR) }
        // A barely judged tag borrows from its musical neighbours, a well judged one speaks for itself.
        tagOdds = DoubleArray(vocabulary.size) { id ->
            raw[id] + around(neighbours[id], raw) * 2 / (2 + tags[id].p + tags[id].n)
        }
    }

    private fun Cell.add(i: Item) {
        if (i.mass > 0) p += i.mass else n -= i.mass
        if (i.liked) likes++ else if (i.rejected) rejects++
    }

    private fun rangesOf(a: DoubleArray?) = if (a == null) IntArray(0) else Range.entries.filter { it.matches(a) }.map { it.ordinal }.toIntArray()

    /** Pair keys: low part tag, high part other tag or (after the tags) a range. */
    private inline fun <T : Any> forPairs(v: TagVector, r: IntArray, f: (Int) -> T?): List<T> {
        val out = ArrayList<T>()
        val m = vocabulary.size; val ids = v.ids
        for (a in 0 until min(6, ids.size)) {
            if (ids[a] >= m) continue
            for (b in a + 1 until min(6, ids.size)) if (ids[b] < m) f(min(ids[a], ids[b]) + (m + 20) * max(ids[a], ids[b]))?.let(out::add)
            for (x in r) f(ids[a] + (m + 20) * (m + x))?.let(out::add)
        }
        return out
    }

    private fun around(ids: IntArray, values: DoubleArray) = if (ids.isEmpty()) 0.0 else 0.6 * ids.sumOf { values[it] } / ids.size

    fun tag(id: Int) = tags[id]
    /** Standard error of a tag's log-odds. */
    fun doubt(id: Int) = tags.getOrNull(id).let { sqrt(1 / (PRIOR + (it?.p ?: 0.0)) + 1 / (PRIOR + (it?.n ?: 0.0))) }
    fun oddsOf(id: Int) = tagOdds[id]
    fun oddsOf(name: String): Double = vocabulary.id(name)?.let { tagOdds[it] }
        ?: around(genreNeighbours[name].orEmpty().mapNotNull(vocabulary::id).toIntArray(), tagOdds)

    /** Null when nothing is known about any tag of the song. */
    fun logOdds(tags: Map<String, Double>, v: TagVector, audio: DoubleArray?): Double? {
        if (v.isEmpty) return null
        var s = 0.0; var w = 0.0
        tags.keys.forEachIndexed { i, t -> val x = v.w[i]; s += x * oddsOf(t); w += x }
        // A combination only adds what its parts do not explain already.
        val extra = forPairs(v, rangesOf(audio)) { pairs[it]?.takeIf { c -> c.likes + c.rejects >= 3 }?.let { c -> it to c } }
        val m = vocabulary.size + 20
        val residual = extra.sumOf { (k, c) ->
            val a = k % m; val b = k / m
            val parts = tagOdds[a] + if (b < vocabulary.size) tagOdds[b] else rangeOdds(b - vocabulary.size)
            odds.log(c.p, c.n, PRIOR) - parts / 2
        }
        return s / sqrt(w) + 0.7 * residual / (extra.size + 1)
    }

    private fun rangeOdds(r: Int) = odds.log(ranges[r].p, ranges[r].n, PRIOR)

    private class Found(val text: String, val z: Double, val cell: Cell)

    /** Only properties whose like rate clearly differs from the rest of the songs; shared ones therefore stay unblamed. */
    fun patterns(likes: Int, rejects: Int): List<Pattern> {
        fun z(c: Cell): Double {
            // Difference of two smoothed proportions: songs with the property vs all others.
            val n1 = c.likes + c.rejects; val n2 = likes + rejects - n1
            if (n1 < 3) return 0.0
            val base = (likes + 1.0) / (likes + rejects + 2)
            val p1 = (c.likes + 2 * base) / (n1 + 2); val p2 = (likes - c.likes + 2 * base) / (n2 + 2)
            val p = (likes + 1.0) / (likes + rejects + 2)
            return (p1 - p2) / sqrt(p * (1 - p) * (1.0 / (n1 + 2) + 1.0 / (n2 + 2)))
        }
        val m = vocabulary.size
        val single = tags.indices.map { Found("„${vocabulary.names[it]}“", z(tags[it]), tags[it]) } +
            Range.entries.map { Found(it.text, z(ranges[it.ordinal]), ranges[it.ordinal]) }
        val combined = pairs.entries.filter { it.value.likes + it.value.rejects >= 3 }.mapNotNull { (k, c) ->
            val a = single[k % (m + 20)]; val b = single[k / (m + 20)]; val zc = z(c)
            // Worth telling only when it is purer than either part.
            fun purity(x: Cell) = abs((x.likes + 1.0) / (x.likes + x.rejects + 2) - 0.5)
            if (purity(c) > max(purity(a.cell), purity(b.cell)) + 0.04) Found("${a.text} und ${b.text}", zc, c) else null
        }
        return (single + combined).filter { abs(it.z) >= 1.5 && if (it.z > 0) it.cell.likes >= 3 && it.cell.likes > it.cell.rejects else it.cell.rejects >= 3 && it.cell.rejects > it.cell.likes }
            .sortedWith(compareByDescending<Found> { abs(it.z) }.thenBy { it.text })
            .let { f -> f.filter { it.z > 0 }.take(6) + f.filter { it.z < 0 }.take(6) }
            .map {
                val n = it.cell.likes + it.cell.rejects
                if (it.z > 0) Pattern("Songs mit ${it.text} gefallen dir (${it.cell.likes} von $n)", true, n)
                else Pattern("Songs mit ${it.text} lehnst du meist ab (${it.cell.rejects} von $n)", false, n)
            }
    }

    private companion object { const val PRIOR = 1.5 }
}
