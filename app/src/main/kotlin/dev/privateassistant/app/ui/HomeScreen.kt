package dev.privateassistant.app.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.runtime.rememberUpdatedState
import dev.privateassistant.app.voice.VoicePhase
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.automirrored.filled.VolumeDown
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.SettingsRemote
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.privateassistant.app.AppClock
import dev.privateassistant.app.AppGraph
import dev.privateassistant.app.R
import dev.privateassistant.app.LightActivity
import dev.privateassistant.app.LightFailure
import dev.privateassistant.app.LightRequestState
import dev.privateassistant.core.Capability
import dev.privateassistant.core.ClockFormat
import dev.privateassistant.core.Command
import dev.privateassistant.core.CountdownTimer
import dev.privateassistant.core.Device
import dev.privateassistant.core.DeviceKind
import dev.privateassistant.core.DriverStatus
import dev.privateassistant.core.Playback
import dev.privateassistant.core.TvKey
import dev.privateassistant.core.WeatherProvider
import dev.privateassistant.core.WeatherReport
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.math.roundToInt

/** How long "Turn lights back on" stays after "All lights off". */
const val ALL_OFF_UNDO_MILLIS = 20_000L

/** Whether Home shows the TV strip: while the TV is on, or while its state is not yet known. Known off, it hides. */
fun tvStripShown(tv: Device?, status: DriverStatus): Boolean = when {
    tv == null || status == DriverStatus.NOT_CONFIGURED -> false
    tv.state.on == true -> true
    status == DriverStatus.CONNECTING -> true
    status == DriverStatus.CONNECTED -> tv.state.on == null
    else -> false
}

/**
 * The always-on screen. Nothing here scrolls in a typical home: one side is for reading (time, weather, and only
 * what is happening: a running timer, an alarm due soon, the shopping list), the other for acting (scenes, rooms, and
 * the TV while it is on). A fault is one line across the top, nowhere else.
 *
 * This gathers what Home shows into one [HomeModel], draws the chosen [HomeLayout] from it, and lays the open panels
 * ([HomePanels]) over it. The layouts and the room cards never reach the graph for a light: they are handed
 * [HomeModel.onSend], [HomeModel.onRetry] and the other actions.
 */
@Composable
fun HomeScreen(graph: AppGraph, onOpenSettings: (SettingsSection) -> Unit) {
    // What the lights reported, with what was just asked of them laid over it, so a touch shows at once.
    val devices by graph.lightRequests.devices.collectAsStateWithLifecycle()
    val requests by graph.lightRequests.state.collectAsStateWithLifecycle()
    val weather by graph.weather.collectAsStateWithLifecycle()
    val weatherFetchedAt by graph.weatherFetchedAt.collectAsStateWithLifecycle()
    val timers by graph.timers.timers.collectAsStateWithLifecycle()
    val activeScene by graph.activeScene.collectAsStateWithLifecycle()
    val tvStatus by (graph.home.driver("androidtv") ?: graph.tv).status.collectAsStateWithLifecycle()
    val found by graph.casambi.found.collectAsStateWithLifecycle()
    val lightsStatus by (graph.home.driver("casambi") ?: graph.casambi).status.collectAsStateWithLifecycle()
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    val health = rememberHealth(graph)

    val rooms = remember(devices, settings.home.hiddenOnHome) { roomsOf(devices, settings.home.hiddenOnHome) }
    // Lights exist but the owner has left every one off Home: say so, rather than "not set up".
    val allHidden = rooms.isEmpty() && devices.any { it.kind == DeviceKind.LIGHT }
    val scenes = devices.filter { it.kind == DeviceKind.SCENE }
    val tv = devices.firstOrNull { it.kind == DeviceKind.TV }
    // When the tablet itself has lost the lights, every room is out for one shared reason: one line, not one per card.
    val linkDown = lightsDown(rooms)
    val fault = homeFault(health, linkDown)
    val panels = remember { HomePanels() }
    val allOff = rememberAllOffUndo(graph)
    val showTvStrip = tvStripShown(tv, tvStatus)
    // While the assistant is answering, a room that changes was changed by it: its card pulses once.
    val voice by graph.voice.state.collectAsStateWithLifecycle()
    val watchVoiceSession by graph.watchVoice.session.collectAsStateWithLifecycle()
    val voiceTurn = voice.phase == VoicePhase.THINKING || voice.phase == VoicePhase.SPEAKING || voice.reply.isNotEmpty()
    // If a spoken request runs (or voice Watch results open), close the touch What to watch panel so panels never stack or linger.
    LaunchedEffect(watchVoiceSession != null) { if (watchVoiceSession != null) panels.watch = false }
    LaunchedEffect(voice.phase) { if (voice.phase == VoicePhase.THINKING) panels.watch = false }

    // With the strip hidden (TV known to be off), this is the one touch path to switching it on.
    val tvButton: (() -> Unit)? = if (tv != null && !showTvStrip && tvStatus != DriverStatus.NOT_CONFIGURED) {
        { if (tvStatus == DriverStatus.ERROR) onOpenSettings(SettingsSection.TV) else graph.act(tv.id, Command.SetPower(true)) }
    } else null
    val model = HomeModel(
        graph = graph, rooms = rooms, requests = requests, scenes = scenes, activeScene = activeScene,
        tv = tv, tvStatus = tvStatus, showTvStrip = showTvStrip, tvButton = tvButton,
        lightsStatus = lightsStatus, linkDown = linkDown, allHidden = allHidden, foundNetworks = found.map { it.name },
        weather = weather, weatherFetchedAt = weatherFetchedAt, timers = timers,
        undoAvailable = allOff.available, fault = fault, voiceTurn = voiceTurn,
        voiceEnabled = settings.voiceEnabled, wakeWord = settings.wakeWordEnabled, micActive = voice.micActive,
        hasLocation = settings.home.latitude != null && settings.home.longitude != null,
        roomIcons = settings.home.roomIcons,
        showHint = settings.roomTaps < 1,
        onOpenSettings = onOpenSettings, onOpenRoom = { panels.room = it.name }, onRemote = { panels.remote = true },
        onWatch = { panels.remote = false; panels.watch = true },
        onAgenda = { panels.agenda = true }, onForecast = { panels.forecast = true }, onAllOff = allOff.toggle,
        onScene = { graph.act(it.id, Command.Activate) },
        onStopTimer = { graph.timers.cancel(it.id) },
        onAddMinute = { graph.timers.addSeconds(it.id, 60) },
        showWatchInScenes = !showTvStrip && tv != null && tv.can(Capability.APP_LAUNCH) && settings.watchOnline,
        onSend = graph::sendToLights,
        onRetry = graph.lightRequests::retry,
        onFirstTap = { graph.settings.update { s -> s.copy(roomTaps = s.roomTaps + 1) } },
    )

    Box(Modifier.fillMaxSize()) {
        when (HomeLayout.fromKey(settings.homeLayout)) {
            HomeLayout.CLASSIC -> ClassicHome(model)
            HomeLayout.CLOCK_FIRST -> ClockFirstHome(model)
            HomeLayout.BANDS -> BandsHome(model)
        }
        OpenPanels(panels, model, graph, onOpenSettings)
    }
}

