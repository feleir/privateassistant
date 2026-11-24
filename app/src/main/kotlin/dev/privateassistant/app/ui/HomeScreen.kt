package dev.privateassistant.app.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.automirrored.filled.VolumeDown
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.SettingsRemote
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.privateassistant.app.AppGraph
import dev.privateassistant.core.Capability
import dev.privateassistant.core.Command
import dev.privateassistant.core.CountdownTimer
import dev.privateassistant.core.Device
import dev.privateassistant.core.DeviceKind
import dev.privateassistant.core.DriverStatus
import dev.privateassistant.core.TvKey
import dev.privateassistant.core.WeatherProvider
import dev.privateassistant.core.WeatherReport
import kotlinx.coroutines.delay
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

/** Lights that belong together. This, not the single fixture, is what people switch. */
class Room(val name: String, val lights: List<Device>, private val group: Device?) {
    val lit: List<Device> get() = lights.filter { it.state.on == true }
    val anyOn: Boolean get() = lit.isNotEmpty()
    val allSilent: Boolean get() = lights.none { it.state.online }
    val silentCount: Int get() = lights.count { !it.state.online }
    val canDim: Boolean get() = lights.any { it.can(Capability.DIM) }
    val level: Float get() = lit.mapNotNull { it.state.level }.takeIf { it.isNotEmpty() }?.average()?.toFloat() ?: if (anyOn) 1f else 0f

    /** True when the status word already carries the brightness ("On 80%"), so the bar need not repeat it. */
    val statusShowsLevel: Boolean get() = anyOn && lit.size == lights.size && canDim

    /** The room in words, always shown: "Off", "On 80%", "1 of 2 on", "No signal". */
    val summary: String
        get() = when {
            allSilent -> "No signal"
            !anyOn -> "Off"
            lit.size == lights.size -> if (canDim) "On ${(level * 100).roundToInt()}%" else "On"
            else -> "${lit.size} of ${lights.size} on"
        }

    /** One command to the Casambi group when the room is one; otherwise one per light. */
    fun send(graph: AppGraph, command: Command) {
        if (group != null) graph.act(group.id, command) else lights.forEach { graph.act(it.id, command) }
    }
}

fun roomsOf(devices: List<Device>): List<Room> {
    val groups = devices.filter { it.kind == DeviceKind.LIGHT_GROUP }
    return devices.filter { it.kind == DeviceKind.LIGHT }
        .groupBy { it.room ?: "Other lights" }
        .map { (name, lights) -> Room(name, lights, groups.firstOrNull { it.name == name }) }
}

/** Whether Home shows the TV strip: while the TV is on, or while its state is not yet known. Known off, it hides. */
fun tvStripShown(tv: Device?, status: DriverStatus): Boolean = when {
    tv == null || status == DriverStatus.NOT_CONFIGURED -> false
    tv.state.on == true -> true
    status == DriverStatus.CONNECTING -> true
    status == DriverStatus.CONNECTED -> tv.state.on == null
    else -> false
}

/**
 * The always-on screen. Nothing here scrolls in a typical home: the left pane is
 * for reading (time, weather, and only what is happening: a running timer, an
 * alarm due soon, the shopping list), the right for acting (scenes, rooms, and
 * the TV while it is on). A fault is one line across the top, nowhere else.
 */
