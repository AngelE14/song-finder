package de.songfinder.app.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import kotlin.math.abs

// Identity: the lit dial of an old radio. Petrol housing, amber light, tick scales. The covers bring every other colour.
private val Dark = darkColorScheme(
    primary = Color(0xFFFFB454), onPrimary = Color(0xFF2A1700),
    primaryContainer = Color(0xFF4A3010), onPrimaryContainer = Color(0xFFFFDDB0),
    secondary = Color(0xFFB4C9CA), onSecondary = Color(0xFF122022),
    secondaryContainer = Color(0xFF24363A), onSecondaryContainer = Color(0xFFE6EFEE),
    background = Color(0xFF0C1416), onBackground = Color(0xFFF0F5F3),
    surface = Color(0xFF0C1416), onSurface = Color(0xFFF0F5F3),
    surfaceVariant = Color(0xFF1B292C), onSurfaceVariant = Color(0xFFB2C1C1),
    surfaceContainer = Color(0xFF142023), surfaceContainerHigh = Color(0xFF1A282B), surfaceContainerHighest = Color(0xFF223236),
    surfaceContainerLow = Color(0xFF10191C), surfaceTint = Color.Transparent,
    outline = Color(0xFF7C8E90), outlineVariant = Color(0xFF2C3D40),
    error = Color(0xFFFFA08E), onError = Color(0xFF3C0A02),
    inverseSurface = Color(0xFFE6EFEE), inverseOnSurface = Color(0xFF142023), inversePrimary = Color(0xFF8A4300),
)
private val Light = lightColorScheme(
    primary = Color(0xFF8A4300), onPrimary = Color.White,
    primaryContainer = Color(0xFFFFDDB0), onPrimaryContainer = Color(0xFF4A2400),
    secondary = Color(0xFF38575B), onSecondary = Color.White,
    secondaryContainer = Color(0xFFD3E1E0), onSecondaryContainer = Color(0xFF122022),
    background = Color(0xFFF1F5F4), onBackground = Color(0xFF0F1C1F),
    surface = Color(0xFFF1F5F4), onSurface = Color(0xFF0F1C1F),
    surfaceVariant = Color(0xFFDEE7E6), onSurfaceVariant = Color(0xFF415357),
    surfaceContainer = Color(0xFFFFFFFF), surfaceContainerHigh = Color(0xFFFFFFFF), surfaceContainerHighest = Color(0xFFE3EBEA),
    surfaceContainerLow = Color(0xFFF7FAF9), surfaceTint = Color.Transparent,
    outline = Color(0xFF66797C), outlineVariant = Color(0xFFC4D1D0),
    error = Color(0xFFA62A12), onError = Color.White,
    inverseSurface = Color(0xFF17262A), inverseOnSurface = Color(0xFFF0F5F3), inversePrimary = Color(0xFFFFB454),
)

val ColorScheme.isDark get() = background.luminance() < .5f
/** Fixed order for genres and clusters, checked for colour-blind separation on both backgrounds. */
val ColorScheme.series get() =
    if (isDark) listOf(0xFFCC8412, 0xFF2E93D1, 0xFFD9573F, 0xFF1FA37F).map(::Color)
    else listOf(0xFFB86E00, 0xFF1F7FC0, 0xFFC9442C, 0xFF12876A).map(::Color)
/** Translucent, so panels keep the cover colour behind them. */
val ColorScheme.panel get() = if (isDark) Color.White.copy(alpha = .06f) else Color.White.copy(alpha = .62f)

/** Backdrop where no cover sets the colour. */
val ColorScheme.idleTint get() = if (isDark) Color(0xFF17303A) else Color(0xFFD6E6E6)

private fun style(size: Int, line: Int, weight: FontWeight, track: Float = 0f) =
    TextStyle(fontSize = size.sp, lineHeight = line.sp, fontWeight = weight, letterSpacing = track.em)

