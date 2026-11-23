package dev.privateassistant.app.ui

import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.privateassistant.app.AppGraph
import dev.privateassistant.app.models.ModelCatalog
import dev.privateassistant.app.models.ModelSpec
import dev.privateassistant.app.models.ModelState
import dev.privateassistant.core.DeviceKind
import dev.privateassistant.assistant.eval.EvalReport
import dev.privateassistant.assistant.eval.EvalRunner
import dev.privateassistant.assistant.eval.EvalSuite
import dev.privateassistant.assistant.eval.SampleHome
import dev.privateassistant.core.DriverStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import androidx.compose.ui.text.font.FontFamily
import java.io.File
import kotlinx.coroutines.launch

@Composable
fun SettingsScreen(graph: AppGraph, onRequestPermissions: () -> Unit, onVoiceSettingChanged: () -> Unit) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).widthIn(max = 900.dp).padding(bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text("Settings", style = MaterialTheme.typography.headlineMedium)
        CasambiSection(graph, onRequestPermissions)
        TvSection(graph)
        VoiceSection(graph, onRequestPermissions, onVoiceSettingChanged)
        ModelsSection(graph)
        HomeSection(graph, onRequestPermissions)
        EvaluationSection(graph)
        PrivacySection(graph)
    }
}

@Composable
private fun Panel(title: String, subtitle: String? = null, content: @Composable () -> Unit) {
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        shape = RoundedCornerShape(24.dp),
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(title, style = MaterialTheme.typography.titleLarge)
            if (subtitle != null) Text(subtitle, color = MaterialTheme.colorScheme.onSurfaceVariant)
            content()
        }
    }
}

@Composable
private fun ErrorText(text: String?) {
    if (!text.isNullOrBlank()) Text(text, color = MaterialTheme.colorScheme.error)
}

private fun statusText(status: DriverStatus) = when (status) {
    DriverStatus.NOT_CONFIGURED -> "Not set up"
    DriverStatus.CONNECTING -> "Connecting…"
    DriverStatus.CONNECTED -> "Connected"
    DriverStatus.DISCONNECTED -> "Disconnected, retrying"
    DriverStatus.ERROR -> "Problem"
}

@Composable
private fun CasambiSection(graph: AppGraph, onRequestPermissions: () -> Unit) {
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    val status by graph.casambi.status.collectAsStateWithLifecycle()
    val error by graph.casambi.error.collectAsStateWithLifecycle()
    val found by graph.casambi.found.collectAsStateWithLifecycle()
    val scanning by graph.casambi.scanning.collectAsStateWithLifecycle()
    val devices by graph.home.devices.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var password by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var setupError by remember { mutableStateOf<String?>(null) }

    Panel("Casambi lights", "Talks to the lights directly over Bluetooth. The internet is used once, to fetch the network's keys from Casambi.") {
        if (settings.casambiAddress != null) {
            val lights = devices.count { it.kind == DeviceKind.LIGHT }
            Text("${settings.casambiName ?: "Network"} · ${statusText(status)}" + if (status == DriverStatus.CONNECTED) " · $lights lights" else "")
            ErrorText(error)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { graph.casambi.reconnect() }) { Text("Reconnect") }
                TextButton(onClick = { graph.casambi.forget() }) { Text("Remove network") }
            }
        } else {
            if (!graph.casambi.hasPermission()) {
                Text("Bluetooth permission is needed to find the lights.")
                Button(onClick = onRequestPermissions) { Text("Allow Bluetooth") }
            } else {
                // Searching starts by itself; with a single network in range it is preselected.
                LaunchedEffect(Unit) { graph.casambi.startScan() }
                LaunchedEffect(found) { if (selected == null && found.size == 1) selected = found.first().address }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        when {
                            found.isNotEmpty() -> if (found.size == 1) "Found one network nearby." else "Found ${found.size} networks nearby. Choose yours."
                            scanning -> "Looking for lights nearby…"
                            else -> "No Casambi network found nearby."
                        },
                    )
                    if (!scanning) TextButton(onClick = { graph.casambi.startScan() }) { Text("Search again") }
                }
                for (network in found) {
                    FilterChip(
                        selected = selected == network.address,
                        onClick = { selected = network.address },
                        label = { Text("${network.name}  ·  ${network.address}", modifier = Modifier.padding(vertical = 8.dp)) },
                    )
                }
                val choice = found.firstOrNull { it.address == selected }
                if (choice != null) {
                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it },
                        label = { Text("Network password") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    )
                    Button(
                        enabled = !busy && password.isNotEmpty(),
                        onClick = {
                            busy = true
                            setupError = null
                            scope.launch {
                                setupError = graph.casambi.setup(choice.address, choice.name, password)
                                if (setupError == null) password = ""
                                busy = false
                            }
                        },
                    ) { Text(if (busy) "Connecting…" else "Add network") }
                }
                ErrorText(setupError)
            }
        }
    }
}