@Composable
fun HomeScreen(graph: AppGraph, onOpenSettings: (SettingsSection) -> Unit) {
    val devices by graph.home.devices.collectAsStateWithLifecycle()
    val weather by graph.weather.collectAsStateWithLifecycle()
    val timers by graph.timers.timers.collectAsStateWithLifecycle()
    val activeScene by graph.activeScene.collectAsStateWithLifecycle()
    val tvStatus by (graph.home.driver("androidtv") ?: graph.tv).status.collectAsStateWithLifecycle()
    val found by graph.casambi.found.collectAsStateWithLifecycle()
    val lightsStatus by (graph.home.driver("casambi") ?: graph.casambi).status.collectAsStateWithLifecycle()
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    val health = rememberHealth(graph)

    val rooms = remember(devices) { roomsOf(devices) }
    val scenes = devices.filter { it.kind == DeviceKind.SCENE }
    val tv = devices.firstOrNull { it.kind == DeviceKind.TV }
    // When the tablet itself has lost the lights, every room is out for one shared reason: one line, not one per card.
    val linkDown = rooms.isNotEmpty() && lightsStatus != DriverStatus.CONNECTED && rooms.all { it.allSilent }
    val fault = homeFault(health, linkDown)
    var openRoom by remember { mutableStateOf<String?>(null) }
    var remoteOpen by remember { mutableStateOf(false) }
    var agendaOpen by remember { mutableStateOf(false) }
    var forecastOpen by remember { mutableStateOf(false) }
    var undo by remember { mutableStateOf<AppGraph.LightsSnapshot?>(null) }
    LaunchedEffect(undo) {
        if (undo != null) {
            delay(20_000)
            undo = null
        }
    }
    val showTvStrip = tvStripShown(tv, tvStatus)

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(Dim.Gap)) {
            if (fault != null) FaultLine(fault) { onOpenSettings(fault.section) }
            Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Dim.Pad)) {
                Column(Modifier.width(352.dp).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(Dim.Gap)) {
                    ClockBlock(weather) { forecastOpen = true }
                    // Only what is happening: a running timer, an alarm within 12 hours, the shopping list. Often nothing.
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        val scroll = rememberScrollState()
                        Column(Modifier.fillMaxSize().verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            for (timer in timers) TimerCard(timer) { graph.timers.cancel(timer.id) }
                            TimeAndListsPane(graph) { agendaOpen = true }
                        }
                        ScrollCue(scroll, Modifier.align(Alignment.BottomCenter))
                    }
                }

                Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(Dim.Gap)) {
                    if (rooms.isEmpty()) {
                        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                            SetupPrompt(
                                title = if (found.isNotEmpty()) "Found your lights" else "Lights aren't set up yet",
                                detail = when {
                                    found.size == 1 -> "“${found.first().name}” is nearby. Add it with the network password."
                                    found.isNotEmpty() -> "${found.size} Casambi networks are nearby."
                                    else -> "Add your Casambi network to control lights from here."
                                },
                                action = "Set up lights",
                            ) { onOpenSettings(SettingsSection.LIGHTS) }
                        }
                    } else {
                        SceneRow(
                            scenes, activeScene,
                            lightsOn = rooms.any { it.anyOn } && !linkDown,
                            undoAvailable = undo != null,
                            // With the strip hidden (TV known to be off), this is the one touch path to switching it on.
                            tvButton = if (tv != null && !showTvStrip && tvStatus != DriverStatus.NOT_CONFIGURED) {
                                { if (tvStatus == DriverStatus.ERROR) onOpenSettings(SettingsSection.TV) else graph.act(tv.id, Command.SetPower(true)) }
                            } else null,
                            onScene = { graph.act(it.id, Command.Activate) },
                        ) {
                            val snapshot = undo
                            if (snapshot != null) {
                                graph.restore(snapshot)
                                undo = null
                            } else {
                                undo = graph.allOff()
                            }
                        }
                        RoomGrid(
                            rooms, graph, Modifier.weight(1f),
                            linkDown = linkDown,
                            connecting = lightsStatus == DriverStatus.CONNECTING,
                            showHint = settings.roomTaps < 1,
                        ) { openRoom = it.name }
                    }
                    when {
                        tv == null || tvStatus == DriverStatus.NOT_CONFIGURED -> TvNotPaired { onOpenSettings(SettingsSection.TV) }
                        showTvStrip -> TvStrip(tv, tvStatus, graph) { remoteOpen = true }
                        // No rooms to put a TV button beside: keep a strip so the TV can still be switched on by touch.
                        rooms.isEmpty() -> TvStrip(tv, tvStatus, graph) { remoteOpen = true }
                    }
                }
            }
        }

        rooms.firstOrNull { it.name == openRoom }?.let { room -> RoomPanel(room, graph) { openRoom = null } }
        if (remoteOpen && tv != null) RemotePanel(tv, graph) { remoteOpen = false }
        if (agendaOpen) AgendaPanel(graph) { agendaOpen = false }
        if (forecastOpen && weather != null) ForecastPanel(weather!!) { forecastOpen = false }
    }
}

