package de.songfinder.app

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import de.songfinder.app.platform.*
import de.songfinder.core.*
import de.songfinder.core.catalog.*
import de.songfinder.core.engine.RankRequest
import de.songfinder.core.engine.TasteEngine
import de.songfinder.core.engine.TasteModel
import de.songfinder.core.importer.ExportParser
import de.songfinder.core.net.UrlHttp
import de.songfinder.core.spotify.*
import de.songfinder.core.update.UpdateChecker
import de.songfinder.core.update.UpdateInfo
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private const val APP_SEEDS = "set.seeds"
private val spotifyOrigins = setOf(Origin.SPOTIFY_LIKED, Origin.SPOTIFY_PLAYLIST, Origin.SPOTIFY_ALBUM, Origin.SPOTIFY_TOP, Origin.SPOTIFY_RECENT)

/** Screens the controller can't open itself because they need an Activity. */
interface FilePicker {
    fun openExport()
    fun createDataFile(name: String)
}

/** Connects UI, engine, catalogue and storage. All state changes happen on the main thread. */
class Controller(
    private val context: Context,
    private val engine: TasteEngine,
    private val versionCode: Int,
    private val versionName: String,
    updateBaseUrl: String,
) : AppActions {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val json = Json { ignoreUnknownKeys = true }
    private val http = UrlHttp()
    private val store: Store = SqliteStore(context)
    private val musicBrainz = MusicBrainzTags(http, store)

    private val mutable = MutableStateFlow(AppState())
    override val state: StateFlow<AppState> = mutable.asStateFlow()
    private val settings get() = mutable.value.settings

    private val catalog: Catalog = DeezerCatalog(
        http, store, PreviewAudioAnalyzer(), musicBrainz, { settings.audioAnalysis },
        ListenBrainz(http, store, musicBrainz), { settings.exploration },
    )
    private val recommender = Recommender(catalog, store)
    private val auth = SpotifyAuth(http, KeystoreSecrets(context), { settings.spotifyClientId })
    private val spotify = SpotifyApi(http, auth)
    private val checker = updateBaseUrl.takeIf { it.isNotBlank() }?.let { UpdateChecker(http, it) }
    private val updater = Updater(context)
    private var update: UpdateInfo? = null

    private val player = PreviewPlayer(context, ::onPreviewEnded, onError = { say("Die Hörprobe lässt sich nicht abspielen.") })

    var picker: FilePicker? = null

    private var model: TasteModel? = null
    /** Tags and audio values for imported songs, which arrive without any. */
    private val enriched = HashMap<String, TrackFeatures>()
    private var homeJob: Job? = null
    private var finderJob: Job? = null
    private var searchJob: Job? = null
    private var enrichJob: Job? = null
    private var similarJob: Job? = null
    private var lastRated: Recommendation? = null
    private var playing: Track? = null

    init {
        scope.launch { player.state.collect { p -> mutable.update { it.copy(player = p) } } }
        scope.launch {
            val loaded = io {
                SettingsState(
                    exploration = store.get("set.exploration")?.toDoubleOrNull() ?: 0.35,
                    spotifyClientId = store.get("set.clientId").orEmpty(),
                    spotifyName = store.get("set.spotifyName").orEmpty(),
                    spotifyConnected = auth.connected,
                    lastImport = store.get("set.lastImport"),
                    seeds = store.get(APP_SEEDS)?.let { runCatching { json.decodeFromString<SeedPreferences>(it) }.getOrNull() } ?: SeedPreferences(),
                    audioAnalysis = store.get("set.audio") != "off",
                    autoPlay = store.get("set.autoplay") != "off",
                    versionName = versionName,
                ) to (store.get("set.onboarded") == "yes")
            }
            mutable.update { it.copy(settings = loaded.first, onboarded = loaded.second) }
            refit()
            mutable.update { it.copy(ready = true) }
            if (loaded.second) refreshHome()
            enrich()
            if (checker != null) check(silent = true)
        }
    }

    private suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.IO) { block() }
    private fun say(text: String) = mutable.update { it.copy(message = text) }
    override fun messageShown() = mutable.update { it.copy(message = null) }
    private fun settings(change: SettingsState.() -> SettingsState) = mutable.update { it.copy(settings = it.settings.change()) }
    private fun home(change: HomeState.() -> HomeState) = mutable.update { it.copy(home = it.home.change()) }
    private fun finder(change: FinderState.() -> FinderState) = mutable.update { it.copy(finder = it.finder.change()) }
    private fun persist(key: String, value: String) = scope.launch { io { store.put(key, value, System.currentTimeMillis()) } }

    private suspend fun refit() {
        val seeds = settings.seeds
        val known = HashMap(enriched)
        val (fitted, counts) = withContext(Dispatchers.Default) {
            val all = store.allFeedback().map { f ->
                known[f.track.key]?.takeIf { f.features.tags.isEmpty() }?.let { f.copy(features = it) } ?: f
            }
            val (own, imported) = all.partition { it.origin == Origin.APP || it.origin == Origin.MANUAL }
            val fitted = engine.fit(all, seeds, System.currentTimeMillis())
            (fitted to fitted.profile()) to (own.distinctBy { it.track.key }.size to imported.distinctBy { it.track.key }.size)
        }
        model = fitted.first
        mutable.update { it.copy(profile = fitted.second) }
        settings { copy(ratedCount = counts.first, importedCount = counts.second) }
    }

    private fun enrich() {
        if (enrichJob?.isActive == true) return
        enrichJob = scope.launch {
            val open = io {
                store.allFeedback().filter { it.features.tags.isEmpty() && it.track.key !in enriched }
                    .sortedByDescending { it.strength }.map { it.track }.distinctBy { it.key }.take(300)
            }
            var fresh = 0
            for (track in open) {
                val features = attempt { catalog.features(track) } ?: continue
                enriched[track.key] = features
                if (++fresh % 25 == 0) refit()
            }
            if (fresh % 25 != 0) refit()
        }
    }

    private suspend fun <T> attempt(block: suspend () -> T): T? =
        try { block() } catch (e: CancellationException) { throw e } catch (e: Exception) { null }

    private fun errorText(e: Exception) =
        if (e is CatalogException) e.message ?: "Die Musikdaten sind gerade nicht erreichbar." else "Etwas ist schiefgelaufen. Versuch es noch einmal."

    override fun refreshHome() {
        if (homeJob?.isActive == true) return
        homeJob = scope.launch {
            home { copy(loading = true, error = null) }
            try {
                val current = model ?: return@launch
                val exclude = queueKeys()
                val forYou = recommender.recommend(current, 11, settings.exploration, discovery = false, exclude = exclude)
                home { copy(highlight = forYou.firstOrNull(), forYou = forYou.drop(1)) }
                val discover = recommender.recommend(current, 10, settings.exploration, discovery = true, exclude = exclude + forYou.map { it.track.key })
                val rated = io { store.allFeedback().map { normalizeName(it.track.artist) }.toSet() }
                val artists = discover.map { it.track }.distinctBy { normalizeName(it.artist) }
                    .filter { normalizeName(it.artist) !in rated }.take(8).map { Artist(it.artistId, it.artist, it.coverUrl) }
                home { copy(discover = discover, newArtists = artists, error = if (forYou.isEmpty() && discover.isEmpty()) "Keine neuen Songs gefunden." else null) }
                val time = System.currentTimeMillis()
                io { (forYou + discover).forEach { store.markShown(it.track.key, time) } }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                home { copy(error = errorText(e)) }
            } finally {
                home { copy(loading = false) }
            }
        }
    }

    private fun queueKeys(): Set<String> = mutable.value.finder.let { f -> (listOfNotNull(f.current) + f.upcoming).map { it.track.key }.toSet() }

    override fun loadFinder() {
        if (finderJob?.isActive == true) return
        finderJob = scope.launch {
            finder { copy(loading = current == null, error = null) }
            try {
                val current = model ?: return@launch
                val found = recommender.recommend(current, 10, settings.exploration, mutable.value.finder.discoveryMode, exclude = queueKeys())
                finder { copy(upcoming = upcoming + found) }
                if (mutable.value.finder.current == null) next()
                if (mutable.value.finder.current == null) finder { copy(error = "Keine neuen Songs gefunden. Bewerte ein paar Songs oder erhöhe die Entdeckungsfreude.") }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (mutable.value.finder.current == null) finder { copy(error = errorText(e)) }
            } finally {
                finder { copy(loading = false) }
            }
        }
    }

    private fun next() = show(mutable.value.finder.upcoming.firstOrNull(), mutable.value.finder.upcoming.drop(1))

    private fun stopPreview() {
        player.stop()
        playing = null
        mutable.update { it.copy(player = PlayerState()) }
    }

    private fun show(rec: Recommendation?, upcoming: List<Recommendation>) {
        stopPreview()
        finder { copy(current = rec, upcoming = upcoming, similar = emptyList()) }
        similarJob?.cancel()
        if (rec == null) return
        similarJob = scope.launch {
            io { store.markShown(rec.track.key, System.currentTimeMillis()) }
            val similar = attempt { catalog.artistRadio(Artist(rec.track.artistId, rec.track.artist)) }.orEmpty()
            finder { copy(similar = similar.filter { it.key != rec.track.key }.distinctBy { it.key }.take(8)) }
        }
    }

    override fun setDiscoveryMode(on: Boolean) {
        finderJob?.cancel()
        player.stop()
        finder { FinderState(discoveryMode = on) }
        loadFinder()
    }

    override fun react(reaction: Reaction) {
        val rec = mutable.value.finder.current ?: return
        lastRated = rec
        finder { copy(canUndo = true) }
        // The verdict says it all; with auto play, having heard it is no extra sign of liking.
        playing = null
        next()
        if (reaction == Reaction.SAVE) saveToSpotify(rec.track)
        scope.launch {
            record(rec.track, rec.features, reaction, Origin.APP, rec)
            rerankQueue()
            if (mutable.value.finder.upcoming.size < 4) loadFinder()
        }
    }

    /** The queued songs were chosen before this reaction, so order them again with what is known now. */
    private suspend fun rerankQueue() {
        val current = model ?: return
        val queue = mutable.value.finder.upcoming
        if (queue.size < 2) return
        val time = System.currentTimeMillis()
        val request = RankRequest(
            queue.map { Candidate(it.track, it.features, it.strategy, it.signals["collaborative"] ?: 0.0) },
            limit = queue.size, exploration = settings.exploration, nowMs = time, hour = hourOf(time),
        )
        val ranked = withContext(Dispatchers.Default) { current.rank(request) }
        val reasons = queue.associate { it.track.id to it.reason }
        // Only apply if the queue did not move on meanwhile.
        if (mutable.value.finder.upcoming === queue) finder { copy(upcoming = ranked.map { it.copy(reason = reasons[it.track.id] ?: it.reason) }) }
    }

    private suspend fun record(track: Track, features: TrackFeatures, reaction: Reaction, origin: Origin, rec: Recommendation?) {
        val time = System.currentTimeMillis()
        io {
            // A newer verdict replaces the older one; plays add up.
            if (reaction != Reaction.PLAY && reaction != Reaction.REPLAY) store.removeAppFeedback(track.key)
            store.addFeedback(
                Feedback(
                    track, features, reaction, origin, time, hour = hourOf(time), signals = rec?.signals.orEmpty(),
                    predicted = rec?.score, strategy = rec?.strategy?.name.orEmpty(),
                ),
            )
            store.markShown(track.key, time)
        }
        refit()
        // Tags that were not there in time are fetched now, so this reaction still teaches something.
        if (features.tags.isEmpty()) enrich()
    }

    private fun known(track: Track): Recommendation? = mutable.value.run {
        (listOfNotNull(home.highlight, finder.current) + home.forYou + home.discover + finder.upcoming).firstOrNull { it.track.key == track.key }
    }

    override fun rate(track: Track, reaction: Reaction) {
        val rec = known(track)
        if (reaction == Reaction.SAVE) saveToSpotify(track)
        scope.launch {
            val features = rec?.features ?: withTimeoutOrNull(8_000) { attempt { catalog.features(track) } } ?: TrackFeatures()
            record(track, features, reaction, if (rec == null) Origin.MANUAL else Origin.APP, rec)
        }
    }

    override fun undo() {
        val rec = lastRated ?: return
        lastRated = null
        val f = mutable.value.finder
        show(rec, listOfNotNull(f.current) + f.upcoming)
        finder { copy(canUndo = false) }
        scope.launch {
            io { store.removeAppFeedback(rec.track.key) }
            refit()
        }
    }

    override fun openInFinder(rec: Recommendation) {
        val f = mutable.value.finder
        show(rec, (listOfNotNull(f.current) + f.upcoming).filter { it.track.key != rec.track.key })
    }

    override fun togglePreview(track: Track) {
        if (mutable.value.player.trackId == track.id) return player.toggle(track.id, "")
        player.stop()
        playing = track
        mutable.update { it.copy(player = PlayerState(track.id, loading = true)) }
        scope.launch {
            // Preview links expire, so ask for a fresh one and fall back to the stored link.
            val url = attempt { catalog.refresh(track).previewUrl }?.takeIf { it.isNotEmpty() } ?: track.previewUrl
            if (playing?.id != track.id) return@launch
            if (url.isEmpty()) {
                mutable.update { it.copy(player = PlayerState()) }
                say("Für diesen Song gibt es keine Hörprobe.")
            } else {
                player.toggle(track.id, url)
            }
        }
    }

    /** Listening to most of a preview is a weak like, listening again a stronger one. */
    private fun onPreviewEnded(trackId: String, listenedMs: Long) {
        val track = playing?.takeIf { it.id == trackId } ?: return
        if (listenedMs < 20_000) return
        val rec = known(track)
        scope.launch {
            val again = io { store.allFeedback().any { it.track.key == track.key && it.reaction == Reaction.PLAY && it.origin == Origin.APP } }
            record(track, rec?.features ?: TrackFeatures(), if (again) Reaction.REPLAY else Reaction.PLAY, Origin.APP, rec)
        }
    }

    private fun browse(url: String) {
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure { say("Auf dem Gerät gibt es keine App, die den Link öffnen kann.") }
    }

    override fun openInSpotify(track: Track) {
        scope.launch {
            val uri = track.spotifyUri.ifEmpty { if (settings.spotifyConnected) attempt { spotify.findUri(track) }.orEmpty() else "" }
            val link = if (uri.startsWith("spotify:track:")) {
                "https://open.spotify.com/track/${uri.substringAfterLast(':')}"
            } else {
                "https://open.spotify.com/search/${Uri.encode("${track.artist} ${track.title}")}"
            }
            browse(link)
        }
    }

    private fun saveToSpotify(track: Track) {
        if (!settings.spotifyConnected) return say("In Song Finder gespeichert.")
        scope.launch {
            val saved = attempt {
                val uri = track.spotifyUri.ifEmpty { spotify.findUri(track) ?: return@attempt false }
                spotify.save(listOf(uri))
                true
            }
            say(if (saved == true) "Bei Spotify gespeichert." else "In Song Finder gespeichert. Bei Spotify hat es nicht geklappt.")
        }
    }

    override fun search(query: String) {
        searchJob?.cancel()
        mutable.update { it.copy(search = if (query.isBlank()) SearchState() else it.search.copy(query = query, loading = true, error = null)) }
        if (query.isBlank()) return
        searchJob = scope.launch {
            try {
                val tracks = catalog.searchTracks(query)
                val artists = catalog.searchArtists(query)
                mutable.update { it.copy(search = SearchState(query, tracks = tracks, artists = artists)) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                mutable.update { it.copy(search = SearchState(query, error = errorText(e))) }
            }
        }
    }

    override fun setSeeds(seeds: SeedPreferences) {
        settings { copy(seeds = seeds) }
        persist(APP_SEEDS, json.encodeToString(seeds))
        scope.launch { refit() }
    }

    override fun finishOnboarding() {
        mutable.update { it.copy(onboarded = true) }
        persist("set.onboarded", "yes")
        scope.launch { refit(); refreshHome() }
    }

    override fun setExploration(value: Double) {
        settings { copy(exploration = value) }
        persist("set.exploration", value.toString())
    }

    override fun setAudioAnalysis(on: Boolean) {
        settings { copy(audioAnalysis = on) }
        persist("set.audio", if (on) "on" else "off")
    }

    override fun setAutoPlay(on: Boolean) {
        settings { copy(autoPlay = on) }
        persist("set.autoplay", if (on) "on" else "off")
        if (!on) stopPreview()
    }

    override fun setSpotifyClientId(id: String) {
        settings { copy(spotifyClientId = id.trim()) }
        persist("set.clientId", id.trim())
    }

    override fun connectSpotify() {
        if (settings.spotifyClientId.isBlank()) return say("Trag zuerst deine Spotify Client ID ein.")
        browse(auth.beginLogin())
    }

    fun finishSpotifyLogin(callback: Uri) {
        scope.launch {
            try {
                auth.finishLogin(callback.toString())
                val name = attempt { spotify.me().second }.orEmpty()
                persist("set.spotifyName", name)
                settings { copy(spotifyConnected = true, spotifyName = name) }
                importSpotify()
            } catch (e: SpotifyException) {
                say(e.message ?: "Die Anmeldung bei Spotify hat nicht geklappt.")
            }
        }
    }

    override fun disconnectSpotify() {
        auth.disconnect()
        settings { copy(spotifyConnected = false, spotifyName = "") }
    }

    override fun importSpotify() {
        if (settings.importProgress != null) return
        settings { copy(importProgress = "Import startet …") }
        scope.launch {
            try {
                val result = SpotifyImporter(spotify).import { step -> scope.launch { if (settings.importProgress != null) settings { copy(importProgress = step) } } }
                // Keep the old import if nothing came back, e.g. without network.
                if (result.feedback.isNotEmpty()) {
                    io { store.removeFeedback(spotifyOrigins); store.addFeedback(result.feedback) }
                }
                addSeedArtists(result.seeds.artists.take(30))
                imported((listOf(result.summary) + result.warnings).joinToString(". "))
            } catch (e: SpotifyException) {
                say(e.message ?: "Der Import hat nicht geklappt.")
            } finally {
                settings { copy(importProgress = null, spotifyConnected = auth.connected) }
            }
        }
    }

    private suspend fun addSeedArtists(artists: List<Artist>) {
        val seeds = settings.seeds.let { s -> s.copy(artists = (s.artists + artists).distinctBy { normalizeName(it.name) }) }
        settings { copy(seeds = seeds) }
        io { store.put(APP_SEEDS, json.encodeToString(seeds), System.currentTimeMillis()) }
    }

    private suspend fun imported(summary: String) {
        settings { copy(lastImport = summary) }
        persist("set.lastImport", summary)
        say(summary)
        refit()
        enrich()
    }

    override fun pickExportFile() { picker?.openExport() }

    fun importExport(resolver: ContentResolver, uri: Uri) {
        if (settings.importProgress != null) return
        settings { copy(importProgress = "Datei wird gelesen …") }
        scope.launch {
            try {
                val result = io { resolver.openInputStream(uri) }!!.use { input ->
                    ExportParser().parse(input) { step -> scope.launch { if (settings.importProgress != null) settings { copy(importProgress = step) } } }
                }
                if (result.feedback.isNotEmpty()) {
                    io { store.removeFeedback(setOf(Origin.SPOTIFY_EXPORT)); store.addFeedback(result.feedback) }
                }
                imported((listOf("${result.songs} Songs aus dem Datenexport importiert") + result.warnings).joinToString(". "))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                say(e.message ?: "Die Datei konnte nicht gelesen werden.")
            } finally {
                settings { copy(importProgress = null) }
            }
        }
    }

    private fun clearScreens() {
        lastRated = null
        player.stop()
        homeJob?.cancel()
        finderJob?.cancel()
        similarJob?.cancel()
        mutable.update { it.copy(home = HomeState(), finder = FinderState(discoveryMode = it.finder.discoveryMode)) }
    }

    override fun resetRecommendations() {
        clearScreens()
        scope.launch {
            io { store.clearShown(); store.removeFeedback(setOf(Origin.APP, Origin.MANUAL)) }
            refit()
            say("Empfehlungen wurden zurückgesetzt.")
            refreshHome()
        }
    }

    override fun deleteImported() {
        enrichJob?.cancel()
        scope.launch {
            io { store.removeFeedback(spotifyOrigins + Origin.SPOTIFY_EXPORT) }
            settings { copy(lastImport = null) }
            io { store.remove("set.lastImport") }
            refit()
            say("Importierte Daten wurden gelöscht.")
        }
    }

    override fun deleteEverything() {
        clearScreens()
        enrichJob?.cancel()
        searchJob?.cancel()
        scope.launch {
            io { auth.disconnect(); store.clearAll() }
            enriched.clear()
            mutable.update { AppState(ready = true, settings = SettingsState(versionName = versionName), update = it.update) }
            refit()
        }
    }

    override fun exportOwnData() { picker?.createDataFile("song-finder-daten.json") }

    fun writeData(resolver: ContentResolver, uri: Uri) {
        scope.launch {
            val ok = attempt {
                io {
                    val data = """{"seeds":${json.encodeToString(settings.seeds)},"shown":${json.encodeToString(store.shown())},"feedback":${json.encodeToString(store.allFeedback())}}"""
                    resolver.openOutputStream(uri, "wt")!!.use { it.write(data.toByteArray()) }
                }
            }
            say(if (ok != null) "Deine Daten wurden gespeichert." else "Die Datei konnte nicht geschrieben werden.")
        }
    }

    override fun checkForUpdate() {
        if (checker == null) return say("Diese Version hat keine Update-Adresse.")
        scope.launch { check(silent = false) }
    }

    private fun updateState(state: UpdateState) = mutable.update { it.copy(update = state) }

    private suspend fun check(silent: Boolean) {
        if (mutable.value.update is UpdateState.Downloading) return
        if (!silent) updateState(UpdateState.Checking)
        try {
            val found = checker?.check(versionCode)
            update = found
            updateState(
                when {
                    found != null -> UpdateState.Available(found.versionName, found.notes)
                    silent -> UpdateState.Idle
                    else -> UpdateState.UpToDate
                },
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            updateState(if (silent) UpdateState.Idle else UpdateState.Failed(e.message ?: "Die Suche nach Updates hat nicht geklappt."))
        }
    }

    override fun installUpdate() {
        val info = update ?: return
        if (mutable.value.update is UpdateState.Downloading) return
        updateState(UpdateState.Downloading(0f))
        scope.launch {
            try {
                updater.update(info.apkUrl, info.sha256) { updateState(UpdateState.Downloading(it)) }
                updateState(UpdateState.Idle)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                say(e.message ?: "Das Update hat nicht geklappt.")
                updateState(UpdateState.Available(info.versionName, info.notes))
            }
        }
    }
}
