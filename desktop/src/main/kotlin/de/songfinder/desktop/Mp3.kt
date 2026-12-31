package de.songfinder.desktop

import de.songfinder.app.platform.fetchBytes
import de.songfinder.core.AudioAnalyzer
import de.songfinder.core.AudioFeatures
import de.songfinder.core.audio.measureAudio
import java.io.ByteArrayInputStream
import javazoom.jl.decoder.Bitstream
import javazoom.jl.decoder.Decoder
import javazoom.jl.decoder.SampleBuffer
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

class Pcm(val samples: ShortArray /* interleaved */, val channels: Int, val sampleRate: Int) {
    val durationMs get() = samples.size / channels * 1000L / sampleRate
}

/** Null when there is no audio frame. Stops after two minutes: clips last 30 s, and 4 MB of MP3 could unpack to hundreds. */
fun decodeMp3(clip: ByteArray): Pcm? {
    val stream = Bitstream(ByteArrayInputStream(clip))
    val decoder = Decoder()
    val frames = mutableListOf<ShortArray>()
    var size = 0
    try {
        while (size == 0 || size < decoder.outputFrequency * decoder.outputChannels * 120) {
            val header = stream.readFrame() ?: break
            val out = decoder.decodeFrame(header, stream) as SampleBuffer
            frames += out.buffer.copyOf(out.bufferLength)
            size += out.bufferLength
            stream.closeFrame()
        }
    } catch (e: Exception) {
        // A damaged or truncated frame, JLayer throws unchecked ones too: keep what was decoded before it.
    }
    if (size == 0) return null
    val samples = ShortArray(size)
    var at = 0
    for (f in frames) { f.copyInto(samples, at); at += f.size }
    return Pcm(samples, decoder.outputChannels, decoder.outputFrequency)
}

/** Loads the clip into memory only (the sources forbid storing it), decodes and measures it. */
class Mp3Analyzer : AudioAnalyzer {
    private val slots = Semaphore(2)

    override suspend fun analyze(previewUrl: String): AudioFeatures? = slots.withPermit {
        try {
            withTimeoutOrNull(20_000) {
                val clip = fetchBytes(previewUrl, 4L shl 20)
                withContext(Dispatchers.Default) { decodeMp3(clip)?.let(::measure) }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }
}

/** Measures at most 40 s, as mono at about 22 kHz. */
// shortcut: averaging neighbours is a weak anti-alias filter, use a real FIR if brightness turns out too high.
internal fun measure(pcm: Pcm): AudioFeatures {
    val factor = (pcm.sampleRate / 22_050.0).roundToInt().coerceAtLeast(1)
    val group = factor * pcm.channels
    val rate = pcm.sampleRate / factor
    val mono = FloatArray(minOf(pcm.samples.size / group, rate * 40)) { i ->
        var sum = 0f
        for (j in i * group until (i + 1) * group) sum += pcm.samples[j] / 32768f
        sum / group
    }
    return measureAudio(mono, rate)
}