@Composable
private fun TvSection(graph: AppGraph) {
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
    DisposableEffect(Unit) {
        graph.tv.startDiscovery()
        onDispose { graph.tv.stopDiscovery() }
    }

    Panel("TV box", "Controls an Android TV or Google TV box over your home network.") {
        if (settings.tvPaired && settings.tvHost != null) {
            Text("${settings.tvName ?: "TV"} · ${settings.tvHost} · ${statusText(status)}")
            ErrorText(error)
            TextButton(onClick = { graph.tv.forget() }) { Text("Remove TV") }
        } else if (awaitingCode) {
            Text("Enter the code shown on the TV.")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(value = code, onValueChange = { code = it.uppercase().take(6) }, label = { Text("Code") }, singleLine = true, modifier = Modifier.width(160.dp))
                Button(
                    enabled = !busy && code.length == 6,
                    onClick = {
                        busy = true
                        scope.launch {
                            pairError = graph.tv.finishPairing(code)
                            if (pairError == null) awaitingCode = false
                            code = ""
                            busy = false
                        }
                    },
                ) { Text("Pair") }
                TextButton(onClick = { awaitingCode = false; graph.tv.cancelPairing() }) { Text("Cancel") }
            }
            ErrorText(pairError)
        } else {
            fun begin(address: String, name: String?) {
                busy = true
                pairError = null
                scope.launch {
                    pairError = graph.tv.startPairing(address, name)
                    awaitingCode = pairError == null
                    busy = false
                }
            }
            if (found.isEmpty()) Text("Looking for TVs on the network…", color = MaterialTheme.colorScheme.onSurfaceVariant)
            for (tv in found) {
                OutlinedButton(enabled = !busy, onClick = { begin(tv.host, tv.name) }) { Text("${tv.name}  ·  ${tv.host}") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(value = host, onValueChange = { host = it.trim() }, label = { Text("Or enter its IP address") }, singleLine = true)
                Button(enabled = !busy && host.isNotEmpty(), onClick = { begin(host, null) }) { Text("Pair") }
            }
            ErrorText(pairError)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VoiceSection(graph: AppGraph, onRequestPermissions: () -> Unit, onVoiceSettingChanged: () -> Unit) {
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    val voice by graph.voice.state.collectAsStateWithLifecycle()

    Panel("Voice", "Speech is recognised on this tablet. Audio is never stored or sent anywhere.") {
        ToggleRow("Voice assistant", settings.voiceEnabled) { on ->
            graph.settings.update { it.copy(voiceEnabled = on) }
            if (on) {
                onRequestPermissions()
                graph.models.downloadRequired()
            }
            onVoiceSettingChanged()
        }
        if (settings.voiceEnabled) {
            ErrorText(voice.problem)
            ToggleRow("Listen for the wake phrase", settings.wakeWordEnabled) { on -> graph.settings.update { it.copy(wakeWordEnabled = on) } }
            Text("Wake phrase", style = MaterialTheme.typography.titleSmall)
            Text(
                "Any English phrase works, no training needed. Two or three words with several syllables are recognised most reliably; letters only.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium,
            )
            var phrase by remember(settings.wakePhrase) { mutableStateOf(settings.wakePhrase) }
            val valid = phrase.isNotBlank() && phrase.all { it.isLetter() && it.code < 128 || it == ' ' || it == '\'' }
            fun save(value: String) {
                graph.settings.update { it.copy(wakePhrase = value.trim().lowercase()) }
                graph.voice.restart()
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(value = phrase, onValueChange = { phrase = it }, singleLine = true, isError = !valid, modifier = Modifier.width(320.dp))
                if (valid && phrase.trim().lowercase() != settings.wakePhrase) Button(onClick = { save(phrase) }) { Text("Use") }
            }
            if (!valid) ErrorText("Use letters and spaces only.")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (suggestion in ModelCatalog.wakePhraseSuggestions) {
                    FilterChip(
                        selected = settings.wakePhrase == suggestion,
                        onClick = { save(suggestion) },
                        label = { Text(suggestion.replaceFirstChar { it.uppercase() }) },
                    )
                }
            }
            Text("Wake sensitivity", style = MaterialTheme.typography.titleSmall)
            var sensitivity by remember(settings.wakeSensitivity) { mutableStateOf(1f - settings.wakeSensitivity) }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Strict", color = MaterialTheme.colorScheme.onSurfaceVariant)
                Slider(
                    value = sensitivity,
                    onValueChange = { sensitivity = it },
                    onValueChangeFinished = {
                        graph.settings.update { it.copy(wakeSensitivity = 1f - sensitivity) }
                        graph.voice.restart()
                    },
                    modifier = Modifier.weight(1f),
                )
                Text("Sensitive", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            ToggleRow("Natural voice (when downloaded)", settings.neuralVoice) { on -> graph.settings.update { it.copy(neuralVoice = on) } }
        }
    }
}

@Composable
private fun ToggleRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onChange(!checked) }, verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun ModelsSection(graph: AppGraph) {
    val states by graph.models.states.collectAsStateWithLifecycle()
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var importing by remember { mutableStateOf<ModelSpec?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val spec = importing
        if (uri != null && spec != null) {
            scope.launch { graph.models.import(spec) { context.contentResolver.openInputStream(uri) ?: error("Cannot open file") } }
        }
        importing = null
    }

    Panel("Models", "Downloaded once from GitHub and Hugging Face, then used offline.") {
        for (spec in ModelCatalog.all) {
            val state = states[spec.id] ?: ModelState.Missing
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("${spec.title} · ${if (spec.sizeMb >= 1000) "%.1f GB".format(spec.sizeMb / 1000f) else "${spec.sizeMb} MB"}", style = MaterialTheme.typography.titleMedium)
                        Text(spec.purpose, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                    }
                    when (state) {
                        ModelState.Ready -> TextButton(onClick = { graph.models.delete(spec) }) { Text("Remove") }
                        is ModelState.Downloading -> TextButton(onClick = { graph.models.cancel(spec) }) { Text("Cancel") }
                        else -> {
                            TextButton(onClick = { importing = spec; picker.launch(arrayOf("*/*")) }) { Text("From file") }
                            Button(onClick = { graph.models.download(spec) }) { Text("Download") }
                        }
                    }
                }
                when (state) {
                    is ModelState.Downloading -> {
                        val fraction = state.fraction
                        if (fraction != null && !state.unpacking) LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
                        else LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text(if (state.unpacking) "Unpacking…" else "Downloading…", style = MaterialTheme.typography.bodySmall)
                    }
                    is ModelState.Failed -> ErrorText(state.reason)
                    ModelState.Ready -> Text("Installed", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall)
                    ModelState.Missing -> {}
                }
            }
        }
        var url by remember(settings.llmUrl) { mutableStateOf(settings.llmUrl ?: ModelCatalog.LLM.url) }
        OutlinedTextField(
            value = url,
            onValueChange = { url = it.trim() },
            label = { Text("Language model download address") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        if (url != (settings.llmUrl ?: ModelCatalog.LLM.url)) {
            TextButton(onClick = { graph.settings.update { it.copy(llmUrl = url.takeIf { u -> u != ModelCatalog.LLM.url }) } }) { Text("Save address") }
        }
        ToggleRow("Run the language model on the GPU", settings.llmUseGpu) { on ->
            graph.settings.update { it.copy(llmUseGpu = on) }
            scope.launch { graph.llm.unload() }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HomeSection(graph: AppGraph, onRequestPermissions: () -> Unit) {
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    val devices by graph.home.devices.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var city by rememberSaveable { mutableStateOf("") }
    var cityError by remember { mutableStateOf<String?>(null) }
    var feed by remember(settings.home.newsFeeds) { mutableStateOf(settings.home.newsFeeds.firstOrNull().orEmpty()) }

    Panel("Home") {
        Text(
            "Location for weather: " + (settings.home.locationName ?: "not set") +
                if (settings.locationApproximate && settings.home.locationName != null) " (guessed from the time zone)" else "",
        )
        OutlinedButton(onClick = { onRequestPermissions(); graph.detectLocation(force = true) }) { Text("Detect automatically") }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(value = city, onValueChange = { city = it }, label = { Text("Town or city") }, singleLine = true)
            Button(
                enabled = city.isNotBlank(),
                onClick = {
                    scope.launch {
                        cityError = null
                        val place = runCatching { graph.weatherProvider.geocode(city.trim()) }.getOrNull()
                        if (place == null) cityError = "Couldn't find that place."
                        else {
                            graph.settings.update { it.copy(home = it.home.copy(locationName = place.name, latitude = place.latitude, longitude = place.longitude), locationApproximate = false) }
                            city = ""
                        }
                    }
                },
            ) { Text("Set") }
        }
        ErrorText(cityError)
        ToggleRow("Fahrenheit", settings.home.useFahrenheit) { on -> graph.settings.update { it.copy(home = it.home.copy(useFahrenheit = on)) } }

        val rooms = devices.mapNotNull { it.room }.distinct()
        if (rooms.isNotEmpty()) {
            Text("This tablet is in", style = MaterialTheme.typography.titleSmall)
            Text("“Turn on the lights” with no room named means this room.", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = settings.home.defaultRoom == null, onClick = { graph.settings.update { it.copy(home = it.home.copy(defaultRoom = null)) } }, label = { Text("Whole home") })
                for (room in rooms) {
                    FilterChip(selected = settings.home.defaultRoom == room, onClick = { graph.settings.update { it.copy(home = it.home.copy(defaultRoom = room)) } }, label = { Text(room) })
                }
            }
        }

        OutlinedTextField(value = feed, onValueChange = { feed = it.trim() }, label = { Text("News feed (RSS address)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        if (feed != settings.home.newsFeeds.firstOrNull().orEmpty() && feed.startsWith("https://")) {
            TextButton(onClick = { graph.settings.update { it.copy(home = it.home.copy(newsFeeds = listOf(feed))) } }) { Text("Save feed") }
        }

        Spacer(Modifier.height(4.dp))
        OutlinedButton(onClick = { runCatching { context.startActivity(Intent(Settings.ACTION_HOME_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }) {
            Text("Make this the tablet's home screen")
        }
        OutlinedButton(onClick = { runCatching { context.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }) {
            Text("Open tablet settings")
        }
    }
}

@Composable
private fun PrivacySection(graph: AppGraph) {
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    Panel("Privacy") {
        Text("Voice, transcripts and the language model stay on this tablet. Lights are controlled over Bluetooth and the TV over your local network.")
        // Recomputed whenever settings change, because feeds add hosts.
        val hosts = remember(settings) { graph.allowedHosts.sorted() }
        Text("Information lookups can only reach: ${hosts.joinToString(", ")}.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text("Other connections: Casambi's servers when a Casambi network is added, and model downloads you start above.", color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/**
 * Runs the built-in test phrases against a copy of this home and shows how many
 * the assistant gets right and how long it takes. No light or TV is touched.
 */
@Composable
private fun EvaluationSection(graph: AppGraph) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val models by graph.models.states.collectAsStateWithLifecycle()
    var job by remember { mutableStateOf<Job?>(null) }
    var progress by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    var report by remember { mutableStateOf<String?>(null) }
    var note by remember { mutableStateOf<String?>(null) }
    val modelReady = models[ModelCatalog.LLM.id] == ModelState.Ready

    fun run(withModel: Boolean) {
        report = null
        job = scope.launch {
            val real = graph.home.devices.value
            // Without a connected home the sample one still measures speed, just not your names.
            val devices = real.ifEmpty { SampleHome.devices }
            note = if (real.isEmpty()) "No devices are connected, so a sample home was used." else null
            val result: EvalReport = withContext(Dispatchers.Default) {
                val cases = EvalSuite.build(EvalSuite.loadTemplates(), devices)
                EvalRunner(devices, graph.settings.value.home, if (withModel) graph.llm else null).run(cases) { done, total -> progress = done to total }
            }
            val text = result.toText()
            report = text
            runCatching { File(context.filesDir, "eval-report.txt").writeText(text) }
            progress = null
            job = null
        }
    }

    Panel("Check the assistant", "Tries about 180 test requests against a copy of your home and reports accuracy and speed. Lights and the TV are not touched.") {
        val running = job?.isActive == true
        if (running) {
            val p = progress
            if (p != null) {
                LinearProgressIndicator(progress = { p.first.toFloat() / p.second }, modifier = Modifier.fillMaxWidth())
                Text("${p.first} of ${p.second}")
            } else {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text("Loading…")
            }
            TextButton(onClick = { job?.cancel(); job = null; progress = null }) { Text("Stop") }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { run(withModel = false) }) { Text("Simple commands only") }
                Button(enabled = modelReady, onClick = { run(withModel = true) }) { Text("With the language model") }
            }
            if (!modelReady) Text("Download the language model above to test it. That run takes several minutes.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        ErrorText(note)
        val text = report
        if (text != null) {
            OutlinedButton(onClick = {
                val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
                runCatching { context.startActivity(Intent.createChooser(send, "Share report").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }) { Text("Share report") }
            Text(text, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
        }
    }
}