/** Which of Home's side panels are open. Each is drawn over whichever layout is chosen, and closes itself. */
@Stable
private class HomePanels {
    /** The room whose lights are shown, by [Room.name]. */
    var room by mutableStateOf<String?>(null)
    var remote by mutableStateOf(false)

    /** What to watch, opened from the TV strip or the remote (it replaces the remote panel). */
    var watch by mutableStateOf(false)
    var agenda by mutableStateOf(false)
    var forecast by mutableStateOf(false)
}

/** The panels [panels] has open: a room's lights, the TV remote, what to watch, alarms and lists, the forecast. */
@Composable
private fun OpenPanels(panels: HomePanels, m: HomeModel, graph: AppGraph, onOpenSettings: (SettingsSection) -> Unit) {
    m.rooms.firstOrNull { it.name == panels.room }?.let { room ->
        RoomPanel(room, m.requests, graph, onEditRooms = { panels.room = null; onOpenSettings(SettingsSection.ROOMS) }) { panels.room = null }
    }
    if (panels.remote && m.tv != null) {
        RemotePanel(m.tv, graph, onWhatToWatch = { panels.remote = false; panels.watch = true }) { panels.remote = false }
    }
    if (panels.watch && m.tv != null) {
        WhatToWatchPanel(graph, onOpenSettings = { panels.watch = false; onOpenSettings(SettingsSection.WATCH) }) { panels.watch = false }
    }
    if (panels.agenda) AgendaPanel(graph) { panels.agenda = false }
    if (panels.forecast && m.weather != null) {
        ForecastPanel(m.weather, weatherAsOf(m.weatherFetchedAt, AppClock.millis(), clock = LocalClockFormat.current)) { panels.forecast = false }
    }
}

/**
 * "All lights off" and its undo: [available] for [ALL_OFF_UNDO_MILLIS] after the lights went off (or as long as the
 * household's accessibility timeout asks for, if that is longer: WCAG 2.2.1); [toggle] does whichever is shown.
 */
private class AllOffUndo(val available: Boolean, val toggle: () -> Unit)

@Composable
private fun rememberAllOffUndo(graph: AppGraph): AllOffUndo {
    var undo by remember { mutableStateOf<AppGraph.LightsSnapshot?>(null) }
    val undoMillis = recommendedTimeout(ALL_OFF_UNDO_MILLIS)
    LaunchedEffect(undo) {
        if (undo != null) {
            delay(undoMillis)
            undo = null
        }
    }
    return AllOffUndo(available = undo != null) {
        val snapshot = undo
        if (snapshot != null) {
            graph.restore(snapshot)
            undo = null
        } else {
            undo = graph.allOff()
        }
    }
}

/** Rooms first: the clock and what is happening in a narrow column, the scenes, the room cards and the TV beside it. */
@Composable
internal fun ClassicHome(m: HomeModel) {
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(Dim.Gap)) {
        m.fault?.let { fault -> FaultLine(fault) { m.onOpenSettings(fault.section) } }
        Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Dim.Pad)) {
            ClassicReading(m)
            ClassicActing(m)
        }
    }
}

/** Classic's reading column: the clock and the weather, then only what is happening. */
@Composable
private fun ClassicReading(m: HomeModel) {
    Column(Modifier.width(HomeGeometry.ClassicClockColumn).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(Dim.Gap)) {
        ClockBlock(m.weather, m.weatherFetchedAt, m.onForecast)
        // Only what is happening: a running timer, an alarm within 12 hours, the shopping list. Often nothing.
        Box(Modifier.weight(1f).fillMaxWidth()) {
            val scroll = rememberScrollState()
            Column(Modifier.fillMaxSize().verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                for (timer in m.timers) TimerCard(timer, onAddMinute = { m.onAddMinute(timer) }) { m.onStopTimer(timer) }
                TimeAndListsPane(m.graph, onOpen = m.onAgenda)
            }
            ScrollCue(scroll, Modifier.align(Alignment.BottomCenter))
        }
    }
}

/** Classic's acting side: the scenes and the room cards (or the way to set lights up), then the TV. */
@Composable
private fun RowScope.ClassicActing(m: HomeModel) {
    Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(Dim.Gap)) {
        if (m.rooms.isEmpty()) {
            LightsSetupPrompt(m.allHidden, m.foundNetworks, m.onOpenSettings, Modifier.weight(1f))
        } else {
            SceneRow(
                m.scenes, m.activeScene,
                lightsOn = m.lightsOn,
                undoAvailable = m.undoAvailable,
                tvButton = m.tvButton,
                onScene = m.onScene,
                onAllOff = m.onAllOff,
            )
            RoomGrid(m, Modifier.weight(1f))
        }
        when {
            m.tv == null || m.tvStatus == DriverStatus.NOT_CONFIGURED -> TvNotPaired { m.onOpenSettings(SettingsSection.TV) }
            m.showTvStrip -> TvStrip(m.tv, m.tvStatus, m.graph, onRemote = m.onRemote, onWatch = m.onWatch)
            // No rooms to put a TV button beside: keep a strip so the TV can still be switched on by touch.
            m.rooms.isEmpty() -> TvStrip(m.tv, m.tvStatus, m.graph, onRemote = m.onRemote, onWatch = m.onWatch)
        }
    }
}

/** One line, in words, with what to do and a button to the place that fixes it. Never red text, never repeated. */
@Composable
internal fun FaultLine(fault: HomeFault, onDetails: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 72.dp).clip(RoundedCornerShape(Dim.ControlRadius)).background(Ink.Card).cardEdge(Dim.ControlRadius)
            .padding(start = 20.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Icon(Icons.Default.Warning, contentDescription = stringResource(R.string.homescreen_problem), tint = Ink.Alert, modifier = Modifier.size(28.dp))
        Text(fault.text, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
        Button(onClick = onDetails, modifier = Modifier.height(Dim.Touch).widthIn(min = 120.dp)) { Text(fault.action) }
    }
}

/**
 * "12° Partly cloudy · Rain 30% · 7–14°": the answer to "do I need a coat?" in one line.
 * i18n 0.3: left literal, as are [forecastTime] and [weatherAsOf]: HomeLogicTest calls them as plain JVM tests, without
 * Android resources, and Health.kt and the screenshot tests call them too. The weather words come from
 * WeatherProvider (0.4) and the dates from [ClockFormat] (0.5); "Rain", "yesterday" and "as of" are still to move.
 */
fun weatherLine(weather: WeatherReport): String {
    val today = weather.days.firstOrNull()
    val parts = mutableListOf("${weather.now.temperature.roundToInt()}° " + WeatherProvider.describe(weather.now.code).replaceFirstChar { it.uppercase() })
    today?.rainChance?.takeIf { it >= 20 }?.let { parts += "Rain $it%" }
    today?.let { parts += "${it.min.roundToInt()}–${it.max.roundToInt()}°" }
    return parts.joinToString(" · ")
}

/** Older than this, the forecast on show says when it is from. */
const val WEATHER_STALE_MILLIS = 3 * 60 * 60_000L

