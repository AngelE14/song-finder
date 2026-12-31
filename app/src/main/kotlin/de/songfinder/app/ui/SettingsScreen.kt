package de.songfinder.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import de.songfinder.core.*

private const val REDIRECT = "songfinder://spotify-callback"

private enum class Danger(val button: String, val title: String, val text: String, val confirm: String) {
    RESET("Vorschläge zurücksetzen", "Vorschläge zurücksetzen?", "Alle Bewertungen aus der App und die Liste gezeigter Songs werden gelöscht. Importierte Musik bleibt.", "Zurücksetzen"),
    IMPORTED("Importierte Musik löschen", "Importierte Musik löschen?", "Alles, was aus Spotify oder einem Datenexport kam, wird aus Song Finder gelöscht. In Spotify ändert sich nichts.", "Löschen"),
    ALL("Alles löschen", "Wirklich alles löschen?", "Bewertungen, Importe, Lieblingskünstler und Einstellungen werden endgültig gelöscht. Song Finder startet dann ganz neu.", "Alles löschen"),
}

@Composable
fun SettingsScreen(state: AppState, actions: AppActions, nav: UiNav) = ScrollPage("Einstellungen") {
    val s = state.settings; val c = MaterialTheme.colorScheme
    var danger by rememberSaveable { mutableStateOf<Danger?>(null) }

    Group("App-Version") { UpdateSection(state, actions) }

    Group("Vorschläge") {
        ExplorationDial(s.exploration, actions::setExploration)
        HorizontalDivider(color = c.onSurface.copy(alpha = .14f))
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Lieblingskünstler und Genres", style = MaterialTheme.typography.titleMedium)
            Text((s.seeds.artists.map { it.name } + s.seeds.genres.map(::tagLabel)).take(6).joinToString(", ").ifEmpty { "Noch nichts ausgewählt" }, style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant)
            SecondaryButton("Bearbeiten", { nav.open(Overlay.SEEDS) }, icon = Icons.Rounded.Edit)
        }
        HorizontalDivider(color = c.onSurface.copy(alpha = .14f))
        Row(Modifier.fillMaxWidth().toggleable(s.autoPlay, role = Role.Switch, onValueChange = actions::setAutoPlay), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Automatisch abspielen", style = MaterialTheme.typography.titleMedium)
                Text("Im Finder startet die Hörprobe von selbst, sobald ein Song erscheint.", style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant)
            }
            Switch(s.autoPlay, null)
        }
        HorizontalDivider(color = c.onSurface.copy(alpha = .14f))
        Row(Modifier.fillMaxWidth().toggleable(s.audioAnalysis, role = Role.Switch, onValueChange = actions::setAudioAnalysis), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Klang analysieren", style = MaterialTheme.typography.titleMedium)
                Text("Misst Tempo, Energie und Klangfarbe der Hörproben auf deinem Gerät. Verbraucht etwas mehr Daten.", style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant)
            }
            Switch(s.audioAnalysis, null)
        }
    }

    Group("Spotify") {
        if (s.spotifyConnected) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.CheckCircle, null, tint = c.primary)
                Text(if (s.spotifyName.isBlank()) "Verbunden" else "Verbunden als ${s.spotifyName}", style = MaterialTheme.typography.titleMedium)
            }
            Text("Holt deine Lieblingssongs, Playlists und meistgehörten Künstler als Grundlage für Vorschläge.", style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant)
            ImportStatus(s)
            PrimaryButton("Musik importieren", actions::importSpotify, icon = Icons.Rounded.Download, enabled = s.importProgress == null)
            SecondaryButton("Verbindung trennen", actions::disconnectSpotify)
        } else {
            Text("Verbinde dein Konto, damit Song Finder deinen Geschmack sofort kennt. Es braucht Spotify Premium und etwa fünf Minuten.", style = MaterialTheme.typography.bodyMedium)
            PrimaryButton("Spotify verbinden", { nav.open(Overlay.SPOTIFY) }, icon = Icons.Rounded.Link)
        }
    }

    Group("Spotify-Datenexport") {
        ExportHelp()
        if (!s.spotifyConnected) ImportStatus(s)
        SecondaryButton("Datei auswählen", actions::pickExportFile, icon = Icons.Rounded.FolderOpen, enabled = s.importProgress == null)
    }

    Group("Deine Daten") {
        Text("${count(s.ratedCount)} Bewertungen und ${count(s.importedCount)} importierte Songs auf diesem Gerät", style = MaterialTheme.typography.bodyLarge)
        SecondaryButton("Eigene Daten sichern", actions::exportOwnData, icon = Icons.Rounded.Save)
        HorizontalDivider(color = c.onSurface.copy(alpha = .14f))
        Danger.entries.forEach { d -> SecondaryButton(d.button, { danger = d }, Modifier.fillMaxWidth(), danger = d == Danger.ALL, enabled = d != Danger.IMPORTED || s.importedCount > 0) }
    }

    Group("Datenschutz") { Privacy() }

    danger?.let { d ->
        AlertDialog({ danger = null }, title = { Text(d.title, style = MaterialTheme.typography.titleLarge) }, text = { Text(d.text, style = MaterialTheme.typography.bodyLarge) },
            confirmButton = {
                Button({
                    danger = null
                    if (d != Danger.IMPORTED) nav.liked.clear()
                    when (d) { Danger.RESET -> actions.resetRecommendations(); Danger.IMPORTED -> actions.deleteImported(); Danger.ALL -> { nav.tab = Tab.START; actions.deleteEverything() } }
                }, Modifier.heightIn(min = 48.dp), colors = ButtonDefaults.buttonColors(c.error, c.onError)) { Text(d.confirm) }
            },
            dismissButton = { TextButton({ danger = null }, Modifier.heightIn(min = 48.dp)) { Text("Abbrechen") } })
    }
}

