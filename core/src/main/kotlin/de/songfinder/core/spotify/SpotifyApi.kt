package de.songfinder.core.spotify

import de.songfinder.core.Artist
import de.songfinder.core.Track
import de.songfinder.core.net.*
import java.io.IOException
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement

private const val API = "https://api.spotify.com/v1"

@Serializable internal data class SpImage(val url: String = "", val width: Int? = null)
@Serializable internal data class SpArtist(
    val id: String? = null, val name: String = "", val images: List<SpImage> = emptyList(),
    /** Missing from the current docs, but used when Spotify still sends it. */
    val genres: List<String> = emptyList(),
) {
    fun toArtist() = Artist(id?.let { "spotify:$it" }.orEmpty(), name, images.cover())
}
@Serializable internal data class SpAlbum(
    val id: String? = null, val name: String = "", val artists: List<SpArtist> = emptyList(), val images: List<SpImage> = emptyList(),
    @SerialName("release_date") val releaseDate: String? = null, val tracks: JsonElement? = null,
)
@Serializable internal data class SpTrack(
    val id: String? = null, val name: String = "", val type: String? = null, val uri: String? = null, val artists: List<SpArtist> = emptyList(),
    val album: SpAlbum? = null, @SerialName("duration_ms") val durationMs: Long? = null, @SerialName("external_ids") val externalIds: Map<String, String?> = emptyMap(),
) {
    /** Null for podcasts, local files and removed songs. */
    fun toTrack(fallbackAlbum: SpAlbum? = null): Track? {
        val artist = artists.firstOrNull()
        val id = id
        if (id.isNullOrEmpty() || name.isEmpty() || artist == null || artist.name.isEmpty() || (type != null && type != "track")) return null
        val album = album ?: fallbackAlbum
        // Only the main artist, as in the Deezer catalogue, so both sources give the same Track.key.
        return Track(
            id = "spotify:$id", title = name, artist = artist.name, artistId = artist.id?.let { "spotify:$it" }.orEmpty(),
            album = album?.name.orEmpty(), albumId = album?.id?.let { "spotify:$it" }.orEmpty(), coverUrl = album?.images.orEmpty().cover(),
            isrc = externalIds["isrc"].orEmpty().uppercase(), durationMs = durationMs ?: 0,
            releaseYear = album?.releaseDate?.take(4)?.toIntOrNull(), spotifyUri = uri ?: "spotify:track:$id",
        )
    }
}

/** Smallest image that is still sharp on a card. */
private fun List<SpImage>.cover() = (filter { (it.width ?: 0) >= 300 }.minByOrNull { it.width ?: 0 } ?: firstOrNull())?.url.orEmpty()

internal inline fun <reified T> JsonElement?.read(): T? = (this as? JsonObject)?.let { attemptParse { tolerantJson.decodeFromJsonElement<T>(it) } }
internal fun JsonObject.text(name: String) = (get(name) as? JsonPrimitive)?.contentOrNull

/** The endpoints a personal ("Personal tier") Spotify app may use. */
class SpotifyApi(private val http: Http, private val auth: SpotifyAuth, private val clock: Clock = Clock()) {

    /** @return id and display name. */
    suspend fun me(): Pair<String, String> = get("/me").let { me -> me.text("id").orEmpty().let { it to (me.text("display_name") ?: it) } }

    /** Link to the song on Spotify, or null when there is no exact match. */
    suspend fun findUri(track: Track): String? {
        if (track.spotifyUri.isNotEmpty()) return track.spotifyUri
        if (Regex("[A-Za-z0-9]{12}").matches(track.isrc)) search("isrc:${track.isrc}", 1).firstOrNull()
            // Only a different ISRC is a contradiction; the field may be missing.
            ?.takeIf { it.isrc.isEmpty() || it.isrc.equals(track.isrc, ignoreCase = true) }?.let { return it.spotifyUri }
        fun clean(s: String) = s.replace("\"", " ")
        return search("track:\"${clean(track.title)}\" artist:\"${clean(track.artist)}\"", 10).firstOrNull { it.key == track.key }?.spotifyUri
    }

    /** Adds songs to the user's library. */
    suspend fun save(uris: List<String>) = uris.chunked(40).forEach { request("PUT", "$API/me/library?uris=${enc(it.joinToString(","))}", "") }

    private suspend fun search(query: String, limit: Int): List<Track> =
        (get("/search?type=track&limit=$limit&q=${enc(query)}")["tracks"] as? JsonObject)?.get("items").listOf<SpTrack>().mapNotNull { it.toTrack() }

    internal suspend fun get(path: String): JsonObject = parse(request("GET", API + path))

    /** Follows "next" and hands over each item at once, so pages loaded before a failure are kept. [item] returns false to stop. */
    internal suspend fun pages(path: String, item: suspend (JsonObject) -> Boolean) {
        var url: String? = API + path
        val seen = HashSet<String>()
        while (url != null && seen.add(url)) {
            val answer = parse(request("GET", url))
            // Followed artists come wrapped in "artists".
            val page = answer["artists"] as? JsonObject ?: answer
            page["items"].listOf<JsonObject>().forEach { if (!item(it)) return }
            // The token must not go to any other host.
            url = page.text("next")?.takeIf { it.startsWith("$API/") }
        }
    }

    private fun parse(body: String) = attemptParse { tolerantJson.parseToJsonElement(body) as? JsonObject }
        ?: throw SpotifyException(SpotifyException.Kind.OTHER, "Spotify hat eine unlesbare Antwort geschickt.")

    private suspend fun request(method: String, url: String, body: String? = null): String {
        var token = auth.accessToken()
        var refreshed = false
        var waits = 0
        while (true) {
            val r = try { http.send(method, url, mapOf("Authorization" to "Bearer $token"), body) } catch (e: IOException) { throw offline(e) }
            if (r.ok) return r.body
            when {
                r.code == 401 && !refreshed -> { refreshed = true; token = auth.accessToken(rejected = token) }
                r.code == 401 -> throw SpotifyException(SpotifyException.Kind.DISCONNECTED, "Spotify lehnt die Anmeldung ab. Bitte verbinde dich neu.")
                r.code == 403 && "scope" in r.body.lowercase() ->
                    throw SpotifyException(SpotifyException.Kind.FORBIDDEN, "Der App fehlt eine Berechtigung. Bitte trenne Spotify und verbinde dich neu.")
                r.code == 403 -> throw SpotifyException(SpotifyException.Kind.FORBIDDEN,
                    "Spotify verweigert den Zugriff. Der Besitzer der Spotify-App braucht Premium, und dein Konto muss im Spotify Developer Dashboard unter User Management eingetragen sein.")
                r.code == 429 -> {
                    val seconds = r.headers["retry-after"]?.toLongOrNull() ?: 2
                    if ("QUOTA_EXCEEDED" in r.body || seconds > 60 || waits++ >= 4)
                        throw SpotifyException(SpotifyException.Kind.QUOTA, "Das Spotify-Kontingent dieser App ist aufgebraucht. Versuche es später noch einmal.")
                    clock.sleep(seconds.coerceAtLeast(1) * 1000)
                }
                r.code >= 500 && waits < 3 -> clock.sleep(backoff(waits++))
                else -> throw SpotifyException(SpotifyException.Kind.OTHER, "Spotify antwortet mit Fehler ${r.code}.")
            }
        }
    }
}