/** One line, in words, with what to do and a button to the place that fixes it. Never red text, never repeated. */
@Composable
private fun FaultLine(fault: HomeFault, onDetails: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 72.dp).clip(RoundedCornerShape(Dim.ControlRadius)).background(Ink.Card).cardEdge(Dim.ControlRadius)
            .padding(start = 20.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Icon(Icons.Default.Warning, contentDescription = "Problem", tint = Ink.Alert, modifier = Modifier.size(28.dp))
        Text(fault.text, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
        Button(onClick = onDetails, modifier = Modifier.height(Dim.Touch).widthIn(min = 120.dp)) { Text(fault.action) }
    }
}

/** "12° Partly cloudy · Rain 30% · 7–14°": the answer to "do I need a coat?" in one line. */
fun weatherLine(weather: WeatherReport): String {
    val today = weather.days.firstOrNull()
    val parts = mutableListOf("${weather.now.temperature.roundToInt()}° " + WeatherProvider.describe(weather.now.code).replaceFirstChar { it.uppercase() })
    today?.rainChance?.takeIf { it >= 20 }?.let { parts += "Rain $it%" }
    today?.let { parts += "${it.min.roundToInt()}–${it.max.roundToInt()}°" }
    return parts.joinToString(" · ")
}

@Composable
private fun ClockBlock(weather: WeatherReport?, onForecast: () -> Unit) {
    val now by produceState(LocalDateTime.now()) {
        while (true) {
            value = LocalDateTime.now()
            delay(1000L * (60 - value.second).coerceAtLeast(1))
        }
    }
    Column {
        Text(now.format(DateTimeFormatter.ofPattern("HH:mm")), style = MaterialTheme.typography.displayLarge)
        Text(now.format(DateTimeFormatter.ofPattern("EEEE d MMMM", Locale.ENGLISH)), style = MaterialTheme.typography.headlineSmall, color = Ink.TextSecondary)
        if (weather != null) {
            Spacer(Modifier.height(8.dp))
            val line = weatherLine(weather)
            val temp = line.substringBefore(' ')
            Row(
                Modifier.fillMaxWidth().heightIn(min = Dim.Touch).clip(RoundedCornerShape(Dim.ControlRadius))
                    .clickable(role = Role.Button, onClickLabel = "Show the forecast", onClick = onForecast),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    buildAnnotatedString {
                        withStyle(SpanStyle(fontSize = 28.sp)) { append(temp) }
                        append(line.removePrefix(temp))
                    },
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = Ink.TextSecondary, modifier = Modifier.size(28.dp))
            }
        }
    }
}

/** Today and the next three days, one row each. */
@Composable
private fun ForecastPanel(weather: WeatherReport, onClose: () -> Unit) {
    SidePanel("Forecast", onClose) {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(weatherLine(weather), style = MaterialTheme.typography.titleLarge)
            for ((i, day) in weather.days.take(4).withIndex()) {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 72.dp).clip(RoundedCornerShape(Dim.ControlRadius)).background(Ink.Raised).padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Text(
                        if (i == 0) "Today" else day.date.dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, Locale.ENGLISH),
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.width(140.dp),
                    )
                    Column(Modifier.weight(1f)) {
                        Text(WeatherProvider.describe(day.code).replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.titleMedium)
                        day.rainChance?.let { Text("Rain $it%", style = MaterialTheme.typography.bodyMedium, color = Ink.TextSecondary) }
                    }
                    Text("${day.min.roundToInt()}–${day.max.roundToInt()}°", style = MaterialTheme.typography.headlineSmall)
                }
            }
        }
    }
}

/** A running timer is read from the hob, so it is the largest thing after the clock. Shown only while it runs. */
@Composable
private fun TimerCard(timer: CountdownTimer, onStop: () -> Unit) {
    val left by produceState(((timer.endsAtMillis - System.currentTimeMillis()) / 1000).coerceAtLeast(0), timer.id) {
        while (true) {
            value = ((timer.endsAtMillis - System.currentTimeMillis()) / 1000).coerceAtLeast(0)
            delay(500)
        }
    }
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(Dim.CardRadius)).background(Ink.Card).cardEdge().padding(start = 20.dp, end = 12.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text((timer.label ?: "Timer").replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.titleSmall, color = Ink.Timer)
            Text(formatLeft(left), style = MaterialTheme.typography.displayMedium, color = Ink.Timer)
        }
        Button(onClick = onStop, modifier = Modifier.height(Dim.Touch)) { Text("Stop") }
    }
}