/** When a forecast arrived, in words: "14:05", "yesterday 22:10", or "20 Nov 08:00" ([clock] writes the time). */
fun forecastTime(fetchedAtMillis: Long, nowMillis: Long, zone: ZoneId = ZoneId.systemDefault(), clock: ClockFormat = ClockFormat.current): String {
    val at = Instant.ofEpochMilli(fetchedAtMillis).atZone(zone).toLocalDateTime()
    val today = Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
    val time = clock.clock(at)
    return when (at.toLocalDate()) {
        today -> time
        today.minusDays(1) -> "yesterday $time"
        else -> clock.shortDate(at) + " $time"
    }
}

/** "as of 11:55" for a forecast more than about three hours old; null for a fresh one or none. */
fun weatherAsOf(fetchedAtMillis: Long?, nowMillis: Long, zone: ZoneId = ZoneId.systemDefault(), clock: ClockFormat = ClockFormat.current): String? =
    fetchedAtMillis?.takeIf { nowMillis - it >= WEATHER_STALE_MILLIS }?.let { "as of " + forecastTime(it, nowMillis, zone, clock) }

@Composable
private fun ClockBlock(weather: WeatherReport?, fetchedAtMillis: Long?, onForecast: () -> Unit) {
    val now by produceState(AppClock.now()) {
        while (true) {
            value = AppClock.now()
            delay(1000L * (60 - value.second).coerceAtLeast(1))
        }
    }
    Column {
        ClockText(now, MaterialTheme.typography.displayLarge)
        Text(LocalClockFormat.current.longDate(now), style = MaterialTheme.typography.headlineSmall, color = Ink.TextSecondary)
        Spacer(Modifier.height(8.dp))
        if (weather != null) {
            // Re-read each minute with the clock, so a forecast that grows old starts saying so.
            val asOf = weatherAsOf(fetchedAtMillis, now.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(), clock = LocalClockFormat.current)
            WeatherNowRow(weather, asOf, onForecast)
        } else {
            WeatherUnavailable()
        }
    }
}

/**
 * No forecast at all (Wi-Fi not back yet after a restart, the service down, no location): one quiet line
 * in place of the weather, never a warning. Settings → Status says why.
 */
@Composable
internal fun WeatherUnavailable() {
    Box(Modifier.fillMaxWidth().heightIn(min = Dim.Touch), contentAlignment = Alignment.CenterStart) {
        Text(stringResource(R.string.homescreen_weather_unavailable), style = MaterialTheme.typography.titleLarge, color = Ink.TextSecondary)
    }
}

/**
 * The weather as it is read from the hob: a glyph for the sky, the temperature large, then the words,
 * an umbrella with the chance of rain when it matters, and today's range. TalkBack reads it as one
 * sentence ("12° Partly cloudy · Rain 30% · 7–14°"); a tap opens the forecast. A forecast kept from
 * hours ago adds a small [asOf] ("as of 11:55"), read out too. Under it, the credit Open-Meteo's licence asks for
 * ([WeatherCredit]).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun WeatherNowRow(weather: WeatherReport, asOf: String?, onForecast: () -> Unit) {
    Column {
        WeatherNowLine(weather, asOf, onForecast)
        WeatherCredit()
    }
}

/**
 * "Weather data by Open-Meteo.com": the attribution Open-Meteo's data licence (CC BY 4.0) asks for next to its data,
 * small and quiet, under the weather on Home and in the forecast (docs/LICENSING.md §3.3).
 */
@Composable
internal fun WeatherCredit() {
    Text(stringResource(R.string.homescreen_weather_credit), style = MaterialTheme.typography.bodySmall, color = Ink.TextSecondary)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WeatherNowLine(weather: WeatherReport, asOf: String?, onForecast: () -> Unit) {
    val today = weather.days.firstOrNull()
    val line = weatherLine(weather) + (asOf?.let { ", $it" } ?: "")
    val showForecast = stringResource(R.string.homescreen_show_forecast)
    Row(
        Modifier.fillMaxWidth().heightIn(min = Dim.Touch).clip(RoundedCornerShape(Dim.ControlRadius))
            .focusRing()
            .clickable(role = Role.Button, onClickLabel = showForecast, onClick = onForecast)
            .clearAndSetSemantics {
                contentDescription = line
                role = Role.Button
                onClick(label = showForecast) { onForecast(); true }
            },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(WeatherIcons.forCode(weather.now.code), contentDescription = null, tint = Ink.Text, modifier = Modifier.size(40.dp))
        Text(stringResource(R.string.homescreen_degrees, weather.now.temperature.roundToInt()), style = MaterialTheme.typography.headlineLarge)
        Column(Modifier.weight(1f)) {
            Text(WeatherProvider.describe(weather.now.code).replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                today?.rainChance?.takeIf { it >= 20 }?.let { chance ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Icon(WeatherIcons.Rain, contentDescription = null, tint = Ink.Text, modifier = Modifier.size(24.dp))
                        Text(stringResource(R.string.homescreen_percent, chance), style = MaterialTheme.typography.titleLarge)
                    }
                }
                today?.let { Text(stringResource(R.string.homescreen_degrees_range, it.min.roundToInt(), it.max.roundToInt()), style = MaterialTheme.typography.titleLarge, color = Ink.TextSecondary) }
                asOf?.let { Text(it, style = MaterialTheme.typography.bodyLarge, color = Ink.TextSecondary) }
            }
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = Ink.TextSecondary, modifier = Modifier.size(28.dp))
    }
}

/** Today and the next three days, one row each; a forecast kept from hours ago says when it is from. */
@Composable
private fun ForecastPanel(weather: WeatherReport, asOf: String?, onClose: () -> Unit) {
    SidePanel(stringResource(R.string.homescreen_forecast), onClose) {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(weatherLine(weather), style = MaterialTheme.typography.titleLarge)
            asOf?.let { Text(it.replaceFirstChar { c -> c.uppercase() }, style = MaterialTheme.typography.bodyLarge, color = Ink.TextSecondary) }
            for ((i, day) in weather.days.take(4).withIndex()) {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 72.dp).clip(RoundedCornerShape(Dim.ControlRadius)).background(Ink.Raised).padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Text(
                        if (i == 0) stringResource(R.string.homescreen_today) else LocalClockFormat.current.weekday(day.date.dayOfWeek),
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.width(140.dp),
                    )
                    Icon(WeatherIcons.forCode(day.code), contentDescription = null, tint = Ink.Text, modifier = Modifier.size(32.dp))
                    Column(Modifier.weight(1f)) {
                        Text(WeatherProvider.describe(day.code).replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.titleLarge)
                        day.rainChance?.let { Text(stringResource(R.string.homescreen_rain_chance, it), style = MaterialTheme.typography.bodyMedium, color = Ink.TextSecondary) }
                    }
                    Text(stringResource(R.string.homescreen_degrees_range, day.min.roundToInt(), day.max.roundToInt()), style = MaterialTheme.typography.headlineLarge)
                }
            }
            WeatherCredit()
        }
    }
}

