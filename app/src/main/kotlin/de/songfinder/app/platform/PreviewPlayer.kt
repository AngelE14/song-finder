package de.songfinder.app.platform

import android.app.Activity
import android.app.Application
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import de.songfinder.app.ClipPlayer
import de.songfinder.core.PlayerState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Streams one preview clip at a time. Main thread only; callbacks arrive there too.
 * [onFinished] reports once per clip: at its end, on [stop], or when another clip starts.
 * [onError] usually means that the preview URL has expired.
 */
class PreviewPlayer(
    context: Context,
    private val onFinished: (trackId: String, listenedMs: Long) -> Unit,
    private val onError: (trackId: String) -> Unit = {},
) : ClipPlayer {
    private val _state = MutableStateFlow(PlayerState())
    override val state: StateFlow<PlayerState> = _state.asStateFlow()

    private val audio = context.getSystemService(AudioManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        .setAudioAttributes(attributes)
        .setOnAudioFocusChangeListener({ change ->
            // Lower volume while something else speaks is done by the system.
            if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) pause()
        }, main)
        .build()

    private var player: MediaPlayer? = null
    private var positionMs = 0L

    private val tick = object : Runnable {
        override fun run() {
            val mp = player ?: return
            positionMs = mp.currentPosition.toLong()
            _state.value = _state.value.copy(progress = (positionMs / mp.duration.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f))
            main.postDelayed(this, 100)
        }
    }

    init {
        (context.applicationContext as Application).registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStopped(a: Activity) { if (!a.isChangingConfigurations) stop() }
            override fun onActivityCreated(a: Activity, b: Bundle?) = Unit
            override fun onActivityStarted(a: Activity) = Unit
            override fun onActivityResumed(a: Activity) = Unit
            override fun onActivityPaused(a: Activity) = Unit
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) = Unit
            override fun onActivityDestroyed(a: Activity) = Unit
        })
    }

    override fun toggle(trackId: String, url: String) {
        val s = _state.value
        when {
            player == null || s.trackId != trackId -> start(trackId, url)
            s.loading -> stop()
            s.playing -> pause()
            else -> play()
        }
    }

    override fun stop() = close(positionMs)

    private fun start(trackId: String, url: String) {
        stop()
        if (!url.startsWith("https://")) return onError(trackId)
        val mp = MediaPlayer()
        player = mp
        _state.value = PlayerState(trackId, loading = true)
        try {
            mp.setAudioAttributes(attributes)
            mp.setOnPreparedListener { play() }
            mp.setOnCompletionListener { close(it.duration.toLong()) }
            mp.setOnErrorListener { _, _, _ -> fail(trackId); true }
            mp.setDataSource(url)
            mp.prepareAsync()
        } catch (e: Exception) {
            fail(trackId)
        }
    }

    private fun play() {
        val mp = player ?: return
        if (audio.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return stop() // e.g. during a call
        mp.start()
        _state.value = _state.value.copy(playing = true, loading = false)
        main.post(tick)
    }

    private fun pause() {
        if (!_state.value.playing) return
        main.removeCallbacks(tick)
        player?.pause()
        audio.abandonAudioFocusRequest(focus)
        _state.value = _state.value.copy(playing = false)
    }

    private fun fail(trackId: String) {
        close(positionMs)
        onError(trackId)
    }

    private fun close(listenedMs: Long) {
        val mp = player ?: return
        val id = _state.value.trackId
        player = null
        positionMs = 0
        main.removeCallbacks(tick)
        mp.release()
        audio.abandonAudioFocusRequest(focus)
        _state.value = PlayerState()
        if (id != null && listenedMs > 0) onFinished(id, listenedMs)
    }
}