@Composable
private fun Group(title: String, content: @Composable ColumnScope.() -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
    SectionTitle(title)
    Panel(Modifier.padding(horizontal = Gutter)) { Column(verticalArrangement = Arrangement.spacedBy(14.dp), content = content) }
}

@Composable
private fun UpdateSection(state: AppState, actions: AppActions) {
    val c = MaterialTheme.colorScheme; val u = state.update
    Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }, Arrangement.spacedBy(12.dp)) {
        Text("Song Finder ${state.settings.versionName}".trim(), style = MaterialTheme.typography.titleMedium)
        when (u) {
            is UpdateState.Available -> {
                Text("Version ${u.versionName} ist da", style = MaterialTheme.typography.titleMedium, color = c.primary)
                if (u.notes.isNotBlank()) Text(u.notes.trim(), style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant)
                PrimaryButton("Aktualisieren", actions::installUpdate, Modifier.fillMaxWidth(), Icons.Rounded.SystemUpdate)
                Text("Deine Daten bleiben erhalten.", style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant)
            }
            is UpdateState.Downloading -> {
                Row { Text("Update wird geladen", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium); Text(percent(u.progress.toDouble()), style = MaterialTheme.typography.titleSmall) }
                LinearProgressIndicator({ u.progress }, Modifier.fillMaxWidth().height(6.dp), c.primary, c.onSurface.copy(alpha = .12f), androidx.compose.ui.graphics.StrokeCap.Round)
            }
            UpdateState.Checking -> Row(Modifier.heightIn(min = 52.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) { CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.5.dp); Text("Suche nach Updates …") }
            is UpdateState.Failed -> {
                Text(u.message, style = MaterialTheme.typography.bodyMedium, color = c.error)
                PrimaryButton("Erneut versuchen", actions::checkForUpdate, Modifier.fillMaxWidth(), Icons.Rounded.Refresh)
            }
            UpdateState.UpToDate, UpdateState.Idle -> {
                if (u == UpdateState.UpToDate) Text("Du hast die neueste Version.", style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant)
                PrimaryButton("Nach Updates suchen", actions::checkForUpdate, Modifier.fillMaxWidth(), Icons.Rounded.SystemUpdate)
            }
        }
    }
}

@Composable
fun ImportStatus(s: SettingsState) {
    val c = MaterialTheme.colorScheme
    s.importProgress?.let {
        Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }, Arrangement.spacedBy(8.dp)) {
            Text("Import läuft. $it", style = MaterialTheme.typography.bodyMedium)
            LinearProgressIndicator(Modifier.fillMaxWidth(), c.primary, c.onSurface.copy(alpha = .12f))
        }
    } ?: s.lastImport?.let { Text("Letzter Import: $it", style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant) }
}

@Composable
fun ExportHelp() {
    val uri = LocalUriHandler.current
    Text("Geht auch ohne Premium: Spotify schickt dir deine Daten als Datei.", style = MaterialTheme.typography.bodyMedium)
    Step(1, "Öffne die Datenschutzseite deines Spotify-Kontos und fordere „Kontodaten“ oder den „Erweiterten Streamingverlauf“ an.") {
        SecondaryButton("Seite öffnen", { uri.openUri("https://www.spotify.com/account/privacy/") }, icon = Icons.AutoMirrored.Rounded.OpenInNew)
    }
    Step(2, "Warte auf die E-Mail von Spotify. Das dauert ein paar Tage, beim erweiterten Verlauf bis zu 30.")
    Step(3, "Lade die ZIP-Datei herunter und wähle sie hier aus. Entpacken ist nicht nötig.")
}

@Composable
private fun Step(n: Int, text: String, extra: (@Composable ColumnScope.() -> Unit)? = null) = Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
    val c = MaterialTheme.colorScheme
    Box(Modifier.size(28.dp).background(c.secondaryContainer, CircleShape), Alignment.Center) { Text("$n", style = MaterialTheme.typography.titleSmall, color = c.onSecondaryContainer) }
    Column(Modifier.weight(1f).padding(top = 3.dp), Arrangement.spacedBy(10.dp)) { Text(text, style = MaterialTheme.typography.bodyMedium); extra?.invoke(this) }
}

