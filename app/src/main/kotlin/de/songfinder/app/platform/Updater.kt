package de.songfinder.app.platform

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/** [message] is a German sentence for the user. */
class UpdateException(override val message: String, cause: Throwable? = null) : Exception(message, cause)

/** Installs a new version of this app. Only packages signed with the installed app's certificate are accepted. */
class Updater(context: Context) {
    private val context = context.applicationContext
    private val mutex = Mutex()

    fun canInstall(): Boolean = context.packageManager.canRequestPackageInstalls()

    /** System screen where the user allows this app to install packages. */
    fun openInstallPermission() = context.startActivity(
        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
    )

    /**
     * Downloads, checks and installs. On success Android normally ends this process, so the call may never return.
     * [onProgress] gets 0..1 from a background thread; 1 means that the installation is running.
     */
    suspend fun update(apkUrl: String, sha256: String, onProgress: (Float) -> Unit) = mutex.withLock {
        if (!canInstall()) {
            runCatching { openInstallPermission() }
            throw UpdateException("Bitte erlaube Song Finder das Installieren von Updates und tippe dann noch einmal auf Aktualisieren.")
        }
        val apk = File(context.cacheDir, "update.apk")
        try {
            runInterruptible(Dispatchers.IO) {
                download(apkUrl, sha256, apk, onProgress)
                verify(apk)
            }
            onProgress(1f)
            install(apk)
        } catch (e: IOException) {
            throw UpdateException("Das Update konnte nicht geladen werden. Prüfe die Internetverbindung und den freien Speicher.", e)
        } catch (e: RuntimeException) { // the installer reports some device policies only this way
            if (e is CancellationException) throw e
            throw UpdateException("Das Update konnte nicht installiert werden.", e)
        } finally {
            apk.delete()
        }
    }

    private fun download(url: String, sha256: String, target: File, onProgress: (Float) -> Unit) {
        val digest = MessageDigest.getInstance("SHA-256")
        var percent = 0L
        target.outputStream().use { out ->
            readHttps(url, 200L shl 20) { chunk, n, done, total ->
                out.write(chunk, 0, n)
                digest.update(chunk, 0, n)
                val now = if (total > 0) done * 100 / total else 0
                if (now > percent) { percent = now; onProgress(now / 100f) }
            }
        }
        val actual = digest.digest().joinToString("") { "%02x".format(it) }
        if (!actual.equals(sha256.trim(), ignoreCase = true)) throw UpdateException("Das Update ist beschädigt und wurde verworfen.")
    }

    // GET_SIGNATURES instead of GET_SIGNING_CERTIFICATES: for APK files Android 9 fills only the former.
    @Suppress("DEPRECATION")
    @SuppressLint("PackageManagerGetSignatures")
    private fun verify(apk: File) {
        val pm = context.packageManager
        fun certificates(p: PackageInfo?) = p?.signatures?.map { it.toCharsString() }?.toSet().orEmpty()
        val new = pm.getPackageArchiveInfo(apk.path, PackageManager.GET_SIGNATURES)
        if (new?.packageName != context.packageName) throw UpdateException("Die geladene Datei ist kein Update für Song Finder.")
        val expected = certificates(pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES))
        if (expected.isEmpty() || certificates(new) != expected) {
            throw UpdateException("Das Update ist anders signiert als die installierte App und wurde verworfen.")
        }
    }

    private suspend fun install(apk: File) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            setSize(apk.length())
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        val result = CompletableDeferred<String?>().also { results[id] = it }
        try {
            runInterruptible(Dispatchers.IO) {
                installer.openSession(id).use { session ->
                    session.openWrite("base.apk", 0, apk.length()).use { out ->
                        apk.inputStream().use { it.copyTo(out) }
                        session.fsync(out)
                    }
                    // The system adds the result to the intent, so it has to be mutable. It names our receiver explicitly.
                    val flags = PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
                    session.commit(PendingIntent.getBroadcast(context, id, Intent(context, InstallResultReceiver::class.java), flags).intentSender)
                }
            }
            // Android reports nothing when the user simply leaves the confirmation dialog.
            val error = withTimeoutOrNull(5 * 60_000L) { result.await() ?: "" } ?: "Die Installation wurde nicht bestätigt."
            if (error.isNotEmpty()) throw UpdateException(error)
        } finally {
            results.remove(id)
            runCatching { installer.abandonSession(id) } // no-op or exception once the session has ended
        }
    }

    internal companion object {
        /** Open sessions; completed with null on success, else with a message. */
        val results = ConcurrentHashMap<Int, CompletableDeferred<String?>>()
    }
}

/** Receives the state of an install session. Not exported. */
class InstallResultReceiver : BroadcastReceiver() {
    @SuppressLint("UnsafeIntentLaunch") // the inner intent comes from the system's installer
    override fun onReceive(context: Context, intent: Intent) {
        val result = Updater.results[intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)]
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            @Suppress("DEPRECATION") val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
            runCatching { context.startActivity(confirm!!.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                .onFailure { result?.complete("Android konnte die Bestätigung nicht öffnen.") }
            return
        }
        result?.complete(
            when (status) {
                PackageInstaller.STATUS_SUCCESS -> null
                PackageInstaller.STATUS_FAILURE_ABORTED -> "Die Installation wurde abgebrochen."
                PackageInstaller.STATUS_FAILURE_BLOCKED -> "Die Installation wurde vom Gerät blockiert, zum Beispiel durch Play Protect."
                PackageInstaller.STATUS_FAILURE_CONFLICT -> "Das Update passt nicht zur installierten App. Sie ist anders signiert oder neuer."
                PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> "Das Update läuft nicht auf diesem Gerät."
                PackageInstaller.STATUS_FAILURE_INVALID -> "Das Update ist beschädigt."
                PackageInstaller.STATUS_FAILURE_STORAGE -> "Für das Update ist nicht genug Speicher frei."
                else -> "Das Update konnte nicht installiert werden."
            },
        )
    }
}
