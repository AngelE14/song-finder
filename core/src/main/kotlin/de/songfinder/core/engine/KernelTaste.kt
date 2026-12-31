package de.songfinder.core.engine

import kotlin.math.*

/**
 * Kernel regression (Gaussian process) of like = +1 / reject = -1 over the most telling songs of the history. Compared with
 * plain nearest neighbours it does not count ten near-identical songs ten times, it learns which way a sound preference
 * points inside each genre ("techno, but only dark"), and it knows how unsure it is.
 *
 * Similarity is a sum of parts: shared tags, same artist, and per sound dimension "same genre and same deviation from the
 * usual sound". How much each part matters for this listener is estimated from the data (type II maximum likelihood).
 */
internal class KernelTaste(items: List<Item>, private val audio: AudioTaste) {
    class Prediction(val style: Double, val sound: Double, val uncertainty: Double)

    private val basis = if (items.size <= SIZE) items else items.sortedByDescending { abs(it.mass) }.take(SIZE)
    private val n = basis.size
    private val sounds = Array(n) { basis[it].audio?.let(audio::standardise) }
    /** Importance of tags, artist, then each sound dimension. */
    private val importance = DoubleArray(2 + AUDIO_NAMES.size) { if (it == 0) 1.0 else if (it == 1) 0.2 else 1.0 / AUDIO_NAMES.size }
    private var chol = emptyArray<DoubleArray>()
    private var alpha = DoubleArray(0)

    init {
        val gate = Array(n) { i -> DoubleArray(i + 1) { j -> tags(basis[i], basis[j].vector) } }
        solve(gate)
        repeat(if (n < 20) 0 else 3) { reweigh(gate); solve(gate) }
    }

    private fun solve(gate: Array<DoubleArray>) {
        val a = Array(n) { i -> DoubleArray(i + 1) { j ->
            val g = gate[i][j]; val si = sounds[i]; val sj = sounds[j]
            var s = importance[0] * g + if (sameArtist(i, basis[j].artistKey)) importance[1] else 0.0
            if (si != null && sj != null) s += (GLOBAL + g) * agreement(si, sj)
            s
        } }
        // Weak or old signals are treated as noisy measurements instead of small likes.
        for (i in 0 until n) a[i][i] += NOISE / abs(basis[i].mass).coerceIn(0.02, 1.3)
        for (i in 0 until n) for (j in 0..i) {
            var s = a[i][j]; val ri = a[i]; val rj = a[j]
            for (k in 0 until j) s -= ri[k] * rj[k]
            ri[j] = if (i == j) sqrt(max(s, 1e-9)) else s / rj[j]
        }
        chol = a
        // Never above zero: a library of likes only says nothing good about songs unlike it.
        val mean = min(0.0, basis.sumOf { it.mass } / (basis.sumOf { abs(it.mass) } + 4))
        alpha = forward(DoubleArray(n) { sign(basis[it].mass) - mean })
        for (i in n - 1 downTo 0) { alpha[i] /= a[i][i]; for (k in 0 until i) alpha[k] -= a[i][k] * alpha[i] }
    }

    /** One EM-like step: a part that explains more than its share of the reactions gains importance, others fade. */
    private fun reweigh(gate: Array<DoubleArray>) {
        // Rows of the inverse Cholesky factor; their products give the inverse covariance.
        val inv = Array(n) { DoubleArray(it + 1) }
        for (i in 0 until n) {
            val row = inv[i]; val l = chol[i]
            for (k in 0 until i) { val f = l[k]; val rk = inv[k]; for (j in 0..k) row[j] -= f * rk[j] }
            for (j in 0 until i) row[j] /= l[i]
            row[i] = 1 / l[i]
        }
        val precision = Array(n) { DoubleArray(it + 1) }
        for (k in 0 until n) { val r = inv[k]; for (i in 0..k) { val f = r[i]; val p = precision[i]; for (j in 0..i) p[j] += f * r[j] } }

        val found = DoubleArray(importance.size); val expected = DoubleArray(importance.size)
        for (i in 0 until n) for (j in 0..i) {
            val twice = if (i == j) 1.0 else 2.0
            val f = twice * alpha[i] * alpha[j]; val e = twice * precision[i][j]; val g = gate[i][j]
            found[0] += f * g; expected[0] += e * g
            if (sameArtist(i, basis[j].artistKey)) { found[1] += f; expected[1] += e }
            val si = sounds[i]; val sj = sounds[j]
            if (si != null && sj != null) for (d in AUDIO_NAMES.indices) {
                val k = (GLOBAL + g) * (si[2 * d] * sj[2 * d] + si[2 * d + 1] * sj[2 * d + 1])
                found[2 + d] += f * k; expected[2 + d] += e * k
            }
        }
        // The constant is a prior that keeps the hand-set importance while there is little evidence.
        val a = 4.0
        for (c in importance.indices) importance[c] *= ((importance[c] * found[c] + a) / (importance[c] * expected[c] + a)).coerceIn(0.2, 5.0)
    }

    private fun forward(b: DoubleArray): DoubleArray {
        for (i in 0 until n) { val r = chol[i]; var s = b[i]; for (k in 0 until i) s -= r[k] * b[k]; b[i] = s / r[i] }
        return b
    }

    private fun tags(a: Item, v: TagVector) = a.vector.dot(v) * sqrt(a.vector.norm * v.norm)
    private fun sameArtist(i: Int, artist: String) = basis[i].artistKey == artist && basis[i].track != null
    private fun agreement(a: DoubleArray, b: DoubleArray): Double {
        var s = 0.0
        for (d in AUDIO_NAMES.indices) s += importance[2 + d] * (a[2 * d] * b[2 * d] + a[2 * d + 1] * b[2 * d + 1])
        return s
    }

    fun predict(v: TagVector, artist: String, raw: DoubleArray?): Prediction {
        val s = raw?.let(audio::standardise)
        val k = DoubleArray(n); var style = 0.0; var sound = 0.0
        for (i in 0 until n) {
            val g = tags(basis[i], v); val own = sounds[i]
            val a = importance[0] * g + if (sameArtist(i, artist)) importance[1] else 0.0
            val b = if (own == null || s == null) 0.0 else (GLOBAL + g) * agreement(own, s)
            style += alpha[i] * a; sound += alpha[i] * b; k[i] = a + b
        }
        val prior = importance[0] * v.norm + importance[1] + if (s == null) 0.0 else (GLOBAL + v.norm) * agreement(s, s)
        return Prediction(style, sound, (1 - forward(k).sumOf { it * it } / prior).coerceIn(0.0, 1.0))
    }

    private companion object { const val SIZE = 300; const val NOISE = 3.0; const val GLOBAL = 0.02 }
}
