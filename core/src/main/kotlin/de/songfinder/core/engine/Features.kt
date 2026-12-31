package de.songfinder.core.engine

import de.songfinder.core.*
import kotlin.math.*

/** Sparse unit vector over tag ids. */
internal class TagVector(val ids: IntArray, val w: DoubleArray, val norm: Double) {
    val isEmpty get() = ids.isEmpty()
    /** Most telling tag, -1 without tags. */
    val main: Int = ids.indices.maxByOrNull { w[it] }?.let { ids[it] } ?: -1
    fun dot(o: TagVector): Double { var s = 0.0; for (i in ids.indices) for (j in o.ids.indices) if (ids[i] == o.ids[j]) s += w[i] * o.w[j]; return s }
    fun dot(dense: DoubleArray): Double { var s = 0.0; for (i in ids.indices) if (ids[i] < dense.size) s += w[i] * dense[ids[i]]; return s }
}

/** Tag ids with IDF weights. Tags seen only in candidates get ids in [overlay] so a fitted model stays immutable. */
internal class Vocabulary(itemTags: List<Map<String, Double>>) {
    val names = ArrayList<String>()
    private val ids = HashMap<String, Int>()
    private val idf: DoubleArray
    private val unseen: Double

    init {
        val df = ArrayList<Int>()
        for (tags in itemTags) for (t in tags.keys) {
            val id = ids.getOrPut(t) { names += t; df += 0; names.size - 1 }
            df[id]++
        }
        // The constants act as an imaginary corpus: with few songs every tag is about equally informative.
        fun idfOf(tag: String, n: Int) = ln(1 + (itemTags.size + 20.0) / (n + if (tag in genericTags) 12.0 else 3.0))
        idf = DoubleArray(names.size) { idfOf(names[it], df[it]) }
        unseen = idfOf("", 0)
    }

    val size get() = names.size
    fun id(tag: String): Int? = ids[tag]

    fun vector(tags: Map<String, Double>, overlay: MutableMap<String, Int>? = null): TagVector {
        val known = tags.entries.mapNotNull { (t, w) ->
            val id = ids[t] ?: overlay?.getOrPut(t) { size + overlay.size } ?: return@mapNotNull null
            id to w * (if (id < size) idf[id] else unseen)
        }
        val norm = sqrt(known.sumOf { it.second * it.second })
        return TagVector(IntArray(known.size) { known[it].first }, DoubleArray(known.size) { known[it].second / norm }, norm / unseen)
    }
}

internal fun cleanTags(f: TrackFeatures): Map<String, Double> {
    val out = LinkedHashMap<String, Double>()
    for ((t, w) in f.tags) if (w > 0) { val k = t.lowercase().trim(); if (k.isNotEmpty()) out[k] = max(out[k] ?: 0.0, min(w, 1.0)) }
    return if (out.size <= 10) out else out.entries.sortedByDescending { it.value }.take(10).associate { it.toPair() }
}

internal const val BPM = 0
internal val AUDIO_NAMES = listOf("Tempo", "Energie", "Helligkeit", "Tanzbarkeit", "Akustik", "Dynamik", "Bass")

/** Raw values, NaN = not measured; null when nothing was measured. */
internal fun audioVector(a: AudioFeatures): DoubleArray? {
    val v = listOf(a.bpm?.takeIf { it > 0 }, a.energy, a.brightness, a.danceability, a.acousticness, a.dynamics, a.bass)
    return if (v.all { it == null }) null else DoubleArray(v.size) { v[it] ?: Double.NaN }
}

/** Position on a 0..1 axis; for tempo the circle on which 70 and 140 bpm are the same point. */
private fun axis(dim: Int, v: Double) = if (dim == BPM) (log2(v) + 10) % 1.0 else v.coerceIn(0.0, 1.0)

/**
 * What the listener's measured songs say about sound. Per dimension a smoothed log-odds curve of liked vs rejected songs,
 * which also tells how much the dimension matters when two songs are compared.
 */
internal class AudioTaste(audio: List<DoubleArray?>, mass: DoubleArray, private val odds: Odds) {
    private val dims = AUDIO_NAMES.size
    private val scale = DoubleArray(dims)
    private val centre = DoubleArray(dims)
    private val curve = Array(dims) { DoubleArray(BINS) }
    private val relevance = DoubleArray(dims)

