package dev.privateassistant.app.ui

import android.Manifest
import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.privateassistant.app.AppGraph
import dev.privateassistant.app.assist.AssistantFacts
import dev.privateassistant.app.assist.assistantRoleRequests
import dev.privateassistant.app.assist.holdsAssistantRole
import dev.privateassistant.app.models.ModelCatalog
import dev.privateassistant.app.models.ModelState
import dev.privateassistant.app.voice.OnDeviceSpeech
import dev.privateassistant.app.voice.SpeechEngine
import dev.privateassistant.app.voice.shortLabel
import dev.privateassistant.app.voice.speechRoute
import dev.privateassistant.app.voice.voiceChoice
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.Slider
import dev.privateassistant.core.DeviceKind
import dev.privateassistant.core.DriverStatus
import dev.privateassistant.core.MeasurementSystem
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// The pieces of setup. Each is used twice: as a step of the first-run flow and as a page of Settings,
// so there is one place where a feature is explained, permitted and configured.

@Composable
fun Note(text: String) = Text(text, style = MaterialTheme.typography.bodyMedium, color = Ink.TextSecondary, modifier = Modifier.widthIn(max = Dim.Measure))

/** A problem in words, announced by TalkBack as it appears (WCAG 4.1.3), without moving focus. */
@Composable
fun Problem(text: String?) {
    if (!text.isNullOrBlank()) Text(text, style = MaterialTheme.typography.bodyMedium, color = Ink.Alert, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
}

/** A section's title inside a page: a heading to TalkBack, so it can jump from one to the next. */
@Composable
fun SubHeading(text: String) = Text(text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })

@Composable
fun BigButton(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    Button(onClick = onClick, enabled = enabled, modifier = Modifier.heightIn(min = Dim.Touch).focusRing(Dim.Touch / 2)) { Text(label) }
}

@Composable
fun QuietButton(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, enabled = enabled, modifier = Modifier.heightIn(min = Dim.Touch).focusRing(Dim.Touch / 2)) { Text(label) }
}

/** A labelled switch that is one focus stop for a screen reader and announces its state. */
@Composable
fun ToggleRow(label: String, checked: Boolean, detail: String? = null, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = Dim.Touch).toggleable(value = checked, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            if (detail != null) Note(detail)
        }
        Switch(checked = checked, onCheckedChange = null)
    }
}

/** Shown when Android will no longer display its own permission prompt. */
@Composable
private fun PermissionBlocked(what: String) {
    val context = LocalContext.current
    Problem("$what is blocked for this app. Allow it in the tablet's settings.")
    QuietButton("Open tablet settings") { context.openAppSettings() }
}

