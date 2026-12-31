package de.songfinder.core.importer

import de.songfinder.core.*
import de.songfinder.core.net.DAY_MS
import java.io.BufferedInputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDateTime
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.zip.ZipInputStream
import kotlin.math.ln
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

/** [feedback] holds at most the strongest songs out of [songs] different ones. */
data class ExportResult(val feedback: List<Feedback>, val songs: Int, val plays: Long, val warnings: List<String>)

class ExportException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Reads the personal data export Spotify sends by mail, as ZIP or as one of its JSON files. */
@OptIn(ExperimentalSerializationApi::class)
class ExportParser(
    private val zone: ZoneId = ZoneId.systemDefault(), private val now: () -> Long = System::currentTimeMillis,
    private val maxSongs: Int = 3000, private val maxBytes: Long = 1_500_000_000,
) {
    /** One row of either history format. */
    @Serializable private class Row(
        val endTime: String? = null, val artistName: String? = null, val trackName: String? = null, val msPlayed: Long? = null,
        val ts: String? = null, @SerialName("ms_played") val msPlayedExt: Long? = null,
        @SerialName("master_metadata_track_name") val trackExt: String? = null,
        @SerialName("master_metadata_album_artist_name") val artistExt: String? = null,
        @SerialName("master_metadata_album_album_name") val albumExt: String? = null,
        @SerialName("spotify_track_uri") val uri: String? = null, @SerialName("reason_end") val reasonEnd: String? = null,
    )
    @Serializable private class LibraryTrack(val artist: String? = null, val album: String? = null, val track: String? = null, val uri: String? = null)
    @Serializable private class PlaylistTrack(val trackName: String? = null, val artistName: String? = null, val albumName: String? = null, val trackUri: String? = null)
    @Serializable private class PlaylistItem(val track: PlaylistTrack? = null, val addedDate: String? = null)
    @Serializable private class Playlist(val items: List<PlaylistItem> = emptyList())
    /** YourLibrary.json and Playlist1.json in one, since a single picked file has no reliable name. */
    @Serializable private class Library(val tracks: List<LibraryTrack> = emptyList(), val playlists: List<Playlist> = emptyList())

    private class Song(val artist: String, val title: String) {
        var album = ""; var uri = ""; var plays = 0; var skips = 0; var lastMs = 0L; var liked = false; var inPlaylist = false
        val hours = IntArray(24)
        fun merge(o: Song) {
            album = album.ifEmpty { o.album }; uri = uri.ifEmpty { o.uri }; plays += o.plays; skips += o.skips
            lastMs = maxOf(lastMs, o.lastMs); liked = liked || o.liked; inPlaylist = inPlaylist || o.inPlaylist
            for (h in 0..23) hours[h] += o.hours[h]
        }
    }

    private class TooLarge : IOException()

    /** Counts unpacked bytes. Listening history packs about 1:20; a bomb reaches 1:1000. */
    private class Guard(input: InputStream, private val maxBytes: Long, private val packed: () -> Long) : FilterInputStream(input) {
        private var total = 0L
        private fun count(n: Int): Int {
            if (n > 0) total += n
            if (total > maxBytes || (total > 20_000_000 && total / 200 > packed())) throw TooLarge()
            return n
        }
        override fun read(): Int = super.read().also { if (it >= 0) count(1) }
        override fun read(b: ByteArray, off: Int, len: Int): Int = count(super.read(b, off, len))
        override fun close() = Unit // the ZIP continues after each entry
    }

    private class Counter(input: InputStream) : FilterInputStream(input) {
        var bytes = 0L
        override fun read(): Int = super.read().also { if (it >= 0) bytes++ }
        override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) bytes += it }
    }

    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true; isLenient = true }

    /** Closes [input]. Throws [ExportException] when the file is no Spotify export. */
    suspend fun parse(input: InputStream, progress: (String) -> Unit = {}): ExportResult = withContext(Dispatchers.IO) {
        val songs = HashMap<String, Song>()
        val warnings = mutableListOf<String>()
        var files = 0
        val check = { ensureActive() }
        try {
            BufferedInputStream(input).use { raw ->
                raw.mark(4)
                val isZip = raw.read() == 'P'.code && raw.read() == 'K'.code
                raw.reset()
                if (!isZip) {
                    readFile(Guard(raw, maxBytes) { Long.MAX_VALUE }, songs, check)
                    files++
                } else {
                    val counter = Counter(raw)
                    val zip = ZipInputStream(counter)
                    val guard = Guard(zip, maxBytes) { counter.bytes }
                    var entries = 0
                    while (true) {
                        val entry = zip.nextEntry ?: break
                        if (++entries > 2_000) throw TooLarge()
                        val name = entry.name.substringAfterLast('/').substringAfterLast('\\')
                        if (!entry.isDirectory && WANTED.matches(name)) {
                            progress("$name …")
                            try { readFile(guard, songs, check); files++ } catch (e: IllegalArgumentException) { warnings += "$name war nicht vollständig lesbar." }
                        }
                        // Read the rest through the guard; nextEntry would unpack it unchecked.
                        val buffer = ByteArray(16 * 1024)
                        while (guard.read(buffer, 0, buffer.size) >= 0) check()
                    }
                }
            }
        } catch (e: TooLarge) {
            throw ExportException("Diese Datei ist zu groß oder beschädigt.", e)
        } catch (e: IOException) {
            throw ExportException("Die Datei konnte nicht gelesen werden.", e)
        } catch (e: IllegalArgumentException) {
            throw ExportException("Diese Datei ist kein lesbarer Spotify-Export.", e)
        }
        if (songs.isEmpty()) throw ExportException(
            if (files == 0 && warnings.isEmpty()) "In dieser Datei stecken keine Spotify-Daten. Wähle die ZIP-Datei, die Spotify dir geschickt hat."
            else "In diesem Export wurden keine Songs gefunden.")
        result(songs, warnings)
    }

    private fun readFile(stream: InputStream, songs: HashMap<String, Song>, check: () -> Unit) {
        val input = BufferedInputStream(stream, 64 * 1024)
        input.mark(64)
        var first = input.read()
        while (first >= 0 && (first.toChar().isWhitespace())) first = input.read()
        input.reset()
        fun song(artist: String?, title: String?): Song? {
            if (artist.isNullOrBlank() || title.isNullOrBlank() || artist.length > 300 || title.length > 500) return null
            // Raw names first; the costly normalisation runs once per song, not once per play.
            val key = "$artist\u0000$title"
            songs[key]?.let { return it }
            if (songs.size >= 300_000) return null
            return Song(artist, title).also { songs[key] = it }
        }
        if (first == '['.code) {
            var n = 0
            json.decodeToSequence<Row>(input, DecodeSequenceMode.ARRAY_WRAPPED).forEach { row ->
                if (n++ % 1000 == 0) check()
                val uri = row.uri.orEmpty()
                if (uri.isNotEmpty() && !uri.startsWith("spotify:track:")) return@forEach
                val s = song(row.artistExt ?: row.artistName, row.trackExt ?: row.trackName) ?: return@forEach
                if (s.uri.isEmpty()) s.uri = uri
                if (s.album.isEmpty()) s.album = row.albumExt.orEmpty()
                count(s, row)
            }
        } else if (first == '{'.code) {
            val library = json.decodeFromStream<Library>(input)
            library.tracks.forEach { t -> song(t.artist, t.track)?.let { s -> s.liked = true; s.album = s.album.ifEmpty { t.album.orEmpty() }; s.uri = s.uri.ifEmpty { t.uri.orEmpty() } } }
            library.playlists.forEach { p ->
                p.items.forEach { item ->
                    val t = item.track
                    song(t?.artistName, t?.trackName)?.let { s ->
                        s.inPlaylist = true
                        s.album = s.album.ifEmpty { t?.albumName.orEmpty() }; s.uri = s.uri.ifEmpty { t?.trackUri.orEmpty() }
                        s.lastMs = maxOf(s.lastMs, date { LocalDate.parse(item.addedDate.orEmpty()).atStartOfDay(ZoneOffset.UTC).toInstant() }?.toEpochMilli() ?: 0)
                    }
                }
            }
        } else throw IllegalArgumentException("no JSON")
    }

    private fun count(s: Song, row: Row) {
        val ms = row.msPlayedExt ?: row.msPlayed ?: return
        val at = date { if (row.ts != null) Instant.parse(row.ts) else LocalDateTime.parse(row.endTime.orEmpty().replace(' ', 'T')).toInstant(ZoneOffset.UTC) }
        if (ms >= 30_000 || row.reasonEnd == "trackdone") {
            s.plays++
            if (at != null) s.hours[at.atZone(zone).hour]++
        } else if (ms >= 1_000 && row.reasonEnd !in NO_OPINION) s.skips++ // under a second is flicking through a queue
        else return
        if (at != null) s.lastMs = maxOf(s.lastMs, at.toEpochMilli())
    }

    private inline fun date(parse: () -> Instant): Instant? = try { parse() } catch (_: DateTimeException) { null }

    private fun result(raw: HashMap<String, Song>, warnings: MutableList<String>): ExportResult {
        val songs = HashMap<String, Song>()
        raw.values.forEach { s ->
            val key = songKey(s.artist, s.title)
            songs[key]?.merge(s) ?: songs.put(key, s)
        }
        val unknownTime = now() - 180 * DAY_MS
        val feedback = songs.mapNotNull { (key, s) ->
            val skipped = s.skips >= 2 && s.skips > s.plays
            // 1 play = 0.5, 15 or more = 2.
            val played = (2 * ln(1.0 + s.plays) / ln(16.0)).coerceAtMost(2.0)
            val (reaction, strength) = when {
                s.liked -> Reaction.LIKE to if (skipped) 0.5 else maxOf(1.0, played)
                skipped -> Reaction.SKIP to (0.4 * ln(1.0 + s.skips - s.plays)).coerceAtMost(1.0)
                s.plays > 0 -> Reaction.PLAY to if (s.inPlaylist) maxOf(0.5, played) else played
                s.inPlaylist -> Reaction.LIKE to 0.4
                else -> return@mapNotNull null
            }
            val id = s.uri.removePrefix("spotify:track:")
            Feedback(
                Track(id = if (id.isEmpty()) "export:$key" else "spotify:$id", title = s.title, artist = s.artist, album = s.album, spotifyUri = s.uri),
                reaction = reaction, origin = Origin.SPOTIFY_EXPORT, atMs = s.lastMs.takeIf { it > 0 } ?: unknownTime, strength = strength, hour = typicalHour(s.hours),
            )
        }
        if (feedback.size > maxSongs) warnings += "Von ${feedback.size} Songs wurden die $maxSongs wichtigsten übernommen."
        return ExportResult(
            feedback.sortedWith(compareByDescending<Feedback> { it.strength }.thenByDescending { it.atMs }).take(maxSongs),
            songs.size, songs.values.sumOf { it.plays.toLong() }, warnings,
        )
    }

    /** Hour whose surroundings (3 h) hold at least half of the plays; null without a clear pattern. */
    private fun typicalHour(hours: IntArray): Int? {
        val total = hours.sum()
        if (total < 4) return null
        fun around(h: Int) = hours[(h + 23) % 24] + hours[h] + hours[(h + 1) % 24]
        val best = (0..23).maxWith(compareBy({ around(it) }, { hours[it] }))
        return best.takeIf { around(it) * 2 >= total }
    }

    private companion object {
        val WANTED = Regex("""StreamingHistory(_music_)?\d*\.json|Streaming_History_Audio_.*\.json|endsong_\d+\.json|YourLibrary\.json|Playlist\d*\.json""", RegexOption.IGNORE_CASE)
        /** Ended by a technical reason, not by the listener. */
        val NO_OPINION = setOf("trackerror", "logout", "unexpected-exit", "unexpected-exit-while-paused", "appload", "backbtn")
    }
}
