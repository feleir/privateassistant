package dev.privateassistant.app.ui

import androidx.activity.compose.BackHandler
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.privateassistant.app.AppGraph
import dev.privateassistant.app.diag.DiagnosticsReport
import dev.privateassistant.app.diag.UpdateCheck
import dev.privateassistant.app.models.ModelCatalog
import dev.privateassistant.app.models.ModelSpec
import dev.privateassistant.app.models.ModelState
import dev.privateassistant.assistant.eval.EvalReport
import dev.privateassistant.assistant.eval.EvalRunner
import dev.privateassistant.assistant.eval.EvalSuite
import dev.privateassistant.assistant.eval.SampleHome
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Everyday items first; anything only the installer needs is under Advanced. */
enum class SettingsSection(val title: String) {
    STATUS("Status"), ROUTINES("Routines"), LIGHTS("Lights"), ROOMS("Rooms"), TV("TV"), VOICE("Voice"), TABLET("This tablet"), PRIVACY("Privacy"), ADVANCED("Advanced"),
}

@Composable
fun SettingsScreen(graph: AppGraph, section: SettingsSection, onSection: (SettingsSection) -> Unit, onVoiceSettingChanged: () -> Unit, onRunSetup: () -> Unit) {
    val health = rememberHealth(graph)
    // Back from a section returns to Status, and from Status to Home.
    BackHandler(enabled = section != SettingsSection.STATUS) { onSection(SettingsSection.STATUS) }
    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(Dim.Pad)) {
        Column(Modifier.width(260.dp).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Settings", style = MaterialTheme.typography.headlineMedium, modifier = Modifier.padding(start = 16.dp, bottom = 12.dp).semantics { heading() })
            for (s in SettingsSection.entries) {
                val selected = s == section
                val trouble = health.any { it.section == s && it.isProblem }
                Row(
                    Modifier
                        .fillMaxWidth()
                        .height(Dim.Touch)
                        .clip(RoundedCornerShape(Dim.ControlRadius))
                        .background(if (selected) Ink.Raised else Ink.Background)
                        .focusRing()
                        .clickable(role = Role.Tab) { onSection(s) }
                        .semantics { this.selected = selected }
                        .padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // A bar as well as a fill: the fill alone differs from the page by about 1.3:1.
                    Box(Modifier.width(4.dp).height(28.dp).clip(RoundedCornerShape(2.dp)).background(if (selected) Ink.Text else Color.Transparent))
                    Text(s.title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f).padding(start = 12.dp))
                    if (trouble) Text("Needs attention", style = MaterialTheme.typography.labelSmall, color = Ink.Alert)
                }
            }
        }
        // Each page starts at its top; a cue at the foot says when more lies below (S-06).
        val scroll = key(section) { rememberScrollState() }
        Box(Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(Dim.CardRadius)).background(Ink.Card)) {
        Column(
            Modifier.fillMaxSize().verticalScroll(scroll).padding(Dim.Pad),
            verticalArrangement = Arrangement.spacedBy(Dim.Gap),
        ) {
            Text(section.title, style = MaterialTheme.typography.headlineMedium, modifier = Modifier.semantics { heading() })
            Column(Modifier.widthIn(max = 720.dp), verticalArrangement = Arrangement.spacedBy(Dim.Gap)) {
                when (section) {
                    SettingsSection.STATUS -> StatusPage(graph, health, onSection, onRunSetup)
                    SettingsSection.ROUTINES -> RoutinesPage(graph)
                    SettingsSection.LIGHTS -> LightsSetup(graph)
                    SettingsSection.ROOMS -> RoomsPage(graph)
                    SettingsSection.TV -> TvSetup(graph)
                    SettingsSection.VOICE -> {
                        val settings by graph.settings.settings.collectAsStateWithLifecycle()
                        VoiceSetup(graph, onVoiceSettingChanged)
                        if (settings.voiceEnabled) {
                            HorizontalDivider(color = Ink.Hairline)
                            VoiceOptions(graph)
                        }
                    }
                    SettingsSection.TABLET -> TabletPage(graph)
                    SettingsSection.PRIVACY -> PrivacyPage(graph)
                    SettingsSection.ADVANCED -> AdvancedPage(graph)
                }
            }
        }
        ScrollCue(scroll, Modifier.align(Alignment.BottomCenter), surface = Ink.Card)
        }
    }
}

