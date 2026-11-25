package dev.privateassistant.app.ui

import android.content.Context
import android.content.ContextWrapper
import android.graphics.Color as AndroidColor
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.privateassistant.app.AppGraph
import dev.privateassistant.app.voice.VoicePhase
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val IDLE_MILLIS = 2 * 60_000L

/**
 * The app's frame: a slim rail, the current screen, and the assistant bar under
 * every screen. It also decides when to fall back to the idle clock, how bright
 * the window is ([ScreenBrightness]) and how the system bars look ([SystemBars]).
 *
 * @param launcher where the launcher is; the activity passes its own so the Home key can reach it.
 * @param onScreenBrightness the window brightness 0–1, or null for the system's; called on every change.
 * @param startIdle test hook: show the idle screen immediately (when [launcher] is not given).
 * @param nightOverride test hook: force night (22:00–07:00) on or off instead of reading the clock.
 */
@Composable
fun AppRoot(
    graph: AppGraph,
    onVoiceSettingChanged: () -> Unit,
    onScreenBrightness: (Float?) -> Unit = {},
    startIdle: Boolean = false,
    nightOverride: Boolean? = null,
    launcher: LauncherState? = null,
) {
    val nav = launcher ?: remember { LauncherState(startIdle) }
    val themeSettings by graph.settings.settings.collectAsStateWithLifecycle()
    val forecast by graph.weather.collectAsStateWithLifecycle()
    val now by produceState(java.time.LocalDateTime.now()) {
        while (true) {
            delay(60_000)
            value = java.time.LocalDateTime.now()
        }
    }
    val today = forecast?.days?.firstOrNull { it.date == now.toLocalDate() }
    val night = nightOverride ?: isNight(now)
    // Late in the evening the dashboard dims whatever theme was chosen: no bright amber, softer text.
    val wanted = if (night) Palettes.Night else Palettes.resolve(themeSettings.theme, Palettes.isDaylight(now, today?.sunrise, today?.sunset), themeSettings.nightTheme)
    var shown by remember { mutableStateOf(wanted) }
    var chosen by remember { mutableStateOf(themeSettings.theme to themeSettings.nightTheme) }
    // A theme the household picks applies at once. A change caused by sunrise or sunset waits until the
    // idle clock is showing (or happens at once if idling is off), so the screen never flips in someone's hands.
    LaunchedEffect(wanted, nav.idle, themeSettings.theme, themeSettings.nightTheme, themeSettings.ambientMode) {
        val picked = themeSettings.theme to themeSettings.nightTheme
        if (picked != chosen || nav.idle || !themeSettings.ambientMode || !themeSettings.onboardingDone) shown = wanted
        chosen = picked
    }
    HomeTheme(shown) {
        val settings by graph.settings.settings.collectAsStateWithLifecycle()
        val voice by graph.voice.state.collectAsStateWithLifecycle()
        val ringing by graph.timeAndLists.agenda.ringing.collectAsStateWithLifecycle()
        val snackbar = remember { SnackbarHostState() }

        LaunchedEffect(Unit) { graph.messages.collect { if (!snackbar.isShowing(it)) snackbar.showSnackbar(it, duration = SnackbarDuration.Long) } }
        // A light command that didn't take is shown on its card. Only where no card shows it (another
        // screen, or a light hidden from Home) does it need a message: naming the light, with Retry.
        LaunchedEffect(Unit) {
            graph.lightRequests.failed.collect { failure ->
                val homeShown = nav.screen == Screen.HOME && !nav.idle && graph.settings.value.onboardingDone && !nav.rerunSetup
                if (!needsMessage(failure, homeShown, graph.settings.value.home.hiddenOnHome)) return@collect
                val text = failureMessage(failure)
                if (snackbar.isShowing(text)) return@collect
                launch {
                    val result = snackbar.showSnackbar(text, actionLabel = "Retry", duration = SnackbarDuration.Long)
                    if (result == SnackbarResult.ActionPerformed) graph.lightRequests.retry(listOf(failure))
                }
            }
        }
        // As the launcher there is nowhere to go "back" to; back returns to the dashboard. Panels, sub-views
        // and setup steps register their own handlers after this one, so Back closes those first.
        BackHandler(enabled = true) { nav.screen = Screen.HOME }

        val onboarding = !settings.onboardingDone || nav.rerunSetup
        val voiceBusy = voice.phase == VoicePhase.LISTENING || voice.phase == VoicePhase.THINKING || voice.phase == VoicePhase.SPEAKING

        // Idle after two minutes without touch or speech. Voice activity and a finishing timer wake the screen.
        LaunchedEffect(nav.activity, settings.ambientMode, onboarding, voiceBusy) {
            nav.countdownRestarted()
            if (settings.ambientMode && !onboarding && !voiceBusy) {
                delay(IDLE_MILLIS)
                nav.screen = Screen.HOME
                nav.idle = true
            }
        }
        LaunchedEffect(Unit) { graph.timeAndLists.agenda.started.collect { nav.touched() } }
        val idleClock = nav.idle && !onboarding && !voiceBusy && voice.notice == null && voice.reply.isEmpty()

        // One brightness for (idle clock, night), recomputed whenever either changes: night is re-read every minute,
        // so an idle clock started at 21:59 dims at 22:00 and one from the night brightens at 07:00.
        val context = LocalContext.current
        LaunchedEffect(idleClock, night) { onScreenBrightness(ScreenBrightness.level(idleClock, night, ScreenBrightness.system(context.contentResolver))) }
        val bars = SystemBars.of(shown, idleClock, ringing.isNotEmpty() && !onboarding)
        LaunchedEffect(bars) { context.findActivity()?.applySystemBars(bars) }

        Surface(
            Modifier.fillMaxSize().pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        awaitPointerEvent(PointerEventPass.Initial)
                        nav.touched()
                    }
                }
            },
            color = MaterialTheme.colorScheme.background,
        ) {
            Box(Modifier.windowInsetsPadding(WindowInsets.safeDrawing)) {
                when {
                    onboarding -> OnboardingScreen(graph, onVoiceSettingChanged) {
                        graph.settings.update { it.copy(onboardingDone = true) }
                        nav.rerunSetup = false
                        nav.screen = Screen.HOME
                    }
                    idleClock -> AmbientScreen(graph, nightOverride = nightOverride) { nav.touched() }
                    // The Home key bumps resets: everything below is composed afresh, so every panel and dialog closes.
                    else -> key(nav.resets) { Row(Modifier.fillMaxSize()) {
                        Rail(nav.screen) { nav.screen = it }
                        Column(Modifier.weight(1f).fillMaxHeight().padding(end = Dim.Pad, top = Dim.Pad, bottom = Dim.Gap), verticalArrangement = Arrangement.spacedBy(Dim.Gap)) {
                            Box(Modifier.weight(1f).fillMaxWidth()) {
                                when (nav.screen) {
                                    Screen.HOME -> HomeScreen(graph) {
                                        nav.section = it
                                        nav.screen = Screen.SETTINGS
                                    }
                                    Screen.APPS -> AppsScreen(graph)
                                    // With a PIN set, Settings asks for it unless it was unlocked in the last five minutes.
                                    Screen.SETTINGS -> PinGate(graph) { SettingsScreen(graph, nav.section, { nav.section = it }, onVoiceSettingChanged) { nav.rerunSetup = true } }
                                }
                            }
                            AssistantBar(graph) {
                                nav.section = SettingsSection.VOICE
                                nav.screen = Screen.SETTINGS
                            }
                        }
                    } }
                }
                // A ringing timer, alarm or reminder covers everything, the idle clock included.
                if (!onboarding) RingingOverlay(graph, night)
                // At the bottom, as M3 places it, just above the assistant bar so it never covers it.
                // In the palette's own inverse (its text colour as the surface), not M3's stock purple action.
                SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(bottom = AssistantBarHeight + Dim.Gap * 2)) {
                    Snackbar(it, containerColor = Ink.Text, contentColor = Ink.Background, actionColor = Ink.Background)
                }
            }
        }
    }
}