/** A running timer is read from the hob, so it is the largest thing after the clock. Shown only while it runs. */
@Composable
internal fun TimerCard(timer: CountdownTimer, modifier: Modifier = Modifier, onAddMinute: (() -> Unit)? = null, onStop: () -> Unit) {
    val left by produceState(((timer.endsAtMillis - AppClock.millis()) / 1000).coerceAtLeast(0), timer.id, timer.endsAtMillis) {
        while (true) {
            value = ((timer.endsAtMillis - AppClock.millis()) / 1000).coerceAtLeast(0)
            delay(500)
        }
    }
    Row(
        modifier.fillMaxWidth().clip(RoundedCornerShape(Dim.CardRadius)).background(Ink.Card).cardEdge().padding(start = 20.dp, end = 12.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text((timer.label ?: stringResource(R.string.homescreen_timer)).replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.titleSmall, color = Ink.Timer)
            Text(formatLeft(left), style = MaterialTheme.typography.displayMedium, color = Ink.Timer)
        }
        if (onAddMinute != null) {
            val addLabel = stringResource(R.string.homescreen_timer_add_one)
            OutlinedButton(onClick = onAddMinute, modifier = Modifier.heightIn(min = Dim.Touch).semantics { contentDescription = addLabel }) {
                Text(stringResource(R.string.homescreen_timer_plus_one))
            }
        }
        Button(onClick = onStop, modifier = Modifier.heightIn(min = Dim.Touch)) { Text(stringResource(R.string.homescreen_stop)) }
    }
}

fun formatLeft(seconds: Long): String =
    if (seconds >= 3600) "%d:%02d:%02d".format(seconds / 3600, seconds % 3600 / 60, seconds % 60) else "%d:%02d".format(seconds / 60, seconds % 60)

@Composable
internal fun SetupPrompt(title: String, detail: String, action: String, onClick: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(Icons.Outlined.Lightbulb, contentDescription = null, tint = Ink.TextSecondary, modifier = Modifier.size(56.dp))
        Text(title, style = MaterialTheme.typography.headlineMedium)
        Text(detail, style = MaterialTheme.typography.bodyLarge, color = Ink.TextSecondary)
        Button(onClick = onClick, modifier = Modifier.height(Dim.Touch)) { Text(action) }
    }
}

/** In place of the rooms when Home has none: every light hidden from Home, or no lights set up yet. */
@Composable
internal fun LightsSetupPrompt(allHidden: Boolean, found: List<String>, onOpenSettings: (SettingsSection) -> Unit, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        if (allHidden) {
            SetupPrompt(
                title = stringResource(R.string.homescreen_no_lights_on_home),
                detail = stringResource(R.string.homescreen_all_hidden),
                action = stringResource(R.string.homescreen_edit_rooms),
            ) { onOpenSettings(SettingsSection.ROOMS) }
        } else {
            SetupPrompt(
                title = stringResource(if (found.isNotEmpty()) R.string.homescreen_found_lights else R.string.homescreen_lights_not_set_up),
                detail = when {
                    found.size == 1 -> stringResource(R.string.homescreen_found_one, found.first())
                    found.isNotEmpty() -> pluralStringResource(R.plurals.homescreen_found_networks, found.size, found.size)
                    else -> stringResource(R.string.homescreen_add_network)
                },
                action = stringResource(R.string.homescreen_set_up_lights),
            ) { onOpenSettings(SettingsSection.LIGHTS) }
        }
    }
}

/** Scenes as tonal chips; "All lights off" only while something is on (or to undo it); "TV" only while the TV strip is hidden. */
@Composable
internal fun SceneRow(
    scenes: List<Device>,
    active: String?,
    lightsOn: Boolean,
    undoAvailable: Boolean,
    tvButton: (() -> Unit)?,
    onScene: (Device) -> Unit,
    height: androidx.compose.ui.unit.Dp = 64.dp,
    onAllOff: () -> Unit,
) {
    Row(Modifier.fillMaxWidth().height(height), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.weight(1f)) {
            val scroll = rememberScrollState()
            Row(Modifier.fillMaxWidth().horizontalScroll(scroll), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                for (scene in scenes) {
                    ChoiceChip(scene.name, scene.id == active, { onScene(scene) }, icon = SceneIcons.forScene(scene.name), height = height, outlined = false)
                }
            }
            SideScrollCue(scroll, Modifier.align(Alignment.CenterEnd))
        }
        if (tvButton != null) TonalButton(Icons.Default.Tv, stringResource(R.string.homescreen_tv), stringResource(R.string.homescreen_turn_tv_on), tvButton, height)
        if (lightsOn || undoAvailable) {
            TonalButton(
                if (undoAvailable) Icons.AutoMirrored.Filled.Undo else Icons.Default.PowerSettingsNew,
                stringResource(if (undoAvailable) R.string.homescreen_lights_back_on else R.string.homescreen_all_lights_off),
                null,
                onAllOff,
                height,
            )
        }
    }
}

@Composable
internal fun TonalButton(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, clickLabel: String?, onClick: () -> Unit, height: androidx.compose.ui.unit.Dp = 64.dp) {
    Row(
        Modifier
            .height(height)
            .clip(RoundedCornerShape(Dim.ControlRadius))
            .background(Ink.Raised)
            .focusRing()
            .clickable(role = Role.Button, onClickLabel = clickLabel, onClick = onClick)
            .padding(horizontal = 24.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(24.dp), tint = Ink.Text)
        Text(label, style = MaterialTheme.typography.titleMedium, color = Ink.Text)
    }
}

/** Below this a card cannot hold its name, its state and − bar + side by side, so the grid stays two across. */
private val MinCardWidth = 320.dp

/**
 * The rooms, two across (three only where each card stays at least [MinCardWidth]). Up to two rows share
 * the height. A third row, or text too large for a card's share, does not cut anything off: each row
 * grows to what its cards need and the grid scrolls, with "More below" while there is more.
 */
@Composable
private fun RoomGrid(m: HomeModel, modifier: Modifier) {
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val columns = if (m.rooms.size > 4 && maxWidth >= MinCardWidth * 3 + Dim.Gap * 2) 3 else 2
        val rows = m.rooms.chunked(columns)
        // Two rows fill the area; with more, a little of the next row shows, so it reads as "there is more".
        val visible = if (rows.size > 2) 2.4f else rows.size.toFloat()
        val share = (maxHeight - Dim.Gap * (kotlin.math.ceil(visible).toInt() - 1)) / visible
        val state = rememberScrollState()
        Column(Modifier.fillMaxSize().verticalScroll(state), verticalArrangement = Arrangement.spacedBy(Dim.Gap)) {
            for (row in rows) {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = share).height(IntrinsicSize.Min),
                    horizontalArrangement = Arrangement.spacedBy(Dim.Gap),
                ) {
                    for (room in row) {
                        RoomCard(
                            room, m.requests.activity(room.lightIds), Modifier.weight(1f).fillMaxHeight(),
                            linkDown = m.linkDown, connecting = m.connecting, showHint = m.showHint, voiceTurn = m.voiceTurn, roomIcons = m.roomIcons,
                            onOpen = { m.onOpenRoom(room) }, onSend = m.onSend, onRetry = m.onRetry, onFirstTap = m.onFirstTap,
                        )
                    }
                    repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
        ScrollCue(state, Modifier.align(Alignment.BottomCenter))
    }
}

