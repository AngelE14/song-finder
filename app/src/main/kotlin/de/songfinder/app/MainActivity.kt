package de.songfinder.app

import android.app.Application
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.graphics.asImageBitmap
import de.songfinder.app.platform.AndroidPlatform
import de.songfinder.app.platform.Images
import de.songfinder.app.ui.SongFinderApp
import de.songfinder.app.ui.UiNav
import de.songfinder.core.engine.HybridEngine

class SongFinderApplication : Application() {
    val controller by lazy { Controller(AndroidPlatform(this), HybridEngine(), BuildConfig.VERSION_CODE, BuildConfig.VERSION_NAME, BuildConfig.UPDATE_BASE_URL) }
    val images by lazy { Images() }
    /** Survives rotation, like the rest of the app state. */
    val nav by lazy { UiNav() }
}

class MainActivity : ComponentActivity(), FilePicker {
    private val app get() = application as SongFinderApplication

    private val openExportFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) app.controller.importExport { contentResolver.openInputStream(uri) }
    }
    private val createDataFile = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) app.controller.writeData { contentResolver.openOutputStream(uri, "wt") }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        app.controller.picker = this
        setContent {
            BackHandler(enabled = app.nav.canGoBack) { app.nav.back() }
            SongFinderApp(app.controller, { url -> app.images.load(url, 500)?.asImageBitmap() }, app.nav)
        }
        if (savedInstanceState == null) handle(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    private fun handle(intent: Intent) {
        val data = intent.data ?: return
        if (data.scheme == "songfinder") app.controller.finishSpotifyLogin(data.toString())
    }

    override fun openExport() = openExportFile.launch(arrayOf("application/zip", "application/json", "application/octet-stream"))
    override fun createDataFile(name: String) = createDataFile.launch(name)

    override fun onDestroy() {
        if (app.controller.picker === this) app.controller.picker = null
        super.onDestroy()
    }
}
