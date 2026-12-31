package de.songfinder.app.platform

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible

/**
 * Blocking GET, https only, at most [maxBytes]. [sink] gets each chunk with its length, the bytes read so far and the
 * expected total (-1 if unknown). Call inside runInterruptible: it stops between chunks when the coroutine is cancelled.
 */
internal fun readHttps(url: String, maxBytes: Long, sink: (chunk: ByteArray, length: Int, done: Long, total: Long) -> Unit) {
    // HttpURLConnection never follows a redirect from https to http, so checking the first URL is enough.
    val c = URL(url).takeIf { it.protocol == "https" }?.openConnection() as? HttpURLConnection ?: throw IOException("only https")
    try {
        c.connectTimeout = 10_000
        c.readTimeout = 10_000
        if (c.responseCode != 200) throw IOException("HTTP ${c.responseCode}")
        val total = c.contentLengthLong
        if (total > maxBytes) throw IOException("too large")
        val chunk = ByteArray(32 * 1024)
        var done = 0L
        c.inputStream.use { input ->
            while (true) {
                if (Thread.interrupted()) throw InterruptedException()
                val n = input.read(chunk)
                if (n < 0) break
                done += n
                if (done > maxBytes) throw IOException("too large")
                sink(chunk, n, done, total)
            }
        }
        if (total >= 0 && done != total) throw IOException("incomplete")
    } finally {
        c.disconnect()
    }
}

internal suspend fun fetchBytes(url: String, maxBytes: Long): ByteArray = runInterruptible(Dispatchers.IO) {
    ByteArrayOutputStream().also { out -> readHttps(url, maxBytes) { chunk, n, _, _ -> out.write(chunk, 0, n) } }.toByteArray()
}