private val Type = Typography(
    displaySmall = style(34, 38, FontWeight.ExtraBold, -.025f),
    headlineMedium = style(28, 33, FontWeight.ExtraBold, -.02f),
    headlineSmall = style(23, 28, FontWeight.ExtraBold, -.015f),
    titleLarge = style(20, 25, FontWeight.Bold, -.01f),
    titleMedium = style(16, 21, FontWeight.SemiBold),
    titleSmall = style(14, 19, FontWeight.SemiBold),
    bodyLarge = style(16, 23, FontWeight.Normal),
    bodyMedium = style(14, 20, FontWeight.Normal),
    bodySmall = style(13, 18, FontWeight.Normal),
    labelLarge = style(15, 20, FontWeight.SemiBold),
    labelMedium = style(13, 17, FontWeight.Medium),
    labelSmall = style(11, 15, FontWeight.Medium),
)

@Composable
fun SongFinderTheme(dark: Boolean, content: @Composable () -> Unit) = MaterialTheme(
    colorScheme = if (dark) Dark else Light, typography = Type,
    shapes = Shapes(small = RoundedCornerShape(8.dp), medium = RoundedCornerShape(14.dp), large = RoundedCornerShape(20.dp), extraLarge = RoundedCornerShape(24.dp)),
    content = content,
)

/** The most present saturated colour of a cover; its average when the cover is grey. Null if pixels can't be read. */
fun dominantColor(image: ImageBitmap): Color? = runCatching {
    val px = image.toPixelMap()
    val weight = FloatArray(24); val sum = Array(24) { FloatArray(3) }
    val all = FloatArray(3); var n = 0
    val step = maxOf(1, minOf(px.width, px.height) / 40)
    for (y in 0 until px.height step step) for (x in 0 until px.width step step) {
        val c = px[x, y]
        val max = maxOf(c.red, c.green, c.blue); val min = minOf(c.red, c.green, c.blue); val d = max - min
        all[0] += c.red; all[1] += c.green; all[2] += c.blue; n++
        if (d < .08f) continue
        val h = when (max) { c.red -> (c.green - c.blue) / d + 6; c.green -> (c.blue - c.red) / d + 2; else -> (c.red - c.green) / d + 4 } % 6
        val b = (h * 4).toInt().coerceIn(0, 23); val w = d * (1 - abs(max - .65f))
        weight[b] += w; sum[b][0] += c.red * w; sum[b][1] += c.green * w; sum[b][2] += c.blue * w
    }
    val best = weight.indices.maxBy { weight[it] }
    if (weight[best] < n * .02f) Color(all[0] / n, all[1] / n, all[2] / n)
    else Color(sum[best][0] / weight[best], sum[best][1] / weight[best], sum[best][2] / weight[best])
}.getOrNull()

/** Moves a cover colour to a lightness on which all text colours keep a contrast of 4.5:1. */
fun backgroundTint(cover: Color, dark: Boolean): Color {
    val target = if (dark) Color(0xFF0C1416) else Color.White
    return (0..20).map { lerp(cover, target, it / 20f) }.first { if (dark) it.luminance() <= .05f else it.luminance() >= .72f }
}

private val tagNames = mapOf("r&b" to "R&B", "hip hop" to "Hip-Hop", "k-pop" to "K-Pop", "lo-fi" to "Lo-Fi",
    "classical" to "Klassik", "neoclassical" to "Neoklassik", "singer-songwriter" to "Singer-Songwriter", "post-rock" to "Post-Rock",
    "drum and bass" to "Drum and Bass", "electronic" to "Elektronisch", "country" to "Country")
fun tagLabel(tag: String) = tagNames[tag] ?: tag.split(' ').joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }
fun count(n: Int): String = String.format(java.util.Locale.GERMANY, "%,d", n)
fun percent(v: Double) = "${(v.coerceIn(0.0, 1.0) * 100).let { Math.round(it) }}\u00A0%"
