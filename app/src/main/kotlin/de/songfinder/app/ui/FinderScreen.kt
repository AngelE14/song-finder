package de.songfinder.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import de.songfinder.core.*
import de.songfinder.core.engine.SignalNames
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs

/** Position of the draggable cover. Buttons use the same way out as a swipe, so both feel like one gesture. */
class Swipe(private val scope: CoroutineScope, private val react: (Reaction) -> Unit) {
    val offset = Animatable(Offset.Zero, Offset.VectorConverter)
    var size = 1f
    private var leaving = false
    private val threshold get() = size * .3f
    /** What letting go now would do, with 0..1 how close the finger is. */
    fun intent(): Pair<Reaction?, Float> {
        val (x, y) = offset.value
        val r = when { abs(x) < 8 && y > -8 -> null; -y > abs(x) -> Reaction.SKIP; x > 0 -> Reaction.LIKE; else -> Reaction.DISLIKE }
        return r to ((if (r == Reaction.SKIP) -y else abs(x)) / threshold).coerceIn(0f, 1f)
    }
    fun drag(by: Offset) { if (!leaving) scope.launch { offset.snapTo(offset.value + by) } }
    fun release() {
        if (leaving) return
        val (r, p) = intent()
        if (r != null && p >= 1f) leave(r) else scope.launch { offset.animateTo(Offset.Zero, spring(.7f, 500f)) }
    }
    fun leave(r: Reaction) {
        if (leaving) return
        leaving = true
        scope.launch {
            val out = when (r) { Reaction.LIKE, Reaction.SAVE -> Offset(size * 1.6f, offset.value.y); Reaction.DISLIKE -> Offset(-size * 1.6f, offset.value.y); else -> Offset(0f, -size * 1.6f) }
            offset.animateTo(out, tween(220))
            react(r)
            // Still here means no next song came: bring the cover back instead of leaving a hole.
            delay(1200); offset.snapTo(Offset.Zero); leaving = false
        }
    }
}

@Composable
fun FinderScreen(state: AppState, actions: AppActions, nav: UiNav) = Column(Modifier.fillMaxSize()) {
    val f = state.finder
    LaunchedEffect(Unit) { if (f.current == null && !f.loading && f.error == null) actions.loadFinder() }
    val images = LocalImages.current
    // Lives in the screen, so nothing starts while another tab is open.
    LaunchedEffect(f.current?.track?.id, state.settings.autoPlay) {
        val track = f.current?.track
        if (state.settings.autoPlay && track != null && state.player.trackId != track.id) actions.togglePreview(track)
    }
    LaunchedEffect(f.upcoming) { f.upcoming.take(2).forEach { images.get(it.track.coverUrl) } }
    var tuning by rememberSaveable { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(start = Gutter, end = 8.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) { ModeSwitch(f.discoveryMode, actions::setDiscoveryMode) }
        IconButton({ tuning = !tuning }, Modifier.size(48.dp)) { Icon(Icons.Rounded.Tune, if (tuning) "Entdeckungsfreude ausblenden" else "Entdeckungsfreude einstellen", tint = if (tuning) MaterialTheme.colorScheme.primary else LocalContentColor.current) }
        IconButton(actions::undo, Modifier.size(48.dp), f.canUndo) { Icon(Icons.AutoMirrored.Rounded.Undo, "Letzte Bewertung rückgängig machen") }
    }
    AnimatedVisibility(tuning) { Panel(Modifier.padding(horizontal = Gutter, vertical = 8.dp)) { ExplorationDial(state.settings.exploration, actions::setExploration) } }
    val rec = f.current
    when {
        rec != null -> Song(rec, state, actions, nav, Modifier.weight(1f))
        f.loading -> FinderSkeleton()
        f.error != null -> Box(Modifier.weight(1f).verticalScroll(rememberScrollState())) { ErrorNotice(f.error!!, actions::loadFinder) }
        else -> Box(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            Notice(Icons.Rounded.Radio, "Hier ist gerade Sendepause", "Zu deinen Einstellungen gibt es im Moment nichts Neues. Dreh weiter raus oder lade neu.") {
                PrimaryButton("Neu laden", actions::loadFinder, icon = Icons.Rounded.Refresh)
                if (!f.discoveryMode) SecondaryButton("Entdecken einschalten", { actions.setDiscoveryMode(true) })
            }
        }
    }
}

