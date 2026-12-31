package de.songfinder.app.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.songfinder.core.*

@Composable
fun HomeScreen(state: AppState, actions: AppActions, nav: UiNav) = Column {
    UpdateBanner(state.update, actions)
    val home = state.home
    val empty = home.highlight == null && home.forYou.isEmpty() && home.discover.isEmpty()
    val openInFinder = { r: Recommendation -> actions.openInFinder(r); nav.tab = Tab.FINDER }
    val like = { t: Track -> actions.rate(t, Reaction.LIKE); nav.liked += t.key }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = 12.dp, bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
        item { HomeHeader(home.loading && !empty, actions::refreshHome) { nav.open(Overlay.SEARCH) } }
        when {
            empty && home.loading -> item { HomeSkeleton() }
            empty && home.error != null -> item { ErrorNotice(home.error!!, actions::refreshHome) }
            empty -> item {
                Notice(Icons.Rounded.Radio, "Noch kein Empfang", "Wähle ein paar Künstler oder Genres, dann stellt sich Song Finder auf dich ein.") {
                    PrimaryButton("Geschmack angeben", { nav.open(Overlay.SEEDS) })
                    SecondaryButton("Neu laden", actions::refreshHome)
                }
            }
            else -> {
                if (home.error != null) item { InlineError(home.error!!, actions::refreshHome) }
                home.highlight?.let { r -> item { Highlight(r, state.player, r.track.key in nav.liked, { actions.togglePreview(r.track) }, { like(r.track) }) { openInFinder(r) } } }
                if (home.forYou.isNotEmpty()) item {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        SectionTitle("Für dich")
                        val row = rememberLazyListState()
                        LazyRow(Modifier.mouseDrag(row), row, contentPadding = PaddingValues(horizontal = Gutter), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                            items(home.forYou, key = { it.track.id }) { RecommendationTile(it) { openInFinder(it) } }
                        }
                    }
                }
                if (home.discover.isNotEmpty()) item {
                    Column {
                        SectionTitle("Neu entdecken", Modifier.padding(bottom = 6.dp), "Ein Stück neben deiner üblichen Frequenz")
                        home.discover.take(6).forEach { r ->
                            TrackRow(r.track, state.player, { actions.togglePreview(r.track) }, r.track.key in nav.liked, { like(r.track) }, sub = r.reason, onClick = { openInFinder(r) })
                        }
                    }
                }
                if (home.newArtists.isNotEmpty()) item {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        SectionTitle("Neue Künstler")
                        val row = rememberLazyListState()
                        LazyRow(Modifier.mouseDrag(row), row, contentPadding = PaddingValues(horizontal = Gutter), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(home.newArtists, key = { it.id }) { a ->
                                Column(Modifier.width(112.dp).clip(MaterialTheme.shapes.medium).clickable(onClickLabel = "Songs suchen", role = Role.Button) { actions.search(a.name); nav.open(Overlay.SEARCH) }.padding(8.dp),
                                    Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally) {
                                    Cover(a.imageUrl, Modifier.size(92.dp), shape = CircleShape, fallback = Icons.Rounded.Person)
                                    Text(a.name, style = MaterialTheme.typography.titleSmall, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HomeHeader(refreshing: Boolean, onRefresh: () -> Unit, onSearch: () -> Unit) = Column(Modifier.padding(horizontal = Gutter), Arrangement.spacedBy(10.dp)) {
    val c = MaterialTheme.colorScheme
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Song Finder", Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
        if (refreshing) Box(Modifier.size(48.dp), Alignment.Center) { CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.5.dp) }
        else IconButton(onRefresh, Modifier.size(48.dp)) { Icon(Icons.Rounded.Refresh, "Vorschläge neu laden") }
    }
    Row(Modifier.fillMaxWidth().heightIn(min = 50.dp).clip(CircleShape).background(c.panel).clickable(role = Role.Button, onClick = onSearch).padding(horizontal = 16.dp, vertical = 10.dp),
        Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
        Icon(Icons.Rounded.Search, null, tint = c.onSurfaceVariant)
        Text("Songs und Künstler suchen", style = MaterialTheme.typography.bodyLarge, color = c.onSurfaceVariant)
    }
}

@Composable
private fun Highlight(r: Recommendation, player: PlayerState, liked: Boolean, onPlay: () -> Unit, onLike: () -> Unit, onOpen: () -> Unit) = BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = Gutter)) {
    val side = maxWidth >= 560.dp
    val cover: @Composable (Modifier) -> Unit = { m ->
        Box(m.aspectRatio(1f)) {
            Cover(r.track.coverUrl, Modifier.fillMaxSize().clickable(onClickLabel = "Im Finder öffnen", onClick = onOpen), "Cover von ${r.track.title}")
            PlayButton(r.track, player, onPlay, Modifier.align(Alignment.BottomEnd).padding(12.dp), 60.dp)
        }
    }
    val text: @Composable (Modifier, Alignment.Horizontal) -> Unit = { m, align ->
        val ta = if (align == Alignment.Start) TextAlign.Start else TextAlign.Center
        Column(m, Arrangement.spacedBy(4.dp), align) {
            Text("Dein Treffer gerade", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            Text(r.track.title, style = MaterialTheme.typography.headlineMedium, textAlign = ta, maxLines = 3, overflow = TextOverflow.Ellipsis)
            Text(r.track.artist, style = MaterialTheme.typography.titleMedium, textAlign = ta, color = MaterialTheme.colorScheme.onSurfaceVariant)
            MatchDial(r.score, Modifier.padding(top = 8.dp).widthIn(max = 380.dp))
            Text(r.reason, Modifier.padding(top = 4.dp, bottom = 10.dp), style = MaterialTheme.typography.bodyLarge, textAlign = ta)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                PrimaryButton("Im Finder öffnen", onOpen, Modifier.weight(1f, fill = false), Icons.Rounded.Radio)
                LikeButton(r.track, liked, onLike, Modifier.clip(CircleShape).background(MaterialTheme.colorScheme.panel))
            }
        }
    }
    if (side) Row(horizontalArrangement = Arrangement.spacedBy(32.dp), verticalAlignment = Alignment.CenterVertically) {
        cover(Modifier.weight(.9f).widthIn(max = 380.dp)); text(Modifier.weight(1f), Alignment.Start)
    } else Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(18.dp), Alignment.CenterHorizontally) {
        cover(Modifier.fillMaxWidth(.82f)); text(Modifier.fillMaxWidth(), Alignment.CenterHorizontally)
    }
}

@Composable
private fun RecommendationTile(r: Recommendation, onClick: () -> Unit) {
    val side = 148.dp * LocalDensity.current.fontScale.coerceIn(1f, 1.35f)
    Column(Modifier.width(side).clip(CoverShape).clickable(onClickLabel = "Im Finder öffnen", onClick = onClick), Arrangement.spacedBy(3.dp)) {
        Cover(r.track.coverUrl, Modifier.size(side).padding(bottom = 5.dp))
        Text(r.track.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(r.track.artist, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text("${percent(r.score)} Treffer", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
    }
}

@Composable
fun InlineError(message: String, onRetry: () -> Unit) = Row(Modifier.fillMaxWidth().padding(horizontal = Gutter).clip(MaterialTheme.shapes.medium)
    .background(MaterialTheme.colorScheme.panel).padding(start = 16.dp, end = 6.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
    Text(message, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
    TextButton(onRetry, Modifier.heightIn(min = 48.dp)) { Text("Erneut") }
}

@Composable
private fun HomeSkeleton() = Column(Modifier.fillMaxWidth().padding(horizontal = Gutter), Arrangement.spacedBy(16.dp), Alignment.CenterHorizontally) {
    Skeleton(Modifier.fillMaxWidth(.82f).widthIn(max = 380.dp).aspectRatio(1f))
    Skeleton(Modifier.size(200.dp, 28.dp)); Skeleton(Modifier.size(130.dp, 18.dp))
    Text("Song Finder sucht passende Songs …", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) { repeat(3) { Skeleton(Modifier.weight(1f).aspectRatio(1f)) } }
}

@Composable
fun UpdateBanner(update: UpdateState, actions: AppActions) {
    if (update !is UpdateState.Available && update !is UpdateState.Downloading) return
    val c = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().animateContentSize().background(c.primaryContainer).semantics { liveRegion = LiveRegionMode.Polite }) {
        Row(Modifier.fillMaxWidth().padding(start = Gutter, end = 8.dp, top = 4.dp, bottom = 4.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            Text(if (update is UpdateState.Available) "Version ${update.versionName} ist da" else "Update wird geladen",
                Modifier.weight(1f).padding(vertical = 8.dp), style = MaterialTheme.typography.titleSmall, color = c.onPrimaryContainer)
            if (update is UpdateState.Available) Button(actions::installUpdate, Modifier.heightIn(min = 48.dp).padding(vertical = 4.dp), contentPadding = PaddingValues(horizontal = 18.dp)) { Text("Aktualisieren") }
            else Text(percent((update as UpdateState.Downloading).progress.toDouble()), Modifier.padding(end = 12.dp), style = MaterialTheme.typography.titleSmall, color = c.onPrimaryContainer)
        }
        if (update is UpdateState.Downloading) LinearProgressIndicator({ update.progress }, Modifier.fillMaxWidth(), c.primary, c.onPrimaryContainer.copy(alpha = .2f))
    }
}
