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
import androidx.compose.foundation.layout.offset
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
import androidx.compose.material.icons.filled.Lock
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
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.privateassistant.app.AppClock
import dev.privateassistant.app.AppGraph
import dev.privateassistant.app.R
import dev.privateassistant.app.ScreenWake
import dev.privateassistant.app.diag.PinSession
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Opens an external app/URL through [LockGate] and [PinSession], so links on Home never bypass device lock or PIN. */
val LocalOpenExternal = staticCompositionLocalOf<(() -> Unit) -> Unit> { { it() } }

/**
 * The app's frame: a slim rail, the current screen, and the assistant bar under
 * every screen. It also decides how bright the window is ([ScreenBrightness]), when the screen
 * stays on ([dev.privateassistant.app.ScreenWake]), how the system bars look ([SystemBars]) and what
 * opens over the lock screen ([LockPolicy]). Idling is Android's screen timeout and screen saver.
 *
 * @param launcher where the launcher is; the activity passes its own so the Home key can reach it.
 * @param onScreenBrightness the window brightness 0–1, or null for the system's; called on every change.
 * @param onKeepScreenOn whether the window keeps the screen on (while talking or ringing); called on every change.
 * @param lockGate Android's lock screen; none (never locked) when not given, as in previews.
 * @param nightOverride test hook: force night (22:00–07:00) on or off instead of reading the clock.
 */