@Composable
fun LightsSetup(graph: AppGraph) {
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    val status by graph.casambi.status.collectAsStateWithLifecycle()
    val error by graph.casambi.error.collectAsStateWithLifecycle()
    val found by graph.casambi.found.collectAsStateWithLifecycle()
    val scanning by graph.casambi.scanning.collectAsStateWithLifecycle()
    val devices by graph.home.devices.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val bluetooth = rememberPermissionRequest(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT) { graph.casambi.start() }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var password by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var setupError by remember { mutableStateOf<String?>(null) }
    var bluetoothOn by remember { mutableStateOf(context.isBluetoothOn()) }
    LaunchedEffect(Unit) {
        while (true) {
            val now = context.isBluetoothOn()
            if (now && !bluetoothOn && bluetooth.granted) graph.casambi.start()
            bluetoothOn = now
            delay(1500)
        }
    }

    if (settings.casambiAddress != null) {
        val lights = devices.count { it.kind == DeviceKind.LIGHT }
        Text(settings.casambiName ?: "Casambi network", style = MaterialTheme.typography.titleLarge)
        Text(
            when (status) {
                DriverStatus.CONNECTED -> "Connected · $lights lights"
                DriverStatus.CONNECTING -> "Connecting…"
                else -> "Not connected. Trying again automatically."
            },
            style = MaterialTheme.typography.bodyLarge,
        )
        Problem(error)
        if (!bluetooth.granted) {
            Problem("Bluetooth permission was removed.")
            if (bluetooth.blocked) PermissionBlocked("Bluetooth") else BigButton("Allow Bluetooth", onClick = bluetooth.ask)
        } else if (!bluetoothOn) {
            Problem("Bluetooth is turned off on this tablet.")
            QuietButton("Open Bluetooth settings") { context.openBluetoothSettings() }
        }
        val silent = devices.filter { it.kind == DeviceKind.LIGHT && !it.state.online }
        if (status == DriverStatus.CONNECTED && silent.isNotEmpty()) {
            Text("No signal from:", style = MaterialTheme.typography.titleMedium)
            for (light in silent) Text("•  ${light.name}" + (light.room?.let { " ($it)" } ?: ""), style = MaterialTheme.typography.bodyLarge)
            Note("A light with no signal usually has its wall switch off or has lost power.")
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            QuietButton("Reconnect") { graph.casambi.reconnect() }
            PinConfirmButton(graph, "Remove this network", "Remove ${settings.casambiName ?: "this network"}? Its lights disappear from the tablet until you add it again.", "Remove") { graph.casambi.forget() }
        }
        return
    }

    Note("The tablet talks to your lights directly over Bluetooth. The internet is used once, to fetch the network's keys from Casambi.")
    if (!bluetooth.granted) {
        if (bluetooth.blocked) PermissionBlocked("Bluetooth") else BigButton("Allow Bluetooth to find lights", onClick = bluetooth.ask)
        return
    }
    if (!bluetoothOn) {
        Problem("Bluetooth is turned off on this tablet. Lights can't be found until it is on.")
        BigButton("Open Bluetooth settings") { context.openBluetoothSettings() }
        return
    }
    LaunchedEffect(Unit) { graph.casambi.startScan() }
    LaunchedEffect(found) { if (selected == null && found.size == 1) selected = found.first().address }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            when {
                found.size == 1 -> "Found one network nearby."
                // Each entry is one light; several can belong to one network, and the Bluetooth name is
                // not the network's name in the Casambi app, which shows once the password is accepted.
                found.isNotEmpty() -> "Found ${found.size} Casambi lights nearby. Choose one and enter its network's password: the network's name shows once it is accepted."
                scanning -> "Looking for lights nearby…"
                else -> "No Casambi network found nearby. Move the tablet closer to a light."
            },
            style = MaterialTheme.typography.bodyLarge,
        )
        if (!scanning) TextButton(onClick = { graph.casambi.startScan() }) { Text("Search again") }
    }
    for (network in found) {
        ChoiceChip(network.label(found), selected == network.address, { selected = network.address })
    }
    val choice = found.firstOrNull { it.address == selected }
    if (choice != null) {
        OutlinedTextField(
            value = password,
            onValueChange = { password = it },
            label = { Text("Network password (from the Casambi app)") },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            modifier = Modifier.width(420.dp),
        )
        BigButton(if (busy) "Connecting…" else "Add network", enabled = !busy && password.isNotEmpty()) {
            busy = true
            setupError = null
            scope.launch {
                setupError = graph.casambi.setup(choice.address, choice.name, password)
                if (setupError == null) password = ""
                busy = false
            }
        }
    }
    Problem(setupError)
}

