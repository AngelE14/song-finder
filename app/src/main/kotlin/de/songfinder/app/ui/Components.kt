package de.songfinder.app.ui

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import de.songfinder.core.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

val Gutter = 20.dp

/** For short labels in fixed columns that sit beside an icon or number: they may grow less than reading text, so no word is cut. */
@Composable
fun CapFont(max: Float, content: @Composable () -> Unit) {
    val d = LocalDensity.current
    CompositionLocalProvider(LocalDensity provides Density(d.density, d.fontScale.coerceAtMost(max)), content = content)
}
val CoverShape = RoundedCornerShape(10.dp)

/** Small memory cache, so covers don't flicker while scrolling. Used from the UI thread only. */
class Images(private val load: suspend (String) -> ImageBitmap?) {
    private val cache = LinkedHashMap<String, ImageBitmap>(16, .75f, true)
    private val tints = HashMap<String, Color?>()
    fun cached(url: String) = cache[url]
    fun cachedTint(url: String) = tints[url]
    suspend fun get(url: String): ImageBitmap? {
        if (url.isBlank()) return null
        cache[url]?.let { return it }
        val image = try { load(url) } catch (e: CancellationException) { throw e } catch (_: Exception) { null } ?: return null
        cache[url] = image
        while (cache.size > 1 && cache.values.sumOf { it.width * it.height } > 10_000_000) cache.remove(cache.keys.first())
        return image
    }
    suspend fun tint(url: String): Color? = tints[url] ?: get(url)?.let { image ->
        withContext(Dispatchers.Default) { dominantColor(image) }.also { tints[url] = it }
    }
}
val LocalImages = staticCompositionLocalOf<Images> { error("Images fehlt") }

@Composable
fun Cover(url: String, modifier: Modifier = Modifier, description: String? = null, shape: Shape = CoverShape, fallback: ImageVector = Icons.Rounded.MusicNote) {
    val images = LocalImages.current
    val image by produceState(images.cached(url), url) { value = images.cached(url); value = images.get(url) }
    Box(modifier.clip(shape).background(MaterialTheme.colorScheme.surfaceVariant), Alignment.Center) {
        Icon(fallback, description.takeIf { image == null }, Modifier.fillMaxSize(.34f), MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .6f))
        Crossfade(image, animationSpec = tween(220), label = "cover") {
            if (it != null) Image(it, description, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
    }
}

/** The app's signature: a radio dial. Ticks light up to [value], a needle marks the spot. */
fun DrawScope.dial(value: Float, lit: Color, dim: Color, needle: Boolean = true) {
    if (size.width < 8.dp.toPx()) return
    val gap = 6.dp.toPx(); val count = (size.width / gap).toInt().coerceAtLeast(10) / 10 * 10; val step = size.width / count
    val x = size.width * value.coerceIn(0f, 1f)
    for (i in 0..count) {
        val h = size.height * if (i % 10 == 0) .8f else if (i % 5 == 0) .55f else .36f
        val on = i * step <= x + .5f
        drawLine(if (on) lit else dim, Offset(i * step, size.height), Offset(i * step, size.height - h), (if (on) 2.dp else 1.5.dp).toPx())
    }
    if (needle) drawRoundRect(lit, Offset((x - 2.dp.toPx()).coerceIn(0f, size.width - 4.dp.toPx()), 0f), Size(4.dp.toPx(), size.height), CornerRadius(2.dp.toPx()))
}

@Composable
fun Dial(value: Double, modifier: Modifier = Modifier, height: Dp = 22.dp, needle: Boolean = true) {
    val v by animateFloatAsState(value.toFloat(), tween(500), label = "dial")
    val c = MaterialTheme.colorScheme
    Canvas(modifier.height(height)) { dial(v, c.primary, c.onSurface.copy(alpha = .35f), needle) }
}

@Composable
fun MatchDial(score: Double, modifier: Modifier = Modifier) =
    Row(modifier.clearAndSetSemantics { contentDescription = "Passt zu ${percent(score)}" }, Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
        Text(percent(score), style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.primary, maxLines = 1)
        Dial(score, Modifier.weight(1f))
    }

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ExplorationDial(value: Double, onChange: (Double) -> Unit) {
    var v by remember(value) { mutableStateOf(value.toFloat()) }
    val label = when { v < .25f -> "Vertraut"; v < .5f -> "Ausgewogen"; v < .75f -> "Neugierig"; else -> "Neuland" }
    val c = MaterialTheme.colorScheme
    Column {
        FlowRow(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
            Text("Entdeckungsfreude", style = MaterialTheme.typography.titleMedium)
            Text(label, style = MaterialTheme.typography.titleMedium, color = c.primary)
        }
        Slider(
            v, { v = it }, Modifier.semantics { contentDescription = "Entdeckungsfreude"; stateDescription = label },
            onValueChangeFinished = { onChange(v.toDouble()) },
            thumb = { Box(Modifier.size(20.dp, 40.dp), Alignment.Center) { Box(Modifier.size(6.dp, 40.dp).background(c.primary, CircleShape)) } },
            track = { s -> Canvas(Modifier.fillMaxWidth().height(28.dp)) { dial(s.value, c.primary, c.onSurface.copy(alpha = .35f), needle = false) } },
        )
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
            Text("Nah an deinem Geschmack", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant)
            Text("Weit weg davon", Modifier.weight(1f), textAlign = TextAlign.End, style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant)
        }
    }
}

