package dev.privateassistant.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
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
            lights.size == 1 -> "On · ${(level * 100).roundToInt()}%"
            else -> "${lit.size} of ${lights.size} on · ${(level * 100).roundToInt()}%"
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
    val health = rememberHealth(graph)

    val rooms = remember(devices) { roomsOf(devices) }
    val scenes = devices.filter { it.kind == DeviceKind.SCENE }
    val tv = devices.firstOrNull { it.kind == DeviceKind.TV }
    var openRoom by remember { mutableStateOf<String?>(null) }
    var remoteOpen by remember { mutableStateOf(false) }
    var undo by remember { mutableStateOf<AppGraph.LightsSnapshot?>(null) }
    LaunchedEffect(undo) {
        if (undo != null) {
            delay(8000)
            undo = null
        }
    }

    Box(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(Dim.Pad)) {
            Column(Modifier.width(352.dp).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(Dim.Gap)) {
                ClockBlock(weather)
                for (timer in timers) TimerCard(timer) { graph.timers.cancel(timer.id) }
                Spacer(Modifier.weight(1f))
                for (item in health.filter { !it.ok && !it.notSetUp }) Warning(item) { onOpenSettings(item.section) }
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
                    RoomGrid(rooms, graph, Modifier.weight(1f)) { openRoom = it.name }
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
        Modifier.fillMaxWidth().clip(RoundedCornerShape(Dim.CardRadius)).background(Ink.Card).padding(start = 20.dp, end = 12.dp, top = 12.dp, bottom = 12.dp),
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
        Modifier.fillMaxWidth().clip(RoundedCornerShape(Dim.ControlRadius)).background(Ink.Card).clickable(onClickLabel = "Fix", onClick = onFix).padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(Icons.Default.Warning, contentDescription = null, tint = Ink.Alert, modifier = Modifier.size(28.dp))
        Text(item.detail, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
        Text("Fix", style = MaterialTheme.typography.labelLarge, color = Ink.Alert)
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
                val selected = scene.id == active
                Row(
                    Modifier
                        .height(64.dp)
                        .clip(RoundedCornerShape(Dim.ControlRadius))
                        .background(if (selected) Ink.Raised else Ink.Card)
                        .then(if (selected) Modifier.offOutline(Dim.ControlRadius) else Modifier)
                        .clickable(role = Role.Button, onClickLabel = "Start scene") { onScene(scene) }
                        .semantics { if (selected) stateDescription = "Active" }
                        .padding(horizontal = 24.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    // A tick as well as an outline: the active scene is not marked by colour alone.
                    if (selected) Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(22.dp))
                    Text(scene.name, style = MaterialTheme.typography.titleMedium, maxLines = 1)
                }
            }
        }
        Row(
            Modifier
                .height(64.dp)
                .clip(RoundedCornerShape(Dim.ControlRadius))
                .background(Ink.Card)
                .offOutline(Dim.ControlRadius)
                .clickable(enabled = lightsOn || undoAvailable, role = Role.Button, onClick = onAllOff)
                .padding(horizontal = 24.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(Icons.Default.PowerSettingsNew, contentDescription = null, modifier = Modifier.size(24.dp), tint = if (lightsOn || undoAvailable) Ink.Text else Ink.TextSecondary)
            Text(if (undoAvailable) "Undo all off" else "All off", style = MaterialTheme.typography.titleMedium, color = if (lightsOn || undoAvailable) Ink.Text else Ink.TextSecondary)
        }
    }
}

