package de.songfinder.app.platform

import android.content.Context
import android.content.Intent
import android.net.Uri
import de.songfinder.app.Platform

class AndroidPlatform(private val context: Context) : Platform {
    override val store = SqliteStore(context)
    override val secrets = KeystoreSecrets(context)
    override val analyzer = PreviewAudioAnalyzer()
    private val updater = Updater(context)

    override fun player(onFinished: (String, Long) -> Unit, onError: (String) -> Unit) = PreviewPlayer(context, onFinished, onError)
    override fun browse(url: String) = context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    override suspend fun update(url: String, sha256: String, onProgress: (Float) -> Unit) = updater.update(url, sha256, onProgress)
}