/** [withApps] false in Settings, where the TV's apps are a page of their own beside it. */
@Composable
fun TvSetup(graph: AppGraph, withApps: Boolean = true) {
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    val status by graph.tv.status.collectAsStateWithLifecycle()
    val error by graph.tv.error.collectAsStateWithLifecycle()
    val found by graph.tv.found.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var host by rememberSaveable { mutableStateOf("") }
    var code by rememberSaveable { mutableStateOf("") }
    var awaitingCode by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var pairError by remember { mutableStateOf<String?>(null) }
    var searchedLongEnough by remember { mutableStateOf(false) }

    if (settings.tvPaired && settings.tvHost != null) {
        Text(settings.tvName ?: "TV", style = MaterialTheme.typography.titleLarge)
        Text(
            when (status) {
                DriverStatus.CONNECTED -> "Connected"
                DriverStatus.CONNECTING -> "Connecting…"
                DriverStatus.ERROR -> "The TV no longer accepts this tablet."
                else -> "Not answering. Trying again automatically."
            },
            style = MaterialTheme.typography.bodyLarge,
        )
        Problem(error)
        if (withApps) {
            TvAppsSection(graph)
            HorizontalDivider(color = Ink.Hairline)
        } else {
            // In Settings, not the first-run wizard: an extra the household sets up on the TV when it wants.
            WhatsPlayingSection(graph)
            HorizontalDivider(color = Ink.Hairline)
            TvSoundSection(graph)
            HorizontalDivider(color = Ink.Hairline)
        }
        PinConfirmButton(graph, "Remove this TV", "Remove ${settings.tvName ?: "this TV"}? You will need its on-screen code to pair again.", "Remove") { graph.tv.forget() }
        return
    }

    DisposableEffect(Unit) {
        graph.tv.startDiscovery()
        onDispose {
            graph.tv.stopDiscovery()
            graph.tv.cancelPairing()
        }
    }
    LaunchedEffect(Unit) {
        delay(20_000)
        searchedLongEnough = true
    }
    Note("Works with Android TV and Google TV boxes on the same Wi-Fi. The TV must be on.")

    if (awaitingCode) {
        Text("Enter the code shown on the TV.", style = MaterialTheme.typography.bodyLarge)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(value = code, onValueChange = { code = it.uppercase().take(6) }, label = { Text("Code") }, singleLine = true, modifier = Modifier.width(180.dp), textStyle = MaterialTheme.typography.headlineSmall)
            BigButton("Pair", enabled = !busy && code.length == 6) {
                busy = true
                scope.launch {
                    pairError = graph.tv.finishPairing(code)
                    if (pairError == null || !graph.tv.isPairing) awaitingCode = false
                    code = ""
                    busy = false
                }
            }
            TextButton(onClick = { awaitingCode = false; graph.tv.cancelPairing() }) { Text("Cancel") }
        }
        Problem(pairError)
        return
    }

    fun begin(address: String, name: String?) {
        busy = true
        pairError = null
        scope.launch {
            pairError = graph.tv.startPairing(address, name)
            awaitingCode = pairError == null
            busy = false
        }
    }
    when {
        found.isNotEmpty() -> for (tv in found) QuietButton(tv.name, enabled = !busy) { begin(tv.host, tv.name) }
        searchedLongEnough -> Text("No TV found on the network.", style = MaterialTheme.typography.bodyLarge)
        else -> Text("Looking for TVs on the network…", style = MaterialTheme.typography.bodyLarge)
    }
    if (found.isEmpty() && searchedLongEnough || host.isNotEmpty()) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(value = host, onValueChange = { host = it.trim() }, label = { Text("TV's network address, e.g. 192.168.1.40") }, singleLine = true, modifier = Modifier.width(420.dp))
            BigButton("Pair", enabled = !busy && host.isNotEmpty()) { begin(host, null) }
        }
    } else if (found.isEmpty()) {
        TextButton(onClick = { searchedLongEnough = true }) { Text("Enter its address instead") }
    }
    Problem(pairError)
}

private val SPEECH_MODELS = listOf(ModelCatalog.WAKE, ModelCatalog.VAD, ModelCatalog.STT)

/**
 * Turning voice on is three explicit choices — use it, allow the microphone, download the models — never a side effect of one switch.
 * [compact] is Settings → Voice: the switch carries the state in one line and nothing is explained twice.
 */
