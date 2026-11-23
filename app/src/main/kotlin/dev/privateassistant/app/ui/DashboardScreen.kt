package dev.privateassistant.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.filled.VolumeDown
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.FastRewind
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.privateassistant.app.AppGraph
import dev.privateassistant.app.voice.VoicePhase
import dev.privateassistant.app.voice.VoiceUiState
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

@Composable
fun DashboardScreen(graph: AppGraph, onOpenSettings: () -> Unit = {}) {
    val devices by graph.home.devices.collectAsStateWithLifecycle()
    val voice by graph.voice.state.collectAsStateWithLifecycle()
    val weather by graph.weather.collectAsStateWithLifecycle()
    val timers by graph.timers.timers.collectAsStateWithLifecycle()
    // Read through the home so whichever driver is registered is the one shown.
    val casambiStatus by (graph.home.driver("casambi") ?: graph.casambi).status.collectAsStateWithLifecycle()
    val tvStatus by (graph.home.driver("androidtv") ?: graph.tv).status.collectAsStateWithLifecycle()
    val foundNetworks by graph.casambi.found.collectAsStateWithLifecycle()

    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Column(
            Modifier.weight(0.38f).fillMaxHeight().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            ClockPanel(weather)
            AssistantPanel(
                voice,
                onMic = { if (voice.phase == VoicePhase.IDLE || voice.phase == VoicePhase.OFF) graph.voice.listenNow() else graph.voice.cancel() },
                onText = { graph.voice.submitText(it) },
            )
            for (timer in timers) TimerRow(timer) { graph.timers.cancel(timer.id) }
        }

        LazyColumn(
            Modifier.weight(0.62f).fillMaxHeight(),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            contentPadding = PaddingValues(bottom = 24.dp),
        ) {
            val scenes = devices.filter { it.kind == DeviceKind.SCENE }
            val groups = devices.filter { it.kind == DeviceKind.LIGHT_GROUP }
            val lights = devices.filter { it.kind == DeviceKind.LIGHT }
            val tv = devices.firstOrNull { it.kind == DeviceKind.TV }

            if (scenes.isNotEmpty()) item(key = "scenes") {
                Section("Scenes") { SceneChips(scenes) { graph.act(it.id, Command.Activate) } }
            }
            if (groups.isNotEmpty()) item(key = "groups") {
                Section("Groups") { LightGrid(groups, graph) }
            }
            for ((room, inRoom) in lights.groupBy { it.room ?: "Lights" }) {
                item(key = "room-$room") { Section(room) { LightGrid(inRoom, graph) } }
            }
            if (lights.isEmpty() && groups.isEmpty()) item(key = "nolights") {
                Section("Lights") {
                    Hint(
                        when (casambiStatus) {
                            DriverStatus.NOT_CONFIGURED -> when {
                                foundNetworks.size == 1 -> "Found “${foundNetworks.first().name}” nearby."
                                foundNetworks.isNotEmpty() -> "Found ${foundNetworks.size} Casambi networks nearby."
                                else -> "Looking for Casambi lights nearby…"
                            }
                            DriverStatus.CONNECTING -> "Connecting to the lights…"
                            DriverStatus.ERROR, DriverStatus.DISCONNECTED -> "Can't reach the lights. Retrying…"
                            DriverStatus.CONNECTED -> "No lights found in this network."
                        },
                    )
                    if (casambiStatus == DriverStatus.NOT_CONFIGURED) {
                        androidx.compose.material3.Button(onClick = onOpenSettings) { Text(if (foundNetworks.isEmpty()) "Set up lights" else "Add it") }
                    }
                }
            }
            item(key = "tv") {
                Section("TV") {
                    if (tv == null || tvStatus == DriverStatus.NOT_CONFIGURED) Hint("Pair your TV box in Settings.")
                    else TvPanel(tv, tvStatus, graph)
                }
            }
        }
    }
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        content()
    }
}

