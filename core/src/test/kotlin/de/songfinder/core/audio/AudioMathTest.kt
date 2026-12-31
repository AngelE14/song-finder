package de.songfinder.core.audio

import de.songfinder.core.AudioFeatures
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AudioMathTest {
    private val rate = 22_050
    private fun signal(seconds: Double = 30.0, f: (Double) -> Double) = FloatArray((seconds * rate).toInt()) { f(it / rate.toDouble()).toFloat() }
    private fun sine(hz: Double, gain: Double = 0.3) = signal { gain * sin(2 * PI * hz * it) }
    private fun noise(gain: Double = 0.3) = Random(1).let { r -> signal { gain * (r.nextDouble() * 2 - 1) } }
    private fun clicks(bpm: Double) = signal { val t = it % (60 / bpm); 0.8 * exp(-t * 60) * sin(2 * PI * 1000 * t) }
    private fun measure(s: FloatArray) = measureAudio(s, rate)

    @Test fun findsTempoOfClickTracks() = listOf(80.0, 100.0, 128.0, 150.0, 174.0).forEach { bpm ->
        val f = measure(clicks(bpm))
        assertEquals(bpm, assertNotNull(f.bpm, "$bpm"), 1.5)
        assertTrue(f.danceability!! > 0.7, "$bpm: $f")
    }

    @Test fun findsTempoUnderNoiseAndOffbeats() {
        val r = Random(2)
        val beat = signal {
            val t = it % (60 / 124.0); val off = (it + 30 / 124.0) % (60 / 124.0)
            0.8 * exp(-t * 20) * sin(2 * PI * 60 * t) + (0.15 * exp(-off * 80) + 0.02) * (r.nextDouble() * 2 - 1)
        }
        assertEquals(124.0, assertNotNull(measure(beat).bpm), 1.5)
    }

    @Test fun toneAndNoiseHaveNoBeat() = listOf(sine(440.0), noise()).forEach {
        val f = measure(it)
        assertNull(f.bpm, "$f")
        assertTrue(f.danceability!! < 0.3, "$f")
    }

    @Test fun noiseIsBrighterAndLessAcousticThanTone() {
        val tone = measure(sine(440.0)); val noise = measure(noise())
        assertTrue(noise.brightness!! > tone.brightness!! + 0.4, "$tone $noise")
        assertTrue(tone.acousticness!! > 0.8 && noise.acousticness!! < 0.4, "$tone $noise")
    }

    @Test fun bassShare() {
        assertTrue(measure(sine(60.0)).bass!! > 0.9)
        assertTrue(measure(sine(1000.0)).bass!! < 0.05)
    }

    @Test fun energyAndDynamics() {
        assertTrue(measure(sine(440.0, 0.9)).energy!! > measure(sine(440.0, 0.05)).energy!! + 0.4)
        val swelling = signal { (0.02 + 0.6 * (0.5 - 0.5 * sin(it / 3))) * sin(2 * PI * 300 * it) }
        assertTrue(measure(swelling).dynamics!! > measure(sine(300.0)).dynamics!! + 0.4)
    }

    @Test fun silenceAndUnusableInput() {
        assertEquals(AudioFeatures(energy = 0.0), measure(signal { 0.0 }))
        assertEquals(AudioFeatures(), measure(FloatArray(0)))
        assertEquals(AudioFeatures(), measure(clicks(120.0).copyOf(rate / 2)))
        assertEquals(AudioFeatures(), measure(signal { Double.NaN }))
        assertNull(measure(clicks(120.0).copyOf(rate * 3)).bpm)
    }

    @Test fun valuesStayInRange() = listOf(sine(440.0, 1.0), noise(1.0), clicks(128.0), sine(60.0)).map(::measure).forEach { f ->
        listOf(f.energy, f.brightness, f.danceability, f.acousticness, f.dynamics, f.bass).forEach { assertTrue(it!! in 0.0..1.0, "$f") }
    }

    @Test fun fastEnough() {
        val s = clicks(128.0)
        measure(s)
        val start = System.nanoTime()
        measure(s)
        val ms = (System.nanoTime() - start) / 1_000_000
        println("measureAudio: $ms ms for 30 s")
        assertTrue(ms < 1000, "$ms ms")
    }
}