@Composable
fun VoiceSetup(graph: AppGraph, onVoiceSettingChanged: () -> Unit, compact: Boolean = false) {
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    val models by graph.models.states.collectAsStateWithLifecycle()
    val voice by graph.voice.state.collectAsStateWithLifecycle()
    val mic = rememberPermissionRequest(Manifest.permission.RECORD_AUDIO) {
        graph.settings.update { it.copy(voiceEnabled = true) }
        onVoiceSettingChanged()
    }
    // Android 13+ needs this for the "assistant is listening" notification that keeps voice alive.
    val notifications = rememberPermissionRequest(Manifest.permission.POST_NOTIFICATIONS)
    fun turnOn() {
        if (mic.granted) {
            graph.settings.update { it.copy(voiceEnabled = true) }
            onVoiceSettingChanged()
        } else mic.ask()
    }

    val states = SPEECH_MODELS.map { models[it.id] ?: ModelState.Missing }
    val totalMb = SPEECH_MODELS.sumOf { it.sizeMb }
    val ready = states.all { it == ModelState.Ready }

    if (!compact) Note("Speech is recognised on this tablet. No audio or transcript is stored or leaves it.")
    if (!settings.voiceEnabled) {
        if (compact) {
            RowGroup { SwitchRow("Voice assistant", false, "Off. Touch and typing still work.") { if (!mic.blocked) turnOn() } }
            if (mic.blocked) PermissionBlocked("The microphone")
            return
        }
        Text("Voice is off. Touch and typing work without it.", style = MaterialTheme.typography.bodyLarge)
        if (mic.blocked) PermissionBlocked("The microphone")
        else BigButton("Turn on voice") { turnOn() }
        return
    }

    val off: (Boolean) -> Unit = {
        graph.settings.update { s -> s.copy(voiceEnabled = false) }
        onVoiceSettingChanged()
    }
    if (compact) {
        val state = when {
            !mic.granted -> "Needs the microphone."
            ready && voice.problem == null -> "Ready. Speech stays on this tablet."
            ready -> "Not working right now."
            states.any { it is ModelState.Downloading } -> "Getting ready…"
            else -> "Needs speech models."
        }
        RowGroup { SwitchRow("Voice assistant", true, state, off) }
    } else {
        ToggleRow("Voice assistant", true, onChange = off)
    }
    if (!mic.granted) {
        Problem("Voice needs the microphone.")
        if (mic.blocked) PermissionBlocked("The microphone") else BigButton("Allow the microphone", onClick = mic.ask)
        return
    }

    if (!notifications.granted) {
        Note(if (compact) "Allow notifications so voice keeps working while another app is open." else "Android shows a small “assistant is listening” notice while voice is on. Allow notifications so voice keeps working when another app is open.")
        if (notifications.blocked) PermissionBlocked("Notifications") else QuietButton("Allow notifications", onClick = notifications.ask)
    }

    when {
        ready -> {
            if (!compact) Text("Voice is ready. Nothing needs downloading.", style = MaterialTheme.typography.bodyLarge)
            Problem(voice.problem)
        }
        // Models that ship inside the app are being unpacked: seconds, not a download.
        states.any { it is ModelState.Downloading && it.unpacking } -> {
            Text("Getting voice ready…", style = MaterialTheme.typography.bodyLarge)
            LinearProgressIndicator(Modifier.fillMaxWidth().height(8.dp))
        }
        states.any { it is ModelState.Downloading } -> {
            val done = SPEECH_MODELS.zip(states).sumOf { (spec, state) ->
                when (state) {
                    ModelState.Ready -> spec.sizeMb.toDouble()
                    is ModelState.Downloading -> spec.sizeMb * (state.fraction ?: 0f).toDouble()
                    else -> 0.0
                }
            }
            Text("Downloading speech models: ${done.toInt()} of $totalMb MB", style = MaterialTheme.typography.bodyLarge)
            LinearProgressIndicator(progress = { (done / totalMb).toFloat() }, modifier = Modifier.fillMaxWidth().height(8.dp))
            Note("This continues in the background. Voice starts by itself when it finishes.")
        }
        else -> {
            val failed = states.filterIsInstance<ModelState.Failed>().firstOrNull()
            if (failed != null) Problem("The download stopped: ${failed.reason}")
            Text("Voice needs speech models: $totalMb MB, downloaded once.", style = MaterialTheme.typography.bodyLarge)
            BigButton(if (failed != null) "Try the download again" else "Download $totalMb MB") { graph.models.downloadRequired() }
        }
    }
}

/** Settings → Voice → Wake phrase: the phrase, a few that are heard well, and how easily it wakes. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WakePhraseOptions(graph: AppGraph) {
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    var phrase by remember(settings.wakePhrase) { mutableStateOf(settings.wakePhrase) }
    val valid = phrase.isNotBlank() && phrase.all { it.isLetter() && it.code < 128 || it == ' ' || it == '\'' }
    fun save(value: String) {
        graph.settings.update { it.copy(wakePhrase = value.trim().lowercase()) }
        graph.voice.restart()
    }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(value = phrase, onValueChange = { phrase = it }, singleLine = true, isError = !valid, modifier = Modifier.width(320.dp), textStyle = MaterialTheme.typography.bodyLarge)
        if (valid && phrase.trim().lowercase() != settings.wakePhrase) BigButton("Use this phrase") { save(phrase) }
    }
    if (!valid) Problem("Use letters and spaces only.")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        for (suggestion in ModelCatalog.wakePhraseSuggestions) {
            ChoiceChip(suggestion.replaceFirstChar { it.uppercase() }, settings.wakePhrase == suggestion, { save(suggestion) })
        }
    }
    Note("Any English phrase works; longer ones are heard more reliably.")

    // A separate choice: twice the space of the related lines above.
    Box(Modifier.height(16.dp))
    SubHeading("Sensitivity")
    var sensitivity by remember(settings.wakeSensitivity) { mutableStateOf(1f - settings.wakeSensitivity) }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Text("Strict", style = MaterialTheme.typography.bodyLarge, color = Ink.TextSecondary)
        Slider(
            value = sensitivity,
            onValueChange = { sensitivity = it },
            onValueChangeFinished = {
                graph.settings.update { it.copy(wakeSensitivity = 1f - sensitivity) }
                graph.voice.restart()
            },
            modifier = Modifier.weight(1f),
        )
        Text("Sensitive", style = MaterialTheme.typography.bodyLarge, color = Ink.TextSecondary)
    }
    Note("More sensitive hears you from further away, and wakes by mistake more often.")
}

/** Settings → Voice → Speech: which recogniser turns speech into text, and the voice that answers. */
@Composable
fun SpeechOptions(graph: AppGraph) {
    SpeechEngineOptions(graph)
    // The voice list lives in SpokenAnswers.kt.
    SpokenAnswersOptions(graph)
}