@Composable
private fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun ClockPanel(weather: WeatherReport?) {
    val now by produceState(LocalDateTime.now()) {
        while (true) {
            value = LocalDateTime.now()
            delay(1000L * (60 - value.second).coerceAtLeast(1))
        }
    }
    Column {
        Text(
            now.format(DateTimeFormatter.ofPattern("HH:mm")),
            fontSize = 96.sp,
            fontWeight = FontWeight.Light,
            lineHeight = 100.sp,
        )
        Text(
            now.format(DateTimeFormatter.ofPattern("EEEE d MMMM", Locale.ENGLISH)),
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (weather != null) {
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("${weather.now.temperature.roundToInt()}°", fontSize = 44.sp, fontWeight = FontWeight.Light)
                Column {
                    Text(WeatherProvider.describe(weather.now.code).replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.titleMedium)
                    weather.days.firstOrNull()?.let { d ->
                        val rain = d.rainChance?.takeIf { it >= 20 }?.let { " · $it% rain" } ?: ""
                        Text(
                            "${d.min.roundToInt()}° – ${d.max.roundToInt()}°$rain",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AssistantPanel(voice: VoiceUiState, onMic: () -> Unit, onText: (String) -> Unit) {
    var typed by remember { mutableStateOf("") }
    fun send() {
        if (typed.isNotBlank()) onText(typed)
        typed = ""
    }
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer), shape = RoundedCornerShape(24.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                val active = voice.phase == VoicePhase.LISTENING
                FilledIconButton(
                    onClick = onMic,
                    modifier = Modifier.size(64.dp),
                    colors = IconButtonDefaults.filledIconButtonColors(
                        containerColor = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHighest,
                        contentColor = if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                    ),
                ) {
                    val busy = voice.phase == VoicePhase.THINKING || voice.phase == VoicePhase.SPEAKING
                    Icon(if (busy) Icons.Default.Stop else Icons.Default.Mic, contentDescription = if (busy) "Stop" else "Talk", modifier = Modifier.size(32.dp))
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        when (voice.phase) {
                            VoicePhase.LISTENING -> "Listening…"
                            VoicePhase.THINKING -> "Thinking…"
                            VoicePhase.SPEAKING -> "Speaking"
                            VoicePhase.IDLE -> if (voice.micActive) "Say the wake phrase, or tap" else "Tap to talk"
                            VoicePhase.OFF -> voice.problem ?: "Voice is off. Type below."
                        },
                        style = MaterialTheme.typography.titleMedium,
                    )
                    if (voice.heard.isNotEmpty()) {
                        Text("“${voice.heard}”", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            if (voice.reply.isNotEmpty()) Text(voice.reply, style = MaterialTheme.typography.bodyLarge)
            OutlinedTextField(
                value = typed,
                onValueChange = { typed = it },
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text("Type a request") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { send() }),
                trailingIcon = { IconButton(onClick = { send() }) { Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send") } },
                shape = RoundedCornerShape(16.dp),
            )
        }
    }
}

@Composable
private fun TimerRow(timer: CountdownTimer, onCancel: () -> Unit) {
    val left by produceState(0L, timer.id) {
        while (true) {
            value = ((timer.endsAtMillis - System.currentTimeMillis()) / 1000).coerceAtLeast(0)
            delay(500)
        }
    }
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer), shape = RoundedCornerShape(20.dp)) {
        Row(Modifier.padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                (timer.label?.replaceFirstChar { it.uppercase() }?.plus("  ") ?: "") + "%d:%02d".format(left / 60, left % 60),
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = onCancel) { Icon(Icons.Default.Close, contentDescription = "Cancel timer") }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SceneChips(scenes: List<Device>, onActivate: (Device) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (scene in scenes) {
            AssistChip(onClick = { onActivate(scene) }, label = { Text(scene.name, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(vertical = 10.dp)) })
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LightGrid(lights: List<Device>, graph: AppGraph) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        for (light in lights) LightTile(light, graph, Modifier.width(220.dp))
    }
}

@Composable
private fun LightTile(light: Device, graph: AppGraph, modifier: Modifier = Modifier) {
    // A group has no state of its own, so it is treated as "on" while any member is.
    val on = light.state.on == true
    val reachable = light.state.online
    val container = if (on) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh
    val content = if (on) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface
    var dragging by remember { mutableStateOf(false) }
    var dragValue by remember { mutableFloatStateOf(0f) }
    val level = if (dragging) dragValue else if (on) light.state.level ?: 1f else 0f

    Card(
        modifier = modifier.clip(RoundedCornerShape(20.dp)).clickable(enabled = reachable) { graph.act(light.id, Command.SetPower(!on)) },
        colors = CardDefaults.cardColors(containerColor = container, contentColor = content),
        shape = RoundedCornerShape(20.dp),
    ) {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(Icons.Default.Lightbulb, contentDescription = null, tint = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                Column(Modifier.weight(1f)) {
                    Text(light.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        when {
                            !reachable -> "Unreachable"
                            !on -> "Off"
                            light.can(Capability.DIM) -> "${(level * 100).roundToInt()}%"
                            else -> "On"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = content.copy(alpha = 0.7f),
                    )
                }
            }
            if (light.can(Capability.DIM)) {
                Slider(
                    value = level,
                    onValueChange = {
                        dragging = true
                        dragValue = it
                    },
                    onValueChangeFinished = {
                        graph.act(light.id, Command.SetLevel(dragValue))
                        dragging = false
                    },
                    enabled = reachable,
                )
            } else {
                Spacer(Modifier.height(8.dp))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TvPanel(tv: Device, status: DriverStatus, graph: AppGraph) {
    fun key(k: TvKey) = graph.act(tv.id, Command.PressKey(k))
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer), shape = RoundedCornerShape(24.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(tv.name, style = MaterialTheme.typography.titleLarge)
                    Text(
                        when {
                            status != DriverStatus.CONNECTED -> "Not reachable"
                            tv.state.on == false -> "Off"
                            tv.state.currentApp != null -> tv.state.currentApp!!
                            else -> "On"
                        },
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                RemoteButton(Icons.Default.PowerSettingsNew, "Power", tint = Color(0xFFE5705E)) { key(TvKey.POWER) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(24.dp), verticalAlignment = Alignment.CenterVertically) {
                // Direction pad
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    RemoteButton(Icons.Default.KeyboardArrowUp, "Up") { key(TvKey.UP) }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        RemoteButton(Icons.Default.KeyboardArrowLeft, "Left") { key(TvKey.LEFT) }
                        Box(
                            Modifier.size(64.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary).clickable { key(TvKey.OK) },
                            contentAlignment = Alignment.Center,
                        ) { Text("OK", color = MaterialTheme.colorScheme.onPrimary, fontWeight = FontWeight.Bold) }
                        RemoteButton(Icons.Default.KeyboardArrowRight, "Right") { key(TvKey.RIGHT) }
                    }
                    RemoteButton(Icons.Default.KeyboardArrowDown, "Down") { key(TvKey.DOWN) }
                }
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        RemoteButton(Icons.AutoMirrored.Filled.ArrowBack, "Back") { key(TvKey.BACK) }
                        RemoteButton(Icons.Default.Home, "Home") { key(TvKey.HOME) }
                        RemoteButton(Icons.AutoMirrored.Filled.VolumeOff, "Mute") { key(TvKey.MUTE) }
                        RemoteButton(Icons.AutoMirrored.Filled.VolumeDown, "Volume down") { key(TvKey.VOLUME_DOWN) }
                        RemoteButton(Icons.AutoMirrored.Filled.VolumeUp, "Volume up") { key(TvKey.VOLUME_UP) }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        RemoteButton(Icons.Default.SkipPrevious, "Previous") { key(TvKey.PREVIOUS) }
                        RemoteButton(Icons.Default.FastRewind, "Rewind") { key(TvKey.REWIND) }
                        RemoteButton(Icons.Default.PlayArrow, "Play or pause") { key(TvKey.PLAY_PAUSE) }
                        RemoteButton(Icons.Default.FastForward, "Fast forward") { key(TvKey.FAST_FORWARD) }
                        RemoteButton(Icons.Default.SkipNext, "Next") { key(TvKey.NEXT) }
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.widthIn(max = 420.dp)) {
                        for (app in listOf("Netflix", "YouTube", "Prime Video", "Disney+", "Spotify")) {
                            AssistChip(onClick = { graph.act(tv.id, Command.LaunchApp(app)) }, label = { Text(app) })
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RemoteButton(icon: ImageVector, description: String, tint: Color? = null, onClick: () -> Unit) {
    FilledTonalIconButton(
        onClick = onClick,
        modifier = Modifier.size(56.dp),
        colors = IconButtonDefaults.filledTonalIconButtonColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHighest),
    ) {
        Icon(icon, contentDescription = description, tint = tint ?: MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(28.dp))
    }
}
