package de.songfinder.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import de.songfinder.core.*

@Composable
fun OnboardingScreen(state: AppState, actions: AppActions, nav: UiNav) = Box(Modifier.fillMaxSize(), Alignment.TopCenter) {
    val s = state.settings; val step = nav.onboardingStep
    Column(Modifier.widthIn(max = 640.dp).fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(start = Gutter, end = 8.dp, top = 8.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
            Dial((step + 1) / 3.0, Modifier.weight(1f).semantics { contentDescription = "Schritt ${step + 1} von 3" }, 18.dp)
            TextButton(actions::finishOnboarding, Modifier.heightIn(min = 48.dp)) { Text("Überspringen") }
        }
        Box(Modifier.weight(1f)) {
            key(step) {
                when (step) {
                    0 -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = Gutter, vertical = 16.dp), Arrangement.spacedBy(18.dp)) {
                        StepTitle("Was läuft bei dir?", "Wähle ein paar Genres. Song Finder stellt sich darauf ein und lernt mit jeder Bewertung dazu.")
                        GenrePicker(s.seeds.genres, { actions.setSeeds(s.seeds.copy(genres = s.seeds.genres.toggle(it))) })
                    }
                    1 -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(vertical = 16.dp)) {
                        item { Box(Modifier.padding(horizontal = Gutter)) { StepTitle("Wen hörst du gern?", "Drei bis fünf Künstler reichen für gute erste Vorschläge.") } }
                        artistPicker(state, actions)
                    }
                    else -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = Gutter, vertical = 16.dp), Arrangement.spacedBy(18.dp)) {
                        StepTitle("Bring deine Musik mit", "Freiwillig, aber der schnellste Weg zu Treffern. Du kannst es später in den Einstellungen nachholen.")
                        Panel {
                            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                Text("Spotify verbinden", style = MaterialTheme.typography.titleLarge)
                                Text(if (s.spotifyConnected) "Verbunden. Importiere jetzt deine Lieblingssongs und Playlists." else "Für Konten mit Spotify Premium. Dauert etwa fünf Minuten, Schritt für Schritt erklärt.", style = MaterialTheme.typography.bodyMedium)
                                if (s.spotifyConnected) PrimaryButton("Musik importieren", actions::importSpotify, icon = Icons.Rounded.Download, enabled = s.importProgress == null)
                                else SecondaryButton("Anleitung öffnen", { nav.open(Overlay.SPOTIFY) }, icon = Icons.Rounded.Link)
                            }
                        }
                        if (s.importProgress != null || s.lastImport != null) Panel { ImportStatus(s) }
                        Panel {
                            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                Text("Datenexport nutzen", style = MaterialTheme.typography.titleLarge)
                                ExportHelp()
                                SecondaryButton("Datei auswählen", actions::pickExportFile, icon = Icons.Rounded.FolderOpen, enabled = s.importProgress == null)
                            }
                        }
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = Gutter, vertical = 12.dp), Arrangement.spacedBy(12.dp)) {
            if (step > 0) SecondaryButton("Zurück", nav::back, Modifier.heightIn(min = 52.dp))
            PrimaryButton(if (step < 2) "Weiter" else "Loslegen", { if (step < 2) nav.onboardingStep++ else actions.finishOnboarding() }, Modifier.weight(1f))
        }
    }
}

@Composable
private fun StepTitle(title: String, text: String) = Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.displaySmall)
    Text(text, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** Search on top, chosen artists below it, results last. */
private fun LazyListScope.artistPicker(state: AppState, actions: AppActions) {
    val s = state.search; val seeds = state.settings.seeds
    val toggle = { a: Artist -> actions.setSeeds(seeds.toggle(a)) }
    item(key = "field") { SearchField(s, actions::search, "Künstler suchen", Modifier.padding(horizontal = Gutter, vertical = 14.dp)) }
    if (s.query.isNotBlank()) {
        val found = s.artists.filterNot(seeds::has).take(8)
        when {
            s.error != null -> item { InlineError(s.error!!) { actions.search(s.query) } }
            found.isEmpty() && !s.loading && s.artists.isEmpty() -> item { Text("Kein Künstler zu „${s.query}“ gefunden.", Modifier.padding(horizontal = Gutter, vertical = 12.dp), style = MaterialTheme.typography.bodyLarge) }
        }
        items(found, key = { it.id }) { ArtistRow(it, false) { toggle(it) } }
    }
    if (seeds.artists.isNotEmpty()) {
        item { SectionTitle("Deine Auswahl", Modifier.padding(top = 16.dp, bottom = 6.dp)) }
        items(seeds.artists, key = { it.id }) { ArtistRow(it, true) { toggle(it) } }
    }
}

@Composable
fun SeedsScreen(state: AppState, actions: AppActions, nav: UiNav) = Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
    val seeds = state.settings.seeds
    BackBar("Künstler und Genres", nav::back)
    LazyColumn(Modifier.widthIn(max = 680.dp), contentPadding = PaddingValues(top = 12.dp, bottom = 32.dp)) {
        item { SectionTitle("Lieblingskünstler") }
        artistPicker(state, actions)
        item { SectionTitle("Genres", Modifier.padding(top = 28.dp, bottom = 14.dp)) }
        item { GenrePicker(seeds.genres, { actions.setSeeds(seeds.copy(genres = seeds.genres.toggle(it))) }, Modifier.padding(horizontal = Gutter)) }
    }
}
