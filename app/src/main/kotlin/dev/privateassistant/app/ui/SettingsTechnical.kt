package dev.privateassistant.app.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.privateassistant.app.AppGraph
import dev.privateassistant.app.diag.UpdateCheck
import dev.privateassistant.app.models.ModelCatalog
import dev.privateassistant.app.models.ModelSpec
import dev.privateassistant.app.models.ModelState
import dev.privateassistant.assistant.eval.EvalReport
import dev.privateassistant.assistant.eval.EvalRunner
import dev.privateassistant.assistant.eval.EvalSuite
import dev.privateassistant.assistant.eval.SampleHome
import dev.privateassistant.core.NewsFeeds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

// Tablet & privacy's own pages: Privacy (to read), Downloads, and Advanced (for whoever set the tablet up).

@Composable
internal fun PrivacyPage(graph: AppGraph) {
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    Text(PRIVACY_STATEMENT, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.widthIn(max = Dim.Measure))
    // General questions by lookup (GeneralQuestions): the one switch here, since it is what sends a question out.
    RowGroup {
        SwitchRow(LOOK_UP_ONLINE_TITLE, settings.lookUpOnline, LOOK_UP_ONLINE_HINT) { on -> graph.settings.update { it.withLookupChoice(on) } }
    }
    SubHeading("What uses the internet")
    val hosts = remember(settings) { graph.allowedHosts.sorted() }
    for ((what, where) in listOf(
        "Weather: the position of your town, its name if you typed one, and the name of any place you ask about, such as “weather in Paris”" to "api.open-meteo.com, geocoding-api.open-meteo.com",
        "News headlines: ${NewsFeeds.byUrl(settings.home.newsFeeds.firstOrNull())?.name ?: "the feed you entered"}, chosen under Advanced. Fetched only when you ask for the news" to hosts.filterNot { "open-meteo" in it }.joinToString(", ").ifEmpty { "none" },
        "General questions, only with “$LOOK_UP_ONLINE_TITLE” on (${if (settings.lookUpOnline) "on" else "off"}): the words of the question, nothing about you or your home" to "en.wikipedia.org",
        "Lights: once, when a Casambi network is added, to fetch its keys" to "api.casambi.com",
        "Downloads you start: speech models, voice, the reply model" to "github.com, huggingface.co and the download servers they hand over to",
        "Check for updates: only when you press the button under Advanced. Asks for the latest release of ${settings.updateRepository}" to UpdateCheck.HOST,
        "“Use this tablet's location”: Android's own location service, run by Amazon or Google, not this app" to "the tablet's operating system",
    )) {
        Column {
            Text(what, style = MaterialTheme.typography.bodyLarge)
            Text(where, style = MaterialTheme.typography.bodySmall, color = Ink.TextSecondary, fontFamily = FontFamily.Monospace)
        }
    }
    Note("Weather and news requests are refused by the app itself unless they go to the addresses above. While the microphone is in use, the bar at the bottom of every screen says “Mic on”, and Android shows its own indicator.")
    SubHeading("On your home network only")
    Note(
        "The TV remote talks to the TV over Wi-Fi. “What's playing” (Settings → TV, ${if (settings.tvPlaybackLink) "on" else "off"}) " +
            "uses the TV's debugging connection to run one command, which lists what is playing or paused; it cannot send keys or change " +
            "anything on the TV, and what it reads stays on this tablet." +
            (if (settings.samsungPaired) " TV sound (Settings → TV) sends volume and mute to the Samsung TV and reads its volume, over Wi-Fi; to find it when its address changes, it asks the Wi-Fi which Samsung TVs are there." else ""),
    )
    SubHeading("The tablet itself")
    Note("The tablet's own software, from Amazon and including Alexa, sends its own data independently of this app, and this app cannot stop it. Turn off Alexa hands-free in the tablet's settings so it is not also listening.")
    Note("Nothing from this app is included in the tablet's backups or copied to a new device.")
}

@Composable
internal fun AdvancedPage(graph: AppGraph) {
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    SubHeading("Language model")
    RowGroup {
        SwitchRow("Only act on lights and scenes you named", settings.vetoUnnamedTargets, "Stops it guessing which lights you meant; it may ask for the room.") { on ->
            graph.settings.update { it.copy(vetoUnnamedTargets = on) }
        }
        RowGap()
        SwitchRow("Word replies with the talker", settings.replyWithSmallModel, "Joins the tools' own sentences into a natural reply, about a second later. Needs the talker model download.") { on ->
            graph.settings.update { it.copy(replyWithSmallModel = on) }
        }
    }

    Evaluation(graph)

    NewsFeedSection(graph)

    UpdateCheckSection(graph)
}

/** Language tag → the name the list is headed with, in that language. */
private val FEED_LANGUAGES = mapOf("en" to "English", "es-ES" to "Español (España)")