/**
 * The whole card is the switch. A lit room is filled (amber by day, a warm edge at night) with a
 * a switch drawn on and the words "On 80%"; an off room is the plain card with the switch drawn off,
 * "Off" and "Tap to turn on". Fill, switch and words all differ, so nothing depends on hue. The "›" opens each light.
 * Brightness − / + stay visible on a lit room for hands that cannot drag; an off room has none.
 *
 * A tap shows its result at once ([room] carries the requested state) with "Turning on…" until the lights
 * confirm it. A command that didn't take shows what the lights report again plus "Didn't respond · Retry".
 * The card stays the switch then (Retry is a button of its own), so it keeps its toggleable state ([RoomSwitchState]).
 *
 * Commands go out through [onSend]; [onRetry] sends a failed one again; [onFirstTap] counts the first tap, which
 * retires the lit card's hint ([showHint]).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RoomCard(
    room: Room,
    activity: LightActivity,
    modifier: Modifier,
    linkDown: Boolean,
    connecting: Boolean,
    showHint: Boolean,
    voiceTurn: Boolean,
    roomIcons: Map<String, String>,
    onOpen: () -> Unit,
    onSend: SendToLights,
    onRetry: (List<LightFailure>) -> Unit,
    onFirstTap: () -> Unit,
) {
    val (switchable, on, failed) = roomSwitchState(room, activity, linkDown)
    val night = Ink.palette.night
    val container = if (on) Ink.LightOn else Ink.Card
    val content = if (on) Ink.OnLight else if (linkDown) Ink.TextSecondary else Ink.Text
    val control = if (on) Ink.LitControl else Ink.Raised
    val onControl = if (on) Ink.LitControlInk else Ink.Text
    // Lights that don't report are listed in Settings, not flagged here: a room where every light is
    // silent says "No signal" in plain words (it can't be switched), one with a silent light says nothing.
    val context = LocalContext.current
    val title = room.title
    val status = when {
        linkDown -> stringResource(if (connecting) R.string.homescreen_connecting else R.string.homescreen_unavailable)
        room.allSilent -> room.summary(context)
        else -> lightStatus(context, room.summary(context), activity)
    }
    val shape = RoundedCornerShape(Dim.CardRadius)
    val edge = if (on) Ink.LitEdge else null
    val motion = rememberMotion()
    // The fill fades between off and on instead of flipping in one frame.
    val fill by animateColorAsState(container, Motion.spec(motion), label = "card fill")
    val pulse = rememberVoicePulse(on to (room.level * 100).roundToInt(), voiceTurn && motion)
    val openRoom = stringResource(R.string.homescreen_open, title)
    Column(
        modifier
            .clip(shape)
            .background(fill)
            // The assistant's blue, once, round the card it just changed.
            .voicePulse(pulse, Dim.CardRadius)
            .then(if (edge != null) Modifier.border(if (night) 2.dp else 3.dp, edge, shape) else if (!on) Modifier.cardEdge() else Modifier)
            .focusRing(Dim.CardRadius)
            .combinedClickable(
                enabled = switchable,
                role = Role.Switch,
                onClickLabel = stringResource(if (on) R.string.homescreen_turn_off else R.string.homescreen_turn_on),
                onLongClickLabel = openRoom,
                onLongClick = onOpen,
            ) {
                if (showHint) onFirstTap()
                room.send(Command.SetPower(!on), onSend)
            }
            .semantics {
                stateDescription = lightStateDescription(context, status, failed != null)
                if (switchable) toggleableState = ToggleableState(on)
                // Announced once, politely, when a command the user just sent didn't take.
                if (failed != null) liveRegion = LiveRegionMode.Polite
            }
            .padding(start = 20.dp, end = 12.dp, top = 12.dp, bottom = 16.dp),
    ) {
        Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            // The room's own picture identifies it from across the kitchen; the bulb beside the status carries on/off.
            Icon(RoomIcons.forRoom(room.name, roomIcons).image, contentDescription = null, tint = content, modifier = Modifier.padding(top = 8.dp).size(44.dp))
            RoomCardWords(
                title, status, content, switchable = switchable, on = on,
                // An off card always says what a tap does, filling its empty space; a lit card says so until the first tap.
                tapHint = failed == null && switchable && (!on || showHint),
            )
            OpenRoomButton(openRoom, onControl, onOpen, background = control)
        }
        if (failed != null) {
            // On the card it was meant for, under the room's name and in words, with the one action that helps.
            // Lit, the card stays in its own ink (amber means "on" and nothing else); off, the glyph is the alert colour.
            DidntRespond(title, content, control, onControl, alertGlyph = !on) { onRetry(failed.failures) }
        }
        Spacer(Modifier.weight(1f))
        if (on && room.canDim) RoomCardLevel(room, title, control, onControl) { room.sendLevel(it, onSend) }
    }
}

/** A room card's name, its switch (or, when it can't be switched, a plain bulb) and state in words, and the tap hint. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RowScope.RoomCardWords(title: String, status: String, ink: Color, switchable: Boolean, on: Boolean, tapHint: Boolean) {
    Column(Modifier.weight(1f).padding(top = 4.dp)) {
        // Larger text wraps a long name rather than cutting it; only a third line is elided.
        Text(title, style = MaterialTheme.typography.headlineLarge, color = ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            // A visible switch shows the state and that the card is the control (docs/UX.md).
            // It draws only: the whole card stays the touch target and the one TalkBack switch.
            if (switchable) RoomSwitch(on)
            if (!switchable) {
                Icon(Icons.Outlined.Lightbulb, contentDescription = null, tint = ink, modifier = Modifier.size(28.dp))
            }
            Text(status, style = MaterialTheme.typography.headlineSmall, color = ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (tapHint) {
            Text(
                stringResource(if (on) R.string.homescreen_tap_card_off else R.string.homescreen_tap_on),
                style = MaterialTheme.typography.bodySmall,
                color = if (on) ink else Ink.TextSecondary,
            )
        }
    }
}

/** The "›" that opens a room's lights: a 56 dp target of its own, beside the card or tile that is the switch. */
@Composable
internal fun OpenRoomButton(label: String, ink: Color, onOpen: () -> Unit, background: Color? = null) {
    Box(
        Modifier
            .size(Dim.Touch)
            .clip(RoundedCornerShape(Dim.ControlRadius))
            .then(if (background != null) Modifier.background(background) else Modifier)
            .focusRing()
            .clickable(role = Role.Button, onClickLabel = label, onClick = onOpen)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = ink, modifier = Modifier.size(32.dp)) }
}

/**
 * A lit room's brightness: − / bar / +, sharing one held level so quick steps go on from what is shown. [onLevel]
 * sends to the lit lights only, so dimming "1 of 2 on" never lights the other (L6).
 */
