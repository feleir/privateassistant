package dev.privateassistant.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.automirrored.filled.VolumeDown
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.SettingsRemote
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material3.Button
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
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

    val summary: String
        get() = when {
            allSilent -> "No signal"
            !anyOn -> "Off"
            lights.size == 1 -> "On"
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

/**
 * The always-on screen. Nothing here scrolls in a typical home: the left pane is
 * for reading (time, weather, timers, warnings), the right for acting (scenes,
 * rooms, TV). Individual lights and the full remote are one tap away.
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
    val health = rememberHealth(graph)

    val rooms = remember(devices) { roomsOf(devices) }
    val scenes = devices.filter { it.kind == DeviceKind.SCENE }
    val tv = devices.firstOrNull { it.kind == DeviceKind.TV }
    var openRoom by remember { mutableStateOf<String?>(null) }
    var remoteOpen by remember { mutableStateOf(false) }
    var agendaOpen by remember { mutableStateOf(false) }
    var undo by remember { mutableStateOf<AppGraph.LightsSnapshot?>(null) }
    LaunchedEffect(undo) {
        if (undo != null) {
            delay(20_000)
            undo = null
        }
    }

    Box(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(Dim.Pad)) {
            Column(Modifier.width(352.dp).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(Dim.Gap)) {
                ClockBlock(weather)
                for (timer in timers) TimerCard(timer) { graph.timers.cancel(timer.id) }
                // Shopping list, next alarms and reminders, missed things; nothing at all when there are none.
                TimeAndListsPane(graph, Modifier.weight(100f, fill = false)) { agendaOpen = true }
                Spacer(Modifier.weight(1f))
                for (item in health.filter { it.isProblem }) Warning(item) { onOpenSettings(item.section) }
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
                    SceneRow(scenes, activeScene, lightsOn = rooms.any { it.anyOn }, undoAvailable = undo != null, onScene = { graph.act(it.id, Command.Activate) }) {
                        val snapshot = undo
                        if (snapshot != null) {
                            graph.restore(snapshot)
                            undo = null
                        } else {
                            undo = graph.allOff()
                        }
                    }
                    RoomGrid(rooms, graph, Modifier.weight(1f), linkDown = lightsStatus != DriverStatus.CONNECTED && rooms.all { it.allSilent }) { openRoom = it.name }
                }
                if (tv == null || tvStatus == DriverStatus.NOT_CONFIGURED) {
                    TvNotPaired { onOpenSettings(SettingsSection.TV) }
                } else {
                    TvBar(tv, tvStatus == DriverStatus.CONNECTED, graph) { remoteOpen = true }
                }
            }
        }

        rooms.firstOrNull { it.name == openRoom }?.let { room -> RoomPanel(room, graph) { openRoom = null } }
        if (remoteOpen && tv != null) RemotePanel(tv, graph) { remoteOpen = false }
        if (agendaOpen) AgendaPanel(graph) { agendaOpen = false }
    }
}

@Composable
private fun ClockBlock(weather: WeatherReport?) {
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
            Spacer(Modifier.height(Dim.Gap))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Dim.Gap)) {
                Text("${weather.now.temperature.roundToInt()}°", style = MaterialTheme.typography.displayMedium)
                Column {
                    Text(WeatherProvider.describe(weather.now.code).replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.titleMedium)
                    weather.days.firstOrNull()?.let { d ->
                        val rain = d.rainChance?.takeIf { it >= 20 }?.let { " · $it% rain" } ?: ""
                        Text("${d.min.roundToInt()}° to ${d.max.roundToInt()}°$rain", style = MaterialTheme.typography.bodyMedium, color = Ink.TextSecondary)
                    }
                }
            }
            // The next few days, so the pane answers "do I need a coat tomorrow?" without asking.
            val later = weather.days.drop(1).take(3)
            if (later.isNotEmpty()) {
                Spacer(Modifier.height(Dim.Gap))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    for (day in later) {
                        Column(Modifier.weight(1f).clip(RoundedCornerShape(Dim.ControlRadius)).background(Ink.Card).cardEdge(Dim.ControlRadius).padding(12.dp)) {
                            Text(day.date.dayOfWeek.getDisplayName(java.time.format.TextStyle.SHORT, Locale.ENGLISH), style = MaterialTheme.typography.titleSmall)
                            Text("${day.max.roundToInt()}° / ${day.min.roundToInt()}°", style = MaterialTheme.typography.titleMedium)
                            Text(WeatherProvider.describe(day.code).replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.bodySmall, color = Ink.TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}

/** A running timer is read from the hob, so it is the largest thing after the clock. */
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
            Text(
                if (left >= 3600) "%d:%02d:%02d".format(left / 3600, left % 3600 / 60, left % 60) else "%d:%02d".format(left / 60, left % 60),
                style = MaterialTheme.typography.displayMedium,
                color = Ink.Timer,
            )
        }
        OutlinedButton(onClick = onStop, modifier = Modifier.height(Dim.Touch)) { Text("Stop") }
    }
}