fun formatLeft(seconds: Long): String =
    if (seconds >= 3600) "%d:%02d:%02d".format(seconds / 3600, seconds % 3600 / 60, seconds % 60) else "%d:%02d".format(seconds / 60, seconds % 60)

@Composable
private fun SetupPrompt(title: String, detail: String, action: String, onClick: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(Icons.Outlined.Lightbulb, contentDescription = null, tint = Ink.TextSecondary, modifier = Modifier.size(56.dp))
        Text(title, style = MaterialTheme.typography.headlineMedium)
        Text(detail, style = MaterialTheme.typography.bodyLarge, color = Ink.TextSecondary)
        Button(onClick = onClick, modifier = Modifier.height(Dim.Touch)) { Text(action) }
    }
}

/** Scenes as tonal chips; "All lights off" only while something is on (or to undo it); "TV" only while the TV strip is hidden. */
@Composable
private fun SceneRow(
    scenes: List<Device>,
    active: String?,
    lightsOn: Boolean,
    undoAvailable: Boolean,
    tvButton: (() -> Unit)?,
    onScene: (Device) -> Unit,
    onAllOff: () -> Unit,
) {
    Row(Modifier.fillMaxWidth().height(64.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.weight(1f)) {
            val scroll = rememberScrollState()
            Row(Modifier.fillMaxWidth().horizontalScroll(scroll), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                for (scene in scenes) {
                    ChoiceChip(scene.name, scene.id == active, { onScene(scene) }, icon = SceneIcons.forScene(scene.name), height = 64.dp, outlined = false)
                }
            }
            SideScrollCue(scroll, Modifier.align(Alignment.CenterEnd))
        }
        if (tvButton != null) TonalButton(Icons.Default.Tv, "TV", "Turn the TV on", tvButton)
        if (lightsOn || undoAvailable) {
            TonalButton(
                if (undoAvailable) Icons.AutoMirrored.Filled.Undo else Icons.Default.PowerSettingsNew,
                if (undoAvailable) "Turn lights back on" else "All lights off",
                null,
                onAllOff,
            )
        }
    }
}

@Composable
private fun TonalButton(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, clickLabel: String?, onClick: () -> Unit) {
    Row(
        Modifier
            .height(64.dp)
            .clip(RoundedCornerShape(Dim.ControlRadius))
            .background(Ink.Raised)
            .clickable(role = Role.Button, onClickLabel = clickLabel, onClick = onClick)
            .padding(horizontal = 24.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(24.dp), tint = Ink.Text)
        Text(label, style = MaterialTheme.typography.titleMedium, color = Ink.Text)
    }
}