@Composable
private fun RoomGrid(rooms: List<Room>, graph: AppGraph, modifier: Modifier, onOpen: (Room) -> Unit) {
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
                for (room in row) RoomCard(room, graph, Modifier.weight(1f).fillMaxHeight()) { onOpen(room) }
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

/**
 * The whole card is the switch. On is a solid amber card with dark text, off is
 * a dark card with an outline, no signal says so in words with a warning icon:
 * three states that differ in fill, shape and wording, never in hue alone.
 */
@Composable
private fun RoomCard(room: Room, graph: AppGraph, modifier: Modifier, onOpen: () -> Unit) {
    val on = room.anyOn
    val container = if (on) Ink.LightOn else Ink.Card
    val content = if (on) Ink.OnLight else Ink.Text
    val control = if (on) Ink.OnLight.copy(alpha = 0.14f) else Ink.Raised
    Column(
        modifier
            .clip(RoundedCornerShape(Dim.CardRadius))
            .background(container)
            .then(if (on) Modifier else Modifier.offOutline())
            .toggleable(value = on, enabled = !room.allSilent, role = Role.Switch) { room.send(graph, Command.SetPower(it)) }
            .semantics { stateDescription = room.summary }
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(
                when {
                    room.allSilent -> Icons.Default.Warning
                    on -> Icons.Filled.Lightbulb
                    else -> Icons.Outlined.Lightbulb
                },
                contentDescription = null,
                tint = if (room.allSilent) Ink.Alert else content,
                modifier = Modifier.size(32.dp),
            )
            Column(Modifier.weight(1f)) {
                Text(room.name, style = MaterialTheme.typography.headlineSmall, color = content, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(room.summary, style = MaterialTheme.typography.titleSmall, color = content)
                if (!room.allSilent && room.silentCount > 0) {
                    Text("${room.silentCount} with no signal", style = MaterialTheme.typography.bodySmall, color = content)
                }
            }
        }
        Spacer(Modifier.weight(1f))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (room.canDim) {
                StepButton("−", "Dim ${room.name}", { room.send(graph, Command.SetLevel((room.level - 0.1f).coerceAtLeast(0.05f))) }, enabled = on, container = control, content = content)
                LevelBar(
                    value = if (on) room.level else 0f,
                    onCommit = { room.send(graph, Command.SetLevel(it.coerceAtLeast(0.05f))) },
                    label = "${room.name} brightness",
                    modifier = Modifier.weight(1f),
                    enabled = !room.allSilent,
                    fill = androidx.compose.ui.graphics.SolidColor(if (on) Ink.OnLight.copy(alpha = 0.35f) else Ink.Outline),
                    track = control,
                    textOnFill = content,
                    valueText = { if (it <= 0f) "Off" else "${(it * 100).roundToInt()}%" },
                )
                StepButton("+", "Brighten ${room.name}", { room.send(graph, Command.SetLevel((room.level + 0.1f).coerceAtMost(1f))) }, enabled = !room.allSilent, container = control, content = content)
            } else {
                Spacer(Modifier.weight(1f))
            }
            Box(
                Modifier
                    .height(Dim.Touch)
                    .clip(RoundedCornerShape(Dim.ControlRadius))
                    .background(control)
                    .clickable(role = Role.Button, onClickLabel = "Show the lights in ${room.name}", onClick = onOpen)
                    .padding(horizontal = 16.dp),
                contentAlignment = Alignment.Center,
            ) { Text(if (room.lights.size == 1) "More" else "${room.lights.size} lights", style = MaterialTheme.typography.labelLarge, color = content) }
        }
    }
}

/** Every light in a room, each with its own switch, brightness and (where the fitting supports it) white tone. */
@Composable
private fun RoomPanel(room: Room, graph: AppGraph, onClose: () -> Unit) {
    SidePanel(room.name, onClose) {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Dim.Gap)) {
            for (light in room.lights) LightRow(light, graph)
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
            Icon(
                if (!online) Icons.Default.Warning else if (on) Icons.Filled.Lightbulb else Icons.Outlined.Lightbulb,
                contentDescription = null,
                tint = if (!online) Ink.Alert else if (on) Ink.LightOn else Ink.TextSecondary,
                modifier = Modifier.size(28.dp),
            )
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
                LevelBar(level, { graph.act(light.id, Command.SetLevel(it.coerceAtLeast(0.05f))) }, "${light.name} brightness", Modifier.weight(1f), track = Ink.Card, valueText = { if (it <= 0f) "Off" else "${(it * 100).roundToInt()}%" })
                StepButton("+", "Brighten ${light.name}", { graph.act(light.id, Command.SetLevel((level + 0.1f).coerceAtMost(1f))) }, container = Ink.Card)
            }
        }
        val range = light.colorTempRangeK ?: (2700..6000)
        if (light.can(Capability.COLOR_TEMP) && online) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for ((label, kelvin) in listOf("Warm" to 2700, "Neutral" to 4000, "Cool" to 5000, "Daylight" to 6000)) {
                    val k = kelvin.coerceIn(range.first, range.last)
                    val selected = light.state.colorTempK?.let { kotlin.math.abs(it - k) < 300 } == true
                    Row(
                        Modifier
                            .weight(1f)
                            .height(Dim.Touch)
                            .clip(RoundedCornerShape(Dim.ControlRadius))
                            .background(Ink.Card)
                            .then(if (selected) Modifier.offOutline(Dim.ControlRadius) else Modifier)
                            .clickable(role = Role.Button, onClickLabel = "Set ${light.name} to $label white") { graph.act(light.id, Command.SetColorTemp(k)) },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        if (selected) Icon(Icons.Default.Check, contentDescription = "Selected", modifier = Modifier.size(20.dp).padding(end = 4.dp))
                        Text(label, style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
    }
}

@Composable
private fun TvNotPaired(onPair: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().height(104.dp).clip(RoundedCornerShape(Dim.CardRadius)).background(Ink.Card).padding(horizontal = 20.dp),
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
        Modifier.fillMaxWidth().height(104.dp).clip(RoundedCornerShape(Dim.CardRadius)).background(Ink.Card).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(tv.name, style = MaterialTheme.typography.headlineSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                when {
                    !connected -> "Not answering"
                    confirmOff -> "Tap Off again to switch off"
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
            if (!isOn) "Turn on" else if (confirmOff) "Confirm" else "Off",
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
            tint = Ink.Alert,
            enabled = connected,
        )
    }
}
