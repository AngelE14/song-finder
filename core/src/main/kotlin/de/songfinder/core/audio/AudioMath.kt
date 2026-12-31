package de.songfinder.core.audio

import de.songfinder.core.AudioFeatures
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.log2
import kotlin.math.sin
import kotlin.math.sqrt

private const val SIZE = 1024
private const val HOP = 256

/**
 * Measures mono samples (-1..1), best at about 22 kHz. Under one second everything is null, silence has only an energy
 * of 0, and [AudioFeatures.bpm] is null without a clear pulse or under four seconds.
 */
// shortcut: the ranges mapped to 0..1 are estimates for mastered music, recalibrate them once real clips were measured.
fun measureAudio(samples: FloatArray, sampleRate: Int): AudioFeatures {
    if (sampleRate <= 0 || samples.size < sampleRate || samples.size < SIZE * 2) return AudioFeatures()
    val rms = sqrt(samples.sumOf { it.toDouble() * it } / samples.size)
    if (!rms.isFinite()) return AudioFeatures()
    if (rms < 0.001) return AudioFeatures(energy = 0.0)

    val frames = (samples.size - SIZE) / HOP + 1
    val fft = Fft(SIZE)
    val half = SIZE / 2
    val window = FloatArray(SIZE) { (0.5 - 0.5 * cos(2 * PI * it / SIZE)).toFloat() }
    val re = FloatArray(SIZE)
    val im = FloatArray(SIZE)
    var previous = FloatArray(half)
    var current = FloatArray(half)
    val onset = DoubleArray(frames)
    val loudness = DoubleArray(frames)
    val hz = sampleRate.toDouble() / SIZE
    val bassEnd = (150 / hz).toInt().coerceAtLeast(1)
    val highStart = (3000 / hz).toInt().coerceAtMost(half - 1)
    var bassPower = 0.0; var allPower = 0.0
    var centroid = 0.0; var centroidWeight = 0.0
    var flatness = 0.0; var loudFrames = 0
    var highOnset = 0.0

    for (f in 0 until frames) {
        // Relative to the overall loudness, so a quiet master gives the same rhythm and timbre.
        for (i in 0 until SIZE) { re[i] = (samples[f * HOP + i] / rms).toFloat() * window[i]; im[i] = 0f }
        fft.transform(re, im)
        var power = 0.0; var magnitudes = 0.0; var weighted = 0.0; var logs = 0.0; var flux = 0.0; var highFlux = 0.0
        for (k in 1 until half) {
            val p = re[k] * re[k] + im[k] * im[k]
            val m = sqrt(p)
            power += p; magnitudes += m; weighted += m * k
            if (k <= bassEnd) bassPower += p
            val level = ln(1f + m)
            logs += 2 * ln(m + 1e-6f)
            current[k] = level
            val rise = level - previous[k]
            if (f > 0 && rise > 0) { flux += rise; if (k >= highStart) highFlux += rise }
        }
        allPower += power
        onset[f] = flux / half
        loudness[f] = 10 * log10(power + 1e-9)
        if (power > 1) { // skip pauses, their spectrum is only noise
            centroid += weighted * hz; centroidWeight += magnitudes
            flatness += exp(logs / (half - 1)) / (power / (half - 1))
            loudFrames++
            highOnset += highFlux / (half - highStart)
        }
        val swap = previous; previous = current; current = swap
    }
    if (loudFrames == 0) return AudioFeatures(energy = 0.0)

    val flatDb = 10 * log10(flatness / loudFrames + 1e-9)
    val harshness = 0.6 * scale(flatDb, -45.0, -8.0) + 0.4 * scale(highOnset / loudFrames, 0.02, 0.35)
    val sorted = loudness.sortedArray()
    val spread = sorted[(frames - 1) * 95 / 100] - sorted[(frames - 1) * 10 / 100]
    val pulse = if (samples.size >= sampleRate * 4) pulse(onset, sampleRate.toDouble() / HOP) else null

    return AudioFeatures(
        bpm = pulse?.takeIf { it.clarity > 0.15 }?.bpm,
        energy = scale(20 * log10(rms), -35.0, -8.0),
        brightness = scale(log2(centroid / centroidWeight), log2(400.0), log2(5000.0)),
        danceability = pulse?.let { scale(it.clarity, 0.08, 0.6) },
        acousticness = 1 - harshness,
        dynamics = scale(spread, 2.0, 30.0),
        bass = (bassPower / allPower).coerceIn(0.0, 1.0),
    )
}