@Composable
private fun RoomGrid(rooms: List<Room>, graph: AppGraph, modifier: Modifier, linkDown: Boolean, connecting: Boolean, showHint: Boolean, onOpen: (Room) -> Unit) {
    val columns = if (rooms.size <= 4) 2 else 3
    val rows = rooms.chunked(columns)
    // Up to six rooms fit without scrolling; a larger home scrolls this area only, with a cue that there is more.
    val scrolls = rows.size > 2
    val state = rememberScrollState()
    Box(modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxSize().then(if (scrolls) Modifier.verticalScroll(state) else Modifier), verticalArrangement = Arrangement.spacedBy(Dim.Gap)) {
            for (row in rows) {
                Row(
                    (if (scrolls) Modifier.height(232.dp) else Modifier.weight(1f)).fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(Dim.Gap),
                ) {
                    for (room in row) RoomCard(room, graph, Modifier.weight(1f).fillMaxHeight(), linkDown, connecting, showHint) { onOpen(room) }
                    repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
        if (scrolls) ScrollCue(state, Modifier.align(Alignment.BottomCenter))
    }
}

/**
 * The whole card is the switch. A lit room is filled (amber by day, a warm edge at night) with a
 * filled bulb and the words "On 80%"; an off room is the plain card with an outline bulb and "Off".
 * Fill, glyph and words all differ, so nothing depends on hue. The "›" opens each light.
 * Brightness − / + stay visible on a lit room for hands that cannot drag; an off room has none.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RoomCard(room: Room, graph: AppGraph, modifier: Modifier, linkDown: Boolean, connecting: Boolean, showHint: Boolean, onOpen: () -> Unit) {
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    val unavailable = linkDown
    val silent = room.allSilent && !unavailable
    val on = room.anyOn && !silent && !unavailable
    val night = Ink.palette.night
    val container = if (on) Ink.LightOn else Ink.Card
    val content = if (on) Ink.OnLight else if (unavailable) Ink.TextSecondary else Ink.Text
    val control = if (on) Ink.LitControl else Ink.Raised
    val onControl = if (on) Ink.LitControlInk else Ink.Text
    val faulty = silent || (!unavailable && room.silentCount > 0)
    val status = when {
        unavailable -> if (connecting) "Connecting…" else "Unavailable"
        silent -> "No signal"
        room.silentCount > 0 -> "${room.summary} · No signal"
        else -> room.summary
    }
    val shape = RoundedCornerShape(Dim.CardRadius)
    val edge = if (on) Ink.LitEdge else null
    Column(
        modifier
            .clip(shape)
            .background(container)
            .then(if (edge != null) Modifier.border(if (night) 2.dp else 3.dp, edge, shape) else if (!on) Modifier.cardEdge() else Modifier)
            .combinedClickable(
                enabled = !silent && !unavailable,
                role = Role.Switch,
                onClickLabel = if (on) "Turn off" else "Turn on",
                onLongClickLabel = "Open ${room.name}",
                onLongClick = onOpen,
            ) {
                if (settings.roomTaps < 1) graph.settings.update { s -> s.copy(roomTaps = s.roomTaps + 1) }
                room.send(graph, Command.SetPower(!on))
            }
            .semantics {
                stateDescription = status
                if (!silent && !unavailable) toggleableState = ToggleableState(on)
            }
            .padding(start = 20.dp, end = 12.dp, top = 12.dp, bottom = 16.dp),
    ) {
        Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            // The room's own picture identifies it from across the kitchen; the bulb beside the status carries on/off.
            Icon(RoomIcons.forRoom(room.name, settings.home.roomIcons).image, contentDescription = null, tint = content, modifier = Modifier.padding(top = 8.dp).size(44.dp))
            Column(Modifier.weight(1f).padding(top = 4.dp)) {
                Text(room.name, style = MaterialTheme.typography.headlineLarge, color = content, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(
                        when {
                            faulty -> Icons.Default.Warning
                            on -> Icons.Filled.Lightbulb
                            else -> Icons.Outlined.Lightbulb
                        },
                        contentDescription = null,
                        // On a lit card the warning takes the card's ink; red on amber is nearly invisible.
                        tint = if (faulty && !on) Ink.Alert else content,
                        modifier = Modifier.size(28.dp),
                    )
                    Text(status, style = MaterialTheme.typography.headlineSmall, color = content, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                // Until the card has been tapped once, it says what a tap does.
                if (showHint && !silent && !unavailable) {
                    Text("Tap the card to turn ${if (on) "off" else "on"}", style = MaterialTheme.typography.bodySmall, color = content)
                }
            }
            Box(
                Modifier
                    .size(Dim.Touch)
                    .clip(RoundedCornerShape(Dim.ControlRadius))
                    .background(control)
                    .clickable(role = Role.Button, onClickLabel = "Open ${room.name}", onClick = onOpen)
                    .semantics { contentDescription = "Open ${room.name}" },
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = onControl, modifier = Modifier.size(32.dp)) }
        }
        Spacer(Modifier.weight(1f))
        if (on && room.canDim) {
            // The control row swallows taps, so a near miss on − or + never switches the room.
            Row(
                Modifier.fillMaxWidth().padding(end = 8.dp).pointerInput(Unit) { detectTapGestures { } },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                StepButton("−", "Dim ${room.name}", { room.send(graph, Command.SetLevel((room.level - 0.1f).coerceAtLeast(0.05f))) }, container = control, content = onControl)
                val barFill = if (night) Color(Palettes.NIGHT_LIT_EDGE) else Ink.OnLight
                LevelBar(
                    value = room.level,
                    onCommit = { room.send(graph, Command.SetLevel(it.coerceAtLeast(0.05f))) },
                    label = "${room.name} brightness",
                    modifier = Modifier.weight(1f),
                    fill = SolidColor(barFill),
                    track = if (night) Ink.LightOn else Ink.OnLight.copy(alpha = 0.25f),
                    textOnFill = if (night) Color.Black else Ink.LitControlInk,
                    textOnTrack = content,
                    edge = barFill,
                    // "On 80%" is already written above; a partly lit room's bar still says its level.
                    showValue = !room.statusShowsLevel,
                )
                StepButton("+", "Brighten ${room.name}", { room.send(graph, Command.SetLevel((room.level + 0.1f).coerceAtMost(1f))) }, container = control, content = onControl)
            }
        }
    }
}

/** Every light in a room, each with its own switch, brightness and (where the fitting supports it) white tone. */
@Composable
private fun RoomPanel(room: Room, graph: AppGraph, onClose: () -> Unit) {
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    val current = RoomIcons.forRoom(room.name, settings.home.roomIcons)
    var choosing by remember { mutableStateOf(false) }
    SidePanel(
        room.name,
        onClose,
        // The room's picture in the header is the button that changes it.
        leading = {
            Box(
                Modifier.size(Dim.Touch).clip(RoundedCornerShape(Dim.ControlRadius)).background(if (choosing) Ink.Text else Ink.Raised)
                    .clickable(role = Role.Button, onClickLabel = "Change this room's picture") { choosing = !choosing },
                contentAlignment = Alignment.Center,
            ) { Icon(current.image, contentDescription = "Picture: ${current.label}", tint = if (choosing) Ink.Background else Ink.Text, modifier = Modifier.size(32.dp)) }
        },
    ) {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Dim.Gap)) {
            if (choosing) {
                Text("Choose a picture for this room", style = MaterialTheme.typography.titleMedium)
                IconChoices(current.key) { key ->
                    graph.settings.update { it.copy(home = it.home.copy(roomIcons = it.home.roomIcons + (room.name to key))) }
                    choosing = false
                }
            }
            for (light in room.lights) LightRow(light, graph)
        }
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun IconChoices(selectedKey: String, onChoose: (String) -> Unit) {
    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        for (icon in RoomIcons.all) {
            val selected = icon.key == selectedKey
            Column(
                Modifier
                    .size(width = 100.dp, height = 76.dp)
                    .clip(RoundedCornerShape(Dim.ControlRadius))
                    .background(if (selected) Ink.Text else Ink.Raised)
                    .clickable(role = Role.RadioButton, onClickLabel = "Use the ${icon.label} icon") { onChoose(icon.key) }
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

@Composable
private fun LightRow(light: Device, graph: AppGraph) {
    val on = light.state.on == true
    val online = light.state.online
    val level = if (on) light.state.level ?: 1f else 0f
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(Dim.ControlRadius)).background(Ink.Raised).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().toggleable(value = on, enabled = online, role = Role.Switch) { graph.act(light.id, Command.SetPower(it)) },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // A lit bulb sits on a dark disc: amber on a pale surface would be 1.4:1.
            Box(Modifier.size(40.dp).clip(androidx.compose.foundation.shape.CircleShape).background(if (on && online) Ink.OnLight else Color.Transparent), contentAlignment = Alignment.Center) {
                Icon(
                    if (!online) Icons.Default.Warning else if (on) Icons.Filled.Lightbulb else Icons.Outlined.Lightbulb,
                    contentDescription = null,
                    tint = if (!online) Ink.Alert else if (on) Ink.LightOn else Ink.TextSecondary,
                    modifier = Modifier.size(28.dp),
                )
            }
            Text(light.name, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                if (!online) "No signal" else if (on) "On" else "Off",
                style = MaterialTheme.typography.titleMedium,
                color = if (!online) Ink.Alert else Ink.Text,
            )
        }
        if (light.can(Capability.DIM) && online) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StepButton("−", "Dim ${light.name}", { graph.act(light.id, Command.SetLevel((level - 0.1f).coerceAtLeast(0.05f))) }, enabled = on, container = Ink.Card)
                LevelBar(level, { graph.act(light.id, Command.SetLevel(it.coerceAtLeast(0.05f))) }, "${light.name} brightness", Modifier.weight(1f), track = Ink.Card, edge = Ink.Outline, showValue = on)
                StepButton("+", "Brighten ${light.name}", { graph.act(light.id, Command.SetLevel((level + 0.1f).coerceAtMost(1f))) }, container = Ink.Card)
            }
        }
        val range = light.colorTempRangeK ?: (2700..6000)
        if (light.can(Capability.COLOR_TEMP) && online) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for ((label, kelvin) in listOf("Warm" to 2700, "Neutral" to 4000, "Cool" to 5000, "Daylight" to 6000)) {
                    val k = kelvin.coerceIn(range.first, range.last)
                    val selected = light.state.colorTempK?.let { kotlin.math.abs(it - k) < 300 } == true
                    ChoiceChip(label, selected, { graph.act(light.id, Command.SetColorTemp(k)) }, Modifier.weight(1f))
                }
            }
        }
    }
}


