package de.songfinder.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import de.songfinder.core.*
import kotlin.math.roundToInt

private const val ENOUGH = 5

/** Single readable column, centred on tablets. */
@Composable
fun ScrollPage(title: String, spacing: Int = 28, content: @Composable ColumnScope.() -> Unit) = Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), Alignment.TopCenter) {
    Column(Modifier.widthIn(max = 680.dp).fillMaxWidth().padding(top = 16.dp, bottom = 32.dp), Arrangement.spacedBy(spacing.dp)) {
        if (title.isNotEmpty()) CapFont(1.15f) { Text(title, Modifier.padding(horizontal = Gutter).semantics { heading() }, style = MaterialTheme.typography.displaySmall) }
        content()
    }
}

@Composable
fun ProfileScreen(state: AppState, nav: UiNav) = ScrollPage("Dein Profil") {
    val p = state.profile
    val rated = (p?.likes ?: 0) + (p?.dislikes ?: 0)
    if (p == null || rated < ENOUGH) {
        Notice(Icons.Rounded.GraphicEq, "Dein Profil entsteht gerade",
            if (rated == 0) "Bewerte $ENOUGH Songs im Finder. Danach siehst du hier, was deinen Geschmack ausmacht." else "Noch ${ENOUGH - rated} ${if (ENOUGH - rated == 1) "Bewertung" else "Bewertungen"}, dann zeigt sich dein erstes Muster.") {
            Dial(rated / ENOUGH.toDouble(), Modifier.fillMaxWidth().padding(vertical = 12.dp).semantics { contentDescription = "$rated von $ENOUGH Bewertungen" }, 32.dp)
            PrimaryButton("Zum Finder", { nav.tab = Tab.FINDER }, icon = Icons.Rounded.Radio)
            SecondaryButton("Künstler und Genres wählen", { nav.open(Overlay.SEEDS) })
        }
        return@ScrollPage
    }
    val c = MaterialTheme.colorScheme
    Row(Modifier.padding(horizontal = Gutter).height(IntrinsicSize.Min), Arrangement.spacedBy(10.dp)) {
        Stat(count(p.likes), "Likes", Modifier.weight(1f)); Stat(count(p.dislikes), "Dislikes", Modifier.weight(1f))
        Stat(p.hitRate.lastOrNull()?.let(::percent) ?: "–", "Treffer", Modifier.weight(1f))
    }
    if (p.clusters.isNotEmpty()) Section("Deine Geschmackswelten", "Gruppen von Songs, die für dich zusammengehören") {
        val shown = p.clusters.take(4)
        Row(Modifier.fillMaxWidth().height(14.dp).clearAndSetSemantics { }, Arrangement.spacedBy(2.dp)) {
            shown.forEachIndexed { i, cl -> Box(Modifier.weight(cl.share.toFloat().coerceAtLeast(.02f)).fillMaxHeight().background(c.series[i], MaterialTheme.shapes.extraSmall)) }
            val rest = 1 - shown.sumOf { it.share }
            if (rest > .02) Box(Modifier.weight(rest.toFloat()).fillMaxHeight().background(c.outline, MaterialTheme.shapes.extraSmall))
        }
        shown.forEachIndexed { i, cl ->
            Row(Modifier.semantics(mergeDescendants = true) { }, Arrangement.spacedBy(12.dp)) {
                Box(Modifier.padding(top = 5.dp).size(12.dp).background(c.series[i], CircleShape))
                Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) {
                    Text(cl.label, style = MaterialTheme.typography.titleMedium)
                    if (cl.topTags.isNotEmpty()) Text(cl.topTags.joinToString(", ") { tagLabel(it) }, style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant)
                    if (cl.topArtists.isNotEmpty()) Text("Mit ${cl.topArtists.joinToString(", ")}", style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant)
                    cl.whenLabel?.let { Text("Vor allem $it", style = MaterialTheme.typography.bodyMedium, color = c.primary) }
                }
                Text(percent(cl.share), style = MaterialTheme.typography.titleMedium)
            }
        }
    }
    if (p.genres.isNotEmpty()) Section("Genres") { Bars(p.genres.take(8).map { tagLabel(it.first) to it.second }) }
    if (p.artists.isNotEmpty()) Section("Künstler") { Bars(p.artists.take(8)) }
    if (p.audio.isNotEmpty()) Section("So klingt dein Geschmack", "Gemessen an den Hörproben der Songs, die du magst") {
        p.audio.forEach { (name, v) ->
            Column(Modifier.clearAndSetSemantics { contentDescription = "$name: ${percent(v)}" }, Arrangement.spacedBy(6.dp)) {
                Row { Text(name, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall); Text(percent(v), style = MaterialTheme.typography.titleSmall) }
                Dial(v, Modifier.fillMaxWidth(), 20.dp)
            }
        }
    }
    if (p.patterns.isNotEmpty()) Section("Erkannte Muster") {
        p.patterns.sortedByDescending { it.positive }.forEach { m ->
            Row(Modifier.semantics(mergeDescendants = true) { }, Arrangement.spacedBy(12.dp)) {
                Icon(if (m.positive) Icons.Rounded.ThumbUp else Icons.Rounded.ThumbDown, if (m.positive) "Mag ich" else "Mag ich nicht", Modifier.padding(top = 2.dp).size(20.dp), if (m.positive) c.primary else c.onSurfaceVariant)
                Column {
                    Text(m.text, style = MaterialTheme.typography.bodyLarge)
                    Text(if (m.evidence == 1) "aus einer Bewertung" else "aus ${m.evidence} Bewertungen", style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant)
                }
            }
        }
    }
    if (p.evolution.size >= 2) Section("Wie sich dein Geschmack bewegt", "Anteil der Genres pro Monat") { Evolution(p.evolution.takeLast(8)) }
    if (p.hitRate.isNotEmpty()) Section("Trefferquote", "Wie viele Vorschläge du mochtest, gemessen in Blöcken von 20 Songs") {
        if (p.hitRate.size < 2) Text("Erster Block: ${percent(p.hitRate[0])}. Ab 40 bewerteten Vorschlägen siehst du hier den Verlauf.", style = MaterialTheme.typography.bodyLarge)
        else HitRate(p.hitRate)
    }
    if (p.weights.isNotEmpty()) Section("Was Song Finder gelernt hat", "Welche Hinweise bei dir am besten vorhersagen, ob ein Song passt") {
        val sum = p.weights.sumOf { it.second.coerceAtLeast(0.0) }.takeIf { it > 0 } ?: 1.0
        Bars(p.weights.sortedByDescending { it.second }.map { (signalLabels[it.first] ?: tagLabel(it.first)) to it.second.coerceAtLeast(0.0) / sum }, showValue = true)
    }
}