/** What Settings → Voice shows for the recogniser and the answering voice, in a few words: "Moonshine · Cori". */
@Composable
fun speechSummary(graph: AppGraph): String {
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    val models by graph.models.states.collectAsStateWithLifecycle()
    val engine = if (SpeechEngine.fromKey(settings.speechEngine) == SpeechEngine.ANDROID) "Android on-device" else "Moonshine"
    val voice = speechRoute(settings.voiceChoice, { models[it.id] == ModelState.Ready }, graph.models::path).shortLabel()
    return "$engine · $voice"
}

/** Settings → Display → Voice feedback: how the screen shows a voice request. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun VoiceFeedbackOptions(graph: AppGraph) {
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    val feedback = VoiceFeedbackStyle.fromKey(settings.voiceFeedback)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        for (style in VoiceFeedbackStyle.entries) {
            ChoiceChip(style.label + if (style == VoiceFeedbackStyle.DEFAULT) " (recommended)" else "", feedback == style, { graph.settings.update { it.copy(voiceFeedback = style.key) } })
        }
    }
    Note(feedback.description)
}

/** The Units choice in plain words. */
val MeasurementSystem.label: String
    get() = when (this) {
        MeasurementSystem.METRIC -> "Metric (250 ml cup, grams, °C)"
        MeasurementSystem.US -> "US (240 ml cup, ounces, °F)"
    }

/** The Units choice in a word, for the row that opens it. */
val MeasurementSystem.word: String
    get() = when (this) {
        MeasurementSystem.METRIC -> "Metric"
        MeasurementSystem.US -> "US"
    }

/**
 * Settings → Display → Units, the Weather page and the wizard's Weather step: one choice for the weather's degrees
 * and the kitchen answers (what a cup is, oven temperatures, weights). Metric until the household picks US.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun UnitsOptions(graph: AppGraph) {
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    val chosen = settings.home.measurement
    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        for (system in MeasurementSystem.entries) {
            ChoiceChip(system.label, chosen == system, { graph.settings.update { it.copy(home = it.home.copy(usMeasures = system == MeasurementSystem.US)) } })
        }
    }
    Note("Used for the weather, and for cups, oven temperatures and weights in the assistant's answers. A unit you name, as in “350 Fahrenheit in Celsius”, is always used.")
}

/**
 * The wizard's "Look things up online" step, also shown once on its own to a tablet set up before the wizard asked.
 * The chip shows [AppSettings.lookupPreselected][dev.privateassistant.app.data.AppSettings.lookupPreselected]: On until
 * the household chooses. A tap is written at once; the step's own button writes what is shown.
 */
@Composable
fun LookupSetup(graph: AppGraph) {
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    val on = settings.lookupPreselected
    Text(LOOKUP_STEP_INTRO, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.widthIn(max = Dim.Measure))
    for (line in listOf(LOOKUP_STEP_ON, LOOKUP_STEP_OFF)) Text("•  $line", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.widthIn(max = Dim.Measure))
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        ChoiceChip("On", on, { graph.settings.update { it.withLookupChoice(true) } })
        ChoiceChip("Off", !on, { graph.settings.update { it.withLookupChoice(false) } })
    }
    Note(LOOKUP_STEP_NOTE)
}

const val LOOKUP_STEP_INTRO =
    "The assistant can answer a general question, such as “how tall is Everest?”, by looking it up on Wikipedia."
const val LOOKUP_STEP_ON =
    "On: only the words of your question are sent over the internet to Wikipedia, never your name or anything about " +
        "your home, and the answer is read from the article."
const val LOOKUP_STEP_OFF = "Off: the assistant says it can't look things up, and nothing leaves the tablet."
const val LOOKUP_STEP_NOTE =
    "Lights, the TV, timers and lists never depend on this. You can change it later in Settings → Tablet & privacy → Privacy."

