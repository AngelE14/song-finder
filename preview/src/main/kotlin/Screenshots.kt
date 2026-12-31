import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import de.songfinder.app.ui.*
import de.songfinder.core.*
import de.songfinder.core.engine.SignalNames
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.EncodedImageFormat
import java.io.File
import javax.swing.SwingUtilities
import kotlin.random.Random

// All songs, artists and numbers are made up.
class FakeActions(initial: AppState) : AppActions {
    override val state = MutableStateFlow(initial)
    val calls = mutableListOf<String>()
    override fun refreshHome() { calls += "refreshHome" }
    override fun loadFinder() { calls += "loadFinder" }
    override fun setDiscoveryMode(on: Boolean) { calls += "discovery $on" }
    override fun react(reaction: Reaction) {
        calls += "react $reaction"
        state.value = state.value.let { it.copy(finder = it.finder.copy(current = it.finder.upcoming.firstOrNull(), upcoming = it.finder.upcoming.drop(1), canUndo = true)) }
    }
    override fun rate(track: Track, reaction: Reaction) { calls += "rate $reaction" }
    override fun undo() { calls += "undo" }
    override fun openInFinder(rec: Recommendation) { calls += "openInFinder"; state.value = state.value.let { it.copy(finder = it.finder.copy(current = rec)) } }
    override fun togglePreview(track: Track) { calls += "preview" }
    override fun openInSpotify(track: Track) { calls += "spotify" }
    override fun search(query: String) { calls += "search $query" }
    override fun setSeeds(seeds: SeedPreferences) { state.value = state.value.let { it.copy(settings = it.settings.copy(seeds = seeds)) } }
    override fun finishOnboarding() { calls += "finishOnboarding" }
    override fun setExploration(value: Double) { calls += "exploration" }
    override fun setAudioAnalysis(on: Boolean) {}
    override fun setAutoPlay(on: Boolean) {}
    override fun setSpotifyClientId(id: String) {}
    override fun connectSpotify() {}
    override fun disconnectSpotify() {}
    override fun importSpotify() {}
    override fun pickExportFile() {}
    override fun resetRecommendations() { calls += "reset" }
    override fun deleteImported() {}
    override fun deleteEverything() {}
    override fun exportOwnData() {}
    override fun checkForUpdate() {}
    override fun installUpdate() { calls += "installUpdate" }
    override fun messageShown() { state.value = state.value.copy(message = null) }
}