@Composable
fun AppRoot(
    graph: AppGraph,
    onVoiceSettingChanged: () -> Unit,
    onScreenBrightness: (Float?) -> Unit = {},
    onKeepScreenOn: (Boolean) -> Unit = {},
    nightOverride: Boolean? = null,
    launcher: LauncherState? = null,
    lockGate: LockGate? = null,
) {
    val nav = launcher ?: remember { LauncherState() }
    val gate = lockGate ?: remember { LockGate.none() }
    val themeSettings by graph.settings.settings.collectAsStateWithLifecycle()
    val forecast by graph.weather.collectAsStateWithLifecycle()
    val now by produceState(AppClock.now()) {
        while (true) {
            delay(60_000)
            value = AppClock.now()
        }
    }
    val today = forecast?.days?.firstOrNull { it.date == now.toLocalDate() }
    val night = nightOverride ?: isNight(now)
    // Late in the evening the dashboard dims whatever theme was chosen: no bright amber, softer text.
    val wanted = if (night) Palettes.Night else Palettes.resolve(themeSettings.theme, Palettes.isDaylight(now, today?.sunrise, today?.sunset), themeSettings.nightTheme)
    val shown = rememberShownPalette(wanted, themeSettings.theme, themeSettings.nightTheme, nav.resets, themeSettings.onboardingDone)
    HomeTheme(shown) { ProvideClockFormat(graph) {
        val settings by graph.settings.settings.collectAsStateWithLifecycle()
        val voice by graph.voice.state.collectAsStateWithLifecycle()
        val watchSession by graph.watchVoice.session.collectAsStateWithLifecycle()
        val ringing by graph.timeAndLists.agenda.ringing.collectAsStateWithLifecycle()
        val snackbar = remember { SnackbarHostState() }

        LaunchedEffect(nav.resets) { if (nav.resets > 0) graph.watchVoice.dismiss() }

        LaunchedEffect(Unit) { graph.messages.collect { if (!snackbar.isShowing(it)) snackbar.showSnackbar(it, duration = SnackbarDuration.Long) } }
        // A light command that didn't take is shown on its card. Only where no card shows it (another
        // screen, or a light hidden from Home) does it need a message: naming the light, with Retry.
        val retry = stringResource(R.string.approot_retry)
        val context = LocalContext.current
        LaunchedEffect(Unit) {
            graph.lightRequests.failed.collect { failure ->
                val homeShown = nav.screen == Screen.HOME && graph.settings.value.onboardingDone && !nav.rerunSetup
                if (!needsMessage(failure, homeShown, graph.settings.value.home.hiddenOnHome)) return@collect
                val text = failureMessage(context, failure)
                if (snackbar.isShowing(text)) return@collect
                launch {
                    val result = snackbar.showSnackbar(text, actionLabel = retry, duration = SnackbarDuration.Long)
                    if (result == SnackbarResult.ActionPerformed) graph.lightRequests.retry(listOf(failure))
                }
            }
        }
        // As the launcher there is nowhere to go "back" to; back returns to the dashboard. Panels, sub-views
        // and setup steps register their own handlers after this one, so Back closes those first.
        BackHandler(enabled = true) {
            graph.watchVoice.dismiss()
            nav.screen = Screen.HOME
        }
        LaunchedEffect(ringing.isNotEmpty()) { if (ringing.isNotEmpty()) graph.watchVoice.dismiss() }

        val onboarding = !settings.onboardingDone || nav.rerunSetup

        // The dashboard's brightness, recomputed as night begins and ends (night is re-read every minute).
        // The screen saver dims itself (ClockDream).
        LaunchedEffect(night) { onScreenBrightness(ScreenBrightness.dashboard(night, ScreenBrightness.system(context.contentResolver))) }
        // Otherwise Android's screen timeout applies, and after it the screen saver.
        val keepOn = ScreenWake.keepOn(ringing.isNotEmpty(), voice)
        LaunchedEffect(keepOn) { onKeepScreenOn(keepOn) }
        val bars = SystemBars.of(shown, ringing.isNotEmpty() && !onboarding)
        LaunchedEffect(bars) { context.findActivity()?.applySystemBars(bars) }

        // What opens over the lock screen. A page left open when the tablet locked goes back to the dashboard.
        val lock = gate.state
        val pinSet = settings.pinHash != null
        val screenBlocked = LockPolicy.access(LockPolicy.of(nav.screen), lock, pinSet, pinUnlocked = true) == Access.UNLOCK_DEVICE
        val setupLocked = LockPolicy.access(Destination.SETUP, lock, pinSet, pinUnlocked = true) == Access.UNLOCK_DEVICE
        val setupBlocked = onboarding && setupLocked
        // Set up before the wizard asked about lookups: that one step, once. Not over the lock screen (it changes
        // what leaves the tablet); the dashboard shows meanwhile, and lookups stay off until a choice is made.
        // A tap on On or Off is written at once; the step stays until its "Done".
        var askingLookups by rememberSaveable { mutableStateOf(false) }
        val lookupChoice = !onboarding && !setupLocked && (settings.lookupChoicePending || askingLookups)
        SideEffect { if (lookupChoice) askingLookups = true }
        val screen = if (screenBlocked) Screen.HOME else nav.screen
        LaunchedEffect(screenBlocked) { if (screenBlocked) nav.screen = Screen.HOME }
        val pinApplies = LockPolicy.pinApplies(lock)
        // Settings and Apps ask for Android's unlock first while the lock screen is up; a cancelled unlock stays here.
        fun go(target: Screen, section: SettingsSection? = null) {
            graph.watchVoice.dismiss()
            if (target == Screen.HOME) PinSession.lock()
            gate.open(LockPolicy.of(target), pinSet, beforeUnlock = { nav.leaving() }) {
                if (section != null) nav.section = section
                nav.screen = target
            }
        }
        val openExternal: (() -> Unit) -> Unit = { launch ->
            gate.open(Destination.OTHER_APP, pinSet, beforeUnlock = { nav.leaving() }) {
                if (!pinApplies || !pinSet || PinSession.isUnlocked()) launch()
            }
        }
        val locked = Screen.entries.filter { LockPolicy.access(LockPolicy.of(it), lock, pinSet, pinUnlocked = true) == Access.UNLOCK_DEVICE }.toSet()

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
            Box(Modifier.windowInsetsPadding(WindowInsets.safeDrawing)) { CompositionLocalProvider(LocalDeviceSecure provides lock.deviceSecure, LocalOpenExternal provides openExternal) {
                when {
                    // Setup shows network passwords and pairs the TV: not over the lock screen.
                    setupBlocked -> UnlockToContinue(stringResource(if (settings.onboardingDone) R.string.lockgate_unlock_to_continue_setup else R.string.lockgate_unlock_to_set_up)) {
                        gate.open(Destination.SETUP, pinSet, beforeUnlock = { nav.leaving() }) {}
                    }
                    onboarding -> OnboardingScreen(graph, onVoiceSettingChanged) {
                        graph.settings.update { it.copy(onboardingDone = true) }
                        nav.rerunSetup = false
                        nav.screen = Screen.HOME
                    }
                    // Its "Done" writes the choice shown.
                    lookupChoice -> OnboardingScreen(graph, onVoiceSettingChanged, startAt = LOOKUP_STEP, only = true) { askingLookups = false }
                    // The Home key bumps resets: everything below is composed afresh, so every panel and dialog closes.
                    else -> key(nav.resets) { Row(Modifier.fillMaxSize()) {
                        Rail(screen, locked) { go(it) }
                        Column(Modifier.weight(1f).fillMaxHeight().padding(end = Dim.Pad, top = Dim.Pad, bottom = Dim.Gap), verticalArrangement = Arrangement.spacedBy(Dim.Gap)) {
                            Box(Modifier.weight(1f).fillMaxWidth()) {
                                when (screen) {
                                    Screen.HOME -> HomeScreen(graph) { go(Screen.SETTINGS, it) }
                                    // Without a screen lock, a PIN (when set) guards Apps and Settings for five minutes at a time.
                                    Screen.APPS -> PinGate(graph, enabled = pinApplies, what = stringResource(Screen.APPS.label)) {
                                        AppsScreen(graph) { launch -> gate.open(Destination.OTHER_APP, pinSet, go = launch) }
                                    }
                                    Screen.SETTINGS -> PinGate(graph, enabled = pinApplies) { SettingsScreen(graph, nav.section, { nav.section = it }, onVoiceSettingChanged) { nav.rerunSetup = true } }
                                }
                                // Spoken What to watch results sit above the current screen and above the AssistantBar
                                // so the household can see the numbered cards while speaking or tapping a choice.
                                watchSession?.let { active ->
                                    WatchVoicePanel(graph, active) { graph.watchVoice.dismiss() }
                                }
                            }
                            AssistantBar(graph) { go(Screen.SETTINGS, SettingsSection.VOICE) }
                        }
                    } }
                }
                // A ringing timer, alarm or reminder covers everything, over the lock screen too.
                if (!onboarding) RingingOverlay(graph, night)
                // At the bottom, as M3 places it, just above the assistant bar so it never covers it.
                // In the palette's own inverse (its text colour as the surface), not M3's stock purple action.
                SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(bottom = AssistantBarHeight + Dim.Gap * 2)) {
                    Snackbar(it, containerColor = Ink.Text, contentColor = Ink.Background, actionColor = Ink.Background)
                }
            } }
            // The assistant listening, working and answering, edge to edge as chosen in Settings → Display → Voice feedback. It steps
            // aside while something rings (the ringing screen and its Stop come first).
            if (!onboarding && !setupBlocked) VoiceFeedbackOverlay(graph)
        }
    } }
}

