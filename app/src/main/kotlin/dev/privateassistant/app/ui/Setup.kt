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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.annotation.StringRes
import dev.privateassistant.app.AppGraph
import dev.privateassistant.app.R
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

/** Shown when Android will no longer display its own permission prompt. [message] says which permission, in a sentence. */
@Composable
private fun PermissionBlocked(@StringRes message: Int) {
    val context = LocalContext.current
    Problem(stringResource(message))
    QuietButton(stringResource(R.string.setup_open_tablet_settings)) { context.openAppSettings() }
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
        Text(settings.casambiName ?: stringResource(R.string.setup_lights_network), style = MaterialTheme.typography.titleLarge)
        Text(
            when (status) {
                DriverStatus.CONNECTED -> pluralStringResource(R.plurals.setup_lights_connected, lights, lights)
                DriverStatus.CONNECTING -> stringResource(R.string.setup_connecting)
                else -> stringResource(R.string.setup_lights_not_connected)
            },
            style = MaterialTheme.typography.bodyLarge,
        )
        Problem(error)
        if (!bluetooth.granted) {
            Problem(stringResource(R.string.setup_lights_bluetooth_removed))
            if (bluetooth.blocked) PermissionBlocked(R.string.setup_blocked_bluetooth) else BigButton(stringResource(R.string.setup_lights_allow_bluetooth), onClick = bluetooth.ask)
        } else if (!bluetoothOn) {
            Problem(stringResource(R.string.setup_lights_bluetooth_off))
            QuietButton(stringResource(R.string.setup_lights_bluetooth_settings)) { context.openBluetoothSettings() }
        }
        val silent = devices.filter { it.kind == DeviceKind.LIGHT && !it.state.online }
        if (status == DriverStatus.CONNECTED && silent.isNotEmpty()) {
            Text(stringResource(R.string.setup_lights_no_signal_from), style = MaterialTheme.typography.titleMedium)
            for (light in silent) {
                val named = light.room?.let { stringResource(R.string.setup_lights_light_in_room, light.name, it) } ?: light.name
                Text("•  $named", style = MaterialTheme.typography.bodyLarge)
            }
            Note(stringResource(R.string.setup_lights_no_signal_note))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            QuietButton(stringResource(R.string.setup_lights_reconnect)) { graph.casambi.reconnect() }
            PinConfirmButton(
                graph,
                stringResource(R.string.setup_lights_remove),
                settings.casambiName?.let { stringResource(R.string.setup_lights_remove_question, it) } ?: stringResource(R.string.setup_lights_remove_question_unnamed),
                stringResource(R.string.setup_remove),
            ) { graph.casambi.forget() }
        }
        return
    }

    Note(stringResource(R.string.setup_lights_intro))
    if (!bluetooth.granted) {
        if (bluetooth.blocked) PermissionBlocked(R.string.setup_blocked_bluetooth) else BigButton(stringResource(R.string.setup_lights_allow_bluetooth_to_find), onClick = bluetooth.ask)
        return
    }
    if (!bluetoothOn) {
        Problem(stringResource(R.string.setup_lights_bluetooth_off_cannot_find))
        BigButton(stringResource(R.string.setup_lights_bluetooth_settings)) { context.openBluetoothSettings() }
        return
    }
    LaunchedEffect(Unit) { graph.casambi.startScan() }
    LaunchedEffect(found) { if (selected == null && found.size == 1) selected = found.first().address }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            when {
                found.size == 1 -> stringResource(R.string.setup_lights_found_one)
                // Each entry is one light; several can belong to one network, and the Bluetooth name is
                // not the network's name in the Casambi app, which shows once the password is accepted.
                found.isNotEmpty() -> pluralStringResource(R.plurals.setup_lights_found, found.size, found.size)
                scanning -> stringResource(R.string.setup_lights_looking)
                else -> stringResource(R.string.setup_lights_none_found)
            },
            style = MaterialTheme.typography.bodyLarge,
        )
        if (!scanning) TextButton(onClick = { graph.casambi.startScan() }) { Text(stringResource(R.string.setup_lights_search_again)) }
    }
    for (network in found) {
        ChoiceChip(network.label(found, context.resources), selected == network.address, { selected = network.address })
    }
    val choice = found.firstOrNull { it.address == selected }
    if (choice != null) {
        OutlinedTextField(
            value = password,
            onValueChange = { password = it },
            label = { Text(stringResource(R.string.setup_lights_password)) },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            modifier = Modifier.width(420.dp),
        )
        BigButton(stringResource(if (busy) R.string.setup_connecting else R.string.setup_lights_add_network), enabled = !busy && password.isNotEmpty()) {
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
        Text(settings.tvName ?: stringResource(R.string.setup_tv), style = MaterialTheme.typography.titleLarge)
        Text(
            when (status) {
                DriverStatus.CONNECTED -> stringResource(R.string.setup_tv_connected)
                DriverStatus.CONNECTING -> stringResource(R.string.setup_connecting)
                DriverStatus.ERROR -> stringResource(R.string.setup_tv_refused)
                else -> stringResource(R.string.setup_tv_not_answering)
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
        PinConfirmButton(
            graph,
            stringResource(R.string.setup_tv_remove),
            settings.tvName?.let { stringResource(R.string.setup_tv_remove_question, it) } ?: stringResource(R.string.setup_tv_remove_question_unnamed),
            stringResource(R.string.setup_remove),
        ) { graph.tv.forget() }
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
    Note(stringResource(R.string.setup_tv_intro))

    if (awaitingCode) {
        Text(stringResource(R.string.setup_tv_enter_code), style = MaterialTheme.typography.bodyLarge)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(value = code, onValueChange = { code = it.uppercase().take(6) }, label = { Text(stringResource(R.string.setup_tv_code)) }, singleLine = true, modifier = Modifier.width(180.dp), textStyle = MaterialTheme.typography.headlineSmall)
            BigButton(stringResource(R.string.setup_tv_pair), enabled = !busy && code.length == 6) {
                busy = true
                scope.launch {
                    pairError = graph.tv.finishPairing(code)
                    if (pairError == null || !graph.tv.isPairing) awaitingCode = false
                    code = ""
                    busy = false
                }
            }
            TextButton(onClick = { awaitingCode = false; graph.tv.cancelPairing() }) { Text(stringResource(R.string.setup_cancel)) }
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
        searchedLongEnough -> Text(stringResource(R.string.setup_tv_none_found), style = MaterialTheme.typography.bodyLarge)
        else -> Text(stringResource(R.string.setup_tv_looking), style = MaterialTheme.typography.bodyLarge)
    }
    if (found.isEmpty() && searchedLongEnough || host.isNotEmpty()) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(value = host, onValueChange = { host = it.trim() }, label = { Text(stringResource(R.string.setup_tv_address)) }, singleLine = true, modifier = Modifier.width(420.dp))
            BigButton(stringResource(R.string.setup_tv_pair), enabled = !busy && host.isNotEmpty()) { begin(host, null) }
        }
    } else if (found.isEmpty()) {
        TextButton(onClick = { searchedLongEnough = true }) { Text(stringResource(R.string.setup_tv_enter_address)) }
    }
    Problem(pairError)
}

/**
 * Turning voice on is three explicit choices — use it, allow the microphone, download the models — never a side effect of one switch.
 * [compact] is Settings → Voice: the switch carries the state in one line and nothing is explained twice.
 */
@Composable
fun VoiceSetup(graph: AppGraph, onVoiceSettingChanged: () -> Unit, compact: Boolean = false) {
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    val models by graph.models.states.collectAsStateWithLifecycle()
    val voice by graph.voice.state.collectAsStateWithLifecycle()
    // The language's wake word, voice detection and bundled recogniser (docs/ADDING-A-LANGUAGE.md §2.4).
    val speechModels = graph.languageModels.voiceModels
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

    val states = speechModels.map { models[it.id] ?: ModelState.Missing }
    val totalMb = speechModels.sumOf { it.sizeMb }
    val ready = states.all { it == ModelState.Ready }

    if (!compact) Note(stringResource(R.string.setup_voice_intro))
    if (!settings.voiceEnabled) {
        if (compact) {
            RowGroup { SwitchRow(stringResource(R.string.setup_voice_assistant), false, stringResource(R.string.setup_voice_off_short)) { if (!mic.blocked) turnOn() } }
            if (mic.blocked) PermissionBlocked(R.string.setup_blocked_microphone)
            return
        }
        Text(stringResource(R.string.setup_voice_off), style = MaterialTheme.typography.bodyLarge)
        if (mic.blocked) PermissionBlocked(R.string.setup_blocked_microphone)
        else BigButton(stringResource(R.string.setup_voice_turn_on)) { turnOn() }
        return
    }

    val off: (Boolean) -> Unit = {
        graph.settings.update { s -> s.copy(voiceEnabled = false) }
        onVoiceSettingChanged()
    }
    if (compact) {
        val state = stringResource(
            when {
                !mic.granted -> R.string.setup_voice_needs_mic_short
                ready && voice.problem == null -> R.string.setup_voice_ready_short
                ready -> R.string.setup_voice_not_working
                states.any { it is ModelState.Downloading } -> R.string.setup_voice_getting_ready_short
                else -> R.string.setup_voice_needs_models_short
            },
        )
        RowGroup { SwitchRow(stringResource(R.string.setup_voice_assistant), true, state, off) }
    } else {
        ToggleRow(stringResource(R.string.setup_voice_assistant), true, onChange = off)
    }
    if (!mic.granted) {
        Problem(stringResource(R.string.setup_voice_needs_mic))
        if (mic.blocked) PermissionBlocked(R.string.setup_blocked_microphone) else BigButton(stringResource(R.string.setup_voice_allow_mic), onClick = mic.ask)
        return
    }

    if (!notifications.granted) {
        Note(stringResource(if (compact) R.string.setup_voice_notifications_short else R.string.setup_voice_notifications))
        if (notifications.blocked) PermissionBlocked(R.string.setup_blocked_notifications) else QuietButton(stringResource(R.string.setup_voice_allow_notifications), onClick = notifications.ask)
    }

    when {
        ready -> {
            if (!compact) Text(stringResource(R.string.setup_voice_ready), style = MaterialTheme.typography.bodyLarge)
            Problem(voice.problem)
        }
        // Models that ship inside the app are being unpacked: seconds, not a download.
        states.any { it is ModelState.Downloading && it.unpacking } -> {
            Text(stringResource(R.string.setup_voice_getting_ready), style = MaterialTheme.typography.bodyLarge)
            LinearProgressIndicator(Modifier.fillMaxWidth().height(8.dp))
        }
        states.any { it is ModelState.Downloading } -> {
            val done = speechModels.zip(states).sumOf { (spec, state) ->
                when (state) {
                    ModelState.Ready -> spec.sizeMb.toDouble()
                    is ModelState.Downloading -> spec.sizeMb * (state.fraction ?: 0f).toDouble()
                    else -> 0.0
                }
            }
            Text(stringResource(R.string.setup_voice_downloading, done.toInt(), totalMb), style = MaterialTheme.typography.bodyLarge)
            LinearProgressIndicator(progress = { (done / totalMb).toFloat() }, modifier = Modifier.fillMaxWidth().height(8.dp))
            Note(stringResource(R.string.setup_voice_downloading_note))
        }
        else -> {
            val failed = states.filterIsInstance<ModelState.Failed>().firstOrNull()
            if (failed != null) Problem(stringResource(R.string.setup_voice_download_stopped, failed.reason))
            Text(stringResource(R.string.setup_voice_needs_models, totalMb), style = MaterialTheme.typography.bodyLarge)
            BigButton(if (failed != null) stringResource(R.string.setup_voice_retry_download) else stringResource(R.string.setup_voice_download, totalMb)) { graph.models.downloadRequired() }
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
        if (valid && phrase.trim().lowercase() != settings.wakePhrase) BigButton(stringResource(R.string.setup_wake_use_phrase)) { save(phrase) }
    }
    if (!valid) Problem(stringResource(R.string.setup_wake_letters_only))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        for (suggestion in ModelCatalog.wakePhraseSuggestions) {
            ChoiceChip(suggestion.replaceFirstChar { it.uppercase() }, settings.wakePhrase == suggestion, { save(suggestion) })
        }
    }
    Note(stringResource(R.string.setup_wake_any_phrase))

    // A separate choice: twice the space of the related lines above.
    Box(Modifier.height(16.dp))
    SubHeading(stringResource(R.string.setup_wake_sensitivity))
    var sensitivity by remember(settings.wakeSensitivity) { mutableStateOf(1f - settings.wakeSensitivity) }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(stringResource(R.string.setup_wake_strict), style = MaterialTheme.typography.bodyLarge, color = Ink.TextSecondary)
        Slider(
            value = sensitivity,
            onValueChange = { sensitivity = it },
            onValueChangeFinished = {
                graph.settings.update { it.copy(wakeSensitivity = 1f - sensitivity) }
                graph.voice.restart()
            },
            modifier = Modifier.weight(1f),
        )
        Text(stringResource(R.string.setup_wake_sensitive), style = MaterialTheme.typography.bodyLarge, color = Ink.TextSecondary)
    }
    Note(stringResource(R.string.setup_wake_sensitivity_note))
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
    val offline = offlineRecogniserInUse(graph)
    val engine = when {
        SpeechEngine.fromKey(settings.speechEngine) == SpeechEngine.ANDROID -> stringResource(R.string.setup_speech_android_short)
        offline.family == dev.privateassistant.app.models.RecogniserFamily.MOONSHINE -> MOONSHINE
        else -> offline.name
    }
    val voice = speechRoute(settings.voiceChoice, { models[it.id] == ModelState.Ready }, graph.models::path, graph.languageModels).shortLabel(LocalContext.current)
    return "$engine · $voice"
}