/** True when [text] is already on screen or waiting, so a burst of the same message shows once. */
private fun SnackbarHostState.isShowing(text: String): Boolean = currentSnackbarData?.visuals?.message == text

/**
 * Three destinations, each a 72 dp target with its name written out. With larger text the rail widens to
 * keep each name on one line, rather than breaking "Settings" in two.
 */
@Composable
private fun Rail(current: Screen, onSelect: (Screen) -> Unit) {
    Column(
        Modifier.widthIn(min = 96.dp).width(androidx.compose.foundation.layout.IntrinsicSize.Max).fillMaxHeight().padding(vertical = Dim.Pad, horizontal = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
    ) {
        for (s in Screen.entries) {
            val selected = s == current
            Column(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 88.dp)
                    .clip(RoundedCornerShape(Dim.ControlRadius))
                    .background(if (selected) Ink.Raised else Ink.Background)
                    .focusRing()
                    .clickable(role = Role.Tab) { onSelect(s) }
                    .semantics { this.selected = selected },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Icon(
                    when (s) {
                        Screen.HOME -> Icons.Default.Home
                        Screen.APPS -> Icons.Default.Apps
                        Screen.SETTINGS -> Icons.Default.Settings
                    },
                    contentDescription = null,
                    tint = if (selected) Ink.Text else Ink.TextSecondary,
                    modifier = Modifier.size(28.dp),
                )
                Text(s.label, style = MaterialTheme.typography.labelSmall, color = if (selected) Ink.Text else Ink.TextSecondary, maxLines = 1, softWrap = false, modifier = Modifier.padding(horizontal = 8.dp))
                Box(Modifier.padding(top = 4.dp).width(28.dp).height(4.dp).clip(RoundedCornerShape(2.dp)).background(if (selected) Ink.Text else Ink.Background))
            }
        }
        Spacer(Modifier.height(0.dp))
    }
}

private tailrec fun Context.findActivity(): ComponentActivity? = when (this) {
    is ComponentActivity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/** Transparent bars over the page, icons dark or light to suit it, hidden on the idle clock and the ringing screen. */
private fun ComponentActivity.applySystemBars(bars: SystemBars) {
    val style = if (bars.darkIcons) SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT) else SystemBarStyle.dark(AndroidColor.TRANSPARENT)
    enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
    val controller = WindowCompat.getInsetsController(window, window.decorView)
    controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    if (bars.hidden) controller.hide(WindowInsetsCompat.Type.systemBars()) else controller.show(WindowInsetsCompat.Type.systemBars())
}