/** "Is everything working?" on one page: each row says what is wrong in plain words and leads to the fix. */
@Composable
private fun StatusPage(graph: AppGraph, health: List<HealthItem>, onSection: (SettingsSection) -> Unit, onRunSetup: () -> Unit) {
    for (item in health) {
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(Dim.ControlRadius)).background(Ink.Raised).clickable { onSection(item.section) }.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            val (word, color) = when (item.state) {
                HealthItem.State.WORKING -> "Working" to Ink.Timer
                HealthItem.State.WAITING -> "Waiting" to Ink.TextSecondary
                HealthItem.State.NOT_SET_UP -> "Not set up" to Ink.TextSecondary
                HealthItem.State.PROBLEM -> "Problem" to Ink.Alert
            }
            Box(Modifier.size(12.dp).clip(CircleShape).background(color))
            Column(Modifier.weight(1f)) {
                Text(item.name, style = MaterialTheme.typography.titleMedium)
                Note(item.detail)
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(word, style = MaterialTheme.typography.labelLarge, color = color)
                Text("${item.action} ›", style = MaterialTheme.typography.labelMedium, color = Ink.Text)
            }
        }
    }
    DndAccessRow(graph)
    SwitchPressesSection(graph)
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        QuietButton("Run setup again", onClick = onRunSetup)
        ShareDiagnosticsButton(graph, health)
    }
}

/**
 * Builds a plain-text report of versions, every status row, the devices, models and voice, plus this
 * app's recent log, with quoted text, addresses and keys removed, and hands it to the share sheet.
 */
@Composable
private fun ShareDiagnosticsButton(graph: AppGraph, health: List<HealthItem>) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    QuietButton(if (busy) "Preparing…" else "Share diagnostics", enabled = !busy) {
        busy = true
        val rows = health.map { Triple(it.name, it.state.name.lowercase().replace('_', ' '), it.detail) }
        scope.launch {
            val report = withContext(Dispatchers.IO) { DiagnosticsReport.build(DiagnosticsReport.collect(context, graph, rows)) }
            busy = false
            DiagnosticsReport.share(context, report)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TabletPage(graph: AppGraph) {
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    val devices by graph.home.devices.collectAsStateWithLifecycle()
    val context = LocalContext.current
    // While another app is the home screen, that comes first: it is what Status sends people here for.
    val homeFirst = remember { !context.isDefaultHome() }
    val homeScreen: @Composable () -> Unit = {
        SubHeading("Home screen")
        HomeScreenSetup()
        QuietButton("Open the tablet's own settings") { runCatching { context.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }
    }
    if (homeFirst) {
        homeScreen()
        HorizontalDivider(color = Ink.Hairline)
    }

    val rooms = devices.mapNotNull { it.room }.distinct()
    if (rooms.isNotEmpty()) {
        SubHeading("This tablet is in")
        Note("“Turn on the lights” with no room named means this room.")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            for (room in listOf<String?>(null) + rooms) {
                ChoiceChip(room ?: "Whole home", settings.home.defaultRoom == room, { graph.settings.update { it.copy(home = it.home.copy(defaultRoom = room)) } })
            }
        }
        HorizontalDivider(color = Ink.Hairline)
    }
    SubHeading("Appearance")
    Note("Only the mood changes. In every theme a lit room is a filled amber card, a room that is off is an outline, and problems are spelled out in words.")
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        val night = Palettes.all.firstOrNull { it.key == settings.nightTheme && !it.isLight } ?: Palettes.Midnight
        ThemeSwatch("Automatic", "Light in daylight, dark when it gets dark.", Palettes.Paper, night, settings.theme == Palettes.AUTO, Modifier.weight(1f)) {
            graph.settings.update { it.copy(theme = Palettes.AUTO) }
        }
        for (palette in Palettes.all) {
            ThemeSwatch(palette.name, palette.description, palette, null, settings.theme == palette.key, Modifier.weight(1f)) {
                // Automatic uses whichever dark theme the household picked last.
                graph.settings.update { it.copy(theme = palette.key, nightTheme = if (palette.isLight) it.nightTheme else palette.key) }
            }
        }
    }
    SubHeading("Home layout")
    Note("What Home puts first. Every layout has the same rooms, scenes, timers and lists; brightness is always one tap away in a room.")
    val homeLayout = HomeLayout.fromKey(settings.homeLayout)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        for (layout in HomeLayout.entries) {
            ChoiceChip(layout.label, homeLayout == layout, { graph.settings.update { it.copy(homeLayout = layout.key) } })
        }
    }
    Note(homeLayout.description)
    HorizontalDivider(color = Ink.Hairline)
    SubHeading("Weather")
    WeatherSetup(graph)
    ToggleRow("Fahrenheit", settings.home.useFahrenheit) { on -> graph.settings.update { it.copy(home = it.home.copy(useFahrenheit = on)) } }
    HorizontalDivider(color = Ink.Hairline)
    SubHeading("When idle")
    Note("After Android's screen timeout the tablet shows its screen saver while charging. A touch brings the dashboard back; so do the wake phrase and a ringing alarm. From 22:00 to 07:00 the dashboard is dimmer too.")
    ScreenSaverSetup()
    if (!homeFirst) {
        HorizontalDivider(color = Ink.Hairline)
        homeScreen()
    }
}