/** The recogniser's name: a product name, the same in every language. */
private const val MOONSHINE = "Moonshine"

/** The Units choice in plain words. */
val MeasurementSystem.label: String
    @Composable get() = when (this) {
        MeasurementSystem.METRIC -> stringResource(R.string.setup_units_metric)
        MeasurementSystem.US -> stringResource(R.string.setup_units_us)
    }

/** The Units choice in a word, for the row that opens it. */
val MeasurementSystem.word: String
    @Composable get() = when (this) {
        MeasurementSystem.METRIC -> stringResource(R.string.setup_units_metric_short)
        MeasurementSystem.US -> stringResource(R.string.setup_units_us_short)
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
    Note(stringResource(R.string.setup_units_note))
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
    Text(stringResource(R.string.setup_lookup_intro), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.widthIn(max = Dim.Measure))
    for (line in listOf(stringResource(R.string.setup_lookup_on_means), stringResource(R.string.setup_lookup_off_means))) {
        Text("•  $line", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.widthIn(max = Dim.Measure))
    }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        ChoiceChip(stringResource(R.string.setup_on), on, { graph.settings.update { it.withLookupChoice(true) } })
        ChoiceChip(stringResource(R.string.setup_off), !on, { graph.settings.update { it.withLookupChoice(false) } })
    }
    Note(stringResource(R.string.setup_lookup_note))
}