private class Pulse(val bpm: Double, val clarity: Double)

/** Tempo from the autocorrelation of the onset envelope; clarity is the share of the envelope that repeats. */
private fun pulse(onset: DoubleArray, frameRate: Double): Pulse {
    // Subtracting the local average keeps slow swells from looking like a beat.
    val radius = (frameRate / 3).toInt()
    val sums = DoubleArray(onset.size + 1).also { s -> onset.forEachIndexed { i, v -> s[i + 1] = s[i] + v } }
    val peaks = DoubleArray(onset.size) { i ->
        val a = (i - radius).coerceAtLeast(0); val b = (i + radius + 1).coerceAtMost(onset.size)
        (onset[i] - (sums[b] - sums[a]) / (b - a)).coerceAtLeast(0.0)
    }
    val mean = peaks.average()
    if (peaks.max() < 0.02) return Pulse(0.0, 0.0) // a held tone: only rounding noise would be left to correlate
    for (i in peaks.indices) peaks[i] -= mean

    val maxLag = (frameRate * 4).toInt().coerceAtMost(peaks.size / 2)
    val ac = DoubleArray(maxLag + 2) { lag ->
        var s = 0.0
        for (i in lag until peaks.size) s += peaks[i] * peaks[i - lag]
        s / (peaks.size - lag)
    }
    fun at(lag: Double): Double {
        val i = lag.toInt()
        return if (i > maxLag) 0.0 else (ac[i] + (ac[i + 1] - ac[i]) * (lag - i)) / ac[0]
    }
    // A real beat also repeats after two and four beats, which additionally sharpens the tempo.
    fun strength(bpm: Double): Double { val lag = frameRate * 60 / bpm; return (at(lag) + at(lag * 2) + at(lag * 4)) / 3 }

    var best = 120.0; var bestScore = -1.0
    var bpm = 60.0
    while (bpm <= 200) {
        val octaves = log2(bpm / 120)
        val score = strength(bpm) * exp(-0.5 * octaves * octaves / 0.8)
        if (score > bestScore) { bestScore = score; best = bpm }
        bpm += 0.25
    }
    // Half tempo repeats just as well. If the double tempo is equally strong, every half beat is a full one (drum and bass).
    if (best * 2 <= 200 && strength(best * 2) > 0.85 * strength(best)) best *= 2
    return Pulse(best, strength(best).coerceIn(0.0, 1.0))
}

private fun scale(v: Double, from: Double, to: Double) = ((v - from) / (to - from)).coerceIn(0.0, 1.0)

/** In-place radix-2 FFT. */
private class Fft(private val n: Int) {
    private val cosines = FloatArray(n / 2) { cos(2 * PI * it / n).toFloat() }
    private val sines = FloatArray(n / 2) { -sin(2 * PI * it / n).toFloat() }
    private val reversed = IntArray(n) { Integer.reverse(it) ushr (32 - Integer.numberOfTrailingZeros(n)) }

    fun transform(re: FloatArray, im: FloatArray) {
        for (i in 0 until n) {
            val j = reversed[i]
            if (j > i) { val r = re[i]; re[i] = re[j]; re[j] = r; val m = im[i]; im[i] = im[j]; im[j] = m }
        }
        var half = 1
        while (half < n) {
            val step = n / (2 * half)
            for (start in 0 until n step 2 * half) for (k in 0 until half) {
                val a = start + k; val b = a + half
                val c = cosines[k * step]; val s = sines[k * step]
                val r = re[b] * c - im[b] * s; val m = re[b] * s + im[b] * c
                re[b] = re[a] - r; im[b] = im[a] - m
                re[a] += r; im[a] += m
            }
            half *= 2
        }
    }
}
