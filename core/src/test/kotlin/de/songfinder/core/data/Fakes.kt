package de.songfinder.core.data

import de.songfinder.core.net.*
import de.songfinder.core.spotify.SecretStore
import java.net.URLDecoder

fun json(body: String, code: Int = 200, vararg headers: Pair<String, String>) = HttpResponse(code, body, headers.toMap())

data class Call(val method: String, val url: String, val headers: Map<String, String>, val body: String?)

/** Answers by the decoded URL; the first matching route wins. */
class FakeHttp(private val answer: (Call) -> HttpResponse) : Http {
    val calls = java.util.Collections.synchronizedList(mutableListOf<Call>())
    override suspend fun send(method: String, url: String, headers: Map<String, String>, body: String?): HttpResponse {
        val call = Call(method, URLDecoder.decode(url, "UTF-8"), headers, body)
        calls += call
        return answer(call)
    }
    fun count(part: String) = calls.count { part in it.url }
}

class FakeTime(var now: Long = 1_800_000_000_000) {
    val sleeps = mutableListOf<Long>()
    val clock = Clock({ now }, { sleeps += it; now += it })
}

class FakeSecrets : SecretStore {
    val map = HashMap<String, String>()
    override fun save(key: String, value: String) { map[key] = value }
    override fun load(key: String) = map[key]
    override fun delete(key: String) { map.remove(key) }
}