/** Always tappable: the controller looks up a missing or expired clip. */
@Composable
fun PlayButton(track: Track, player: PlayerState, onClick: () -> Unit, modifier: Modifier = Modifier, size: Dp = 56.dp) {
    val mine = player.trackId == track.id
    val playing = mine && player.playing; val loading = mine && player.loading
    val c = MaterialTheme.colorScheme
    Box(
        modifier.size(size).clip(CircleShape).background(Color(0xE60C1416)).clickable(onClickLabel = if (playing) "Pausieren" else "Abspielen", role = Role.Button, onClick = onClick)
            .semantics { contentDescription = if (playing) "Hörprobe von ${track.title} pausieren" else "Hörprobe von ${track.title} abspielen"; if (loading) stateDescription = "lädt" },
        Alignment.Center,
    ) {
        val ring = Color(0xFFFFB454)
        if (loading) CircularProgressIndicator(Modifier.fillMaxSize().padding(3.dp), ring, 3.dp)
        else if (mine) CircularProgressIndicator({ player.progress.coerceIn(0f, 1f) }, Modifier.fillMaxSize().padding(3.dp), ring, 3.dp, Color(0x40FFFFFF), StrokeCap.Round)
        Icon(if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, null, Modifier.size(size * .5f), Color.White)
    }
}

/** Lets a mouse drag a row sideways, which lists only do for fingers. Finger drags never get here, the list consumes them. */
fun Modifier.mouseDrag(state: ScrollableState) =
    pointerInput(state) { detectHorizontalDragGestures { change, by -> change.consume(); state.dispatchRawDelta(-by) } }

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier, sub: String? = null, action: (@Composable () -> Unit)? = null) =
    Row(modifier.fillMaxWidth().padding(horizontal = Gutter), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(text, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
            if (sub != null) Text(sub, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        action?.invoke()
    }

@Composable
fun Panel(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) =
    Column(modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).background(MaterialTheme.colorScheme.panel).padding(16.dp), content = content)

@Composable
fun PrimaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: ImageVector? = null, enabled: Boolean = true) =
    Button(onClick, modifier.heightIn(min = 52.dp), enabled, contentPadding = PaddingValues(horizontal = 22.dp, vertical = 10.dp)) { ButtonLabel(text, icon) }

@Composable
fun SecondaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: ImageVector? = null, danger: Boolean = false, enabled: Boolean = true) {
    val c = MaterialTheme.colorScheme
    OutlinedButton(onClick, modifier.heightIn(min = 48.dp), enabled, border = BorderStroke(1.dp, c.outline.copy(alpha = if (enabled) 1f else .4f)),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = if (danger) c.error else c.onSurface),
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp)) { ButtonLabel(text, icon) }
}

@Composable
private fun ButtonLabel(text: String, icon: ImageVector?) {
    if (icon != null) { Icon(icon, null, Modifier.size(20.dp)); Spacer(Modifier.width(8.dp)) }
    Text(text, textAlign = TextAlign.Center)
}

@Composable
fun BackBar(title: String, onBack: () -> Unit) = Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = Gutter, top = 8.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
    IconButton(onBack, Modifier.size(48.dp)) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Zurück") }
    Text(title, Modifier.padding(start = 4.dp).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
}