    init {
        for (d in 0 until dims) {
            val pos = DoubleArray(BINS); val neg = DoubleArray(BINS)
            var n = 0; var sum = 0.0; var sq = 0.0
            for (i in audio.indices) {
                val v = audio[i]?.get(d) ?: continue
                if (v.isNaN()) continue
                val x = axis(d, v)
                n++; sum += x; sq += x * x
                val b = min(BINS - 1, (x * BINS).toInt())
                if (mass[i] > 0) pos[b] += mass[i] else neg[b] -= mass[i]
            }
            // The mean of a circle is meaningless; a tenth of an octave (100 vs 107 bpm) is a noticeable tempo step.
            scale[d] = if (d == BPM) 0.1 else sqrt((max(0.0, sq - sum * sum / max(n, 1)) + 8 * 0.04) / (n + 8)).coerceAtLeast(0.07)
            centre[d] = (sum + 8 * 0.5) / (n + 8)
            for (b in 0 until BINS) {
                var p = 0.0; var q = 0.0
                for (o in 0 until BINS) { val k = SMOOTH[if (d == BPM) min(abs(o - b), BINS - abs(o - b)) else abs(o - b)]; p += k * pos[o]; q += k * neg[o] }
                curve[d][b] = odds.log(p, q, 3.0)
            }
            val seen = (0 until BINS).sumOf { pos[it] + neg[it] }
            val mean = (0 until BINS).sumOf { (pos[it] + neg[it]) * curve[d][it] } / max(seen, 1e-9)
            val spread = sqrt((0 until BINS).sumOf { (pos[it] + neg[it]) * (curve[d][it] - mean).pow(2) } / max(seen, 1e-9))
            relevance[d] = 0.3 + min(2.0, spread * spread * 2)
        }
    }

    /**
     * Features whose product is large when two songs deviate from the usual sound in the same way: the deviation, its square
     * (for tastes in the middle), and the tempo as a point on the octave circle. Unmeasured values become "usual".
     */
    fun standardise(a: DoubleArray): DoubleArray {
        val out = DoubleArray(2 * dims)
        for (d in 0 until dims) {
            if (a[d].isNaN()) continue
            if (d == BPM) { out[0] = cos(2 * PI * axis(d, a[d])); out[1] = sin(2 * PI * axis(d, a[d])); continue }
            val z = ((axis(d, a[d]) - centre[d]) / scale[d]).coerceIn(-2.5, 2.5)
            out[2 * d] = z; out[2 * d + 1] = 0.4 * (z * z - 1)
        }
        return out
    }

    fun agreement(a: DoubleArray, b: DoubleArray): Double { var s = 0.0; for (i in a.indices) s += a[i] * b[i]; return s / dims }

    /** Scales values so that [similarity] is a plain weighted distance. Tempo in units of steps, wrapped per octave. */
    fun prepare(a: DoubleArray?) = a?.let { DoubleArray(dims) { d -> axis(d, it[d]) / scale[d] } }

    fun similarity(a: DoubleArray, b: DoubleArray): Double {
        var s = 0.0; var w = 0.0
        for (d in 0 until dims) {
            var diff = abs(a[d] - b[d])
            if (diff.isNaN()) continue
            if (d == BPM) diff = min(diff, 1 / scale[BPM] - diff)
            s += relevance[d] * min(9.0, diff * diff); w += relevance[d]
        }
        return if (w == 0.0) 0.5 else exp(-0.6 * s / w)
    }

    private companion object {
        const val BINS = 24
        val SMOOTH = DoubleArray(BINS) { exp(-0.5 * (it / 2.0).pow(2)) }
    }
}

/**
 * Log-odds of like vs reject relative to the listener's own base rate, so zero means "tells nothing". The base is capped at
 * one half: good recommendations and imported libraries raise the like rate, which must not turn a liked tag into a bad one.
 */
internal class Odds(positive: Double, negative: Double) {
    private val base = min(0.5, (positive + 2) / (positive + negative + 4))
    private val baseLog = ln(base / (1 - base))
    fun log(p: Double, n: Double, prior: Double) = ln((p + prior * base) / (n + prior * (1 - base))) - baseLog
}
