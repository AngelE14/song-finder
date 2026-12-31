package de.songfinder.app.platform

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** Loads pictures over https. Memory only: Deezer's terms forbid storing them. */
class Images {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val running = mutableMapOf<String, Deferred<Bitmap?>>()
    private val slots = Semaphore(6)
    private val cache = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 8).coerceAtMost(48L shl 20).toInt()) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }

    /** Immediately available picture, to avoid flicker when scrolling back. */
    fun cached(url: String, sizePx: Int = 640): Bitmap? = cache.get("$sizePx $url")

    /** Scaled down so that both sides are still at least [sizePx] if the source allows. Null when it can't be loaded. */
    suspend fun load(url: String, sizePx: Int = 640): Bitmap? {
        val key = "$sizePx $url"
        cache.get(key)?.let { return it }
        // The load runs in its own scope: one caller scrolling away must not cancel it for the others.
        val job = synchronized(running) {
            running.getOrPut(key) {
                scope.async {
                    try {
                        slots.withPermit { decode(fetchBytes(url, 8L shl 20), sizePx) }?.also { cache.put(key, it) }
                    } catch (e: Exception) {
                        null
                    } finally {
                        synchronized(running) { running.remove(key) }
                    }
                }
            }
        }
        return job.await()
    }

    private fun decode(bytes: ByteArray, sizePx: Int): Bitmap? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        val shorter = minOf(o.outWidth, o.outHeight)
        if (shorter <= 0) return null
        o.inJustDecodeBounds = false
        o.inSampleSize = Integer.highestOneBit((shorter / sizePx.coerceAtLeast(1)).coerceAtLeast(1))
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
    }
}