@Composable
private fun RoomCardLevel(room: Room, title: String, container: Color, ink: Color, onLevel: (Float) -> Unit) {
    val held = rememberHeldLevel(room.level)
    // The control row swallows taps, so a near miss on − or + never switches the room.
    Row(
        Modifier.fillMaxWidth().padding(end = 8.dp).pointerInput(Unit) { detectTapGestures { } },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        StepButton("−", stringResource(R.string.homescreen_dim, title), { held.step(-0.1f) { onLevel(it) } }, container = container, content = ink)
        LevelBar(
            value = room.level,
            onCommit = { onLevel(it) },
            label = stringResource(R.string.homescreen_brightness, title),
            modifier = Modifier.weight(1f),
            held = held,
            // "On 80%" is already written above; a partly lit room's bar still says its level.
            showValue = !room.statusShowsLevel,
        )
        StepButton("+", stringResource(R.string.homescreen_brighten, title), { held.step(0.1f) { onLevel(it) } }, container = container, content = ink)
    }
}

/**
 * 1 → 0 over [Motion.PULSE_MILLIS] each time [state] changes while [active] (the assistant is answering),
 * else 0. Not on first showing, and never repeating.
 */
@Composable
internal fun rememberVoicePulse(state: Any, active: Boolean): Animatable<Float, AnimationVector1D> {
    val pulse = remember { Animatable(0f) }
    var last by remember { mutableStateOf(state) }
    val pulsing by rememberUpdatedState(active)
    LaunchedEffect(state) {
        if (state == last) return@LaunchedEffect
        last = state
        if (pulsing) {
            pulse.snapTo(1f)
            // Held at full strength for the first part, so it is seen from across the room, then fades.
            pulse.animateTo(0f, keyframes { durationMillis = Motion.PULSE_MILLIS; 1f at Motion.PULSE_MILLIS * 2 / 5 using LinearOutSlowInEasing })
        }
    }
    return pulse
}

/**
 * A room card's on/off, drawn as an M3 [Switch] with a bulb in its thumb. It has no handler of its own
 * ([Switch] with `onCheckedChange = null`): the card around it is the switch. Checked, it is the lit
 * card's dark control with an amber thumb, as the − / + beside the bar are.
 */
@Composable
private fun RoomSwitch(on: Boolean) {
    Switch(
        checked = on,
        onCheckedChange = null,
        thumbContent = {
            Icon(if (on) Icons.Filled.Lightbulb else Icons.Outlined.Lightbulb, contentDescription = null, modifier = Modifier.size(SwitchDefaults.IconSize))
        },
        colors = lightSwitchColors(onLitCard = true),
    )
}

/** Switch colours for a light: dark track and amber thumb when on (on a lit card, the card's own dark control colour). */
@Composable
internal fun lightSwitchColors(onLitCard: Boolean) = SwitchDefaults.colors(
    checkedTrackColor = if (onLitCard) Ink.LitControl else Ink.OnLight,
    checkedThumbColor = if (onLitCard) Ink.LitControlInk else Ink.LightOn,
    checkedIconColor = if (onLitCard) Ink.LitControl else Ink.OnLight,
    // At night the lit card's control colour is close to the card itself, so the track gets the warm edge.
    checkedBorderColor = if (onLitCard && Ink.palette.night) Color(Palettes.NIGHT_LIT_EDGE) else Color.Transparent,
    uncheckedTrackColor = Ink.Raised,
    uncheckedThumbColor = Ink.Outline,
    uncheckedIconColor = Ink.Raised,
    uncheckedBorderColor = Ink.Outline,
)