@Composable
private fun Warning(item: HealthItem, onFix: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(Dim.ControlRadius)).background(Ink.Card).cardEdge(Dim.ControlRadius).clickable(onClickLabel = "Fix", onClick = onFix).padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(Icons.Default.Warning, contentDescription = null, tint = Ink.Alert, modifier = Modifier.size(28.dp))
        Text(item.detail, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
        Text(item.action, style = MaterialTheme.typography.labelLarge, color = Ink.Alert)
    }
}

@Composable
private fun SetupPrompt(title: String, detail: String, action: String, onClick: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(Icons.Outlined.Lightbulb, contentDescription = null, tint = Ink.TextSecondary, modifier = Modifier.size(56.dp))
        Text(title, style = MaterialTheme.typography.headlineMedium)
        Text(detail, style = MaterialTheme.typography.bodyLarge, color = Ink.TextSecondary)
        Button(onClick = onClick, modifier = Modifier.height(Dim.Touch)) { Text(action) }
    }
}

@Composable
private fun SceneRow(scenes: List<Device>, active: String?, lightsOn: Boolean, undoAvailable: Boolean, onScene: (Device) -> Unit, onAllOff: () -> Unit) {
    Row(Modifier.fillMaxWidth().height(64.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            for (scene in scenes) {
                ChoiceChip(scene.name, scene.id == active, { onScene(scene) }, icon = SceneIcons.forScene(scene.name), height = 64.dp)
            }
        }
        val enabled = lightsOn || undoAvailable
        Row(
            Modifier
                .height(64.dp)
                .clip(RoundedCornerShape(Dim.ControlRadius))
                .background(Ink.Card)
                .border(1.dp, if (enabled) Ink.Outline else Ink.Hairline, RoundedCornerShape(Dim.ControlRadius))
                .clickable(enabled = enabled, role = Role.Button, onClick = onAllOff)
                .padding(horizontal = 24.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val ink = if (enabled) Ink.Text else Ink.TextSecondary
            Icon(if (undoAvailable) Icons.AutoMirrored.Filled.Undo else Icons.Default.PowerSettingsNew, contentDescription = null, modifier = Modifier.size(24.dp), tint = ink)
            Text(if (undoAvailable) "Turn lights back on" else "All lights off", style = MaterialTheme.typography.titleMedium, color = ink)
        }
    }
}

@Composable
private fun RoomGrid(rooms: List<Room>, graph: AppGraph, modifier: Modifier, linkDown: Boolean, onOpen: (Room) -> Unit) {
    val columns = if (rooms.size <= 4) 2 else 3
    val rows = rooms.chunked(columns)
    // Up to six rooms fit without scrolling; a larger home scrolls this area only.
    val scroll = if (rows.size > 2) Modifier.verticalScroll(rememberScrollState()) else Modifier
    Column(modifier.fillMaxWidth().then(scroll), verticalArrangement = Arrangement.spacedBy(Dim.Gap)) {
        for (row in rows) {
            Row(
                (if (rows.size > 2) Modifier.height(232.dp) else Modifier.weight(1f)).fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(Dim.Gap),
            ) {
                for (room in row) RoomCard(room, graph, Modifier.weight(1f).fillMaxHeight(), linkDown) { onOpen(room) }
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

/**
 * The whole card is the switch, and says so. On is a solid amber card with dark
 * text, off is a dark card with an outline, no signal is a dark card with a red
 * outline and the words "No signal": three states that differ in fill, shape
 * and wording, never in hue alone.
 */
@Composable
private fun RoomCard(room: Room, graph: AppGraph, modifier: Modifier, linkDown: Boolean, onOpen: () -> Unit) {
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    // When the tablet itself has lost the lights, every room is unreachable for one shared reason.
    // That is one warning (in the left pane), not a red card per room.
    val silent = room.allSilent && !linkDown
    val on = room.anyOn && !silent && !linkDown
    val container = if (on) Ink.LightOn else Ink.Card
    val content = if (on) Ink.OnLight else if (linkDown) Ink.TextSecondary else Ink.Text
    // Controls on amber are solid dark with amber marks (9:1), not a faint tint of the card.
    val control = if (on) Ink.OnLight else Ink.Raised
    val onControl = if (on) Ink.LightOn else Ink.Text
    val shape = RoundedCornerShape(Dim.CardRadius)
    Column(
        modifier
            .clip(shape)
            .background(container)
            .then(
                when {
                    silent -> Modifier.border(2.dp, Ink.Alert, shape)
                    linkDown -> Modifier.border(1.dp, Ink.Hairline, shape)
                    // On a light page an amber card needs an edge as crisp as the outline of an off card.
                    on -> if (Ink.palette.isLight) Modifier.border(3.dp, Ink.OnLight, shape) else Modifier
                    else -> Modifier.offOutline()
                },
            )
            .toggleable(value = on, enabled = !silent && !linkDown, role = Role.Switch) {
                graph.settings.update { s -> s.copy(roomTaps = s.roomTaps + 1) }
                room.send(graph, Command.SetPower(it))
            }
            .semantics { stateDescription = if (linkDown) "Not connected" else room.summary }
            .padding(20.dp),
    ) {
        Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            // The room's own picture identifies it from across the kitchen; the bulb beside the status carries on/off.
            Icon(RoomIcons.forRoom(room.name, settings.home.roomIcons).image, contentDescription = null, tint = content, modifier = Modifier.size(56.dp))
            Column(Modifier.weight(1f)) {
                Text(room.name, style = MaterialTheme.typography.headlineLarge, color = content, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(
                        when {
                            silent -> Icons.Default.Warning
                            on -> Icons.Filled.Lightbulb
                            else -> Icons.Outlined.Lightbulb
                        },
                        contentDescription = null,
                        tint = if (silent) Ink.Alert else content,
                        modifier = Modifier.size(32.dp),
                    )
                    Text(
                        if (linkDown) "Not connected" else room.summary,
                        style = MaterialTheme.typography.headlineSmall,
                        color = if (silent) Ink.Alert else content,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                // The hint has its own line so it never shortens the status, and it retires once the
                // gesture has been used a few times.
                if (settings.roomTaps < 8 && !silent && !linkDown) {
                    Text("Tap the card to turn ${if (on) "off" else "on"}", style = MaterialTheme.typography.bodySmall, color = content)
                }
                if (!silent && !linkDown && room.silentCount > 0) {
                    val names = room.lights.filter { !it.state.online }.joinToString { it.name }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        // On an amber card the warning takes the card's dark ink; red on amber is nearly invisible.
                        Icon(Icons.Default.Warning, contentDescription = null, tint = if (on) content else Ink.Alert, modifier = Modifier.size(18.dp))
                        Text("No signal: $names", style = MaterialTheme.typography.bodySmall, color = content, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        Spacer(Modifier.weight(1f))
        // The control row swallows taps, so a near miss on − or + never switches the room.
        Row(
            Modifier.fillMaxWidth().pointerInput(Unit) { detectTapGestures { } },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (silent || linkDown) {
                Text(if (linkDown) "" else "Can't reach these lights", style = MaterialTheme.typography.titleSmall, color = Ink.TextSecondary, modifier = Modifier.weight(1f))
            } else if (room.canDim) {
                StepButton("−", "Dim ${room.name}", { room.send(graph, Command.SetLevel((room.level - 0.1f).coerceAtLeast(0.05f))) }, enabled = on, container = control, content = onControl)
                LevelBar(
                    value = if (on) room.level else 0f,
                    onCommit = { room.send(graph, Command.SetLevel(it.coerceAtLeast(0.05f))) },
                    label = "${room.name} brightness",
                    modifier = Modifier.weight(1f),
                    fill = androidx.compose.ui.graphics.SolidColor(if (on) Ink.OnLight else Ink.Outline),
                    track = if (on) Ink.OnLight.copy(alpha = 0.25f) else Ink.Raised,
                    // On an off room the fill is the outline grey, which needs the page colour on it to be readable.
                    textOnFill = if (on) onControl else Ink.Background,
                    textOnTrack = content,
                    edge = if (on) Ink.OnLight else null,
                    valueText = { if (it <= 0f) "Off" else "${(it * 100).roundToInt()}%" },
                )
                StepButton("+", "Brighten ${room.name}", { room.send(graph, Command.SetLevel((room.level + 0.1f).coerceAtMost(1f))) }, container = control, content = onControl)
            } else {
                Spacer(Modifier.weight(1f))
            }
            Box(
                Modifier
                    .width(100.dp)
                    .height(Dim.Touch)
                    .clip(RoundedCornerShape(Dim.ControlRadius))
                    .background(control)
                    .clickable(role = Role.Button, onClickLabel = "Show the lights in ${room.name}", onClick = onOpen),
                contentAlignment = Alignment.Center,
            ) { Text(if (room.lights.size == 1) "1 light" else "${room.lights.size} lights", style = MaterialTheme.typography.labelLarge, color = onControl) }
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
                LevelBar(level, { graph.act(light.id, Command.SetLevel(it.coerceAtLeast(0.05f))) }, "${light.name} brightness", Modifier.weight(1f), track = Ink.Card, edge = Ink.Outline, valueText = { if (it <= 0f) "Off" else "${(it * 100).roundToInt()}%" })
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
        Modifier.fillMaxWidth().height(104.dp).clip(RoundedCornerShape(Dim.CardRadius)).background(Ink.Card).cardEdge().padding(horizontal = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text("TV", style = MaterialTheme.typography.headlineSmall)
            Text("Not paired yet", style = MaterialTheme.typography.titleSmall, color = Ink.TextSecondary)
        }
        OutlinedButton(onClick = onPair, modifier = Modifier.height(Dim.Touch)) { Text("Pair TV") }
    }
}

/** The controls used while watching — pause and volume — are always on screen; everything else is in the remote. */
@Composable
private fun TvBar(tv: Device, connected: Boolean, graph: AppGraph, onRemote: () -> Unit) {
    fun key(k: TvKey) = graph.act(tv.id, Command.PressKey(k))
    val isOn = tv.state.on == true
    // Switching the TV off takes two taps: the first one asks. No long-press, which some hands cannot do.
    var confirmOff by remember { mutableStateOf(false) }
    LaunchedEffect(confirmOff) {
        if (confirmOff) {
            delay(4000)
            confirmOff = false
        }
    }
    Row(
        Modifier.fillMaxWidth().height(104.dp).clip(RoundedCornerShape(Dim.CardRadius)).background(Ink.Card).cardEdge().padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(tv.name, style = MaterialTheme.typography.headlineSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                when {
                    !connected -> "Not answering"
                    confirmOff -> "Tap again to switch the TV off"
                    !isOn -> "Off"
                    tv.state.currentApp != null -> "On · ${tv.state.currentApp}"
                    else -> "On"
                },
                style = MaterialTheme.typography.titleSmall,
                color = if (!connected || confirmOff) Ink.Alert else Ink.TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        LabeledButton(Icons.Default.PlayArrow, "Play/pause", { key(TvKey.PLAY_PAUSE) }, enabled = connected && isOn)
        LabeledButton(Icons.AutoMirrored.Filled.VolumeDown, "Quieter", { key(TvKey.VOLUME_DOWN) }, enabled = connected && isOn)
        LabeledButton(Icons.AutoMirrored.Filled.VolumeUp, "Louder", { key(TvKey.VOLUME_UP) }, enabled = connected && isOn)
        LabeledButton(Icons.AutoMirrored.Filled.VolumeOff, "Mute", { key(TvKey.MUTE) }, enabled = connected && isOn)
        LabeledButton(Icons.Default.SettingsRemote, "Remote", onRemote, enabled = connected)
        LabeledButton(
            Icons.Default.PowerSettingsNew,
            if (!isOn) "Turn on" else if (confirmOff) "Tap again" else "Off",
            {
                when {
                    !isOn -> graph.act(tv.id, Command.SetPower(true))
                    confirmOff -> {
                        confirmOff = false
                        graph.act(tv.id, Command.SetPower(false))
                    }
                    else -> confirmOff = true
                }
            },
            tint = if (confirmOff) Ink.Alert else Ink.Text,
            enabled = connected,
        )
    }
}