@Composable
private fun Privacy() {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Text("Dein Geschmacksprofil entsteht und bleibt auf diesem Gerät. Es gibt kein Konto, keine Werbung und kein Tracking.", style = MaterialTheme.typography.bodyLarge)
    Text("Diese Dienste fragt die App ab:", style = MaterialTheme.typography.titleSmall)
    listOf("Deezer" to "Songsuche, Cover, Hörproben, verwandte Künstler", "MusicBrainz" to "Genres und Stimmungen", "ListenBrainz" to "Songs, die Hörer mit ähnlichem Geschmack mögen",
        "Spotify" to "nur wenn du dein Konto verbindest", "GitHub" to "neue Versionen der App").forEach { (name, use) ->
        Column { Text(name, style = MaterialTheme.typography.titleSmall); Text(use, style = MaterialTheme.typography.bodyMedium, color = muted) }
    }
    Text("Dabei werden Suchbegriffe, Künstler und Songs übertragen, wie bei jedem Abruf auch deine IP-Adresse. Deine Bewertungen und dein Profil werden nicht gesendet.", style = MaterialTheme.typography.bodyMedium, color = muted)
}

/** Step-by-step for the Client ID; Spotify allows personal apps only with an ID of one's own. */
@Composable
fun SpotifyScreen(state: AppState, actions: AppActions, nav: UiNav) = Column(Modifier.fillMaxSize()) {
    val s = state.settings; val c = MaterialTheme.colorScheme
    val uri = LocalUriHandler.current; val clipboard = LocalClipboardManager.current; val focus = LocalFocusManager.current
    var copied by remember { mutableStateOf(false) }
    var id by rememberSaveable { mutableStateOf(s.spotifyClientId) }
    val valid = id.trim().matches(Regex("[0-9a-fA-F]{32}"))
    BackBar("Spotify verbinden", nav::back)
    ScrollPage("", 20) {
        if (s.spotifyConnected) {
            Notice(Icons.Rounded.CheckCircle, if (s.spotifyName.isBlank()) "Verbunden" else "Verbunden als ${s.spotifyName}", "Importiere jetzt deine Lieblingssongs, Playlists und meistgehörten Künstler.") {
                ImportStatus(s)
                PrimaryButton("Musik importieren", actions::importSpotify, icon = Icons.Rounded.Download, enabled = s.importProgress == null)
                SecondaryButton("Fertig", nav::back)
            }
            return@ScrollPage
        }
        Column(Modifier.padding(horizontal = Gutter), Arrangement.spacedBy(20.dp)) {
            Text("Spotify verlangt für private Apps eine eigene Client ID. Die legst du einmal an, kostenlos. Dein Konto braucht Spotify Premium.", style = MaterialTheme.typography.bodyLarge)
            Step(1, "Öffne das Entwickler-Dashboard, melde dich an und tippe auf „Create app“. Name und Beschreibung sind egal.") {
                SecondaryButton("Dashboard öffnen", { uri.openUri("https://developer.spotify.com/dashboard") }, icon = Icons.AutoMirrored.Rounded.OpenInNew)
            }
            Step(2, "Trage diese Redirect URI genau so ein und wähle bei den APIs „Web API“.") {
                Row(Modifier.fillMaxWidth().background(c.panel, MaterialTheme.shapes.medium).padding(start = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    SelectionContainer(Modifier.weight(1f).padding(vertical = 12.dp)) { Text(REDIRECT, style = MaterialTheme.typography.bodyMedium, fontFamily = FontFamily.Monospace) }
                    IconButton({ clipboard.setText(AnnotatedString(REDIRECT)); copied = true }, Modifier.size(48.dp)) { Icon(if (copied) Icons.Rounded.Check else Icons.Rounded.ContentCopy, if (copied) "Kopiert" else "Redirect URI kopieren", tint = c.primary) }
                }
            }
            Step(3, "Speichere, öffne die „Settings“ der App und kopiere die Client ID hierher.") {
                OutlinedTextField(id, { id = it }, Modifier.fillMaxWidth(), label = { Text("Client ID") }, singleLine = true, isError = id.isNotBlank() && !valid,
                    supportingText = { Text(if (id.isNotBlank() && !valid) "Die Client ID hat 32 Zeichen aus Ziffern und a bis f." else "32 Zeichen, zu finden unter „Basic Information“") },
                    keyboardOptions = KeyboardOptions(KeyboardCapitalization.None, false, KeyboardType.Ascii, ImeAction.Done), keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }))
            }
            PrimaryButton("Mit Spotify verbinden", { actions.setSpotifyClientId(id.trim()); actions.connectSpotify() }, Modifier.fillMaxWidth(), Icons.Rounded.Link, valid)
            Text("Song Finder darf nur lesen: deine Lieblingssongs, Playlists und meistgehörte Musik. Du kannst die Verbindung jederzeit trennen.", style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant)
        }
    }
}