/**
 * The news feed: a publisher from [NewsFeeds], grouped by language, or a custom address checked as before. A stored
 * address that is one of the list shows as that entry; any other shows as Custom, with its address in the field.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NewsFeedSection(graph: AppGraph) {
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    val stored = settings.home.newsFeeds.firstOrNull().orEmpty()
    val listed = NewsFeeds.byUrl(stored)
    // Custom stays open once chosen, even before an address is saved.
    var custom by remember(stored) { mutableStateOf(listed == null) }
    fun use(url: String) = graph.settings.update { it.copy(home = it.home.copy(newsFeeds = listOf(url))) }

    SubHeading("News feed")
    for ((language, feeds) in NewsFeeds.byLanguage) {
        Text(FEED_LANGUAGES[language] ?: language, style = MaterialTheme.typography.titleSmall, color = Ink.TextSecondary, modifier = Modifier.semantics { heading() })
        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            for (feed in feeds) ChoiceChip(feed.name, !custom && listed == feed, { custom = false; use(feed.url) })
        }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        ChoiceChip("Custom address…", custom, { custom = true })
    }
    if (custom) {
        var feed by remember(stored) { mutableStateOf(if (listed == null) stored else "") }
        OutlinedTextField(value = feed, onValueChange = { feed = it.trim() }, label = { Text("Feed address (RSS or Atom, https)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        if (feed != stored && NewsFeeds.isValidCustom(feed)) QuietButton("Save feed") { use(feed) }
    }
    Note("Headlines are fetched from the feed only when you ask for the news.")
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
    Note("Version $installedName ($installedCode). Asks GitHub only when you press the button; nothing installs by itself.")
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

private fun ModelSpec.size(): String = if (sizeMb >= 1000) "%.1f GB".format(sizeMb / 1000f) else "$sizeMb MB"

/** "4 of 6 installed", for the Downloads row. */
@Composable
internal fun downloadsSummary(graph: AppGraph): String {
    val states by graph.models.states.collectAsStateWithLifecycle()
    val ready = ModelCatalog.all.count { states[it.id] == ModelState.Ready }
    return if (ready == ModelCatalog.all.size) "All installed" else "$ready of ${ModelCatalog.all.size} installed"
}

/** Settings → Tablet & privacy → Downloads: each file, its size and state, and one action. Removing is not a warning. */
@Composable
internal fun DownloadsPage(graph: AppGraph) {
    val states by graph.models.states.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var importing by remember { mutableStateOf<ModelSpec?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val spec = importing
        if (uri != null && spec != null) scope.launch { graph.models.import(spec) { context.contentResolver.openInputStream(uri) ?: error("Cannot open file") } }
        importing = null
    }
    Note("Fetched once from GitHub and Hugging Face, then used offline.")
    RowGroup {
        ModelCatalog.all.forEachIndexed { i, spec ->
            if (i > 0) RowGap()
            val state = states[spec.id] ?: ModelState.Missing
            val value = when (state) {
                ModelState.Ready -> "Installed"
                is ModelState.Downloading -> null
                is ModelState.Failed -> "Stopped"
                ModelState.Missing -> null
            }
            ValueRow("${spec.title} · ${spec.size()}", value, spec.purpose) {
                when (state) {
                    ModelState.Ready -> PinConfirmButton(graph, "Remove", "Remove ${spec.title.lowercase()}? It can be downloaded again.", "Remove", quiet = true) { graph.models.delete(spec) }
                    is ModelState.Downloading -> TextButton(onClick = { graph.models.cancel(spec) }) { Text("Cancel") }
                    else -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { importing = spec; picker.launch(arrayOf("*/*")) }) { Text("From file") }
                        QuietButton(if (state is ModelState.Failed) "Retry" else "Download") { graph.models.download(spec) }
                    }
                }
            }
            when (state) {
                is ModelState.Downloading -> Column(Modifier.fillMaxWidth().padding24(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    val fraction = state.fraction
                    if (fraction != null && !state.unpacking) {
                        LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth().height(8.dp))
                        Note("${(fraction * spec.sizeMb).toInt()} of ${spec.sizeMb} MB")
                    } else {
                        LinearProgressIndicator(Modifier.fillMaxWidth().height(8.dp))
                        Note(if (state.verifying) "Checking the file…" else if (state.unpacking) "Unpacking…" else "Starting…")
                    }
                }
                is ModelState.Failed -> Column(Modifier.padding24()) { Problem(state.reason) }
                else -> {}
            }
        }
    }
}

/** Under a row in a [RowGroup]: lined up with the row's text. */
private fun Modifier.padding24(): Modifier = padding(start = 24.dp, end = 24.dp, bottom = 12.dp)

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
    val modelReady = models[ModelCatalog.COMMAND.id] == ModelState.Ready && graph.llm.isAvailable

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
    Note("About 230 test requests against a copy of your home; lights and the TV are not touched.")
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
        if (!modelReady) Note("Install the fast language model under Downloads to test it. That run takes a few minutes.")
        else ToggleRow("Skip the command model", skipUnderstanding, "Every request goes to the language model. Takes much longer.") { skipUnderstanding = it }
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