private val names = listOf(
    "Nachtbus nach Süden" to "Halbe Wahrheit", "Glass Harbour" to "Ivory Tides", "Kupferregen" to "Lene Marquardt", "Paper Satellites" to "Mono Atlas",
    "Slow Orbit" to "Fenna Vale", "Asphaltblüten" to "Kiosk 24", "Tangerine Static" to "The Quiet Arcade", "Im Leerlauf" to "Ada Winterfeld",
    "Velvet Machinery" to "Orrin & June", "Ein sehr langer Songtitel über das letzte warme Licht im Oktober" to "Orchester der kleinen Umwege", "Saltwater Radio" to "Noa Lindqvist", "Zwischen den Zeilen" to "Mirabeau",
)
val tracks = names.mapIndexed { i, (t, a) -> Track("fake:$i", t, a, coverUrl = "cover:$i", previewUrl = if (i % 3 == 0) "" else "x", durationMs = 200_000) }
private val reasons = listOf("Passt zu Mono Atlas und Fenna Vale", "Ruhiger Beat und warme Bässe, wie du sie abends magst", "Ähnlich zu Glass Harbour", "Brücke zwischen Trip Hop und Indie Pop", "Neu in deinem Lieblingsgenre Downtempo")
val recs = tracks.mapIndexed { i, t ->
    Recommendation(t, TrackFeatures(), .94 - i * .045, mapOf(SignalNames.PROFILE to .91, SignalNames.FAVORITES to .84, SignalNames.ARTIST to .52, SignalNames.GENRE to .77, SignalNames.AUDIO to .8,
        SignalNames.CURRENT to .66, SignalNames.COLLABORATIVE to .72, SignalNames.NOVELTY to .4, SignalNames.REACTIONS to .58, SignalNames.CONTEXT to .33), Strategy.entries[i % 6], reasons[i % 5])
}
val artists = listOf("Mono Atlas", "Fenna Vale", "Halbe Wahrheit", "Orchester der kleinen Umwege", "Noa Lindqvist", "Kiosk 24").mapIndexed { i, n -> Artist("a$i", n, "cover:${i + 20}", listOf(1_240_000L, 48_300L, 812L)[i % 3]) }
val profile = ProfileSnapshot(
    184, 61, listOf("downtempo" to .31, "indie pop" to .22, "trip hop" to .17, "deutschrap" to .12, "neo soul" to .08, "ambient" to .05),
    listOf("Mono Atlas" to .9, "Fenna Vale" to .8, "Halbe Wahrheit" to .62, "Ivory Tides" to .5, "Lene Marquardt" to .33),
    listOf("Energie" to .42, "Tanzbarkeit" to .63, "Helligkeit" to .35, "Akustisch" to .58, "Bass" to .71),
    listOf(TasteCluster("Späte Stunden", .44, listOf("downtempo", "trip hop", "ambient"), listOf("Mono Atlas", "Fenna Vale"), "abends"),
        TasteCluster("Sonnige Gitarren", .31, listOf("indie pop", "folk"), listOf("Ivory Tides", "Noa Lindqvist")),
        TasteCluster("Block und Beat", .18, listOf("deutschrap", "lo-fi"), listOf("Kiosk 24", "Halbe Wahrheit"), "nachmittags")),
    listOf(Pattern("Du magst warme Bässe bei ruhigem Tempo.", true, 42), Pattern("Weiblicher Gesang mit wenig Hall kommt oft gut an.", true, 27), Pattern("Sehr schnelle, helle Songs überspringst du meistens.", false, 19)),
    listOf("2026-07" to .20, "2026-08" to .24, "2026-09" to .27, "2026-10" to .33, "2026-11" to .35, "2026-12" to .38).map { (m, d) -> m to mapOf("downtempo" to d, "indie pop" to .45 - d, "trip hop" to .17, "deutschrap" to .14, "neo soul" to .10, "ambient" to .14) },
    listOf(SignalNames.PROFILE to .22, SignalNames.FAVORITES to .19, SignalNames.GENRE to .15, SignalNames.COLLABORATIVE to .13, SignalNames.AUDIO to .11, SignalNames.CURRENT to .08, SignalNames.ARTIST to .06, SignalNames.REACTIONS to .03, SignalNames.NOVELTY to .02, SignalNames.CONTEXT to .01),
    listOf(.38, .42, .40, .51, .49, .58, .63, .61, .68),
)
val seeds = SeedPreferences(artists.take(3), listOf("downtempo", "trip hop", "indie pop", "r&b"))
val full = AppState(
    ready = true, onboarded = true,
    home = HomeState(highlight = recs[0], forYou = recs.subList(1, 7), discover = recs.subList(6, 12), newArtists = artists),
    finder = FinderState(current = recs[1], upcoming = recs.drop(2), similar = tracks.subList(4, 10), canUndo = true),
    profile = profile, settings = SettingsState(seeds = seeds, versionName = "1.4.0", ratedCount = 245, importedCount = 1312, lastImport = "1.312 Songs aus Spotify"),
    player = PlayerState(tracks[1].id, playing = true, progress = .4f),
)
val fresh = AppState(ready = true, settings = SettingsState(versionName = "1.4.0"))

fun cover(seed: Int): ImageBitmap {
    val r = Random(seed * 7919L + 5); val bmp = ImageBitmap(400, 400)
    val hue = (seed * 67f + 200) % 360
    val a = Color.hsl(hue, .62f, .42f); val b = Color.hsl((hue + 35) % 360, .7f, .68f); val ink = Color.hsl(hue, .5f, .12f)
    CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(bmp), Size(400f, 400f)) {
        drawRect(if (seed % 7 == 6) Color(0xFFE9E5DC) else a)
        when (seed % 4) {
            0 -> { drawCircle(b, 120f, Offset(260f, 150f)); for (i in 0..9) drawRect(ink.copy(alpha = .75f), Offset(0f, 230f + i * 18), Size(400f, 4f + i)) }
            1 -> for (i in 0..6) drawCircle(if (i % 2 == 0) b else ink, 190f - i * 27, Offset(200f + i * 9, 210f - i * 6))
            2 -> repeat(7) { i -> rotate(r.nextFloat() * 50 - 25) { drawRect(listOf(b, ink, a)[i % 3], Offset(i * 58f, 40f + r.nextFloat() * 80), Size(44f, 280f)) } }
            else -> { drawRect(Brush.verticalGradient(listOf(ink, a, b))); drawCircle(Color.White.copy(alpha = .85f), 60f, Offset(130f, 130f)); drawCircle(ink, 150f, Offset(330f, 400f), style = Stroke(18f)) }
        }
    }
    return bmp
}