@Composable
private fun PrivacyPage(graph: AppGraph) {
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    Text(PRIVACY_STATEMENT, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.widthIn(max = Dim.Measure))
    SubHeading("What uses the internet")
    val hosts = remember(settings) { graph.allowedHosts.sorted() }
    for ((what, where) in listOf(
        "Weather: the position of your town, its name if you typed one, and the name of any place you ask about, such as “weather in Paris”" to "api.open-meteo.com, geocoding-api.open-meteo.com",
        "News headlines: BBC News unless you change the feed under Advanced. Fetched only when you ask for the news" to hosts.filterNot { "open-meteo" in it }.joinToString(", ").ifEmpty { "none" },
        "Lights: once, when a Casambi network is added, to fetch its keys" to "api.casambi.com",
        "Downloads you start: speech models, voice, language model" to "github.com, huggingface.co and the download servers they hand over to",
        "Check for updates: only when you press the button under Advanced. Asks for the latest release of ${settings.updateRepository}" to UpdateCheck.HOST,
        "“Use this tablet's location”: Android's own location service, run by Amazon or Google, not this app" to "the tablet's operating system",
    )) {
        Column {
            Text(what, style = MaterialTheme.typography.bodyLarge)
            Text(where, style = MaterialTheme.typography.bodySmall, color = Ink.TextSecondary, fontFamily = FontFamily.Monospace)
        }
    }
    Note("Weather and news requests are refused by the app itself unless they go to the addresses above. While the microphone is in use, the bar at the bottom of every screen says “Mic on”, and Android shows its own indicator.")
    SubHeading("The tablet itself")
    Note("The tablet's own software, from Amazon and including Alexa, sends its own data independently of this app, and this app cannot stop it. Turn off Alexa hands-free in the tablet's settings so it is not also listening.")
    Note("Nothing from this app is included in the tablet's backups or copied to a new device.")
    HorizontalDivider(color = Ink.Hairline)
    PinSettings(graph)
}

