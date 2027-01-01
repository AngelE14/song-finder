package de.songfinder.core.spotify

import de.songfinder.core.net.*
import java.io.IOException
import java.net.URLDecoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString

/** Encrypted storage; Android backs it with the Keystore. */
interface SecretStore {
    fun save(key: String, value: String)
    fun load(key: String): String?
    fun delete(key: String)
}

/** Message is German and safe to show; it never contains tokens. */
class SpotifyException(val kind: Kind, message: String, cause: Throwable? = null) : Exception(message, cause) {
    enum class Kind { DISCONNECTED, FORBIDDEN, QUOTA, NETWORK, OTHER }
    /** Further calls would fail the same way. */
    val fatal get() = kind == Kind.DISCONNECTED || kind == Kind.QUOTA
}

const val SPOTIFY_REDIRECT_URI = "songfinder://spotify-callback"
private const val TOKEN_URL = "https://accounts.spotify.com/api/token"
private const val SCOPES = "user-library-read user-library-modify playlist-read-private playlist-read-collaborative " +
    "user-top-read user-read-recently-played user-follow-read"
private const val PENDING = "spotify.pending"
private const val TOKENS = "spotify.tokens"

internal fun codeChallenge(verifier: String): String = base64Url(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))
private fun base64Url(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
private fun form(vararg fields: Pair<String, String>) = fields.joinToString("&") { "${it.first}=${enc(it.second)}" }

/** Spotify login with PKCE, so the app needs no client secret. */
class SpotifyAuth(
    private val http: Http, private val secrets: SecretStore, private val clientId: () -> String,
    private val clock: Clock = Clock(), private val random: SecureRandom = SecureRandom(),
) {
    // The client id is stored along: tokens only work with the id that requested them.
    @Serializable private class Pending(val verifier: String, val state: String, val clientId: String)
    @Serializable private class Tokens(val access: String, val refresh: String, val expiresAt: Long, val clientId: String)
    @Serializable private class TokenAnswer(
        @SerialName("access_token") val access: String = "", @SerialName("refresh_token") val refresh: String = "",
        @SerialName("expires_in") val expiresIn: Long = 3600, val error: String = "",
    )

    private val mutex = Mutex()

    val connected: Boolean get() = tokens() != null

    /** URL to open in the browser. Verifier and state are stored, since Android may kill the app meanwhile. */
    fun beginLogin(): String {
        val id = clientId().trim()
        if (id.isEmpty()) throw SpotifyException(SpotifyException.Kind.OTHER, "Trage zuerst deine Spotify Client-ID ein.")
        // Reused while a login is open: after a second click, the browser tab of the first one must still work.
        val pending = pending()?.takeIf { it.clientId == id }
            ?: Pending(randomText(64), randomText(24), id).also { secrets.save(PENDING, tolerantJson.encodeToString(it)) }
        return "https://accounts.spotify.com/authorize?" + form(
            "client_id" to id, "response_type" to "code", "redirect_uri" to SPOTIFY_REDIRECT_URI, "scope" to SCOPES,
            "state" to pending.state, "code_challenge_method" to "S256", "code_challenge" to codeChallenge(pending.verifier),
        )
    }

    /** @param callbackUrl the full songfinder://spotify-callback?... URL that opened the app. */
    suspend fun finishLogin(callbackUrl: String): Unit = mutex.withLock {
        // Windows and some browsers hand the link over with a slash before the query.
        val query = callbackUrl.takeIf { it.substringBefore('?').removeSuffix("/") == SPOTIFY_REDIRECT_URI }?.substringAfter('?', "")?.substringBefore('#').orEmpty()
            .split("&").associate { decode(it.substringBefore("=")) to decode(it.substringAfter("=", "")) }
        val pending = pending()
        // Any app may call our URL. A foreign call must not end the real login, so the pending entry stays.
        if (pending == null || query["state"] != pending.state) throw SpotifyException(SpotifyException.Kind.OTHER, "Die Anmeldung passt nicht zu dieser App. Bitte starte sie neu.")
        val code = query["code"]
        if (code.isNullOrEmpty()) {
            secrets.delete(PENDING)
            throw SpotifyException(SpotifyException.Kind.OTHER, if (query["error"] == "access_denied") "Du hast den Zugriff auf Spotify abgelehnt." else "Die Spotify-Anmeldung ist fehlgeschlagen.")
        }
        val answer = requestToken(form(
            "grant_type" to "authorization_code", "code" to code, "redirect_uri" to SPOTIFY_REDIRECT_URI,
            "client_id" to pending.clientId, "code_verifier" to pending.verifier,
        ))
        secrets.delete(PENDING)
        if (answer.error.isNotEmpty() || answer.refresh.isEmpty()) throw SpotifyException(SpotifyException.Kind.OTHER, "Die Spotify-Anmeldung ist fehlgeschlagen. Prüfe Client-ID und Redirect-URI.")
        save(answer, answer.refresh, pending.clientId)
    }

    /** Valid access token. [rejected] is a token Spotify refused, which forces a refresh unless another call already did it. */
    suspend fun accessToken(rejected: String? = null): String = mutex.withLock {
        val old = tokens() ?: throw disconnected()
        if (old.access != rejected && clock.now() < old.expiresAt - 60_000) return@withLock old.access
        val answer = requestToken(form("grant_type" to "refresh_token", "refresh_token" to old.refresh, "client_id" to old.clientId))
        if (answer.error == "invalid_grant") { secrets.delete(TOKENS); throw disconnected() }
        if (answer.error.isNotEmpty()) throw SpotifyException(SpotifyException.Kind.OTHER, "Spotify hat die Anmeldung nicht erneuert. Prüfe die Client-ID.")
        // The user may have disconnected while the request was running.
        if (tokens() == null) throw disconnected()
        save(answer, answer.refresh.ifEmpty { old.refresh }, old.clientId)
        answer.access
    }

    fun disconnect() { secrets.delete(TOKENS); secrets.delete(PENDING) }

    private fun pending() = secrets.load(PENDING)?.let { attemptParse { tolerantJson.decodeFromString<Pending>(it) } }
    private fun tokens() = secrets.load(TOKENS)?.let { attemptParse { tolerantJson.decodeFromString<Tokens>(it) } }
    private fun save(a: TokenAnswer, refresh: String, id: String) =
        secrets.save(TOKENS, tolerantJson.encodeToString(Tokens(a.access, refresh, clock.now() + a.expiresIn * 1000, id)))
    private fun disconnected() = SpotifyException(SpotifyException.Kind.DISCONNECTED, "Die Verbindung zu Spotify ist abgelaufen. Bitte verbinde dich neu.")
    private fun randomText(bytes: Int) = base64Url(ByteArray(bytes).also(random::nextBytes))
    private fun decode(s: String) = attemptParse { URLDecoder.decode(s, "UTF-8") }.orEmpty()

    private suspend fun requestToken(body: String): TokenAnswer {
        val r = try { http.send("POST", TOKEN_URL, mapOf("Content-Type" to "application/x-www-form-urlencoded"), body) } catch (e: IOException) { throw offline(e) }
        val answer = attemptParse { tolerantJson.decodeFromString<TokenAnswer>(r.body) }
        if (r.code == 429 || r.code >= 500 || answer == null || (answer.error.isEmpty() && (!r.ok || answer.access.isEmpty())))
            throw SpotifyException(SpotifyException.Kind.OTHER, "Die Spotify-Anmeldung antwortet gerade nicht. Versuche es später noch einmal.")
        return answer
    }
}

internal fun offline(e: IOException) = SpotifyException(SpotifyException.Kind.NETWORK, "Spotify ist nicht erreichbar. Prüfe deine Internetverbindung.", e)
