package de.songfinder.desktop

import de.songfinder.app.Platform
import de.songfinder.app.platform.readHttps
import de.songfinder.core.update.UpdateException
import de.songfinder.core.update.sha256
import java.awt.Desktop
import java.io.File
import java.io.IOException
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import kotlin.system.exitProcess
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import org.sqlite.SQLiteErrorCode
import org.sqlite.SQLiteException

/** A damaged database would keep the app from ever starting again, so it is set aside and a new one begun. */
internal fun openStore(file: File) = try {
    JdbcStore(file)
} catch (e: SQLiteException) {
    if (e.resultCode != SQLiteErrorCode.SQLITE_NOTADB && e.resultCode != SQLiteErrorCode.SQLITE_CORRUPT) throw e
    for (end in listOf("", "-wal", "-shm")) File(file.path + end).takeIf { it.exists() }
        ?.let { Files.move(it.toPath(), Path.of("${file.path}.damaged$end"), StandardCopyOption.REPLACE_EXISTING) }
    JdbcStore(file)
}

class WindowsPlatform(home: File, private val scope: CoroutineScope) : Platform {
    override val store = openStore(File(home, "songfinder.db"))
    override val secrets = DpapiSecrets(File(home, "secrets"))
    override val analyzer = Mp3Analyzer()
    private val updates = File(home, "update").also { it.deleteRecursively() }

    override fun player(onFinished: (String, Long) -> Unit, onError: (String) -> Unit) = DesktopPlayer(scope, onFinished, onError)
    override fun browse(url: String) = Desktop.getDesktop().browse(URI(url))

    /** Downloads the installer, starts it and ends the app; the installer starts the new version. */
    override suspend fun update(url: String, sha256: String, onProgress: (Float) -> Unit) {
        val setup = File(updates, "song-finder-setup.exe")
        try {
            runInterruptible(Dispatchers.IO) {
                updates.mkdirs()
                var percent = 0L
                setup.outputStream().use { out ->
                    readHttps(url, 500L shl 20) { chunk, n, done, total ->
                        out.write(chunk, 0, n)
                        val now = if (total > 0) done * 100 / total else 0
                        if (now > percent) { percent = now; onProgress(now / 100f) }
                    }
                }
                if (!sha256(setup).equals(sha256, ignoreCase = true)) throw UpdateException("Das Update ist beschädigt und wurde verworfen.")
                // Shows only a progress window, and a message if something goes wrong.
                ProcessBuilder(setup.path, "/SILENT", "/NORESTART").start()
            }
        } catch (e: IOException) {
            throw UpdateException("Das Update konnte nicht geladen oder gestartet werden. Prüfe die Internetverbindung und den freien Speicher.", e)
        }
        exitProcess(0)
    }
}
