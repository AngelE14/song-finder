package de.songfinder.desktop

import de.songfinder.core.PlayerState
import java.io.IOException
import java.lang.reflect.Proxy
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import javax.sound.sampled.LineUnavailableException
import javax.sound.sampled.SourceDataLine
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

private const val URL = "https://x/clip.mp3"

/** runBlocking's thread plays the main thread; the sound output is a fake that plays in real time. */
class PlayerTest {
    private val events: MutableList<String> = Collections.synchronizedList(mutableListOf())
    private val open = AtomicInteger()
    private val opened = AtomicInteger()

    private fun fakeLine(): SourceDataLine {
        var written = 0L
        var played = 0L
        var since = 0L // 0 = stopped
        fun position() = minOf(written, played + if (since == 0L) 0 else (System.nanoTime() - since) * 441 / 10_000_000)
        return Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SourceDataLine::class.java)) { _, m, args ->
            when (m.name) {
                "open" -> { open.incrementAndGet(); opened.incrementAndGet(); null }
                "close" -> { open.decrementAndGet(); null }
                "start" -> { since = System.nanoTime(); null }
                "stop" -> { played = position(); since = 0; null }
                "getBufferSize" -> 88_200
                "available" -> 88_200 - ((written - position()) * 4).toInt()
                "write" -> (args[2] as Int).also { written += it / 4 }
                "getLongFramePosition" -> position()
                else -> error(m.name)
            }
        } as SourceDataLine
    }

    private fun CoroutineScope.player(line: () -> SourceDataLine = ::fakeLine, load: suspend (String) -> ByteArray = { tone }) =
        DesktopPlayer(this, { id, ms -> events += "$id ${if (ms > 1_900) "ganz" else "teilweise"}" }, { events += "$it Fehler" }, load, { line() })

    private suspend fun DesktopPlayer.until(what: (PlayerState) -> Boolean) = withTimeout(5_000) { state.first(what) }
    private suspend fun released() = withTimeout(2_000) { while (open.get() > 0) delay(5) }

    @Test fun `plays to the end and reports once`() = runBlocking {
        val p = player()
        p.toggle("a", URL)
        assertEquals(PlayerState("a", loading = true), p.state.value)
        assertTrue(p.until { it.progress > 0.5f }.playing)
        p.until { it.trackId == null }
        p.stop()
        assertEquals(listOf("a ganz"), events)
        released()
    }

    @Test fun `pause holds the position and resume goes on`() = runBlocking {
        val p = player()
        p.toggle("a", URL)
        p.until { it.progress > 0.1f }
        p.toggle("a", URL)
        delay(150) // the last position may still arrive
        val held = p.state.value
        assertTrue(!held.playing && !held.loading && held.trackId == "a")
        delay(300)
        assertEquals(held, p.state.value)
        p.toggle("a", URL)
        assertTrue(p.until { it.progress > held.progress }.playing)
        p.toggle("a", URL)
        p.stop() // while paused
        assertEquals(PlayerState(), p.state.value)
        assertEquals(listOf("a teilweise"), events)
        released()
    }

    @Test fun `stopping while loading reports nothing, even if loading then fails`() = runBlocking {
        val answer = CompletableDeferred<Unit>()
        val p = player { withContext(NonCancellable) { answer.await() }; throw IOException() }
        p.toggle("a", URL)
        delay(50)
        p.toggle("a", URL)
        answer.complete(Unit)
        delay(100)
        assertEquals(PlayerState(), p.state.value)
        assertEquals(emptyList(), events)
        assertEquals(0, opened.get())
    }

    @Test fun `switching replaces the old clip`() = runBlocking {
        val p = player()
        p.toggle("a", URL)
        p.until { it.progress > 0.1f }
        repeat(20) { p.toggle("b$it", URL); delay(it.toLong()) }
        p.toggle("c", URL)
        p.until { it.trackId == "c" && it.progress > 0.2f }
        assertEquals(1, open.get())
        assertEquals("a teilweise", events.first())
        assertTrue(events.none { it.endsWith("Fehler") })
        p.stop()
        assertEquals("c teilweise", events.last())
        released()
    }

    @Test fun `errors reset the state`() = runBlocking {
        player().toggle("http", "http://x/clip.mp3")
        val broken = listOf(
            player { throw IOException() }, player { ByteArray(9) },
            player({ throw LineUnavailableException() }), player({ throw IllegalArgumentException() }),
        )
        broken.forEachIndexed { i, p -> p.toggle("$i", URL); p.until { it.trackId == null } }
        assertEquals(listOf("http Fehler") + List(4) { "$it Fehler" }, events)
    }

    @Test fun `the real output plays or reports an error, with or without a device`() = runBlocking {
        val p = DesktopPlayer(this, { _, _ -> events += "Ende" }, { events += "Fehler" }, { tone })
        p.toggle("a", URL)
        withTimeout(15_000) { p.state.first { it.trackId == null } }
        println("Tonausgabe: $events")
        assertEquals(1, events.size)
    }
}
