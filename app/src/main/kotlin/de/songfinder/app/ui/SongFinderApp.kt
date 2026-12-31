package de.songfinder.app.ui

import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import de.songfinder.core.*

enum class Tab(val label: String, val icon: ImageVector) {
    START("Start", Icons.Rounded.Home), FINDER("Finder", Icons.Rounded.Radio),
    PROFILE("Profil", Icons.Rounded.GraphicEq), SETTINGS("Einstellungen", Icons.Rounded.Settings)
}
enum class Overlay { SEARCH, SEEDS, SPOTIFY }

/** Navigation state. The activity connects the system back button: enabled = [canGoBack], action = [back]. */
@Stable
class UiNav(tab: Tab = Tab.START) {
    var tab by mutableStateOf(tab)
    val overlays = mutableStateListOf<Overlay>()
    /** Liked outside the finder in this session; the state has no field for it. */
    val liked = mutableStateListOf<String>()
    var onboardingStep by mutableStateOf(0)
    val canGoBack get() = overlays.isNotEmpty() || tab != Tab.START || onboardingStep > 0
    fun back() {
        if (overlays.isNotEmpty()) overlays.removeAt(overlays.lastIndex)
        else if (onboardingStep > 0) onboardingStep--
        else tab = Tab.START
    }
    fun open(o: Overlay) { if (overlays.lastOrNull() != o) overlays += o }
}

@Composable
fun SongFinderApp(
    actions: AppActions,
    loadImage: suspend (url: String) -> ImageBitmap?,
    nav: UiNav = remember { UiNav() },
    dark: Boolean = isSystemInDarkTheme(),
) {
    val state by actions.state.collectAsState()
    val images = remember { Images(loadImage) }
    LaunchedEffect(state.onboarded) { if (state.onboarded) nav.onboardingStep = 0 }
    SongFinderTheme(dark) {
        CompositionLocalProvider(LocalImages provides images, LocalContentColor provides MaterialTheme.colorScheme.onBackground) {
            val overlay = nav.overlays.lastOrNull()
            val tintUrl = when {
                !state.onboarded || overlay != null -> ""
                nav.tab == Tab.START -> state.home.highlight?.track?.coverUrl.orEmpty()
                nav.tab == Tab.FINDER -> state.finder.current?.track?.coverUrl.orEmpty()
                else -> ""
            }
            CoverBackdrop(tintUrl) {
                val snackbar = remember { SnackbarHostState() }
                LaunchedEffect(state.message) { state.message?.let { snackbar.showSnackbar(it); actions.messageShown() } }
                BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                    val wide = maxWidth >= 600.dp
                    val showNav = state.ready && state.onboarded && overlay == null
                    val typing = WindowInsets.ime.getBottom(LocalDensity.current) > 0
                    Row {
                        if (showNav && wide) NavItems(nav, vertical = true)
                        Column(Modifier.weight(1f)) {
                            Box(Modifier.weight(1f)) {
                                Screens(state, actions, nav, overlay)
                                SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
                            }
                            if (showNav && !wide && !typing) NavItems(nav, vertical = false)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Screens(state: AppState, actions: AppActions, nav: UiNav, overlay: Overlay?) {
    // Keeps each tab's scroll position while another one is open.
    val holder = rememberSaveableStateHolder()
    val target: Any? = overlay ?: when { !state.ready -> null; !state.onboarded -> "onboarding"; else -> nav.tab }
    Crossfade(target, animationSpec = tween(180), label = "screen") { screen ->
        holder.SaveableStateProvider(screen?.toString() ?: "loading") {
            when (screen) {
                null -> Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }
                "onboarding" -> OnboardingScreen(state, actions, nav)
                Overlay.SEARCH -> SearchScreen(state, actions, nav)
                Overlay.SEEDS -> SeedsScreen(state, actions, nav)
                Overlay.SPOTIFY -> SpotifyScreen(state, actions, nav)
                Tab.START -> HomeScreen(state, actions, nav)
                Tab.FINDER -> FinderScreen(state, actions, nav)
                Tab.PROFILE -> ProfileScreen(state, nav)
                Tab.SETTINGS -> SettingsScreen(state, actions, nav)
            }
        }
    }
}

/** The core idea: the current cover colours the whole room. */
@Composable
private fun CoverBackdrop(coverUrl: String, content: @Composable () -> Unit) {
    val images = LocalImages.current; val c = MaterialTheme.colorScheme
    val cover by produceState(images.cachedTint(coverUrl), coverUrl) { value = if (coverUrl.isEmpty()) null else images.tint(coverUrl) }
    val tint by animateColorAsState(cover?.let { backgroundTint(it, c.isDark) } ?: c.idleTint, tween(600), label = "tint")
    Box(Modifier.fillMaxSize().background(c.background).drawBehind {
        drawRect(Brush.verticalGradient(0f to tint, .45f to tint.copy(alpha = .75f), 1f to tint.copy(alpha = .25f)))
    }) { content() }
}

@Composable
private fun NavItems(nav: UiNav, vertical: Boolean) {
    CapFont(1.1f) {
        val items: @Composable (Modifier) -> Unit = { m -> Tab.entries.forEach { NavItem(it, nav.tab == it, { nav.tab = it }, m) } }
        if (vertical) Column(Modifier.width(96.dp).fillMaxHeight().selectableGroup(), Arrangement.spacedBy(12.dp, Alignment.CenterVertically)) { items(Modifier.fillMaxWidth()) }
        else Row(Modifier.fillMaxWidth().selectableGroup().padding(vertical = 4.dp)) { items(Modifier.weight(1f)) }
    }
}

@Composable
private fun NavItem(tab: Tab, selected: Boolean, onClick: () -> Unit, modifier: Modifier) {
    val c = MaterialTheme.colorScheme
    val color by animateColorAsState(if (selected) c.primary else c.onSurfaceVariant, label = "nav")
    Column(modifier.heightIn(min = 56.dp).clip(MaterialTheme.shapes.medium).selectable(selected, role = Role.Tab, onClick = onClick).padding(vertical = 6.dp),
        Arrangement.spacedBy(3.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
        Icon(tab.icon, null, Modifier.size(24.dp), color)
        Text(tab.label, style = MaterialTheme.typography.labelSmall, color = color, maxLines = 1, softWrap = false)
        Box(Modifier.size(16.dp, 3.dp).background(if (selected) c.primary else Color.Transparent, CircleShape))
    }
}
