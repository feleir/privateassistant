package dev.privateassistant.app.ui

import androidx.activity.compose.BackHandler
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
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.privateassistant.app.AppGraph
import dev.privateassistant.app.voice.VoicePhase
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class Screen(val label: String) { HOME("Home"), APPS("Apps"), SETTINGS("Settings") }

private const val IDLE_MILLIS = 2 * 60_000L

/**
 * The app's frame: a slim rail, the current screen, and the assistant bar under
 * every screen. It also decides when to fall back to the idle clock.
 *
 * @param startIdle test hook: show the idle screen immediately.
 * @param nightOverride test hook: force night (22:00–07:00) on or off instead of reading the clock.
 */
@Composable
fun AppRoot(
    graph: AppGraph,
    onVoiceSettingChanged: () -> Unit,
    onScreenBrightness: (Float?) -> Unit = {},
    startIdle: Boolean = false,
    nightOverride: Boolean? = null,
) {
    val themeSettings by graph.settings.settings.collectAsStateWithLifecycle()
    val forecast by graph.weather.collectAsStateWithLifecycle()
    val now by produceState(java.time.LocalDateTime.now()) {
        while (true) {
            delay(60_000)
            value = java.time.LocalDateTime.now()
        }
    }
    var idle by remember { mutableStateOf(startIdle) }
    val today = forecast?.days?.firstOrNull { it.date == now.toLocalDate() }
    val night = nightOverride ?: isNight(now)
    // Late in the evening the dashboard dims whatever theme was chosen: no bright amber, softer text.
    val wanted = if (night) Palettes.Night else Palettes.resolve(themeSettings.theme, Palettes.isDaylight(now, today?.sunrise, today?.sunset), themeSettings.nightTheme)
    var shown by remember { mutableStateOf(wanted) }
    var chosen by remember { mutableStateOf(themeSettings.theme to themeSettings.nightTheme) }
    // A theme the household picks applies at once. A change caused by sunrise or sunset waits until the
    // idle clock is showing (or happens at once if idling is off), so the screen never flips in someone's hands.
    LaunchedEffect(wanted, idle, themeSettings.theme, themeSettings.nightTheme, themeSettings.ambientMode) {
        val picked = themeSettings.theme to themeSettings.nightTheme
        if (picked != chosen || idle || !themeSettings.ambientMode || !themeSettings.onboardingDone) shown = wanted
        chosen = picked
    }
    HomeTheme(shown) {
        val settings by graph.settings.settings.collectAsStateWithLifecycle()
        val voice by graph.voice.state.collectAsStateWithLifecycle()
        var screen by rememberSaveable { mutableStateOf(Screen.HOME) }
        var section by rememberSaveable { mutableStateOf(SettingsSection.STATUS) }
        var rerunSetup by rememberSaveable { mutableStateOf(false) }
        var lastTouch by remember { mutableLongStateOf(System.currentTimeMillis()) }
        val snackbar = remember { SnackbarHostState() }

        LaunchedEffect(Unit) { graph.messages.collect { if (!snackbar.isShowing(it)) snackbar.showSnackbar(it, duration = SnackbarDuration.Long) } }
        // A light command that didn't take is shown on its card. Only where no card shows it (another
        // screen, or a light hidden from Home) does it need a message: naming the light, with Retry.
        LaunchedEffect(Unit) {
            graph.lightRequests.failed.collect { failure ->
                val homeShown = screen == Screen.HOME && !idle && graph.settings.value.onboardingDone && !rerunSetup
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
        BackHandler(enabled = true) { screen = Screen.HOME }

        val onboarding = !settings.onboardingDone || rerunSetup
        val voiceBusy = voice.phase == VoicePhase.LISTENING || voice.phase == VoicePhase.THINKING || voice.phase == VoicePhase.SPEAKING

        // Idle after two minutes without touch or speech. Voice activity and a finishing timer wake the screen.
        LaunchedEffect(lastTouch, settings.ambientMode, onboarding, voiceBusy) {
            if (!startIdle) idle = false
            if (settings.ambientMode && !onboarding && !voiceBusy) {
                delay(IDLE_MILLIS)
                screen = Screen.HOME
                idle = true
            }
        }
        LaunchedEffect(Unit) { graph.timeAndLists.agenda.started.collect { lastTouch = System.currentTimeMillis() } }
        LaunchedEffect(idle) { onScreenBrightness(if (!idle) null else if (night) 0.05f else 0.3f) }

        Surface(
            Modifier.fillMaxSize().pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        awaitPointerEvent(PointerEventPass.Initial)
                        lastTouch = System.currentTimeMillis()
                    }
                }
            },
            color = MaterialTheme.colorScheme.background,
        ) {
            Box(Modifier.windowInsetsPadding(WindowInsets.safeDrawing)) {
                when {
                    onboarding -> OnboardingScreen(graph, onVoiceSettingChanged) {
                        graph.settings.update { it.copy(onboardingDone = true) }
                        rerunSetup = false
                        screen = Screen.HOME
                    }
                    idle && !voiceBusy && voice.notice == null && voice.reply.isEmpty() -> AmbientScreen(graph, nightOverride = nightOverride) { lastTouch = System.currentTimeMillis() }
                    else -> Row(Modifier.fillMaxSize()) {
                        Rail(screen) { screen = it }
                        Column(Modifier.weight(1f).fillMaxHeight().padding(end = Dim.Pad, top = Dim.Pad, bottom = Dim.Gap), verticalArrangement = Arrangement.spacedBy(Dim.Gap)) {
                            Box(Modifier.weight(1f).fillMaxWidth()) {
                                when (screen) {
                                    Screen.HOME -> HomeScreen(graph) {
                                        section = it
                                        screen = Screen.SETTINGS
                                    }
                                    Screen.APPS -> AppsScreen(graph)
                                    // With a PIN set, Settings asks for it unless it was unlocked in the last five minutes.
                                    Screen.SETTINGS -> PinGate(graph) { SettingsScreen(graph, section, { section = it }, onVoiceSettingChanged) { rerunSetup = true } }
                                }
                            }
                            AssistantBar(graph) {
                                section = SettingsSection.VOICE
                                screen = Screen.SETTINGS
                            }
                        }
                    }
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

/** Three destinations, each a 72 dp target with its name written out. */
@Composable
private fun Rail(current: Screen, onSelect: (Screen) -> Unit) {
    Column(Modifier.width(96.dp).fillMaxHeight().padding(vertical = Dim.Pad), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically)) {
        for (s in Screen.entries) {
            val selected = s == current
            Column(
                Modifier
                    .size(width = 80.dp, height = 88.dp)
                    .clip(RoundedCornerShape(Dim.ControlRadius))
                    .background(if (selected) Ink.Raised else Ink.Background)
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
                Text(s.label, style = MaterialTheme.typography.labelSmall, color = if (selected) Ink.Text else Ink.TextSecondary)
                Box(Modifier.padding(top = 4.dp).width(28.dp).height(4.dp).clip(RoundedCornerShape(2.dp)).background(if (selected) Ink.Text else Ink.Background))
            }
        }
        Spacer(Modifier.height(0.dp))
    }
}
