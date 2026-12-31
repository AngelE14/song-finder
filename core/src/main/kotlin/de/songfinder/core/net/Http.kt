package de.songfinder.core.net

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible

data class HttpResponse(val code: Int, val body: String, val headers: Map<String, String>) {
    val ok get() = code in 200..299
}

/** Tests replace this with canned answers. Throws [IOException] when the network fails. */
interface Http {
    suspend fun send(method: String, url: String, headers: Map<String, String> = emptyMap(), body: String? = null): HttpResponse
    suspend fun get(url: String, headers: Map<String, String> = emptyMap()) = send("GET", url, headers)
}

class UrlHttp(private val userAgent: String = "SongFinder/1.0 (Android; private app)") : Http {
    override suspend fun send(method: String, url: String, headers: Map<String, String>, body: String?): HttpResponse =
        runInterruptible(Dispatchers.IO) {
            val c = URL(url).openConnection() as HttpURLConnection
            try {
                c.requestMethod = method
                c.connectTimeout = 10_000
                c.readTimeout = 20_000
                c.setRequestProperty("User-Agent", userAgent)
                c.setRequestProperty("Accept", "application/json")
                headers.forEach(c::setRequestProperty)
                if (body != null) {
                    c.doOutput = true
                    c.outputStream.use { it.write(body.toByteArray()) }
                }
                val code = c.responseCode
                val stream = if (code >= 400) c.errorStream else c.inputStream
                HttpResponse(
                    code, stream?.bufferedReader()?.use { it.readText() }.orEmpty(),
                    c.headerFields.filterKeys { it != null }.entries.associate { it.key.lowercase() to it.value.first() },
                )
            } finally {
                c.disconnect()
            }
        }
}

fun enc(s: String): String = java.net.URLEncoder.encode(s, "UTF-8")
