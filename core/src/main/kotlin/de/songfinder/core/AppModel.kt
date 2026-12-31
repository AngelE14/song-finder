package de.songfinder.core

import kotlinx.coroutines.flow.StateFlow

/** Everything the UI shows. The UI only reads this and calls [AppActions]. */
data class AppState(
    val ready: Boolean = false,
    /** False until the user picked artists/genres, imported, or skipped. */
    val onboarded: Boolean = false,
    val home: HomeState = HomeState(),
    val finder: FinderState = FinderState(),
    val profile: ProfileSnapshot? = null,
    val settings: SettingsState = SettingsState(),
    val update: UpdateState = UpdateState.Idle,
    val player: PlayerState = PlayerState(),
    val search: SearchState = SearchState(),
    /** One-line German message for a snackbar; cleared with [AppActions.messageShown]. */
    val message: String? = null,
)

data class HomeState(
    val loading: Boolean = false,
    val error: String? = null,
    val highlight: Recommendation? = null,
    val forYou: List<Recommendation> = emptyList(),
    val discover: List<Recommendation> = emptyList(),
    val newArtists: List<Artist> = emptyList(),
)

data class FinderState(
    val loading: Boolean = false,
    val error: String? = null,
    val current: Recommendation? = null,
    val upcoming: List<Recommendation> = emptyList(),
    val similar: List<Track> = emptyList(),
    val discoveryMode: Boolean = false,
    val canUndo: Boolean = false,
)

data class SearchState(
    val query: String = "", val loading: Boolean = false, val error: String? = null,
    val tracks: List<Track> = emptyList(), val artists: List<Artist> = emptyList(),
)

data class PlayerState(val trackId: String? = null, val playing: Boolean = false, val loading: Boolean = false, val progress: Float = 0f)

data class SettingsState(
    val exploration: Double = 0.35,
    val spotifyClientId: String = "",
    val spotifyConnected: Boolean = false,
    val spotifyName: String = "",
    /** Non-null while importing, e.g. "Playlists: 120 Songs". */
    val importProgress: String? = null,
    val lastImport: String? = null,
    val seeds: SeedPreferences = SeedPreferences(),
    /** Measure preview clips on the device. */
    val audioAnalysis: Boolean = true,
    /** Start the preview when the finder shows a song. */
    val autoPlay: Boolean = true,
    val versionName: String = "",
    val ratedCount: Int = 0,
    val importedCount: Int = 0,
)

sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data object UpToDate : UpdateState
    data class Available(val versionName: String, val notes: String) : UpdateState
    data class Downloading(val progress: Float) : UpdateState
    data class Failed(val message: String) : UpdateState
}

interface AppActions {
    val state: StateFlow<AppState>
    fun refreshHome()
    fun loadFinder()
    fun setDiscoveryMode(on: Boolean)
    /** Reaction to the finder's current song; moves on to the next one. */
    fun react(reaction: Reaction)
    /** Reaction to any song elsewhere (home, search, similar). */
    fun rate(track: Track, reaction: Reaction)
    fun undo()
    fun openInFinder(rec: Recommendation)
    fun togglePreview(track: Track)
    fun openInSpotify(track: Track)
    fun search(query: String)
    fun setSeeds(seeds: SeedPreferences)
    fun finishOnboarding()
    fun setExploration(value: Double)
    fun setAudioAnalysis(on: Boolean)
    fun setAutoPlay(on: Boolean)
    fun setSpotifyClientId(id: String)
    fun connectSpotify()
    fun disconnectSpotify()
    fun importSpotify()
    /** Opens the system file picker for a Spotify data export (ZIP or JSON). */
    fun pickExportFile()
    /** Forget shown songs and reactions made in the app; keeps imports. */
    fun resetRecommendations()
    fun deleteImported()
    fun deleteEverything()
    /** Writes all stored data as JSON to a file the user picks. */
    fun exportOwnData()
    fun checkForUpdate()
    fun installUpdate()
    fun messageShown()
}

/** Tags offered in onboarding; also the vocabulary for tag search. */
val GENRES = listOf(
    "pop", "indie pop", "synthpop", "hip hop", "trap", "deutschrap", "drill", "lo-fi", "r&b", "soul", "neo soul", "funk", "disco",
    "house", "deep house", "techno", "melodic techno", "trance", "drum and bass", "dubstep", "electronic", "ambient", "downtempo", "trip hop",
    "rock", "alternative rock", "indie rock", "punk", "metal", "metalcore", "shoegaze", "post-rock", "grunge",
    "jazz", "blues", "classical", "neoclassical", "folk", "singer-songwriter", "country", "reggae", "dancehall", "afrobeats",
    "latin", "reggaeton", "k-pop", "phonk", "hyperpop",
)
