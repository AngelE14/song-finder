package de.songfinder.core

import de.songfinder.core.catalog.*
import de.songfinder.core.engine.HybridEngine
import de.songfinder.core.net.UrlHttp
import java.io.File
import kotlin.test.Test
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/** Talks to the real music services. Only runs with LIVE=1 and writes what it saw to build/live.txt. */
class LiveTest {
    @Test fun services() {
        if (System.getenv("LIVE") != "1") return
        val out = File("build/live.txt").apply { parentFile.mkdirs(); writeText("") }
        fun log(s: String) = out.appendText(s + "\n")
        suspend fun <T> step(name: String, show: (T) -> String, block: suspend () -> T): T? {
            val start = System.currentTimeMillis()
            return try {
                withTimeoutOrNull(120_000) { block() }.also { log("$name (${System.currentTimeMillis() - start} ms): ${it?.let(show) ?: "TIMEOUT"}") }
            } catch (e: Exception) {
                log("$name FEHLER: ${e.javaClass.simpleName} ${e.message} ${e.cause?.message.orEmpty()}")
                null
            }
        }
        runBlocking {
            val http = UrlHttp()
            val store = MemoryStore()
            val mb = MusicBrainzTags(http, store)
            val lb = ListenBrainz(http, store, mb)
            val catalog = DeezerCatalog(http, store, null, mb, { false }, lb, { 0.35 })
            val artist = step("searchArtists", { l: List<Artist> -> l.take(3).joinToString { "${it.name}/${it.id}/${it.fans}" } }) { catalog.searchArtists("Bonobo") }?.firstOrNull() ?: return@runBlocking
            val tracks = step("topTracks", { l: List<Track> -> "${l.size} ${l.firstOrNull()}" }) { catalog.topTracks(artist) }.orEmpty()
            step("artistRadio", { l: List<Track> -> "${l.size}" }) { catalog.artistRadio(artist) }
            step("searchTracks", { l: List<Track> -> "${l.size}" }) { catalog.searchTracks("teardrop massive attack") }
            step("MusicBrainz tags", { m: Map<String, Double> -> m.toString().take(200) }) { mb.artistTags("Bonobo") }
            step("MusicBrainz tag artists", { l: List<String> -> "${l.size} ${l.take(5)}" }) { mb.artistsForTag("trip hop") }
            step("ListenBrainz similar", { l: List<Pair<String, Double>> -> "${l.size} ${l.take(5).map { it.first }}" }) { lb.similarArtists("Bonobo", 0.35) }
            step("relatedArtists", { l: List<Artist> -> "${l.size} ${l.take(8).map { it.name }}" }) { catalog.relatedArtists(artist) }
            step("tracksForTag", { l: List<Track> -> "${l.size}" }) { catalog.tracksForTag("trip hop") }
            tracks.firstOrNull()?.let { t ->
                step("features", { f: TrackFeatures -> f.toString().take(300) }) { catalog.features(t) }
                step("refresh", { x: Track -> "preview=${x.previewUrl.take(40)}" }) { catalog.refresh(t.copy(previewUrl = "")) }
                step("lookup spotify-import", { x: Track -> x.id + " " + x.previewUrl.take(30) }) { catalog.refresh(t.copy(id = "spotify:abc", previewUrl = "", isrc = "")) }
            }
            for (tag in listOf("house", "deutschrap")) step("tracksForTag $tag", { l: List<Track> -> "${l.size} ${l.take(5).map { it.artist }}" }) { catalog.tracksForTag(tag) }
            // Cyrillic names and titles must be found too.
            for (name in listOf("Скриптонит", "Кино")) {
                val found = step("searchArtists $name", { l: List<Artist> -> l.take(2).joinToString { "${it.name}/${it.fans}" } }) { catalog.searchArtists(name) }?.firstOrNull()
                if (found != null) step("relatedArtists $name", { l: List<Artist> -> "${l.size} ${l.take(6).map { it.name }}" }) { catalog.relatedArtists(found) }
            }
            step("lookup Cyrillic import", { x: Track -> "preview=${x.previewUrl.isNotEmpty()}" }) { catalog.refresh(Track("spotify:x", "Группа крови", "Кино")) }
            val engine = HybridEngine()
            val model = engine.fit(emptyList(), SeedPreferences(listOf(artist), listOf("house")), System.currentTimeMillis())
            step("recommend", { l: List<Recommendation> -> "${l.size}\n" + l.joinToString("\n") { "${(it.score * 100).toInt()}% ${it.track.artist} - ${it.track.title} [${it.strategy}] tags=${it.features.tags.keys.take(3)} | ${it.reason}" } }) {
                Recommender(catalog, store).recommend(model, 10, 0.35, false)
            }
            // A first start with German rap, cold cache: how long, and does anything off-genre slip in?
            val cold = MemoryStore()
            val coldMb = MusicBrainzTags(http, cold)
            val coldCatalog = DeezerCatalog(http, cold, null, coldMb, { false }, ListenBrainz(http, cold, coldMb), { 0.35 })
            val rappers = listOf("Apache 207", "Haftbefehl", "Kool Savas").mapNotNull { coldCatalog.searchArtists(it).firstOrNull() }
            val rap = engine.fit(emptyList(), SeedPreferences(rappers, listOf("hip hop", "deutschrap")), System.currentTimeMillis())
            for (discovery in listOf(false, true)) step("cold rap discovery=$discovery", { l: List<Recommendation> -> "${l.size}\n" + l.joinToString("\n") { "${it.track.artist} - ${it.track.title} [${it.strategy}] ${it.features.tags.keys.take(3)}" } }) {
                Recommender(coldCatalog, cold).recommend(rap, 11, 0.35, discovery)
            }
        }
    }

}