@Composable
private fun ModeSwitch(discovery: Boolean, onChange: (Boolean) -> Unit) = CapFont(1.15f) {
    val c = MaterialTheme.colorScheme
    Row(Modifier.clip(CircleShape).background(c.panel).selectableGroup()) {
        listOf(false to "Für dich", true to "Entdecken").forEach { (value, label) ->
            val on = value == discovery
            Box(Modifier.heightIn(min = 48.dp).selectable(on, role = Role.RadioButton) { onChange(value) }.padding(5.dp).clip(CircleShape)
                .background(if (on) c.onSurface else androidx.compose.ui.graphics.Color.Transparent).heightIn(min = 38.dp).padding(horizontal = 11.dp), Alignment.Center) {
                Text(label, style = MaterialTheme.typography.titleSmall, color = if (on) c.background else c.onSurface, maxLines = 1)
            }
        }
    }
}

@Composable
private fun Song(rec: Recommendation, state: AppState, actions: AppActions, nav: UiNav, modifier: Modifier) {
    val scope = rememberCoroutineScope()
    val swipe = remember(rec.track.id) { Swipe(scope, actions::react) }
    BoxWithConstraints(modifier) {
        if (maxWidth >= 600.dp) {
            val side = minOf(maxWidth * .42f, maxHeight - 130.dp, 460.dp).coerceAtLeast(110.dp)
            Row(Modifier.fillMaxSize().padding(start = Gutter, end = Gutter), Arrangement.spacedBy(32.dp)) {
                Column(Modifier.width(maxOf(side, 290.dp)).fillMaxHeight().verticalScroll(rememberScrollState()).padding(top = 16.dp, bottom = 8.dp), Arrangement.spacedBy(16.dp), Alignment.CenterHorizontally) {
                    SwipeCover(rec, state.player, swipe, side) { actions.togglePreview(rec.track) }
                    RatingButtons(swipe)
                }
                Column(Modifier.weight(1f).verticalScroll(remember(rec.track.id) { ScrollState(0) }).padding(top = 16.dp, bottom = 32.dp), Arrangement.spacedBy(16.dp)) {
                    SongDetails(rec, state, actions, nav, swipe, Alignment.Start)
                }
            }
        } else Column {
            BoxWithConstraints(Modifier.weight(1f)) {
                val side = minOf(maxWidth - Gutter * 2, maxOf(maxHeight * .52f, 150.dp))
                Column(Modifier.fillMaxSize().verticalScroll(remember(rec.track.id) { ScrollState(0) }).padding(top = 10.dp, bottom = 24.dp), Arrangement.spacedBy(14.dp), Alignment.CenterHorizontally) {
                    SwipeCover(rec, state.player, swipe, side) { actions.togglePreview(rec.track) }
                    SongDetails(rec, state, actions, nav, swipe, Alignment.CenterHorizontally)
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.onSurface.copy(alpha = .1f))
            RatingButtons(swipe, Modifier.align(Alignment.CenterHorizontally).padding(horizontal = Gutter, vertical = 8.dp))
        }
    }
}

@Composable
private fun SwipeCover(rec: Recommendation, player: PlayerState, swipe: Swipe, side: Dp, onPlay: () -> Unit) {
    val haptic = LocalHapticFeedback.current
    val armed by remember(swipe) { derivedStateOf { swipe.intent().second >= 1f } }
    LaunchedEffect(armed) { if (armed) haptic.performHapticFeedback(HapticFeedbackType.LongPress) }
    Box(Modifier.size(side).pointerInput(swipe) {
        swipe.size = size.width.toFloat()
        detectDragGestures(onDragEnd = swipe::release, onDragCancel = swipe::release) { change, by -> change.consume(); swipe.drag(by) }
    }.graphicsLayer {
        translationX = swipe.offset.value.x; translationY = swipe.offset.value.y.coerceAtMost(size.height * .1f)
        rotationZ = swipe.offset.value.x / size.width * 9f
    }) {
        Cover(rec.track.coverUrl, Modifier.fillMaxSize(), "Cover von ${rec.track.title}")
        val (intent, p) = swipe.intent()
        // On the trailing side, so it stays on screen while the cover leaves.
        if (intent != null) Row(Modifier.align(when (intent) { Reaction.LIKE -> Alignment.TopStart; Reaction.DISLIKE -> Alignment.TopEnd; else -> Alignment.BottomStart }).padding(14.dp).alpha((p * 1.4f).coerceAtMost(1f)).scale(.85f + p * .2f).clip(CircleShape)
            .background(if (p >= 1f) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.background).padding(horizontal = 18.dp, vertical = 10.dp),
            Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            val color = if (p >= 1f) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onBackground
            Icon(intent.icon, null, Modifier.size(22.dp), color)
            Text(intent.label, style = MaterialTheme.typography.titleMedium, color = color)
        }
        PlayButton(rec.track, player, onPlay, Modifier.align(Alignment.BottomEnd).padding(12.dp), 60.dp)
    }
}

private val Reaction.icon get() = when (this) { Reaction.LIKE -> Icons.Rounded.Favorite; Reaction.DISLIKE -> Icons.Rounded.Close; else -> Icons.Rounded.SkipNext }
private val Reaction.label get() = when (this) { Reaction.LIKE -> "Gefällt mir"; Reaction.DISLIKE -> "Nicht meins"; else -> "Überspringen" }

@Composable
private fun RatingButtons(swipe: Swipe, modifier: Modifier = Modifier) = CapFont(1.15f) { Row(modifier.widthIn(max = 420.dp).fillMaxWidth(), verticalAlignment = Alignment.Top) {
    val c = MaterialTheme.colorScheme
    listOf(Reaction.DISLIKE, Reaction.SKIP, Reaction.LIKE).forEach { r ->
        val (intent, p) = swipe.intent()
        Column(Modifier.weight(1f).clip(MaterialTheme.shapes.medium).clickable(role = Role.Button) { swipe.leave(r) }.padding(vertical = 4.dp), Arrangement.spacedBy(4.dp), Alignment.CenterHorizontally) {
            val (bg, fg) = if (r == Reaction.LIKE) c.primary to c.onPrimary else c.panel to c.onSurface
            Box(Modifier.scale(if (intent == r) 1f + p * .12f else 1f).size(58.dp).clip(CircleShape).background(bg)
                .then(if (r == Reaction.LIKE) Modifier else Modifier.border(1.5.dp, c.outline, CircleShape)), Alignment.Center) { Icon(r.icon, null, Modifier.size(28.dp), fg) }
            Text(r.label, style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center, maxLines = 1, softWrap = false)
        }
    }
} }

@Composable
private fun ColumnScope.SongDetails(rec: Recommendation, state: AppState, actions: AppActions, nav: UiNav, swipe: Swipe, align: Alignment.Horizontal) {
    val c = MaterialTheme.colorScheme; val t = rec.track
    val ta = if (align == Alignment.Start) TextAlign.Start else TextAlign.Center
    val pad = if (align == Alignment.Start) 0.dp else Gutter
    Column(Modifier.fillMaxWidth().padding(horizontal = pad).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }, Arrangement.spacedBy(2.dp), align) {
        Text(t.title, style = MaterialTheme.typography.headlineSmall, textAlign = ta, maxLines = 5, overflow = TextOverflow.Ellipsis)
        Text(t.artist, style = MaterialTheme.typography.titleMedium, color = c.onSurfaceVariant, textAlign = ta)
        Text(rec.reason, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodyMedium, textAlign = ta)
    }
    MatchDial(rec.score, Modifier.padding(horizontal = pad))
    Row(Modifier.fillMaxWidth().padding(horizontal = pad), Arrangement.spacedBy(8.dp)) {
        SmallAction(Icons.Rounded.BookmarkBorder, "Speichern", Modifier.weight(1f)) { swipe.leave(Reaction.SAVE) }
        SmallAction(Icons.Rounded.DoneAll, "Kenne ich", Modifier.weight(1f)) { swipe.leave(Reaction.KNOWN) }
        SmallAction(Icons.AutoMirrored.Rounded.OpenInNew, "Spotify", Modifier.weight(1f), "In Spotify öffnen") { actions.openInSpotify(t) }
    }
    Why(rec, Modifier.padding(horizontal = pad))
    if (state.finder.similar.isNotEmpty()) Column(Modifier.fillMaxWidth()) {
        Text("Ähnliche Songs", Modifier.padding(start = pad, top = 8.dp, bottom = 6.dp).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
        state.finder.similar.forEach { s ->
            // The row brings its own gutter; the wide layout already has one.
            TrackRow(s, state.player, { actions.togglePreview(s) }, s.key in nav.liked, { actions.rate(s, Reaction.LIKE); nav.liked += s.key },
                if (pad == 0.dp) Modifier.layoutShift() else Modifier, onSpotify = { actions.openInSpotify(s) })
        }
    }
}

private fun Modifier.layoutShift() = offset(x = -Gutter)

@Composable
private fun SmallAction(icon: ImageVector, label: String, modifier: Modifier, description: String = label, onClick: () -> Unit) = CapFont(1.15f) {
    Column(modifier.clip(MaterialTheme.shapes.medium).background(MaterialTheme.colorScheme.panel).clickable(role = Role.Button, onClick = onClick)
        .clearAndSetSemantics { contentDescription = description; role = Role.Button; onClick { onClick(); true } }.heightIn(min = 56.dp).padding(6.dp),
        Arrangement.spacedBy(2.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
        Icon(icon, null, Modifier.size(22.dp)); Text(label, style = MaterialTheme.typography.labelMedium, maxLines = 1, softWrap = false)
    }
}

val signalLabels = mapOf(
    SignalNames.PROFILE to "Passt zu deinen Geschmackswelten", SignalNames.FAVORITES to "Nähe zu deinen Lieblingssongs", SignalNames.ARTIST to "Künstler",
    SignalNames.GENRE to "Genre und Stimmung", SignalNames.AUDIO to "Klang", SignalNames.CURRENT to "Was du zuletzt mochtest",
    SignalNames.COLLABORATIVE to "Hörer mit ähnlichem Geschmack", SignalNames.NOVELTY to "Neu für dich",
    SignalNames.REACTIONS to "Reaktionen auf ähnliche Vorschläge", SignalNames.CONTEXT to "Passt zur Tageszeit",
)
private val Strategy.label get() = when (this) {
    Strategy.SIMILAR_SONG -> "einen ähnlichen Song"; Strategy.SIMILAR_ARTIST -> "einen verwandten Künstler"; Strategy.COLLABORATIVE -> "Hörer mit ähnlichem Geschmack"
    Strategy.GENRE -> "deine Genres"; Strategy.BRIDGE -> "eine Brücke zwischen zwei deiner Geschmackswelten"; Strategy.EXPLORE -> "einen Ausflug in Neuland"
}

/** Values run from 0 to 1 with 0.5 as neutral, so each bar grows from the middle. */
@Composable
private fun Why(rec: Recommendation, modifier: Modifier) {
    var open by rememberSaveable { mutableStateOf(false) }
    val c = MaterialTheme.colorScheme
    Column(modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).background(c.panel)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable(role = Role.Button) { open = !open }.semantics { stateDescription = if (open) "geöffnet" else "geschlossen" }.padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text("Warum dieser Song?", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            Icon(if (open) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null)
        }
        AnimatedVisibility(open) {
            Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp), Arrangement.spacedBy(12.dp)) {
                Text("Gefunden über ${rec.strategy.label}.", style = MaterialTheme.typography.bodyMedium)
                Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
                    Text("spricht dagegen", style = MaterialTheme.typography.labelSmall, color = c.onSurfaceVariant)
                    Text("spricht dafür", style = MaterialTheme.typography.labelSmall, color = c.onSurfaceVariant)
                }
                rec.signals.entries.sortedByDescending { abs(it.value - .5) }.forEach { (name, value) ->
                    val word = when { value > .55 -> "spricht dafür"; value < .45 -> "spricht dagegen"; else -> "neutral" }
                    Column(Modifier.clearAndSetSemantics { contentDescription = "${signalLabels[name] ?: name}: $word" }, Arrangement.spacedBy(5.dp)) {
                        Text(signalLabels[name] ?: tagLabel(name), style = MaterialTheme.typography.bodyMedium)
                        Canvas(Modifier.fillMaxWidth().height(8.dp)) {
                            val mid = size.width / 2; val end = size.width * value.toFloat().coerceIn(0f, 1f); val r = CornerRadius(size.height / 2)
                            drawRoundRect(c.onSurface.copy(alpha = .12f), cornerRadius = r)
                            drawRoundRect(if (value >= .5) c.primary else c.outline, Offset(minOf(mid, end), 0f), Size(abs(end - mid), size.height), r)
                            drawRect(c.onSurface, Offset(mid - 1.dp.toPx(), -2.dp.toPx()), Size(2.dp.toPx(), size.height + 4.dp.toPx()))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FinderSkeleton() = Column(Modifier.fillMaxSize().padding(Gutter), Arrangement.spacedBy(16.dp), Alignment.CenterHorizontally) {
    Skeleton(Modifier.weight(1f, fill = false).widthIn(max = 380.dp).aspectRatio(1f))
    Skeleton(Modifier.size(210.dp, 28.dp)); Skeleton(Modifier.size(130.dp, 18.dp))
    Text("Nächster Song wird gesucht …", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