@Composable
private fun AdvancedPage(graph: AppGraph) {
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    Note("For whoever set this tablet up. The language model is here too: it is a 2.6 GB download that lets the assistant handle requests beyond simple commands.")

    SubHeading("Wake phrase sensitivity")
    var sensitivity by remember(settings.wakeSensitivity) { mutableStateOf(1f - settings.wakeSensitivity) }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Strict", style = MaterialTheme.typography.bodySmall, color = Ink.TextSecondary)
        Slider(
            value = sensitivity,
            onValueChange = { sensitivity = it },
            onValueChangeFinished = {
                graph.settings.update { it.copy(wakeSensitivity = 1f - sensitivity) }
                graph.voice.restart()
            },
            modifier = Modifier.weight(1f),
        )
        Text("Sensitive", style = MaterialTheme.typography.bodySmall, color = Ink.TextSecondary)
    }
    HorizontalDivider(color = Ink.Hairline)
    ModelFiles(graph)
    HorizontalDivider(color = Ink.Hairline)

    SubHeading("News feed")
    var feed by remember(settings.home.newsFeeds) { mutableStateOf(settings.home.newsFeeds.firstOrNull().orEmpty()) }
    OutlinedTextField(value = feed, onValueChange = { feed = it.trim() }, label = { Text("Feed address (RSS or Atom, https)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
    if (feed != settings.home.newsFeeds.firstOrNull().orEmpty() && feed.startsWith("https://")) {
        QuietButton("Save feed") { graph.settings.update { it.copy(home = it.home.copy(newsFeeds = listOf(feed))) } }
    }
    HorizontalDivider(color = Ink.Hairline)
    Evaluation(graph)
    HorizontalDivider(color = Ink.Hairline)
    ToggleRow("Run the language model on the graphics chip", settings.llmUseGpu, "Can be faster, but some tablets give wrong answers on it. Off by default; check with Check the assistant before relying on it.") { on ->
        graph.settings.update { it.copy(llmUseGpu = on) }
        scope.launch { graph.llm.unload() }
    }
    HorizontalDivider(color = Ink.Hairline)
    ToggleRow("Use the language model's older command format", settings.llmNativeTools, "For finding problems only. The older format is slower, takes longer to get ready and uses more memory. Off by default.") { on ->
        graph.settings.update { it.copy(llmNativeTools = on) }
    }
    HorizontalDivider(color = Ink.Hairline)
    ToggleRow(
        "Word replies with a small model", settings.replyWithSmallModel,
        "Off: the assistant says the tools' own sentences, such as \"Kitchen off. Timer set for 10 minutes.\" On: a small model on the tablet joins and smooths them, " +
            "and says the tools' sentences whenever its wording adds anything they did not say or takes too long. Needs the reply model below. Off by default.",
    ) { on ->
        graph.settings.update { it.copy(replyWithSmallModel = on) }
        scope.launch { if (on) graph.replyWriter.warmUp() else graph.replyEngine.unload() }
    }
    HorizontalDivider(color = Ink.Hairline)
    ToggleRow(
        "Answer general questions", settings.answerGeneralQuestions,
        "Off: questions the home can't answer get a short list of what the assistant can do. On: the large language model answers them from its own knowledge; it needs the language model download. Off by default.",
    ) { on ->
        graph.settings.update { it.copy(answerGeneralQuestions = on) }
    }
    HorizontalDivider(color = Ink.Hairline)
    ToggleRow("Only act on lights and scenes you named", settings.vetoUnnamedTargets, "Stops the language model guessing which lights you meant. On by default; it may now and then ask you to say the room.") { on ->
        graph.settings.update { it.copy(vetoUnnamedTargets = on) }
    }
    HorizontalDivider(color = Ink.Hairline)
    UpdateCheckSection(graph)
}

/** Asks api.github.com for the latest release, only when the button is pressed. Never in the background. */
@Composable
private fun UpdateCheckSection(graph: AppGraph) {
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var checking by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<UpdateCheck.Result?>(null) }
    var repo by remember(settings.updateRepository) { mutableStateOf(settings.updateRepository) }
    val info = remember { runCatching { context.packageManager.getPackageInfo(context.packageName, 0) }.getOrNull() }
    val installedName = info?.versionName ?: "0"
    val installedCode = info?.longVersionCode ?: 0L

    SubHeading("Check for updates")
    Note("Installed: version $installedName ($installedCode). Asks GitHub (${UpdateCheck.HOST}) once, when you press the button. Nothing is downloaded or installed by itself.")
    OutlinedTextField(value = repo, onValueChange = { repo = it.trim() }, label = { Text("GitHub repository (owner/name)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        QuietButton(if (checking) "Checking…" else "Check for updates", enabled = !checking) {
            if (repo != settings.updateRepository && UpdateCheck.isValidRepository(repo)) graph.settings.update { it.copy(updateRepository = repo) }
            checking = true
            result = null
            val asked = repo
            scope.launch {
                result = withContext(Dispatchers.IO) { UpdateCheck.check(asked, installedName, installedCode) }
                checking = false
            }
        }
        if (repo != UpdateCheck.DEFAULT_REPOSITORY) TextButton(onClick = { repo = UpdateCheck.DEFAULT_REPOSITORY }) { Text("Use the default") }
    }
    when (val r = result) {
        is UpdateCheck.Result.Newer -> {
            Text("Version ${r.version} is available.", style = MaterialTheme.typography.bodyLarge)
            BigButton("Open the release page") {
                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(r.pageUrl)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }
        }
        is UpdateCheck.Result.UpToDate -> Text("Up to date. The latest release is ${r.latest}.", style = MaterialTheme.typography.bodyLarge, color = Ink.Timer)
        UpdateCheck.Result.NotFound -> Problem("GitHub found no release for $repo. The repository may be private (this check cannot see private ones), misspelt, or have no releases yet.")
        is UpdateCheck.Result.Failed -> Problem(r.reason)
        null -> {}
    }
}

@Composable
private fun ModelFiles(graph: AppGraph) {
    val states by graph.models.states.collectAsStateWithLifecycle()
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var importing by remember { mutableStateOf<ModelSpec?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val spec = importing
        if (uri != null && spec != null) scope.launch { graph.models.import(spec) { context.contentResolver.openInputStream(uri) ?: error("Cannot open file") } }
        importing = null
    }
    SubHeading("Downloaded files")
    Note("Fetched once from GitHub and Hugging Face, then used offline.")
    for (spec in ModelCatalog.all) {
        val state = states[spec.id] ?: ModelState.Missing
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.weight(1f)) {
                    Text("${spec.title} · ${if (spec.sizeMb >= 1000) "%.1f GB".format(spec.sizeMb / 1000f) else "${spec.sizeMb} MB"}", style = MaterialTheme.typography.bodyLarge)
                    Note(spec.purpose)
                }
                when (state) {
                    ModelState.Ready -> PinConfirmButton(graph, "Remove", "Remove ${spec.title.lowercase()}? It can be downloaded again.", "Remove") { graph.models.delete(spec) }
                    is ModelState.Downloading -> TextButton(onClick = { graph.models.cancel(spec) }) { Text("Cancel") }
                    else -> {
                        TextButton(onClick = { importing = spec; picker.launch(arrayOf("*/*")) }) { Text("From file") }
                        QuietButton(if (state is ModelState.Failed) "Retry" else "Download") { graph.models.download(spec) }
                    }
                }
            }
            when (state) {
                is ModelState.Downloading -> {
                    val fraction = state.fraction
                    if (fraction != null && !state.unpacking) {
                        LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth().height(8.dp))
                        Note("${(fraction * spec.sizeMb).toInt()} of ${spec.sizeMb} MB")
                    } else {
                        LinearProgressIndicator(Modifier.fillMaxWidth().height(8.dp))
                        Note(if (state.verifying) "Checking the file…" else if (state.unpacking) "Unpacking…" else "Starting…")
                    }
                }
                is ModelState.Failed -> Problem(state.reason)
                ModelState.Ready -> Text("Installed", style = MaterialTheme.typography.bodySmall, color = Ink.Timer)
                ModelState.Missing -> {}
            }
        }
    }
    var url by remember(settings.llmUrl) { mutableStateOf(settings.llmUrl ?: ModelCatalog.LLM.url) }
    OutlinedTextField(value = url, onValueChange = { url = it.trim() }, label = { Text("Language model download address") }, singleLine = true, modifier = Modifier.fillMaxWidth())
    if (url != (settings.llmUrl ?: ModelCatalog.LLM.url)) {
        QuietButton("Save address") { graph.settings.update { it.copy(llmUrl = url.takeIf { u -> u != ModelCatalog.LLM.url }) } }
    }
}