/** Settings → Display → Home layout: what Home puts first. Every layout has the same rooms, scenes, timers and lists. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HomeLayoutOptions(graph: AppGraph) {
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    val layout = HomeLayout.fromKey(settings.homeLayout)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        for (option in HomeLayout.entries) {
            ChoiceChip(option.label, layout == option, { graph.settings.update { it.copy(homeLayout = option.key) } })
        }
    }
    Note(layout.description)
}

/** Which recogniser turns speech into text, and whether Android's is ready to be used. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SpeechEngineOptions(graph: AppGraph) {
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    val status by graph.androidSpeech.status.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { runCatching { graph.androidSpeech.refresh() } }
    val chosen = SpeechEngine.fromKey(settings.speechEngine)
    SubHeading("Speech recognition")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        ChoiceChip("Android on-device (recommended if available)", chosen == SpeechEngine.ANDROID, { graph.settings.update { it.copy(speechEngine = SpeechEngine.ANDROID.key) } })
        ChoiceChip("Moonshine (open source)", chosen == SpeechEngine.MOONSHINE, { graph.settings.update { it.copy(speechEngine = SpeechEngine.MOONSHINE.key) } })
    }
    if (chosen != SpeechEngine.ANDROID) {
        Note("Both recognise your words on this tablet. No audio is sent anywhere.")
        return
    }
    when (status) {
        OnDeviceSpeech.READY -> Note("Android's recogniser is ready; Moonshine steps in if it ever fails.")
        OnDeviceSpeech.CHECKING -> Note("Checking Android's recogniser…")
        OnDeviceSpeech.UNKNOWN -> Note("Android doesn't say whether it is ready; Moonshine steps in when it fails.")
        OnDeviceSpeech.DOWNLOADING -> Note("Android is downloading its English speech pack. Moonshine is used until then.")
        OnDeviceSpeech.NEEDS_DOWNLOAD -> RowGroup {
            ValueRow("Android's English speech pack", null, "Downloaded once from Google; no audio is sent. Moonshine until then.") {
                QuietButton("Download") { graph.androidSpeech.downloadLanguage { scope.launch { runCatching { graph.androidSpeech.refresh() } } } }
            }
        }
        OnDeviceSpeech.NOT_SUPPORTED -> Note("Android's recogniser here has no English, so Moonshine is used.")
        OnDeviceSpeech.NOT_AVAILABLE -> Note("This tablet has no on-device recogniser from Android, so Moonshine is used.")
    }
}

/** [compact] is Settings → Display → Weather: what is sent where is folded behind "About this". */
@Composable
fun WeatherSetup(graph: AppGraph, compact: Boolean = false) {
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val location = rememberPermissionRequest(Manifest.permission.ACCESS_COARSE_LOCATION) { graph.detectLocation(force = true) }
    var city by rememberSaveable { mutableStateOf("") }
    var cityError by remember { mutableStateOf<String?>(null) }

    val name = settings.home.locationName
    Text(
        when {
            name == null -> "No location yet."
            settings.locationApproximate -> "Weather is shown for $name, guessed from the tablet's time zone."
            else -> "Weather is shown for $name."
        },
        style = MaterialTheme.typography.bodyLarge,
    )
    if (!compact) Note("To get a forecast, the position of your town is sent to the weather service (Open-Meteo). A town you type is also sent there once, to look up where it is.")
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(value = city, onValueChange = { city = it }, label = { Text("Town or city") }, singleLine = true, modifier = Modifier.width(320.dp))
        BigButton("Use this town", enabled = city.isNotBlank()) {
            scope.launch {
                cityError = null
                val lookup = runCatching { graph.weatherProvider.geocode(city.trim()) }
                val place = lookup.getOrNull()
                if (lookup.isFailure) cityError = "Couldn't reach the weather service. Check the internet connection."
                else if (place == null) cityError = "Couldn't find that place."
                else {
                    graph.settings.update { it.copy(home = it.home.copy(locationName = place.name, latitude = place.latitude, longitude = place.longitude), locationApproximate = false) }
                    city = ""
                }
            }
        }
    }
    Problem(cityError)
    if (location.blocked) PermissionBlocked("Location")
    else QuietButton("Use this tablet's location instead") { if (location.granted) graph.detectLocation(force = true) else location.ask() }
    val approximate = "Asks for approximate location only: accurate to about a kilometre, never an address. Android works it out with the tablet's own location service, run by Amazon or Google, which may use nearby Wi-Fi networks."
    if (compact) MoreInfo("The position of your town is sent to the weather service (Open-Meteo); a town you type is sent there once, to look up where it is. $approximate")
    else Note(approximate)
}

