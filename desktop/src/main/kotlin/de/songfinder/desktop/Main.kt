package de.songfinder.desktop

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.key.*
import androidx.compose.ui.res.loadImageBitmap
import androidx.compose.ui.res.useResource
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowState
import androidx.compose.ui.window.application
import de.songfinder.app.Controller
import de.songfinder.app.FilePicker
import de.songfinder.app.platform.fetchBytes
import de.songfinder.app.ui.SongFinderApp
import de.songfinder.app.ui.UiNav
import de.songfinder.core.engine.HybridEngine
import java.awt.Dimension
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import java.time.LocalDateTime
import java.util.Properties
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

private const val LINK = "songfinder://"
private val imageSlots = Semaphore(6)

/** Memory only: Deezer's terms forbid storing pictures. */
private suspend fun loadImage(url: String): ImageBitmap = imageSlots.withPermit {
    val bytes = fetchBytes(url, 8L shl 20)
    withContext(Dispatchers.Default) { org.jetbrains.skia.Image.makeFromEncoded(bytes).toComposeImageBitmap() }
}

private class Dialogs(private val window: Frame, private val controller: Controller) : FilePicker {
    private fun ask(title: String, mode: Int, name: String): File? =
        FileDialog(window, title, mode).apply { file = name; isVisible = true }.run { file?.let { File(directory, it) } }

    // Windows takes the pattern in the name field as a filter.
    override fun openExport() { ask("Spotify-Datenexport auswählen", FileDialog.LOAD, "*.zip;*.json")?.let { controller.importExport { it.inputStream() } } }
    override fun createDataFile(name: String) { ask("Eigene Daten sichern", FileDialog.SAVE, name)?.let { controller.writeData { it.outputStream() } } }
}

fun main(args: Array<String>) {
    val home = File(System.getenv("SONGFINDER_HOME") ?: "${System.getenv("LOCALAPPDATA") ?: System.getProperty("user.home")}/SongFinder").apply { mkdirs() }
    // There is no console, so this file is all that is left of a crash.
    val log = File(home, "app.log").apply { if (length() > 1_000_000) delete() }
    Thread.setDefaultUncaughtExceptionHandler { _, e -> log.appendText("${LocalDateTime.now()} ${e.stackTraceToString()}\n") }

    val starts = Channel<String>(Channel.UNLIMITED)
    val link = args.firstOrNull { it.startsWith(LINK) }.orEmpty()
    if (!claimInstance(home, link) { starts.trySend(it) }) return
    if (link.isNotEmpty()) starts.trySend(link)

    val version = Properties().apply { useResource("version.properties", ::load) }
    val code = version.getProperty("versionCode").toInt()
    val nav = UiNav()
    val icon = BitmapPainter(useResource("icon.png", ::loadImageBitmap))
    val state = WindowState(position = WindowPosition.PlatformDefault, size = DpSize(1100.dp, 760.dp))

    application {
        // Created in here because it belongs to the UI thread.
        val controller = remember {
            val platform = WindowsPlatform(home, CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate))
            Controller(platform, HybridEngine(), code, "1.0.$code", version.getProperty("updateUrl"))
        }
        Window(
            ::exitApplication, state, title = "Song Finder", icon = icon,
            onKeyEvent = { (it.key == Key.Escape && it.type == KeyEventType.KeyDown && nav.canGoBack).also { back -> if (back) nav.back() } },
        ) {
            LaunchedEffect(Unit) {
                window.minimumSize = Dimension(420, 600)
                controller.picker = Dialogs(window, controller)
                for (start in starts) {
                    if (start.startsWith(LINK)) controller.finishSpotifyLogin(start)
                    state.isMinimized = false
                    window.toFront()
                }
            }
            SongFinderApp(controller, ::loadImage, nav)
        }
    }
}