/** Which recogniser turns speech into text, and whether Android's is ready to be used. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SpeechEngineOptions(graph: AppGraph) {
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { runCatching { graph.androidSpeech.refresh() } }
    val chosen = SpeechEngine.fromKey(settings.speechEngine)
    SubHeading(stringResource(R.string.setup_speech_recognition))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        ChoiceChip(stringResource(R.string.setup_speech_android), chosen == SpeechEngine.ANDROID, { graph.settings.update { it.copy(speechEngine = SpeechEngine.ANDROID.key) } })
        ChoiceChip(openSourceLabel(offlineRecogniserInUse(graph)), chosen == SpeechEngine.MOONSHINE, { graph.settings.update { it.copy(speechEngine = SpeechEngine.MOONSHINE.key) } })
    }
    if (chosen != SpeechEngine.ANDROID) Note(stringResource(R.string.setup_speech_both_local)) else AndroidSpeechStatus(graph)
    // Advanced: which open-source recogniser, folded away until asked for.
    OtherRecognisers(graph)
}

/** Whether Android's recogniser is ready, and its language pack's Download button when it is not. */
@Composable
private fun AndroidSpeechStatus(graph: AppGraph) {
    val status by graph.androidSpeech.status.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    when (status) {
        OnDeviceSpeech.READY -> Note(stringResource(R.string.setup_speech_ready))
        OnDeviceSpeech.CHECKING -> Note(stringResource(R.string.setup_speech_checking))
        OnDeviceSpeech.UNKNOWN -> Note(stringResource(R.string.setup_speech_unknown))
        OnDeviceSpeech.DOWNLOADING -> Note(stringResource(R.string.setup_speech_downloading))
        OnDeviceSpeech.NEEDS_DOWNLOAD -> RowGroup {
            ValueRow(stringResource(R.string.setup_speech_pack), null, stringResource(R.string.setup_speech_pack_hint)) {
                QuietButton(stringResource(R.string.setup_download)) { graph.androidSpeech.downloadLanguage { scope.launch { runCatching { graph.androidSpeech.refresh() } } } }
            }
        }
        OnDeviceSpeech.NOT_SUPPORTED -> Note(stringResource(R.string.setup_speech_not_supported))
        OnDeviceSpeech.NOT_AVAILABLE -> Note(stringResource(R.string.setup_speech_not_available))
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
    val unreachable = stringResource(R.string.setup_weather_unreachable)
    val notFound = stringResource(R.string.setup_weather_not_found)

    val name = settings.home.locationName
    Text(
        when {
            name == null -> stringResource(R.string.setup_weather_no_location)
            settings.locationApproximate -> stringResource(R.string.setup_weather_shown_for_guessed, name)
            else -> stringResource(R.string.setup_weather_shown_for, name)
        },
        style = MaterialTheme.typography.bodyLarge,
    )
    if (!compact) Note(stringResource(R.string.setup_weather_intro))
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(value = city, onValueChange = { city = it }, label = { Text(stringResource(R.string.setup_weather_town)) }, singleLine = true, modifier = Modifier.width(320.dp))
        BigButton(stringResource(R.string.setup_weather_use_town), enabled = city.isNotBlank()) {
            scope.launch {
                cityError = null
                val lookup = runCatching { graph.weatherProvider.geocode(city.trim()) }
                val place = lookup.getOrNull()
                if (lookup.isFailure) cityError = unreachable
                else if (place == null) cityError = notFound
                else {
                    graph.settings.update { it.copy(home = it.home.copy(locationName = place.name, latitude = place.latitude, longitude = place.longitude), locationApproximate = false) }
                    city = ""
                }
            }
        }
    }
    Problem(cityError)
    if (location.blocked) PermissionBlocked(R.string.setup_blocked_location)
    else QuietButton(stringResource(R.string.setup_weather_use_tablet_location)) { if (location.granted) graph.detectLocation(force = true) else location.ask() }
    val approximate = stringResource(R.string.setup_weather_approximate)
    if (compact) MoreInfo(stringResource(R.string.setup_weather_more_info, approximate))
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

@Composable
fun HomeScreenSetup() {
    val home = rememberHomeScreen()
    if (home.isHome) {
        Text(stringResource(R.string.setup_home_is_home), style = MaterialTheme.typography.bodyLarge)
        Note(stringResource(R.string.setup_home_is_home_note))
    } else {
        Text(stringResource(R.string.setup_home_make_why), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.widthIn(max = Dim.Measure))
        Note(stringResource(R.string.setup_home_make_how))
        BigButton(stringResource(R.string.setup_home_make), onClick = home.make)
        if (home.failed) Problem(stringResource(R.string.setup_home_by_hand))
    }
}

/** Settings → Tablet & privacy: the same choice as one row, its value, or the button that makes it so. */
@Composable
fun HomeScreenRow() {
    val home = rememberHomeScreen()
    if (home.isHome) {
        ValueRow(stringResource(R.string.setup_home_row), stringResource(R.string.setup_this_app), stringResource(R.string.setup_home_row_is_home))
    } else {
        ValueRow(stringResource(R.string.setup_home_row), null, stringResource(R.string.setup_home_row_other)) { BigButton(stringResource(R.string.setup_home_make), onClick = home.make) }
    }
    if (home.failed) Box(Modifier.padding(start = 24.dp, end = 24.dp, bottom = 12.dp)) { Problem(stringResource(R.string.setup_home_by_hand)) }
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

/** The wizard's part of the home-screen step: make this the tablet's assistant (optional). Nothing on a tablet without the role. */
@Composable
fun AssistantSetup() {
    val role = rememberAssistantRole()
    if (!role.facts.roleAvailable) return
    SubHeading(stringResource(R.string.setup_assistant_title))
    if (role.facts.held) {
        Text(stringResource(R.string.setup_assistant_is_assistant), style = MaterialTheme.typography.bodyLarge)
        Note(stringResource(R.string.setup_assistant_is_assistant_note))
    } else {
        Text(stringResource(R.string.setup_assistant_why), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.widthIn(max = Dim.Measure))
        Note(stringResource(R.string.setup_assistant_how))
        BigButton(stringResource(R.string.setup_assistant_make), onClick = role.make)
        if (role.failed) Problem(stringResource(R.string.setup_assistant_by_hand))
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
        facts.held -> ValueRow(
            stringResource(R.string.setup_assistant_row),
            stringResource(R.string.setup_this_app),
            stringResource(if (facts.bound) R.string.setup_assistant_row_bound else R.string.setup_assistant_row_not_bound),
        )
        else -> ValueRow(
            stringResource(R.string.setup_assistant_row),
            facts.otherHolder,
            stringResource(if (facts.otherHolder != null) R.string.setup_assistant_row_other else R.string.setup_assistant_row_none),
        ) {
            BigButton(stringResource(R.string.setup_assistant_make), onClick = role.make)
        }
    }
    val warnings = facts.otherHolder != null || facts.otherHotword || role.failed
    if (warnings) {
        Column(Modifier.padding(start = 24.dp, end = 24.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            AssistantWarnings(facts)
            if (role.failed) Problem(stringResource(R.string.setup_assistant_by_hand))
        }
    }
}

/** Another assistant, or another app's wake word, takes turns with this app on the microphone: say so and why. */
@Composable
private fun AssistantWarnings(facts: AssistantFacts) {
    facts.otherHolder?.let {
        Problem(stringResource(R.string.setup_assistant_other_holder, it))
    }
    if (facts.otherHotword) {
        Problem(stringResource(R.string.setup_assistant_other_hotword))
    }
}

// The switch for general questions by lookup (GeneralQuestions), under Settings → Tablet & privacy → Privacy, and the
// wizard's step, is R.string.setup_look_up_online_title with R.string.setup_look_up_online_hint; the privacy statement
// (the wizard's first step and Privacy) is R.string.setup_privacy_statement.