/**
 * The ways to make this app the home screen: [ask] is Android's own "use Home as your home app?"
 * question (the home role), null where the build leaves the role out or it is already held. If that
 * is missing, refused or does nothing, [settings] are tried in order: the system's list of home apps,
 * Default apps, then Settings itself.
 */
class HomeAppRequests(val ask: Intent?, val settings: List<Intent>)

fun Context.homeAppRequests(): HomeAppRequests {
    val roles = runCatching { getSystemService(RoleManager::class.java) }.getOrNull()
    val ask = roles
        ?.takeIf { runCatching { it.isRoleAvailable(RoleManager.ROLE_HOME) && !it.isRoleHeld(RoleManager.ROLE_HOME) }.getOrDefault(false) }
        ?.let { runCatching { it.createRequestRoleIntent(RoleManager.ROLE_HOME) }.getOrNull() }
    return HomeAppRequests(
        ask,
        listOf(Intent(Settings.ACTION_HOME_SETTINGS), Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS), Intent(Settings.ACTION_SETTINGS)),
    )
}

/** Starts the first of [intents] that this tablet can open; false if none could be. */
private fun Context.startFirst(intents: List<Intent>): Boolean = intents.any { intent ->
    runCatching { startActivity(Intent(intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
}

/** Whether this app is the home screen, re-checked while shown, and the way to make it so. */
private class HomeScreenState(val isHome: Boolean, val failed: Boolean, val make: () -> Unit)

@Composable
private fun rememberHomeScreen(): HomeScreenState {
    val context = LocalContext.current
    // Re-checked whenever this is shown again, e.g. after returning from system settings.
    var isHome by remember { mutableStateOf(context.isDefaultHome()) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        while (true) {
            isHome = context.isDefaultHome()
            delay(1500)
        }
    }
    // Android's question came back. A "no", or a build that answers it by itself, still leaves the list of home apps.
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        isHome = context.isDefaultHome()
        if (!isHome) failed = !context.startFirst(context.homeAppRequests().settings)
    }
    return HomeScreenState(isHome, failed) {
        failed = false
        val requests = context.homeAppRequests()
        val asked = requests.ask?.let { runCatching { ask.launch(it) }.isSuccess } ?: false
        if (!asked) failed = !context.startFirst(requests.settings)
    }
}

private const val HOME_APP_BY_HAND = "This tablet did not open its home-app setting. Open the tablet's Settings, then Apps, Default apps, Home app, and choose “Home”."

@Composable
fun HomeScreenSetup() {
    val home = rememberHomeScreen()
    if (home.isHome) {
        Text("This app is the tablet's home screen.", style = MaterialTheme.typography.bodyLarge)
        Note("To check, press the tablet's Home button: the dashboard should come back. If another home screen appears instead, the tablet has overridden the choice; set it again here.")
    } else {
        Text("Make this the home screen so the tablet always returns here, also after a restart.", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.widthIn(max = Dim.Measure))
        Note("Android asks whether to use “Home” as the home app, or opens its list of home apps to choose it from. Your other apps stay available under Apps.")
        BigButton("Make this the home screen", onClick = home.make)
        if (home.failed) Problem(HOME_APP_BY_HAND)
    }
}

/** Settings → Tablet & privacy: the same choice as one row, its value, or the button that makes it so. */
@Composable
fun HomeScreenRow() {
    val home = rememberHomeScreen()
    if (home.isHome) {
        ValueRow("Home screen", "This app", "The Home button always comes back here.")
    } else {
        ValueRow("Home screen", null, "Another app. Voice can't start after a restart.") { BigButton("Make this the home screen", onClick = home.make) }
    }
    if (home.failed) Box(Modifier.padding(start = 24.dp, end = 24.dp, bottom = 12.dp)) { Problem(HOME_APP_BY_HAND) }
}

/** Whether this app is the tablet's assistant, re-checked while shown, what competes with it, and the way to make it so. */
private class AssistantRoleState(val facts: AssistantFacts, val failed: Boolean, val make: () -> Unit)

@Composable
private fun rememberAssistantRole(): AssistantRoleState {
    val context = LocalContext.current
    val facts = rememberAssistantFacts()
    var failed by remember { mutableStateOf(false) }
    // AOSP never shows a question for this role: the request comes straight back, and Android's assistant settings follow.
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (!context.holdsAssistantRole()) failed = !context.startFirst(context.assistantRoleRequests().settings)
    }
    return AssistantRoleState(facts, failed) {
        failed = false
        val requests = context.assistantRoleRequests()
        val asked = requests.ask?.let { runCatching { ask.launch(it) }.isSuccess } ?: false
        if (!asked) failed = !context.startFirst(requests.settings)
    }
}

private const val ASSISTANT_BY_HAND = "This tablet did not open its assistant setting. Open the tablet's Settings, then Apps, Default apps, Digital assistant app, and choose “Home”."
private const val ASSISTANT_WHY = "As the tablet's assistant, pressing and holding Home (or the assist gesture) opens this assistant listening, and after an update or a restart the wake phrase comes back without the screen coming on."
private const val ASSISTANT_HOW = "Android opens its “Digital assistant app” setting: choose “Home” there. Only one app can be the assistant."

/** The wizard's part of the home-screen step: make this the tablet's assistant (optional). Nothing on a tablet without the role. */
@Composable
fun AssistantSetup() {
    val role = rememberAssistantRole()
    if (!role.facts.roleAvailable) return
    SubHeading("The tablet's assistant")
    if (role.facts.held) {
        Text("This app is the tablet's assistant.", style = MaterialTheme.typography.bodyLarge)
        Note("To check, press and hold Home: the assistant should start listening.")
    } else {
        Text(ASSISTANT_WHY, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.widthIn(max = Dim.Measure))
        Note(ASSISTANT_HOW)
        BigButton("Make this the tablet's assistant", onClick = role.make)
        if (role.failed) Problem(ASSISTANT_BY_HAND)
    }
    AssistantWarnings(role.facts)
}

/**
 * Settings → Tablet & privacy: the same choice as one row (after a divider), with what competes for the microphone
 * below it. Nothing at all on a tablet without the role.
 */
@Composable
fun AssistantRow() {
    val role = rememberAssistantRole()
    val facts = role.facts
    if (!facts.roleAvailable) return
    RowGap()
    when {
        facts.held -> ValueRow("Assistant", "This app", if (facts.bound) "Press and hold Home to talk." else "Android has not started its assistant service yet.")
        else -> ValueRow("Assistant", facts.otherHolder, if (facts.otherHolder != null) "Competes for the microphone." else "None. Voice may need the screen after a restart.") {
            BigButton("Make this the tablet's assistant", onClick = role.make)
        }
    }
    val warnings = facts.otherHolder != null || facts.otherHotword || role.failed
    if (warnings) {
        Column(Modifier.padding(start = 24.dp, end = 24.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            AssistantWarnings(facts)
            if (role.failed) Problem(ASSISTANT_BY_HAND)
        }
    }
}

/** Another assistant, or another app's wake word, takes turns with this app on the microphone: say so and why. */
@Composable
private fun AssistantWarnings(facts: AssistantFacts) {
    facts.otherHolder?.let {
        Problem("$it is the tablet's assistant. It listens for its own wake word and competes with this app for the microphone, so the wake phrase may be missed. Make this the assistant, or turn off $it's hands-free setting.")
    }
    if (facts.otherHotword) {
        Problem("Another app is listening for its own wake word right now, sharing the microphone with this app. Turn off its hands-free setting.")
    }
}

/** The switch for general questions by lookup (GeneralQuestions), under Settings → Tablet & privacy → Privacy, and the wizard's step. */
const val LOOK_UP_ONLINE_TITLE = "Look things up online"
const val LOOK_UP_ONLINE_HINT =
    "Answers general questions from Wikipedia. Only the words of the question are sent, never names or home details. " +
        "Off: nothing leaves the tablet."

const val PRIVACY_STATEMENT =
    "What you say is processed on this tablet. No audio or transcript is stored, and none leaves it, except while " +
        "“$LOOK_UP_ONLINE_TITLE” is on: then the words of a general question you ask, and nothing else, are sent to Wikipedia. " +
        "There is no account and no analytics. Lights are controlled over Bluetooth and the TV over your own Wi-Fi. " +
        "With “What's playing” on (Settings → TV), the tablet also reads whether the TV is playing or paused, over the TV's " +
        "debugging connection on your home network: it reads only that, and nothing leaves the house. " +
        "A few things do use the internet, listed below: a place you ask about (“weather in Paris”) is sent to the weather service, " +
        "and “use this tablet's location” goes through the tablet's own location service, run by Amazon or Google. " +
        "The tablet's own software, including Alexa, sends its own data whatever this app does; turn off Alexa hands-free in the tablet's settings."
