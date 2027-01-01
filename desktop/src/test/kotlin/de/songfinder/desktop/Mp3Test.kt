package de.songfinder.desktop

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

internal val tone = Mp3Test::class.java.getResource("/tone.mp3")!!.readBytes() // 2 s, 440 Hz, stereo

class Mp3Test {
    @Test fun `decodes duration, rate and pitch`() {
        val pcm = assertNotNull(decodeMp3(tone))
        assertEquals(44_100 to 2, pcm.sampleRate to pcm.channels)
        assertTrue(pcm.durationMs in 1_990..2_150, "${pcm.durationMs} ms")
        val left = List(44_100) { pcm.samples[(it + 22_050) * 2] } // the second in the middle
        val crossings = left.zipWithNext().count { (a, b) -> a < 0 && b >= 0 }
        assertTrue(crossings in 438..442, "$crossings Hz")
    }

    @Test fun `a truncated clip keeps its beginning`() {
        val pcm = assertNotNull(decodeMp3(tone.copyOf(tone.size / 2 + 50)))
        assertTrue(pcm.durationMs in 900..1_150, "${pcm.durationMs} ms")
    }

    @Test fun `a very long clip is cut`() {
        val long = ByteArray(tone.size * 100) { tone[it % tone.size] }
        assertTrue(assertNotNull(decodeMp3(long)).durationMs in 120_000..120_100)
    }

    @Test fun `garbage is no audio`() {
        assertNull(decodeMp3(ByteArray(0)))
        assertNull(decodeMp3("<html>Nicht gefunden</html>".repeat(500).toByteArray()))
        assertNull(decodeMp3(Random(1).nextBytes(20_000)))
    }

    @Test fun `measures the tone`() {
        val f = measure(decodeMp3(tone)!!)
        assertTrue(f.energy!! > 0 && f.brightness!! < 0.3, "$f")
    }

    @Test fun `failure gives null`() = runBlocking { assertNull(Mp3Analyzer().analyze("http://localhost/x.mp3")) }
}
