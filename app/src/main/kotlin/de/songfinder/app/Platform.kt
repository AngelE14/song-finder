package de.songfinder.app

import de.songfinder.core.AudioAnalyzer
import de.songfinder.core.PlayerState
import de.songfinder.core.Store
import de.songfinder.core.spotify.SecretStore
import kotlinx.coroutines.flow.StateFlow

/** What the [Controller] needs from the operating system. Implemented once for Android and once for Windows. */
interface Platform {
    val store: Store
    val secrets: SecretStore
    val analyzer: AudioAnalyzer
    /** [onFinished] reports once per clip how long it was heard. Both callbacks arrive on the main thread. */
    fun player(onFinished: (trackId: String, listenedMs: Long) -> Unit, onError: (trackId: String) -> Unit): ClipPlayer
    /** Opens a link outside the app. Throws when nothing can open it. */
    fun browse(url: String)
    /** Downloads, checks and installs a new version; may end the app. Failures carry a German message. */
    suspend fun update(url: String, sha256: String, onProgress: (Float) -> Unit)
}

/** Plays one preview clip at a time. Main thread only. */
interface ClipPlayer {
    val state: StateFlow<PlayerState>
    fun toggle(trackId: String, url: String)
    fun stop()
}
