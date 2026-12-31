package de.songfinder.app.platform

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaDataSource
import android.media.MediaExtractor
import android.media.MediaFormat
import de.songfinder.core.AudioAnalyzer
import de.songfinder.core.AudioFeatures
import de.songfinder.core.audio.measureAudio
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.coroutines.coroutineContext
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Loads the clip into memory only (the sources forbid storing it), decodes and measures it. */
class PreviewAudioAnalyzer : AudioAnalyzer {
    // Codecs are a scarce system resource and the player needs one too.
    private val slots = Semaphore(2)

    override suspend fun analyze(previewUrl: String): AudioFeatures? = slots.withPermit {
        try {
            withTimeoutOrNull(20_000) {
                val clip = fetchBytes(previewUrl, 4L shl 20)
                withContext(Dispatchers.Default) { decode(clip)?.let { measureAudio(it.samples.copyOf(it.size), it.sampleRate) } }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) { // codecs throw all kinds of unchecked exceptions
            null
        }
    }

    private suspend fun decode(clip: ByteArray): MonoPcm? {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(MemorySource(clip))
            val track = (0 until extractor.trackCount)
                .firstOrNull { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true } ?: return null
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            codec.configure(format, null, null, 0)
            codec.start()

            var pcm: MonoPcm? = null
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            while (true) {
                coroutineContext.ensureActive()
                if (!inputDone) {
                    val i = codec.dequeueInputBuffer(5_000)
                    if (i >= 0) {
                        val n = extractor.readSampleData(codec.getInputBuffer(i)!!, 0)
                        if (n < 0) {
                            codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(i, 0, n, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val o = codec.dequeueOutputBuffer(info, 5_000)
                if (o < 0) continue
                if (info.size > 0) {
                    val out = codec.getOutputBuffer(o)!!
                    out.position(info.offset).limit(info.offset + info.size)
                    // The decoder knows the real format; the container's may be wrong (HE-AAC doubles the rate).
                    val sink = pcm ?: MonoPcm(codec.outputFormat).also { pcm = it }
                    sink.add(out)
                }
                codec.releaseOutputBuffer(o, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0 || pcm?.full == true) return pcm
            }
        } finally {
            codec?.release()
            extractor.release()
        }
    }

    /** Collects decoder output as mono at about 22 kHz, at most 40 s. */
    private class MonoPcm(format: MediaFormat) {
        private val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        private val isFloat = format.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
            format.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
        private val inputRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        private val factor = (inputRate / 22_050.0).roundToInt().coerceAtLeast(1)
        private val group = factor * channels
        val sampleRate = inputRate / factor
        val samples = FloatArray(sampleRate * 40)
        var size = 0
        val full get() = size == samples.size
        private var sum = 0f
        private var count = 0

        // shortcut: averaging neighbours is a weak anti-alias filter, use a real FIR if brightness turns out too high.
        fun add(buffer: ByteBuffer) {
            buffer.order(ByteOrder.nativeOrder())
            if (isFloat) {
                val b = FloatArray(buffer.remaining() / 4).also { buffer.asFloatBuffer().get(it) }
                for (v in b) push(v)
            } else {
                val b = ShortArray(buffer.remaining() / 2).also { buffer.asShortBuffer().get(it) }
                for (v in b) push(v / 32768f)
            }
        }

        private fun push(v: Float) {
            sum += v
            if (++count < group) return
            if (!full) samples[size++] = sum / group
            sum = 0f
            count = 0
        }
    }

    private class MemorySource(private val data: ByteArray) : MediaDataSource() {
        override fun getSize() = data.size.toLong()
        override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
            if (size == 0) return 0
            if (position >= data.size) return -1
            val n = minOf(size, data.size - position.toInt())
            data.copyInto(buffer, offset, position.toInt(), position.toInt() + n)
            return n
        }
        override fun close() = Unit
    }
}