@Composable
private fun TvNotPaired(onPair: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().height(88.dp).clip(RoundedCornerShape(Dim.CardRadius)).background(Ink.Card).cardEdge().padding(horizontal = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text("TV", style = MaterialTheme.typography.headlineSmall)
            Text("Not paired yet", style = MaterialTheme.typography.titleSmall, color = Ink.TextSecondary)
        }
        OutlinedButton(onClick = onPair, modifier = Modifier.height(Dim.Touch)) { Text("Pair TV") }
    }
}

/**
 * Shown while the TV is on (or its state is not known yet): what is playing, a dominant Play/pause,
 * volume, and "More" for Mute, the full remote and switching off. Every button says what it does.
 */
@Composable
private fun TvStrip(tv: Device, status: DriverStatus, graph: AppGraph, onRemote: () -> Unit) {
    fun key(k: TvKey) = graph.act(tv.id, Command.PressKey(k))
    val connected = status == DriverStatus.CONNECTED
    val isOn = tv.state.on == true
    val ready = connected && isOn
    var more by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().height(96.dp).clip(RoundedCornerShape(Dim.CardRadius)).background(Ink.Card).cardEdge().padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        val what = when {
            status == DriverStatus.CONNECTING -> "Connecting…"
            !connected -> "Not answering"
            !isOn -> if (tv.state.on == null) "Checking…" else "Off"
            else -> tv.state.currentApp ?: "On"
        }
        Text(
            "${tv.name} · $what",
            style = MaterialTheme.typography.titleLarge,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(start = 8.dp).semantics { stateDescription = what },
        )
        // Play/pause is what is reached for most while watching: larger and filled.
        Column(
            Modifier
                .width(148.dp)
                .height(72.dp)
                .clip(RoundedCornerShape(Dim.ControlRadius))
                .background(if (ready) Ink.Text else Ink.Raised)
                .clickable(enabled = ready, role = Role.Button, onClickLabel = "Play or pause") { key(TvKey.PLAY_PAUSE) },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            val ink = if (ready) Ink.Background else Ink.TextSecondary
            Icon(Icons.Default.PlayArrow, contentDescription = null, tint = ink, modifier = Modifier.size(36.dp))
            Text("Play/pause", style = MaterialTheme.typography.labelLarge, color = ink, maxLines = 1)
        }
        LabeledButton(Icons.AutoMirrored.Filled.VolumeDown, "Vol −", { key(TvKey.VOLUME_DOWN) }, enabled = ready)
        LabeledButton(Icons.AutoMirrored.Filled.VolumeUp, "Vol +", { key(TvKey.VOLUME_UP) }, enabled = ready)
        Box {
            LabeledButton(Icons.Default.MoreHoriz, "More", { more = true }, enabled = connected)
            DropdownMenu(expanded = more, onDismissRequest = { more = false }) {
                for ((icon, label, action) in listOf(
                    Triple(Icons.AutoMirrored.Filled.VolumeOff, "Mute", { key(TvKey.MUTE) }),
                    Triple(Icons.Default.SettingsRemote, "Remote", onRemote),
                    Triple(Icons.Default.PowerSettingsNew, "Turn TV off", { graph.act(tv.id, Command.SetPower(false)) }),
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
}