// Compose applies state changes on the Swing thread; doing everything there avoids a deadlock with the main thread.
private val swing = java.util.concurrent.Executor { SwingUtilities.invokeLater(it) }.asCoroutineDispatcher()
private fun <T> onUi(block: () -> T): T = runBlocking(swing) { block() }

class Shot(val name: String, state: AppState, val w: Int = 411, val h: Int = 891, val dark: Boolean = true, val font: Float = 1f, tab: Tab = Tab.START, setup: UiNav.() -> Unit = {}) {
    val actions = FakeActions(state); val nav = UiNav(tab).apply(setup)
    private val density = 2f; private var time = 0L
    private val scene = onUi { ImageComposeScene((w * density).toInt(), (h * density).toInt(), Density(density, font), swing) {
        SongFinderApp(actions, { url -> url.removePrefix("cover:").toIntOrNull()?.let(::cover) }, nav, dark)
    } }
    private fun frame() = onUi { time += 30_000_000; scene.render(time) }
    fun settle(ms: Int = 900) { repeat(ms / 30) { Thread.sleep(2); frame() } }
    fun pointer(type: PointerEventType, x: Int, y: Int) { onUi { scene.sendPointerEvent(type, Offset(x * density, y * density)) }; settle(60) }
    fun tap(x: Int, y: Int) { pointer(PointerEventType.Press, x, y); pointer(PointerEventType.Release, x, y); settle() }
    fun save() = File("build/shots/$name.png").apply { parentFile.mkdirs() }.writeBytes(frame().encodeToData(EncodedImageFormat.PNG)!!.bytes)
    fun close() = onUi { scene.close() }
}

/** Text on a tinted background must stay readable whatever the cover looks like. */
private fun checkContrast() {
    fun ratio(a: Color, b: Color) = (maxOf(a.luminance(), b.luminance()) + .05f) / (minOf(a.luminance(), b.luminance()) + .05f)
    for (dark in listOf(true, false)) for (h in 0 until 360 step 15) for (s in listOf(0f, .5f, 1f)) for (l in listOf(.05f, .3f, .5f, .7f, .95f)) {
        val tint = backgroundTint(Color.hsl(h.toFloat(), s, l), dark)
        val panel = Color.White.copy(alpha = if (dark) .06f else .62f).compositeOver(tint)
        val texts = if (dark) listOf(0xFFF0F5F3, 0xFFB2C1C1, 0xFFFFB454) else listOf(0xFF0F1C1F, 0xFF415357, 0xFF8A4300)
        for (t in texts) for (bg in listOf(tint, panel)) check(ratio(Color(t), bg) >= 4.5f) { "Kontrast ${ratio(Color(t), bg)} bei Farbton $h/$s/$l, dunkel=$dark" }
    }
}

private fun checkInteraction() {
    val s = Shot("swipe", full, tab = Tab.FINDER); s.settle()
    s.pointer(PointerEventType.Press, 180, 200); for (x in 190..330 step 20) s.pointer(PointerEventType.Move, x, 205)
    s.save()
    s.pointer(PointerEventType.Release, 330, 205); s.settle(2000)
    check(s.actions.calls - "preview" == listOf("react LIKE")) { s.actions.calls }
    check(s.actions.state.value.finder.current == recs[2])
    s.close()
    val nav = UiNav(Tab.PROFILE).apply { open(Overlay.SEARCH) }
    nav.back(); check(nav.tab == Tab.PROFILE && nav.canGoBack); nav.back(); check(nav.tab == Tab.START && !nav.canGoBack)
}