/** Shared look of empty and error screens: what happened, and the way on. */
@Composable
fun Notice(icon: ImageVector, title: String, text: String, modifier: Modifier = Modifier, actions: @Composable ColumnScope.() -> Unit = {}) =
    Column(modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 32.dp), Arrangement.spacedBy(10.dp), Alignment.CenterHorizontally) {
        Icon(icon, null, Modifier.size(40.dp), MaterialTheme.colorScheme.primary)
        Text(title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        Text(text, Modifier.widthIn(max = 420.dp), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        Spacer(Modifier.height(4.dp))
        actions()
    }

@Composable
fun ErrorNotice(message: String, onRetry: () -> Unit, modifier: Modifier = Modifier) =
    Notice(Icons.Rounded.CloudOff, "Das hat nicht geklappt", message, modifier) { PrimaryButton("Erneut versuchen", onRetry, icon = Icons.Rounded.Refresh) }

/** Placeholder with a slow pulse while something loads. */
@Composable
fun Skeleton(modifier: Modifier, shape: Shape = CoverShape) {
    val on = MaterialTheme.colorScheme.onSurface
    val alpha by rememberInfiniteTransition(label = "skeleton").animateFloat(
        .05f, .13f, infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "alpha")
    Box(modifier.clip(shape).drawBehind { drawRect(on.copy(alpha = alpha)) })
}

@Composable
fun TrackRow(track: Track, player: PlayerState, onPlay: () -> Unit, liked: Boolean, onLike: () -> Unit, modifier: Modifier = Modifier,
             sub: String? = null, onClick: (() -> Unit)? = null, onSpotify: (() -> Unit)? = null) {
    val buttons = @Composable {
        Row {
            if (onSpotify != null) IconButton(onSpotify, Modifier.size(48.dp)) { Icon(Icons.AutoMirrored.Rounded.OpenInNew, "${track.title} in Spotify öffnen", tint = MaterialTheme.colorScheme.onSurfaceVariant) }
            LikeButton(track, liked, onLike)
        }
    }
    // With large text two buttons beside the title would leave no room for whole words.
    val below = onSpotify != null && LocalDensity.current.fontScale > 1.25f
    Row(modifier.fillMaxWidth().then(if (onClick != null) Modifier.clickable(onClickLabel = "Im Finder öffnen", onClick = onClick) else Modifier)
        .padding(start = Gutter, end = 8.dp, top = 6.dp, bottom = 6.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Box {
            Cover(track.coverUrl, Modifier.size(60.dp), shape = RoundedCornerShape(8.dp))
            PlayButton(track, player, onPlay, Modifier.align(Alignment.Center), 48.dp)
        }
        Column(Modifier.weight(1f)) {
            Text(track.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(track.artist, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (sub != null) Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (below) buttons()
        }
        if (!below) buttons()
    }
}

@Composable
fun LikeButton(track: Track, liked: Boolean, onLike: () -> Unit, modifier: Modifier = Modifier) =
    IconButton({ if (!liked) onLike() }, modifier.size(48.dp)) {
        Icon(if (liked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder, if (liked) "${track.title} gefällt dir" else "${track.title} gefällt mir",
            tint = if (liked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
    }

@Composable
fun ArtistRow(artist: Artist, selected: Boolean, onToggle: () -> Unit) =
    Row(Modifier.fillMaxWidth().toggleable(selected, onToggle).padding(horizontal = Gutter, vertical = 6.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Cover(artist.imageUrl, Modifier.size(56.dp), shape = CircleShape, fallback = Icons.Rounded.Person)
        Column(Modifier.weight(1f)) {
            Text(artist.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(if (selected) "Lieblingskünstler" else artist.fans?.let(::fansLabel) ?: "Künstler", style = MaterialTheme.typography.bodyMedium,
                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Icon(if (selected) Icons.Rounded.CheckCircle else Icons.Rounded.AddCircleOutline, null, Modifier.padding(end = 6.dp).size(26.dp),
            if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
    }

fun Modifier.toggleable(selected: Boolean, onToggle: () -> Unit) =
    clickable(role = Role.Checkbox, onClick = onToggle).semantics { toggleableState = androidx.compose.ui.state.ToggleableState(selected) }

private fun fansLabel(n: Long) = when {
    n >= 1_000_000 -> String.format(java.util.Locale.GERMANY, "%.1f Mio. Fans", n / 1e6)
    n >= 1_000 -> "${n / 1000} Tsd. Fans"
    else -> "$n Fans"
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GenrePicker(selected: List<String>, onToggle: (String) -> Unit, modifier: Modifier = Modifier) =
    FlowRow(modifier, Arrangement.spacedBy(8.dp), Arrangement.spacedBy(8.dp)) { GENRES.forEach { g -> Chip(tagLabel(g), g in selected) { onToggle(g) } } }

@Composable
fun Chip(text: String, selected: Boolean, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Row(Modifier.heightIn(min = 48.dp).clip(CircleShape).background(if (selected) c.primary else c.panel)
        .border(1.dp, if (selected) c.primary else c.outline.copy(alpha = .5f), CircleShape).toggleable(selected, onClick).padding(horizontal = 16.dp, vertical = 8.dp),
        Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
        if (selected) Icon(Icons.Rounded.Check, null, Modifier.size(18.dp), c.onPrimary)
        Text(text, style = MaterialTheme.typography.labelLarge, color = if (selected) c.onPrimary else c.onSurface)
    }
}

fun <T> List<T>.toggle(item: T) = if (item in this) this - item else this + item
fun SeedPreferences.toggle(a: Artist) = copy(artists = if (artists.any { it.id == a.id }) artists.filter { it.id != a.id } else artists + a)
fun SeedPreferences.has(a: Artist) = artists.any { it.id == a.id }