/**
 * The palette the window shows next, given the one it [shown] now and the one the settings and the time of
 * day make [wanted]. A theme the household picks ([picked] differs from the [chosen] pair of day and night
 * themes last applied) applies at once, and so does every change before setup is done. A change caused by
 * sunrise, sunset or 22:00 waits until the dashboard is next shown afresh ([resets] has moved on from
 * [appliedAt]: back from the screen saver, Home), so it never flips in someone's hands.
 */
internal fun themeToShow(
    shown: Palette,
    wanted: Palette,
    picked: Pair<String, String>,
    chosen: Pair<String, String>,
    resets: Int,
    appliedAt: Int,
    onboardingDone: Boolean,
): Palette = if (picked != chosen || resets != appliedAt || !onboardingDone) wanted else shown

/**
 * The palette on screen, following [wanted] as [themeToShow] allows. [theme] and [nightTheme] are the saved
 * choices, [resets] is [LauncherState.resets].
 */
@Composable
internal fun rememberShownPalette(wanted: Palette, theme: String, nightTheme: String, resets: Int, onboardingDone: Boolean): Palette {
    var shown by remember { mutableStateOf(wanted) }
    var chosen by remember { mutableStateOf(theme to nightTheme) }
    var appliedAt by remember { mutableIntStateOf(resets) }
    LaunchedEffect(wanted, resets, theme, nightTheme) {
        val picked = theme to nightTheme
        shown = themeToShow(shown, wanted, picked, chosen, resets, appliedAt, onboardingDone)
        chosen = picked
        appliedAt = resets
    }
    return shown
}

/** True when [text] is already on screen or waiting, so a burst of the same message shows once. */
private fun SnackbarHostState.isShowing(text: String): Boolean = currentSnackbarData?.visuals?.message == text

/**
 * Three destinations, each a 72 dp target with its name written out. With larger text the rail widens to
 * keep each name on one line, rather than breaking "Settings" in two. Over the lock screen the [locked]
 * ones carry a small padlock: a tap asks for Android's unlock first.
 */
@Composable
private fun Rail(current: Screen, locked: Set<Screen>, onSelect: (Screen) -> Unit) {
    Column(
        Modifier.widthIn(min = 96.dp).width(androidx.compose.foundation.layout.IntrinsicSize.Max).fillMaxHeight().padding(vertical = Dim.Pad, horizontal = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
    ) {
        for (s in Screen.entries) {
            val selected = s == current
            val lockedWord = stringResource(R.string.approot_locked)
            Column(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 88.dp)
                    .clip(RoundedCornerShape(Dim.ControlRadius))
                    .background(if (selected) Ink.Raised else Ink.Background)
                    .focusRing()
                    .clickable(role = Role.Tab) { onSelect(s) }
                    .semantics {
                        this.selected = selected
                        if (s in locked) stateDescription = lockedWord
                    },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Box {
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
                    if (s in locked) {
                        Icon(
                            Icons.Default.Lock,
                            contentDescription = null,
                            tint = Ink.TextSecondary,
                            modifier = Modifier.align(Alignment.BottomEnd).offset(x = 10.dp, y = 4.dp).size(16.dp).background(if (selected) Ink.Raised else Ink.Background, RoundedCornerShape(4.dp)),
                        )
                    }
                }
                Text(stringResource(s.label), style = MaterialTheme.typography.labelSmall, color = if (selected) Ink.Text else Ink.TextSecondary, maxLines = 1, softWrap = false, modifier = Modifier.padding(horizontal = 8.dp))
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

/** Transparent bars over the page, icons dark or light to suit it, hidden on the ringing screen. */
private fun ComponentActivity.applySystemBars(bars: SystemBars) {
    val style = if (bars.darkIcons) SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT) else SystemBarStyle.dark(AndroidColor.TRANSPARENT)
    enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
    val controller = WindowCompat.getInsetsController(window, window.decorView)
    controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    if (bars.hidden) controller.hide(WindowInsetsCompat.Type.systemBars()) else controller.show(WindowInsetsCompat.Type.systemBars())
}