/**
 * "Didn't respond" and a Retry button, on the card or row whose command didn't take: the loudest line
 * there, led by an error glyph and at the status line's size. The words carry it, not a colour: on a lit
 * card everything stays in the card's own ink; on a dark surface only the glyph takes the alert colour.
 * Retry is a full 56 dp target that sends the same command again, and moves under the words when the
 * card is too narrow for both. The text is left to the card's state description for TalkBack, so it is
 * not read twice.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DidntRespond(name: String, ink: Color, container: Color, onContainer: Color, modifier: Modifier = Modifier, alertGlyph: Boolean = true, onRetry: () -> Unit) {
    FlowRow(
        modifier.padding(top = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Row(Modifier.heightIn(min = Dim.Touch).clearAndSetSemantics { }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Outlined.ErrorOutline, contentDescription = null, tint = if (alertGlyph) Ink.Alert else ink, modifier = Modifier.size(28.dp))
            Text(stringResource(R.string.homescreen_didnt_respond), style = MaterialTheme.typography.headlineSmall, color = ink)
        }
        val retryName = stringResource(R.string.homescreen_retry_name, name)
        Box(
            Modifier
                .heightIn(min = Dim.Touch)
                .widthIn(min = 96.dp)
                .clip(RoundedCornerShape(Dim.ControlRadius))
                .background(container)
                .focusRing()
                .clickable(role = Role.Button, onClickLabel = stringResource(R.string.homescreen_send_again), onClick = onRetry)
                .semantics { contentDescription = retryName }
                .padding(horizontal = 20.dp),
            contentAlignment = Alignment.Center,
        ) { Text(stringResource(R.string.homescreen_retry), style = MaterialTheme.typography.titleMedium, color = onContainer) }
    }
}

/** Every light in a room, each with its own switch, brightness and (where the fitting supports it) white tone. */
@Composable
private fun RoomPanel(room: Room, requests: LightRequestState, graph: AppGraph, onEditRooms: () -> Unit, onClose: () -> Unit) {
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    val current = RoomIcons.forRoom(room.name, settings.home.roomIcons)
    var choosing by remember { mutableStateOf(false) }
    SidePanel(
        room.title,
        onClose,
        // The room's picture in the header is the button that changes it.
        leading = {
            Box(
                Modifier.size(Dim.Touch).clip(RoundedCornerShape(Dim.ControlRadius)).background(if (choosing) Ink.Text else Ink.Raised)
                    .clickable(role = Role.Button, onClickLabel = stringResource(R.string.homescreen_change_picture)) { choosing = !choosing },
                contentAlignment = Alignment.Center,
            ) { Icon(current.image, contentDescription = stringResource(R.string.homescreen_picture, current.label), tint = if (choosing) Ink.Background else Ink.Text, modifier = Modifier.size(32.dp)) }
        },
    ) {
        val scroll = rememberScrollState()
        Box(Modifier.fillMaxSize()) {
            Column(Modifier.verticalScroll(scroll).padding(bottom = 52.dp), verticalArrangement = Arrangement.spacedBy(Dim.Gap)) {
                if (choosing) {
                    Text(stringResource(R.string.homescreen_choose_picture), style = MaterialTheme.typography.titleMedium)
                    IconChoices(current.key) { key ->
                        graph.settings.update { it.copy(home = it.home.copy(roomIcons = it.home.roomIcons + (room.name to key))) }
                        choosing = false
                    }
                }
                // Room-wide toggle and brightness bar for multi-light rooms (so ClockFirst users can dim the whole room in one gesture).
                if (room.lights.size > 1 && !room.allSilent) {
                    val roomActivity = requests.activity(room.lights.map { it.id }.toSet())
                    val (_, roomOn, _) = roomSwitchState(room, roomActivity, linkDown = false)
                    val context = LocalContext.current
                    val status = lightStatus(context, room.summary(context), roomActivity)
                    val allLabel = stringResource(R.string.homescreen_all_in_room, room.title)
                    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(Dim.ControlRadius)).background(Ink.Raised)) {
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 72.dp)
                                .toggleable(value = roomOn, role = Role.Switch) { room.send(Command.SetPower(!roomOn), graph::sendToLights) }
                                .padding(horizontal = 20.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(allLabel, style = MaterialTheme.typography.titleLarge)
                                Text(status, style = MaterialTheme.typography.bodyMedium, color = Ink.TextSecondary)
                            }
                            Switch(checked = roomOn, onCheckedChange = null)
                        }
                        if (room.canDim && roomOn) {
                            Box(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp)) {
                                RoomCardLevel(room, room.title, container = Ink.Card, ink = Ink.Text) { room.sendLevel(it, graph::sendToLights) }
                            }
                        }
                    }
                }
                for (light in room.lights) LightRow(light, requests.activity(setOf(light.id)), onSend = graph::sendToLights, onRetry = graph.lightRequests::retry)
                // Which lights are in which room, and which rooms Home shows, is edited in one place.
                OutlinedButton(onClick = onEditRooms, modifier = Modifier.heightIn(min = Dim.Touch)) { Text(stringResource(R.string.homescreen_edit_rooms)) }
            }
            // A light cut off at the foot of the panel must not look like the last one.
            ScrollCue(scroll, Modifier.align(Alignment.BottomCenter), surface = Ink.Card)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun IconChoices(selectedKey: String, onChoose: (String) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        for (icon in RoomIcons.all) {
            val selected = icon.key == selectedKey
            Column(
                Modifier
                    .size(width = 100.dp, height = 76.dp)
                    .clip(RoundedCornerShape(Dim.ControlRadius))
                    .background(if (selected) Ink.Text else Ink.Raised)
                    .clickable(role = Role.RadioButton, onClickLabel = stringResource(R.string.homescreen_use_icon, icon.label)) { onChoose(icon.key) }
                    .semantics { this.selected = selected },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                val ink = if (selected) Ink.Background else Ink.Text
                Icon(icon.image, contentDescription = null, tint = ink, modifier = Modifier.size(28.dp))
                Text(icon.label, style = MaterialTheme.typography.labelSmall, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/**
 * One light: a list row with its bulb, name, state in words ("35%", "Off", "No signal") and a trailing
 * M3 [Switch]; the whole row is the switch's touch target. Brightness and white tone show only while
 * the light is on, since a level sent to an off light would turn it on. Commands go out through [onSend];
 * [onRetry] sends a failed one again.
 */
@Composable
private fun LightRow(light: Device, activity: LightActivity, onSend: SendToLights, onRetry: (List<LightFailure>) -> Unit) {
    val on = light.state.on == true
    val online = light.state.online
    val level = if (on) light.state.level ?: 1f else 0f
    val dims = light.can(Capability.DIM)
    fun send(command: Command) = onSend(light.id, command, setOf(light.id), light.name)
    // Shared by the bar, − / + and the row's "35%", so all show the level just set while the light catches up.
    val held = rememberHeldLevel(level)
    val failed = (activity as? LightActivity.Failed)?.takeIf { online }
    val word = when {
        !online -> stringResource(R.string.homescreen_no_signal)
        !on -> stringResource(R.string.homescreen_off)
        dims -> stringResource(R.string.homescreen_percent, (held.value * 100).roundToInt())
        else -> stringResource(R.string.homescreen_on)
    }
    val context = LocalContext.current
    val status = if (online) lightStatus(context, word, activity) else word
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(Dim.ControlRadius)).background(Ink.Raised)) {
        ListItem(
            modifier = Modifier.fillMaxWidth().heightIn(min = 72.dp).toggleable(value = on, enabled = online, role = Role.Switch) { send(Command.SetPower(it)) }
                .semantics {
                    if (failed != null || activity is LightActivity.Pending) stateDescription = lightStateDescription(context, status, failed != null)
                    if (failed != null) liveRegion = LiveRegionMode.Polite
                },
            colors = ListItemDefaults.colors(containerColor = Color.Transparent, headlineColor = Ink.Text, supportingColor = Ink.TextSecondary),
            leadingContent = {
                // A lit bulb sits on a dark disc: amber on a pale surface would be 1.4:1.
                Box(Modifier.size(40.dp).clip(CircleShape).background(if (on && online) Ink.OnLight else Color.Transparent), contentAlignment = Alignment.Center) {
                    Icon(
                        // A light that doesn't report is said in words, not flagged: the warning lives in Settings.
                        if (on && online) Icons.Filled.Lightbulb else Icons.Outlined.Lightbulb,
                        contentDescription = null,
                        tint = if (on && online) Ink.LightOn else Ink.TextSecondary,
                        modifier = Modifier.size(28.dp),
                    )
                }
            },
            headlineContent = { Text(light.name, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            supportingContent = { Text(status, style = MaterialTheme.typography.titleMedium) },
            trailingContent = {
                // As in Routines: an 88 x 56 dp area, the switch drawn only; the row handles the touch.
                if (online) {
                    Box(Modifier.size(width = 88.dp, height = Dim.Touch), contentAlignment = Alignment.Center) {
                        Switch(checked = on, onCheckedChange = null, colors = lightSwitchColors(onLitCard = false))
                    }
                }
            },
        )
        if (failed != null) {
            Box(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp)) {
                DidntRespond(light.name, Ink.Text, Ink.Card, Ink.Text) { onRetry(failed.failures) }
            }
        }
        if (dims && online && on) {
            Row(
                Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                StepButton("−", stringResource(R.string.homescreen_dim, light.name), { held.step(-0.1f) { send(Command.SetLevel(it)) } }, container = Ink.Card)
                LevelBar(level, { send(Command.SetLevel(it.coerceAtLeast(MIN_LEVEL))) }, stringResource(R.string.homescreen_brightness, light.name), Modifier.weight(1f), held = held, showValue = false)
                StepButton("+", stringResource(R.string.homescreen_brighten, light.name), { held.step(0.1f) { send(Command.SetLevel(it)) } }, container = Ink.Card)
            }
        }
        if (light.can(Capability.COLOR_TEMP) && online && on) WhiteTones(light) { send(Command.SetColorTemp(it)) }
    }
}

/** A light's white tone as four chips, Warm to Daylight, kept inside what the fitting can do; [onTone] sends the kelvin. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WhiteTones(light: Device, onTone: (Int) -> Unit) {
    val range = light.colorTempRangeK ?: (2700..6000)
    val options = listOf(
        R.string.homescreen_warm to 2700,
        R.string.homescreen_neutral to 4000,
        R.string.homescreen_cool to 5000,
        R.string.homescreen_daylight to 6000,
    ).map { (label, kelvin) -> label to kelvin.coerceIn(range.first, range.last) }
    // Highlight only the single closest preset within 300 K, so clamped ranges never select multiple chips at once.
    val selectedLabel = light.state.colorTempK?.let { current ->
        options.minByOrNull { (_, k) -> kotlin.math.abs(current - k) }
            ?.takeIf { (_, k) -> kotlin.math.abs(current - k) < 300 }
            ?.first
    }
    // Four across while they fit; with larger text they wrap to a second line rather than elide.
    FlowRow(
        Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        for ((label, k) in options) {
            ChoiceChip(stringResource(label), label == selectedLabel, { onTone(k) }, Modifier.weight(1f))
        }
    }
}


@Composable
private fun TvNotPaired(onPair: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 88.dp).clip(RoundedCornerShape(Dim.CardRadius)).background(Ink.Card).cardEdge().padding(horizontal = 20.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.homescreen_tv), style = MaterialTheme.typography.headlineSmall)
            Text(stringResource(R.string.homescreen_not_paired), style = MaterialTheme.typography.titleSmall, color = Ink.TextSecondary)
        }
        OutlinedButton(onClick = onPair, modifier = Modifier.height(Dim.Touch)) { Text(stringResource(R.string.homescreen_pair_tv)) }
    }
}

/**
 * Shown while the TV is on (or its state is not known yet): what is playing, a dominant Play or Pause (as the TV's
 * playback state says, see [playPause]), volume, "More" for Mute, the full remote and switching off, and, for a TV that
 * opens app links, What to watch ([onWatch]: the panel straight away, whatever state What to watch is in). Every button
 * says what it does. One row while the words keep room beside the buttons ([TvStripOneRow], larger with larger text);
 * otherwise the words and What to watch above, the playback controls below.
 */
@Composable
internal fun TvStrip(tv: Device, status: DriverStatus, graph: AppGraph, modifier: Modifier = Modifier, onRemote: () -> Unit, onWatch: (() -> Unit)? = null) {
    fun key(k: TvKey) = graph.act(tv.id, Command.PressKey(k))
    val context = LocalContext.current
    val connected = status == DriverStatus.CONNECTED
    val isOn = tv.state.on == true
    val ready = connected && isOn
    var more by remember { mutableStateOf(false) }
    val shown = shownPlayback(graph, tv.state.playback)
    val button = playPause(context, shown)
    val watch = onWatch?.takeIf { tv.can(Capability.APP_LAUNCH) }
    val what = when {
        status == DriverStatus.CONNECTING -> stringResource(R.string.homescreen_connecting)
        !connected -> stringResource(R.string.homescreen_not_answering)
        !isOn -> stringResource(if (tv.state.on == null) R.string.homescreen_checking else R.string.homescreen_off)
        // "Netflix · The Crown · paused · muted": the title only while something is on screen.
        else -> listOfNotNull(
            tv.state.currentApp ?: stringResource(R.string.homescreen_on),
            tv.state.mediaTitle?.takeIf { shown == Playback.PLAYING || shown == Playback.PAUSED },
            playbackWord(context, shown),
            stringResource(R.string.homescreen_muted).takeIf { tv.state.muted == true },
        ).joinToString(" · ")
    }
    val words: @Composable (Modifier) -> Unit = { m ->
        Text(
            "${tv.name} · $what",
            style = MaterialTheme.typography.titleLarge,
            // Three lines: upright, "Living room TV · Netflix · paused · muted" needs them.
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
            modifier = m.padding(start = 8.dp).semantics { stateDescription = what },
        )
    }
    // Play/pause is what is reached for most while watching: larger and filled.
    val playButton: @Composable (Modifier) -> Unit = { m ->
        Column(
            m
                .widthIn(min = 148.dp)
                .heightIn(min = 72.dp)
                .clip(RoundedCornerShape(Dim.ControlRadius))
                .background(if (ready) Ink.Text else Ink.Raised)
                .focusRing()
                .clickable(enabled = ready, role = Role.Button, onClickLabel = if (button.look == PlayPause.Look.BOTH) stringResource(R.string.homescreen_play_or_pause) else button.label) {
                    key(button.key)
                    graph.tvGuess.expect(button.after)
                }
                .padding(horizontal = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            val ink = if (ready) Ink.Background else Ink.TextSecondary
            PlayPauseIcon(button.look, ink, 36.dp)
            Text(button.label, style = MaterialTheme.typography.labelLarge, color = ink, maxLines = 1, softWrap = false)
        }
    }
    val volumeAndMore: @Composable () -> Unit = {
        LabeledButton(Icons.AutoMirrored.Filled.VolumeDown, stringResource(R.string.homescreen_volume_down), { key(TvKey.VOLUME_DOWN) }, enabled = ready)
        LabeledButton(Icons.AutoMirrored.Filled.VolumeUp, stringResource(R.string.homescreen_volume_up), { key(TvKey.VOLUME_UP) }, enabled = ready)
        Box {
            LabeledButton(Icons.Default.MoreHoriz, stringResource(R.string.homescreen_more), { more = true }, enabled = connected)
            DropdownMenu(expanded = more, onDismissRequest = { more = false }) {
                for ((icon, label, action) in listOf(
                    Triple(muteIcon(tv.state.muted), muteLabel(context, tv.state.muted), { key(TvKey.MUTE) }),
                    Triple(Icons.Default.SettingsRemote, stringResource(R.string.homescreen_remote), onRemote),
                    Triple(Icons.Default.PowerSettingsNew, stringResource(R.string.homescreen_turn_tv_off), { graph.act(tv.id, Command.SetPower(false)) }),
                )) {
                    DropdownMenuItem(
                        text = { Text(label, style = MaterialTheme.typography.titleMedium) },
                        leadingIcon = { Icon(icon, contentDescription = null, modifier = Modifier.size(28.dp)) },
                        onClick = {
                            more = false
                            action()
                        },
                        modifier = Modifier.heightIn(min = Dim.Touch).widthIn(min = 220.dp),
                    )
                }
            }
        }
    }
    // What to watch needs no TV to browse: it is never greyed out, and the panel explains itself until it is set up.
    val watchButton: @Composable () -> Unit = {
        if (watch != null) LabeledButton(Icons.Default.Movie, stringResource(R.string.watch_strip_button), watch)
    }
    BoxWithConstraints(
        modifier.fillMaxWidth().heightIn(min = 96.dp).clip(RoundedCornerShape(Dim.CardRadius)).background(Ink.Card).cardEdge().padding(12.dp),
    ) {
        val oneRow = watch == null || maxWidth >= TvStripOneRow * LocalDensity.current.fontScale.coerceAtLeast(1f)
        if (oneRow) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                words(Modifier.weight(1f))
                watchButton()
                playButton(Modifier)
                volumeAndMore()
            }
        } else {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    words(Modifier.weight(1f))
                    watchButton()
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    playButton(Modifier.weight(1f))
                    volumeAndMore()
                }
            }
        }
    }
}

/**
 * The TV strip keeps one row from this width (at Android's normal font size; it grows with the font scale): enough for
 * the words beside What to watch, Play/pause, Vol −, Vol + and More. Narrower, the controls go to a second row.
 */
internal val TvStripOneRow = 760.dp