@Composable
private fun Section(title: String, sub: String? = null, content: @Composable ColumnScope.() -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
    SectionTitle(title, sub = sub)
    Panel(Modifier.padding(horizontal = Gutter)) { Column(verticalArrangement = Arrangement.spacedBy(16.dp), content = content) }
}

@Composable
private fun Stat(value: String, label: String, modifier: Modifier) = CapFont(1.15f) {
    Column(modifier.fillMaxHeight().background(MaterialTheme.colorScheme.panel, MaterialTheme.shapes.medium).padding(12.dp).semantics(mergeDescendants = true) { }) {
        Text(value, style = MaterialTheme.typography.headlineSmall, maxLines = 1)
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Ranking; lengths are relative to the strongest entry. */
@Composable
private fun Bars(items: List<Pair<String, Double>>, showValue: Boolean = false) {
    val max = items.maxOf { it.second }.takeIf { it > 0 } ?: 1.0; val c = MaterialTheme.colorScheme
    items.forEach { (label, v) ->
        Column(Modifier.semantics(mergeDescendants = true) { }, Arrangement.spacedBy(5.dp)) {
            Row { Text(label, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall); if (showValue) Text(percent(v), style = MaterialTheme.typography.titleSmall) }
            Canvas(Modifier.fillMaxWidth().height(7.dp)) {
                val r = CornerRadius(size.height / 2)
                drawRoundRect(c.onSurface.copy(alpha = .1f), cornerRadius = r)
                drawRoundRect(c.primary, size = Size(maxOf(size.height, size.width * (v / max).toFloat().coerceIn(0f, 1f)), size.height), cornerRadius = r)
            }
        }
    }
}

private val months = listOf("Jan", "Feb", "Mär", "Apr", "Mai", "Jun", "Jul", "Aug", "Sep", "Okt", "Nov", "Dez")
private fun monthLabel(s: String) = s.substringAfter('-', "").toIntOrNull()?.let { months.getOrNull(it - 1) } ?: s

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Evolution(data: List<Pair<String, Map<String, Double>>>) {
    val c = MaterialTheme.colorScheme
    val top = data.flatMap { it.second.entries }.groupBy({ it.key }, { it.value }).mapValues { it.value.sum() }.entries.sortedByDescending { it.value }.take(4).map { it.key }
    val columns = data.map { (month, shares) ->
        val total = shares.values.sum().takeIf { it > 0 } ?: 1.0
        val main = top.map { ((shares[it] ?: 0.0) / total).toFloat() }
        month to main + (1f - main.sum()).coerceAtLeast(0f)
    }
    val colors = c.series + c.outline
    Row(Modifier.fillMaxWidth().height(180.dp).semantics {
        contentDescription = columns.joinToString(". ") { (m, v) -> "${monthLabel(m)}: " + top.indices.joinToString { "${tagLabel(top[it])} ${percent(v[it].toDouble())}" } }
    }, Arrangement.spacedBy(8.dp)) {
        columns.forEach { (month, values) ->
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Canvas(Modifier.weight(1f).widthIn(max = 44.dp).fillMaxWidth()) {
                    var y = size.height
                    values.forEachIndexed { i, v ->
                        val h = v * size.height; y -= h
                        if (h > 3.dp.toPx()) drawRoundRect(colors[if (i == values.lastIndex) 4 else i], Offset(0f, y), Size(size.width, h - 2.dp.toPx()), CornerRadius(3.dp.toPx()))
                    }
                }
                Text(monthLabel(month), Modifier.padding(top = 6.dp).clearAndSetSemantics { }, style = MaterialTheme.typography.labelSmall, color = c.onSurfaceVariant, maxLines = 1, softWrap = false)
            }
        }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        (top.map(::tagLabel) + if (columns.any { it.second.last() > .01f }) listOf("Andere") else emptyList()).forEachIndexed { i, label ->
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(10.dp).background(if (i < top.size) colors[i] else colors[4], CircleShape)); Text(label, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

@Composable
private fun HitRate(rates: List<Double>) {
    val c = MaterialTheme.colorScheme
    val change = ((rates.last() - rates.first()) * 100).roundToInt()
    Text(when { change > 2 -> "$change Prozentpunkte besser als am Anfang"; change < -2 -> "${-change} Prozentpunkte unter dem Anfang"; else -> "Etwa gleich wie am Anfang" }, style = MaterialTheme.typography.titleMedium)
    Row(Modifier.fillMaxWidth().height(150.dp).semantics { contentDescription = "Trefferquote je Block: " + rates.joinToString { percent(it) } }, Arrangement.spacedBy(10.dp)) {
        Column(Modifier.fillMaxHeight().clearAndSetSemantics { }, Arrangement.SpaceBetween, Alignment.End) {
            listOf("100 %", "50 %", "0 %").forEach { Text(it, style = MaterialTheme.typography.labelSmall, color = c.onSurfaceVariant) }
        }
        Canvas(Modifier.weight(1f).fillMaxHeight().padding(vertical = 8.dp)) {
            for (y in listOf(0f, .5f, 1f)) drawLine(c.onSurface.copy(alpha = .15f), Offset(0f, y * size.height), Offset(size.width, y * size.height), 1.dp.toPx())
            val r = 5.dp.toPx(); val w = size.width - 2 * r
            val points = rates.mapIndexed { i, v -> Offset(r + w * i / (rates.size - 1), size.height * (1 - v.coerceIn(0.0, 1.0).toFloat())) }
            val line = Path().apply { points.forEachIndexed { i, p -> if (i == 0) moveTo(p.x, p.y) else lineTo(p.x, p.y) } }
            drawPath(line, c.primary, style = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            drawCircle(c.primary, r, points.last())
        }
    }
    Row(Modifier.fillMaxWidth().clearAndSetSemantics { }, Arrangement.SpaceBetween) {
        Text("Erster Block: ${percent(rates.first())}", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant)
        Text("Jetzt: ${percent(rates.last())}", style = MaterialTheme.typography.titleSmall)
    }
}
