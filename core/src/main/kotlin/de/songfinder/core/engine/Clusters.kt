package de.songfinder.core.engine

import kotlin.math.*

/** One of the listener's tastes. */
internal class Cluster(val centroid: DoubleArray, val items: List<Item>, audio: AudioTaste) {
    val mass = items.sumOf { it.mass }
    /** How close its own songs are to the centre; the yardstick for "fits". */
    private val typical = items.sumOf { it.mass * it.vector.dot(centroid) } / mass
    private val sounds = items.mapNotNull { it.sound }.takeLast(40)
    private val typicalSound: Double

    init {
        val s = sounds.takeLast(12)
        typicalSound = if (s.size < 4) 1.0 else s.indices.sumOf { i -> s.indices.sumOf { j -> if (i == j) 0.0 else audio.similarity(s[i], s[j]) } } / (s.size * (s.size - 1))
    }

    /** 0 = unrelated, 1 = like a typical member. */
    fun fit(v: TagVector, sound: DoubleArray?, audio: AudioTaste): Double {
        val tagFit = min(1.0, v.dot(centroid) / typical)
        if (sound == null || sounds.size < 4) return tagFit
        val soundFit = min(1.0, sounds.sumOf { audio.similarity(sound, it) } / sounds.size / typicalSound)
        return tagFit * (0.4 + 0.6 * soundFit)
    }

    private val hours = DoubleArray(24).also { h ->
        for (i in items) i.hour?.let { at -> for (x in 0..23) h[x] += i.mass * exp(-0.5 * (min(abs(x - at), 24 - abs(x - at)) / 2.0).pow(2)) }
    }
    private val hourMass = items.sumOf { if (it.hour == null) 0.0 else it.mass }

    /** Log-ratio of listening to this taste at [hour] compared with the listener's activity in general. */
    fun hourLift(hour: Int, all: List<Cluster>): Double {
        val total = all.sumOf { it.hourMass }
        if (hourMass < 3 || total == hourMass) return 0.0
        val expected = (all.sumOf { it.hours[hour] } + 1) / (total + 1)
        return ln((hours[hour] + 3 * expected) / (hourMass + 3) / expected)
    }

    fun topTags(vocabulary: Vocabulary) = centroid.indices.filter { centroid[it] > 0 }.sortedByDescending { centroid[it] }.map { vocabulary.names[it] }

    fun whenLabel(): String? {
        val h = items.mapNotNull { it.hour }
        if (h.size < 6) return null
        return listOf("morgens" to 5..10, "tagsüber" to 11..16, "abends" to 17..22, "nachts" to 23..28)
            .firstOrNull { (_, range) -> h.count { it in range || it + 24 in range } >= 0.6 * h.size }?.first
    }
}

/**
 * Weighted spherical k-means over the tag vectors of liked songs. New centres start at the tag that covers most of what
 * the existing ones miss, which makes the result deterministic. The number of tastes is where the gain gets small.
 */
internal fun cluster(positives: List<Item>, vocabulary: Vocabulary, audio: AudioTaste): List<Cluster> {
    val items = positives.filter { !it.vector.isEmpty }
    if (items.isEmpty()) return emptyList()
    val size = vocabulary.size
    val total = items.sumOf { it.mass }
    val seeds = ArrayList<DoubleArray>()
    var best = IntArray(items.size); var bestCost = Double.MAX_VALUE; var bestCentres = emptyList<DoubleArray>()
    var single = 0.0

    fun mean(select: (Int) -> Double): DoubleArray {
        val c = DoubleArray(size)
        for (i in items.indices) { val w = select(i); if (w > 0) items[i].vector.run { for (j in ids.indices) c[ids[j]] += w * this.w[j] } }
        val norm = sqrt(c.sumOf { it * it }); if (norm > 0) for (j in c.indices) c[j] /= norm
        return c
    }

    var covered = DoubleArray(items.size)
    for (k in 1..min(7, items.size)) {
        val missed = DoubleArray(size)
        for (i in items.indices) items[i].vector.run { for (j in ids.indices) missed[ids[j]] += items[i].mass * (1 - covered[i]) * w[j] }
        val tag = missed.indices.maxByOrNull { missed[it] }!!
        seeds += mean { i -> items[i].vector.run { val p = ids.indexOf(tag); if (p < 0) 0.0 else items[i].mass * w[p] * (1.001 - covered[i]) } }
        var centres: List<DoubleArray> = seeds.toList()
        var assigned = IntArray(items.size)
        for (round in 0 until 8) {
            val next = IntArray(items.size) { i -> centres.indices.maxByOrNull { items[i].vector.dot(centres[it]) }!! }
            val done = round > 0 && next.contentEquals(assigned)
            assigned = next
            if (done) break
            centres = centres.indices.map { c -> mean { if (assigned[it] == c) items[it].mass else 0.0 } }
        }
        covered = DoubleArray(items.size) { items[it].vector.dot(centres[assigned[it]]) }
        val loss = items.indices.sumOf { items[it].mass * (1 - covered[it]) } / total
        if (k == 1) single = max(loss, 1e-9)
        val smallest = centres.indices.minOf { c -> items.indices.sumOf { if (assigned[it] == c) items[it].mass else 0.0 } }
        val cost = loss / single + 0.08 * k
        // Tight single tastes are not split just because the relative gain looks large.
        if (k == 1 || cost < bestCost && single > 0.2 && smallest >= max(0.5, 0.03 * total)) { best = assigned; bestCost = cost; bestCentres = centres }
    }
    return bestCentres.indices.map { c -> Cluster(bestCentres[c], items.filterIndexed { i, _ -> best[i] == c }, audio) }
        .sortedByDescending { it.mass }.onEachIndexed { i, c -> c.items.forEach { it.cluster = i } }
}