fun main() {
    checkContrast(); checkInteraction()
    val available = UpdateState.Available("1.5.0", "Neue Entdecker-Ansicht\nSchnellere Suche")
    val search = full.copy(search = SearchState("mono", tracks = tracks.take(8), artists = artists.take(4)))
    fun err(m: String) = full.copy(home = HomeState(error = m), finder = FinderState(error = m), search = SearchState("mono", error = m))
    val offline = err("Keine Verbindung zum Internet. Prüfe dein WLAN oder deine mobilen Daten.")
    val shots = listOf(
        { Shot("onboarding-1", fresh.copy(settings = fresh.settings.copy(seeds = SeedPreferences(genres = listOf("trip hop", "downtempo"))))) },
        { Shot("onboarding-2", fresh.copy(settings = fresh.settings.copy(seeds = seeds), search = SearchState("no", artists = artists))) { onboardingStep = 1 } },
        { Shot("onboarding-3", fresh) { onboardingStep = 2 } },
        { Shot("home", full) },
        { Shot("home-long", full.copy(update = available), h = 1800) },
        { Shot("home-light", full, dark = false, h = 1800) },
        { Shot("home-downloading", full.copy(update = UpdateState.Downloading(.62f))) },
        { Shot("home-loading", full.copy(home = HomeState(loading = true))) },
        { Shot("home-error", offline) },
        { Shot("home-empty", full.copy(home = HomeState())) },
        { Shot("finder", full, tab = Tab.FINDER) },
        { Shot("finder-light", full.copy(finder = full.finder.copy(current = recs[4])), tab = Tab.FINDER, dark = false) },
        { Shot("finder-long", full, tab = Tab.FINDER, h = 1700).apply { settle(); tap(200, 691); tap(331, 32) } },
        { Shot("finder-loading", full.copy(finder = FinderState(loading = true)), tab = Tab.FINDER) },
        { Shot("finder-error", offline, tab = Tab.FINDER) },
        { Shot("finder-empty", full.copy(finder = FinderState()), tab = Tab.FINDER) },
        { Shot("search", search) { open(Overlay.SEARCH) } },
        { Shot("search-start", full) { open(Overlay.SEARCH) } },
        { Shot("search-none", full.copy(search = SearchState("qwertz"))) { open(Overlay.SEARCH) } },
        { Shot("profile", full, tab = Tab.PROFILE, h = 3300) },
        { Shot("profile-light", full, tab = Tab.PROFILE, h = 3300, dark = false) },
        { Shot("profile-empty", full.copy(profile = profile.copy(likes = 2, dislikes = 1)), tab = Tab.PROFILE) },
        { Shot("settings", full.copy(update = available), tab = Tab.SETTINGS, h = 2900) },
        { Shot("settings-light", full.copy(settings = full.settings.copy(spotifyConnected = true, spotifyName = "Mika", importProgress = "Playlists: 120 Songs")), tab = Tab.SETTINGS, h = 2700, dark = false) },
        { Shot("settings-dialog", full.copy(update = available), tab = Tab.SETTINGS, h = 2900).apply { settle(); tap(200, 1838) } },
        { Shot("spotify", full, h = 1000) { open(Overlay.SPOTIFY) } },
        { Shot("seeds", full, h = 1300) { open(Overlay.SEEDS) } },
        { Shot("small-home", full.copy(update = available), 360, 640) },
        { Shot("small-finder", full, 360, 640, tab = Tab.FINDER) },
        { Shot("small-finder-longtitle", full.copy(finder = full.finder.copy(current = recs[9])), 360, 640, tab = Tab.FINDER) },
        { Shot("small-onboarding", fresh, 360, 640) },
        { Shot("font15-home", full.copy(update = available), 360, 1700, font = 1.5f) },
        { Shot("font15-finder", full, 360, 740, font = 1.5f, tab = Tab.FINDER) },
        { Shot("font15-finder-long", full.copy(finder = full.finder.copy(current = recs[9])), 360, 2000, font = 1.5f, tab = Tab.FINDER) },
        { Shot("font15-profile", full, 360, 4300, font = 1.5f, tab = Tab.PROFILE) },
        { Shot("font15-settings", full.copy(update = available), 360, 4200, font = 1.5f, tab = Tab.SETTINGS) },
        { Shot("font15-onboarding", fresh, 360, 740, font = 1.5f) { onboardingStep = 2 } },
        { Shot("tablet-home", full, 1280, 800) },
        { Shot("tablet-finder", full, 1280, 800, tab = Tab.FINDER) },
        { Shot("tablet-portrait-finder", full, 800, 1280, tab = Tab.FINDER, dark = false) },
        { Shot("landscape-finder", full, 740, 360, tab = Tab.FINDER) },
        { Shot("landscape-finder-tuning", full, 640, 320, tab = Tab.FINDER).apply { settle(); tap(560, 32) } },
        { Shot("message", full.copy(message = "Gespeichert in deinen Lieblingssongs")) },
        { Shot("tablet-profile", full, 800, 1280, tab = Tab.PROFILE) },
    )
    val only = System.getenv("SHOTS")?.toRegex()
    shots.forEach { make -> val s = make(); if (only == null || only.containsMatchIn(s.name)) { s.settle(); s.save() }; s.close() }
    kotlin.system.exitProcess(0.also { println("Fertig: ${File("build/shots").absolutePath}") })
}
