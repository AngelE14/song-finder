package de.songfinder.desktop

import de.songfinder.app.ClipPlayer
import de.songfinder.app.platform.fetchBytes
import de.songfinder.core.PlayerState
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.LineUnavailableException
import javax.sound.sampled.SourceDataLine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Plays one preview clip at a time. Main thread only ([scope] must run there); callbacks arrive there too.
 * [onFinished] reports once per clip: at its end, on [stop], or when another clip starts.
 * [onError] means that the clip can't be loaded or that there is no sound output.
 */
class DesktopPlayer(
    private val scope: CoroutineScope,
    private val onFinished: (trackId: String, listenedMs: Long) -> Unit,
    private val onError: (trackId: String) -> Unit,
    private val load: suspend (String) -> ByteArray = { fetchBytes(it, 4L shl 20) },
    private val line: (AudioFormat) -> SourceDataLine = AudioSystem::getSourceDataLine,
) : ClipPlayer {
    private val _state = MutableStateFlow(PlayerState())
    override val state: StateFlow<PlayerState> = _state.asStateFlow()

    // Cancelled on the main thread, where it also touches the state: a replaced clip can't report anything afterwards.
    private var job: Job? = null
    private var positionMs = 0L
    private val paused = MutableStateFlow(false)

    override fun toggle(trackId: String, url: String) {
        val s = _state.value
        when {
            s.trackId != trackId -> start(trackId, url)
            s.loading -> stop()
            else -> {
                paused.value = s.playing
                _state.value = s.copy(playing = !s.playing)
            }
        }
    }

    override fun stop() = close(positionMs)

    private fun start(trackId: String, url: String) {
        stop()
        if (!url.startsWith("https://")) return onError(trackId)
        _state.value = PlayerState(trackId, loading = true)
        paused.value = false
        // Lazy, so that job is set before an immediate dispatcher runs the body.
        job = scope.launch(start = CoroutineStart.LAZY) {
            val durationMs = try {
                val pcm = withContext(Dispatchers.Default) { decodeMp3(load(url)) } ?: throw IOException("no audio")
                sound(pcm).collect { ms ->
                    positionMs = ms
                    val s = _state.value
                    _state.value = s.copy(
                        playing = s.playing || s.loading, loading = false,
                        progress = (ms / pcm.durationMs.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f),
                    )
                }
                pcm.durationMs
            } catch (e: Exception) {
                ensureActive() // a load that failed because of the cancellation is no error
                null
            }
            close(durationMs ?: positionMs)
            if (durationMs == null) onError(trackId)
        }.also { it.start() }
    }

    private fun close(listenedMs: Long) {
        val id = _state.value.trackId ?: return
        job?.cancel()
        job = null
        positionMs = 0
        _state.value = PlayerState()
        if (listenedMs > 0) onFinished(id, listenedMs)
    }

    /** Plays the clip on a background thread, which alone owns the line, and emits the position about every 100 ms. */
    private fun sound(pcm: Pcm): Flow<Long> = flow {
        val format = AudioFormat(pcm.sampleRate.toFloat(), 16, pcm.channels, true, false)
        line(format).use { line ->
            line.open(format, pcm.sampleRate / 2 * format.frameSize)
            // One buffer of silence behind the clip: Windows would repeat old sound when the buffer runs empty.
            val data = ByteArray(pcm.samples.size * 2 + line.bufferSize)
            ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(pcm.samples)
            val frames = pcm.samples.size / pcm.channels
            var written = 0
            var played = 0L
            var stalled = 0
            line.start()
            while (played < frames) {
                emit(played * 1000 / pcm.sampleRate)
                // Never more than fits, so write() doesn't block and stop() takes effect at once.
                val n = minOf(line.available(), data.size - written)
                written += line.write(data, written, n - n % format.frameSize)
                if (withTimeoutOrNull(100) { paused.first { it } } != null) {
                    line.stop()
                    paused.first { !it }
                    line.start()
                }
                val now = line.longFramePosition
                stalled = if (now == played) stalled + 1 else 0
                if (stalled > 30) throw LineUnavailableException("output stalled") // e.g. headphones unplugged
                played = now
            }
        }
    }.flowOn(Dispatchers.IO).conflate()
}
