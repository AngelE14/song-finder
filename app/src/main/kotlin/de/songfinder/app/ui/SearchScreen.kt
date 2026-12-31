package de.songfinder.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import de.songfinder.core.*
import kotlinx.coroutines.delay

/** Text field that searches after a short pause in typing. */
@Composable
fun SearchField(state: SearchState, onSearch: (String) -> Unit, placeholder: String, modifier: Modifier = Modifier) {
    var text by remember { mutableStateOf(state.query) }
    val keyboard = LocalSoftwareKeyboardController.current; val c = MaterialTheme.colorScheme
    LaunchedEffect(text) { if (text.trim() != state.query) { delay(350); onSearch(text.trim()) } }
    TextField(text, { text = it }, modifier.fillMaxWidth(), singleLine = true, shape = CircleShape,
        placeholder = { Text(placeholder, maxLines = 1) },
        leadingIcon = { Icon(Icons.Rounded.Search, null) },
        trailingIcon = {
            if (state.loading) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            else if (text.isNotEmpty()) IconButton({ text = "" }, Modifier.size(48.dp)) { Icon(Icons.Rounded.Close, "Suche leeren") }
        },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { keyboard?.hide(); onSearch(text.trim()) }),
        colors = TextFieldDefaults.colors(focusedContainerColor = c.panel, unfocusedContainerColor = c.panel,
            focusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent, unfocusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent))
}

@Composable
fun SearchScreen(state: AppState, actions: AppActions, nav: UiNav) = Column(Modifier.fillMaxSize()) {
    val s = state.search; val seeds = state.settings.seeds
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { if (s.query.isEmpty()) focus.requestFocus() }
    Row(Modifier.padding(start = 4.dp, end = Gutter, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(nav::back, Modifier.size(48.dp)) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Zurück") }
        SearchField(s, actions::search, "Song oder Künstler", Modifier.focusRequester(focus))
    }
    val none = s.tracks.isEmpty() && s.artists.isEmpty()
    when {
        s.error != null && none -> ErrorNotice(s.error!!, { actions.search(s.query) })
        s.query.isBlank() -> Notice(Icons.Rounded.Search, "Wonach suchst du?", "Likes auf Songs und Künstler, die du hier findest, verbessern deine Vorschläge sofort.")
        none && s.loading -> Column(Modifier.padding(horizontal = Gutter, vertical = 8.dp), Arrangement.spacedBy(12.dp)) {
            repeat(5) { Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Skeleton(Modifier.size(60.dp)); Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { Skeleton(Modifier.size(170.dp, 16.dp)); Skeleton(Modifier.size(110.dp, 14.dp)) }
            } }
        }
        none -> Notice(Icons.Rounded.SearchOff, "Nichts gefunden", "Zu „${s.query}“ gibt es keinen Treffer. Prüfe die Schreibweise oder suche nur nach dem Künstler.")
        else -> LazyColumn(contentPadding = PaddingValues(top = 4.dp, bottom = 28.dp)) {
            if (s.error != null) item { InlineError(s.error!!, { actions.search(s.query) }) }
            if (s.artists.isNotEmpty()) {
                item { SectionTitle("Künstler", Modifier.padding(vertical = 8.dp), "Antippen macht sie zu Lieblingskünstlern") }
                items(s.artists.take(5), key = { "a" + it.id }) { a -> ArtistRow(a, seeds.has(a)) { actions.setSeeds(seeds.toggle(a)) } }
            }
            if (s.tracks.isNotEmpty()) {
                item { SectionTitle("Songs", Modifier.padding(top = 20.dp, bottom = 8.dp)) }
                items(s.tracks, key = { "t" + it.id }) { t ->
                    TrackRow(t, state.player, { actions.togglePreview(t) }, t.key in nav.liked, { actions.rate(t, Reaction.LIKE); nav.liked += t.key }, onSpotify = { actions.openInSpotify(t) })
                }
            }
        }
    }
}
