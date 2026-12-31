package de.songfinder.core.engine

import kotlin.math.*
import kotlin.random.Random

internal fun sigmoid(x: Double) = 1 / (1 + exp(-x))
internal fun gauss(r: Random) = sqrt(-2 * ln(1 - r.nextDouble())) * cos(2 * PI * r.nextDouble())

/** One judged recommendation: signals centred to -1..1, bias first. */
internal class Example(val x: DoubleArray, val label: Double, val weight: Double)

/** Bayesian logistic regression. MAP by Newton steps, Laplace approximation for the uncertainty. */
internal class LogisticRanker(examples: List<Example>) {
    val mean = PRIOR_MEAN.copyOf()
    private val chol: Array<DoubleArray>

    init {
        var l = hessian(examples)
        for (step in 0 until 12) {
            val g = DoubleArray(DIM) { PRIOR_PRECISION[it] * (PRIOR_MEAN[it] - mean[it]) }
            for (e in examples) {
                val r = e.weight * (e.label - sigmoid(dot(mean, e.x)))
                for (i in 0 until DIM) g[i] += r * e.x[i]
            }
            val d = backward(l, forward(l, g))
            // A full Newton step can overshoot far from the optimum.
            val scale = min(1.0, 2 / (d.maxOf { abs(it) } + 1e-12))
            for (i in 0 until DIM) mean[i] += scale * d[i]
            l = hessian(examples)
            if (d.all { abs(it) < 1e-6 }) break
        }
        chol = l
    }

    /**
     * Like probability averaged over the weight uncertainty (MacKay's approximation). Damped, because the signals overlap and
     * their sum was about a fifth too sure of itself in simulation. Does not change the order.
     */
    fun probability(x: DoubleArray): Double {
        val variance = forward(chol, x).sumOf { it * it }
        return sigmoid(0.8 * dot(mean, x) / sqrt(1 + PI / 8 * variance))
    }

    /** Thompson sampling: one plausible weight vector; [spread] 0 returns the mean. */
    fun sample(random: Random, spread: Double): DoubleArray {
        val d = backward(chol, DoubleArray(DIM) { gauss(random) * spread })
        return DoubleArray(DIM) { mean[it] + d[it] }
    }

    /** Lower Cholesky factor of the posterior precision. */
    private fun hessian(examples: List<Example>): Array<DoubleArray> {
        val h = Array(DIM) { i -> DoubleArray(DIM).also { it[i] = PRIOR_PRECISION[i] } }
        for (e in examples) {
            val p = sigmoid(dot(mean, e.x)); val w = e.weight * p * (1 - p)
            for (i in 0 until DIM) { val wx = w * e.x[i]; for (j in 0..i) h[i][j] += wx * e.x[j] }
        }
        for (i in 0 until DIM) for (j in 0..i) {
            var s = h[i][j]
            for (k in 0 until j) s -= h[i][k] * h[j][k]
            h[i][j] = if (i == j) sqrt(s) else s / h[j][j]
        }
        return h
    }

    private fun forward(l: Array<DoubleArray>, b: DoubleArray) = b.copyOf().also {
        for (i in 0 until DIM) { for (k in 0 until i) it[i] -= l[i][k] * it[k]; it[i] /= l[i][i] }
    }
    private fun backward(l: Array<DoubleArray>, b: DoubleArray) = b.copyOf().also {
        for (i in DIM - 1 downTo 0) { for (k in i + 1 until DIM) it[i] -= l[k][i] * it[k]; it[i] /= l[i][i] }
    }

    companion object {
        /** Hand weights on the logit scale: how far a fully positive signal moves the prediction. */
        private val HAND = mapOf(
            SignalNames.PROFILE to 0.5, SignalNames.FAVORITES to 2.4, SignalNames.ARTIST to 0.55, SignalNames.GENRE to 0.5,
            SignalNames.AUDIO to 1.9, SignalNames.CURRENT to 0.25, SignalNames.COLLABORATIVE to 0.5, SignalNames.NOVELTY to 0.0,
            SignalNames.REACTIONS to 0.25, SignalNames.CONTEXT to 0.3,
        )
        private val PRIOR_MEAN = doubleArrayOf(-0.7) + SignalNames.ALL.map { HAND.getValue(it) }
        private val DIM = PRIOR_MEAN.size
        /** Worth about 20 to 30 judged songs per weight; the bias may move faster because the base rate is personal. */
        private val PRIOR_PRECISION = DoubleArray(DIM) { if (it == 0) 1.0 else 4.0 }

        fun dot(a: DoubleArray, b: DoubleArray): Double { var s = 0.0; for (i in a.indices) s += a[i] * b[i]; return s }
        fun inputs(signals: Map<String, Double>) = DoubleArray(DIM) {
            if (it == 0) 1.0 else 2 * ((signals[SignalNames.ALL[it - 1]] ?: 0.5).coerceIn(0.0, 1.0) - 0.5)
        }
    }
}