/** Runs the built-in test phrases against a copy of this home. No light or TV is touched. */
@Composable
private fun Evaluation(graph: AppGraph) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val models by graph.models.states.collectAsStateWithLifecycle()
    var job by remember { mutableStateOf<Job?>(null) }
    var progress by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    var report by remember { mutableStateOf<String?>(null) }
    var note by remember { mutableStateOf<String?>(null) }
    var skipUnderstanding by remember { mutableStateOf(false) }
    val modelReady = models[ModelCatalog.LLM.id] == ModelState.Ready

    fun run(withModel: Boolean) {
        report = null
        job = scope.launch {
            val real = graph.home.devices.value
            val devices = real.ifEmpty { SampleHome.devices }
            note = if (real.isEmpty()) "No devices are connected, so a sample home was used." else null
            val result: EvalReport = withContext(Dispatchers.Default) {
                val cases = EvalSuite.build(EvalSuite.loadTemplates(), devices)
                // The engine's own speed figures are only collected during model runs.
                if (withModel) graph.llm.setBenchmark(true)
                try {
                    EvalRunner(devices, graph.settings.value.home, if (withModel) graph.llm else null, skipUnderstanding = withModel && skipUnderstanding, understanding = graph.understanding)
                        .run(cases) { done, total -> progress = done to total }
                } finally {
                    if (withModel) graph.llm.setBenchmark(false)
                }
            }
            val text = result.toText()
            report = text
            runCatching { File(context.filesDir, "eval-report.txt").writeText(text) }
            progress = null
            job = null
        }
    }

    SubHeading("Check the assistant")
    Note("Tries about 230 test requests, follow-ups and undo included, against a copy of your home and reports accuracy and speed. Lights and the TV are not touched.")
    if (job?.isActive == true) {
        val p = progress
        if (p != null) {
            LinearProgressIndicator(progress = { p.first.toFloat() / p.second }, modifier = Modifier.fillMaxWidth().height(8.dp))
            Note("${p.first} of ${p.second}")
        } else LinearProgressIndicator(Modifier.fillMaxWidth().height(8.dp))
        TextButton(onClick = { job?.cancel(); job = null; progress = null }) { Text("Stop") }
    } else {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            QuietButton("Simple commands only") { run(withModel = false) }
            QuietButton("With the language model", enabled = modelReady) { run(withModel = true) }
        }
        if (!modelReady) Note("Download the language model above to test it. That run takes several minutes.")
        else ToggleRow("Skip the command model", skipUnderstanding, "Send every test request to the language model, to judge it on all of them. Takes much longer.") { skipUnderstanding = it }
    }
    Problem(note)
    val text = report
    if (text != null) {
        QuietButton("Share report") {
            val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
            runCatching { context.startActivity(Intent.createChooser(send, "Share report").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
        Text(text, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
    }
}

/** A small picture of a theme: its background, a card, a lit room and its accents, so the choice is made by eye. */
@Composable
private fun ThemeSwatch(name: String, description: String, palette: Palette, second: Palette?, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Column(
        modifier
            .clip(RoundedCornerShape(Dim.ControlRadius))
            .background(Ink.Raised)
            .then(if (selected) Modifier.border(3.dp, Ink.Text, RoundedCornerShape(Dim.ControlRadius)) else Modifier)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(Modifier.fillMaxWidth().height(72.dp).clip(RoundedCornerShape(12.dp))) {
            for (p in listOfNotNull(palette, second)) {
                Row(Modifier.weight(1f).fillMaxHeight().background(Color(p.background)).padding(8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Box(Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(8.dp)).background(Color(p.lightOn)))
                    Box(Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(8.dp)).background(Color(p.card)).border(2.dp, Color(p.outline), RoundedCornerShape(8.dp)))
                    if (second == null) {
                        Column(Modifier.width(14.dp).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            for (c in listOf(p.assistant, p.timer, p.alert)) Box(Modifier.weight(1f).fillMaxWidth().clip(CircleShape).background(Color(c)))
                        }
                    }
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            // The tick is decoration for a screen reader: the card already announces "selected".
            if (selected) Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(20.dp))
            Text(name, style = MaterialTheme.typography.titleMedium)
        }
        Text(description, style = MaterialTheme.typography.bodySmall, color = Ink.TextSecondary)
    }
}
