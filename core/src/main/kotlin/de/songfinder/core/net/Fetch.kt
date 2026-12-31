package de.songfinder.core.net

import de.songfinder.core.CatalogException
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement

const val DAY_MS = 86_400_000L

/** Injectable time, so tests never really wait. */
class Clock(val now: () -> Long = System::currentTimeMillis, val sleep: suspend (Long) -> Unit = { delay(it) })

/** At most [max] calls in any window of [windowMs]. */
class RateLimiter(private val max: Int, private val windowMs: Long, private val clock: Clock) {
    private val mutex = Mutex()
    private val calls = ArrayDeque<Long>()

    // Sleeping inside the lock keeps waiting callers in order.
    suspend fun acquire() = mutex.withLock {
        while (true) {
            val now = clock.now()
            // Future stamps mean the wall clock was set back.
            calls.removeAll { it > now || now - it >= windowMs }
            if (calls.size < max) break
            clock.sleep(windowMs - (now - calls.first()))
        }
        calls.addLast(clock.now())
    }
}

/** [retryIn] returns the wait before the next try, or null when the answer is final. */
internal suspend fun Http.fetch(
    service: String, url: String, limiter: RateLimiter, clock: Clock,
    headers: Map<String, String> = emptyMap(), tries: Int = 4,
    retryIn: (HttpResponse, attempt: Int) -> Long?,
): String {
    repeat(tries) { attempt ->
        limiter.acquire()
        val r = try { get(url, headers) } catch (e: IOException) { throw CatalogException("$service ist nicht erreichbar. Prüfe deine Internetverbindung.", e) }
        val wait = retryIn(r, attempt)
        if (wait == null) return if (r.ok) r.body else throw CatalogException("$service antwortet mit Fehler ${r.code}.")
        if (attempt < tries - 1) clock.sleep(wait)
    }
    throw CatalogException("$service ist gerade überlastet. Versuche es gleich noch einmal.")
}

internal fun backoff(attempt: Int) = 1000L shl attempt

internal val tolerantJson = Json { ignoreUnknownKeys = true; isLenient = true; coerceInputValues = true; explicitNulls = false }

internal fun parseObject(service: String, body: String): JsonObject =
    attemptParse { tolerantJson.parseToJsonElement(body) as? JsonObject } ?: throw CatalogException("$service hat eine unlesbare Antwort geschickt.")

/** Null instead of an exception; one odd element must not spoil a whole list. */
internal inline fun <T> attemptParse(block: () -> T?): T? = try { block() } catch (_: IllegalArgumentException) { null }

internal inline fun <reified T> JsonElement?.listOf(): List<T> =
    (this as? JsonArray).orEmpty().mapNotNull { e -> attemptParse { tolerantJson.decodeFromJsonElement<T>(e) } }

/** Like runCatching().getOrNull(), but lets coroutine cancellation through. */
internal suspend inline fun <T> attempt(block: () -> T): T? = try { block() } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
