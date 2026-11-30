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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.privateassistant.app.AppGraph
import dev.privateassistant.app.R
import dev.privateassistant.app.diag.UpdateCheck
import dev.privateassistant.app.models.ModelSpec
import dev.privateassistant.app.models.ModelState
import dev.privateassistant.assistant.WikipediaSearch
import dev.privateassistant.assistant.eval.EvalReport
import dev.privateassistant.assistant.eval.EvalRunner
import dev.privateassistant.assistant.eval.EvalSuite
import dev.privateassistant.assistant.eval.SampleHome
import dev.privateassistant.casambi.CasambiCloud
import dev.privateassistant.core.AllowlistHttp
import dev.privateassistant.core.NewsFeeds
import dev.privateassistant.core.watch.WatchmodeClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

// Tablet & privacy's own pages: Privacy (to read), Downloads, and Advanced (for whoever set the tablet up).

@Composable
internal fun PrivacyPage(graph: AppGraph, onSection: (SettingsSection) -> Unit = {}) {
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    val lookUpTitle = stringResource(R.string.setup_look_up_online_title)
    Text(stringResource(R.string.setup_privacy_statement, lookUpTitle), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.widthIn(max = Dim.Measure))
    // General questions by lookup (GeneralQuestions): the one switch here, since it is what sends a question out.
    RowGroup {
        SwitchRow(lookUpTitle, settings.lookUpOnline, stringResource(R.string.setup_look_up_online_hint)) { on -> graph.settings.update { it.withLookupChoice(on) } }
    }
    SubHeading(stringResource(R.string.settingstech_what_uses_internet))
    // The news feeds' hosts: what the information lookups may reach besides the weather service.
    val newsHosts = remember(settings) { (graph.allowedHosts - AllowlistHttp.WEATHER_HOSTS).sorted() }
    // The addresses are written as they are, in every language, from the constants the requests are made with.
    for ((what, where) in listOf(
        stringResource(R.string.settingstech_internet_weather) to AllowlistHttp.WEATHER_HOSTS.joinToString(", "),
        stringResource(R.string.settingstech_internet_news, NewsFeeds.byUrl(settings.home.newsFeeds.firstOrNull())?.name ?: stringResource(R.string.settingstech_feed_you_entered)) to
            newsHosts.joinToString(", ").ifEmpty { stringResource(R.string.settingstech_hosts_none) },
        stringResource(R.string.settingstech_internet_lookup, lookUpTitle, stringResource(if (settings.lookUpOnline) R.string.settingstech_on else R.string.settingstech_off)) to WikipediaSearch.HOST,
        // What to watch (docs/TV.md): Watchmode with the household's key, in a header. No posters, so no image host.
        stringResource(R.string.watch_privacy_row, stringResource(if (settings.watchOnline) R.string.settingstech_on else R.string.settingstech_off)) to WatchmodeClient.HOST,
        stringResource(R.string.settingstech_internet_lights) to CasambiCloud.HOST,
        stringResource(R.string.settingstech_internet_downloads) to stringResource(R.string.settingstech_internet_downloads_where),
        stringResource(R.string.settingstech_internet_updates, settings.updateRepository) to UpdateCheck.HOST,
        stringResource(R.string.settingstech_internet_location) to stringResource(R.string.settingstech_internet_location_where),
    )) {
        Column {
            Text(what, style = MaterialTheme.typography.bodyLarge)
            Text(where, style = MaterialTheme.typography.bodySmall, color = Ink.TextSecondary, fontFamily = FontFamily.Monospace)
        }
    }
    Note(stringResource(R.string.settingstech_refused_note))
    SubHeading(stringResource(R.string.settingstech_home_network_only))
    val playing = stringResource(if (settings.tvPlaybackLink) R.string.settingstech_on else R.string.settingstech_off)
    Note(
        if (settings.samsungPaired) stringResource(R.string.settingstech_home_network_samsung, playing)
        else stringResource(R.string.settingstech_home_network, playing),
    )
    SubHeading(stringResource(R.string.settingstech_tablet_itself))
    Note(stringResource(R.string.settingstech_tablet_software))
    Note(stringResource(R.string.settingstech_no_backups))
    // The licences of everything in the app that is not ours, and where the source is (LicencesPage).
    RowGroup {
        NavRow(SettingsSection.LICENCES.title, null, hint = stringResource(R.string.settingstech_licences_hint)) { onSection(SettingsSection.LICENCES) }
    }
}

@Composable
internal fun AdvancedPage(graph: AppGraph, onSection: (SettingsSection) -> Unit = {}) {
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    val takes by graph.speechTest.saved.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { graph.speechTest.refresh() }
    SubHeading(stringResource(R.string.settingstech_language_model))
    RowGroup {
        SwitchRow(stringResource(R.string.settingstech_veto), settings.vetoUnnamedTargets, stringResource(R.string.settingstech_veto_hint)) { on ->
            graph.settings.update { it.copy(vetoUnnamedTargets = on) }
        }
        RowGap()
        SwitchRow(stringResource(R.string.settingstech_talker), settings.replyWithSmallModel, stringResource(R.string.settingstech_talker_hint)) { on ->
            graph.settings.update { it.copy(replyWithSmallModel = on) }
        }
    }

    Evaluation(graph)

    // The owner's own voice, to compare the recognisers (docs/TESTING.md).
    RowGroup {
        NavRow(
            SettingsSection.SPEECH_TEST.title,
            if (takes > 0) pluralStringResource(R.plurals.speechtest_takes_kept, takes, takes) else null,
            hint = stringResource(R.string.settingstech_speech_test_hint),
        ) { onSection(SettingsSection.SPEECH_TEST) }
    }

    NewsFeedSection(graph)

    UpdateCheckSection(graph)
}

/** Language tag → the name the list is headed with, in that language: endonyms, the same in every language, so not resources. */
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

    SubHeading(stringResource(R.string.settingstech_news_feed))
    for ((language, feeds) in NewsFeeds.byLanguage) {
        Text(FEED_LANGUAGES[language] ?: language, style = MaterialTheme.typography.titleSmall, color = Ink.TextSecondary, modifier = Modifier.semantics { heading() })
        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            for (feed in feeds) ChoiceChip(feed.name, !custom && listed == feed, { custom = false; use(feed.url) })
        }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        ChoiceChip(stringResource(R.string.settingstech_custom_address), custom, { custom = true })
    }
    if (custom) {
        var feed by remember(stored) { mutableStateOf(if (listed == null) stored else "") }
        OutlinedTextField(value = feed, onValueChange = { feed = it.trim() }, label = { Text(stringResource(R.string.settingstech_feed_address)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
        if (feed != stored && NewsFeeds.isValidCustom(feed)) QuietButton(stringResource(R.string.settingstech_save_feed)) { use(feed) }
    }
    Note(stringResource(R.string.settingstech_feed_note))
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

    SubHeading(stringResource(R.string.settingstech_check_updates))
    Note(stringResource(R.string.settingstech_version, installedName, installedCode))
    OutlinedTextField(value = repo, onValueChange = { repo = it.trim() }, label = { Text(stringResource(R.string.settingstech_repository)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        QuietButton(stringResource(if (checking) R.string.settingstech_checking else R.string.settingstech_check_updates), enabled = !checking) {
            if (repo != settings.updateRepository && UpdateCheck.isValidRepository(repo)) graph.settings.update { it.copy(updateRepository = repo) }
            checking = true
            result = null
            val asked = repo
            scope.launch {
                result = withContext(Dispatchers.IO) { UpdateCheck.check(asked, installedName, installedCode) }
                checking = false
            }
        }
        if (repo != UpdateCheck.DEFAULT_REPOSITORY) TextButton(onClick = { repo = UpdateCheck.DEFAULT_REPOSITORY }) { Text(stringResource(R.string.settingstech_use_default)) }
    }
    when (val r = result) {
        is UpdateCheck.Result.Newer -> {
            Text(stringResource(R.string.settingstech_newer, r.version), style = MaterialTheme.typography.bodyLarge)
            BigButton(stringResource(R.string.settingstech_open_release)) {
                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(r.pageUrl)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }
        }
        is UpdateCheck.Result.UpToDate -> Text(stringResource(R.string.settingstech_up_to_date, r.latest), style = MaterialTheme.typography.bodyLarge, color = Ink.Timer)
        UpdateCheck.Result.NotFound -> Problem(stringResource(R.string.settingstech_no_release, repo))
        is UpdateCheck.Result.Failed -> Problem(stringResource(r.reason, *r.args.toTypedArray()))
        null -> {}
    }
}

@Composable
internal fun ModelSpec.size(): String = if (sizeMb >= 1000) stringResource(R.string.settingstech_size_gb, sizeMb / 1000f) else stringResource(R.string.settingstech_size_mb, sizeMb)

/** "4 of 6 installed", for the Downloads row. */
@Composable
internal fun downloadsSummary(graph: AppGraph): String {
    val states by graph.models.states.collectAsStateWithLifecycle()
    val all = graph.packModels.all
    val ready = all.count { states[it.id] == ModelState.Ready }
    return if (ready == all.size) stringResource(R.string.settingstech_all_installed) else stringResource(R.string.settingstech_some_installed, ready, all.size)
}

/**
 * Settings → Tablet & privacy → Downloads: each file, its size and state, and one action. Removing is not a warning.
 * The files are the household language's ([AppGraph.packModels], docs/ADDING-A-LANGUAGE.md §2.4): a tablet has one
 * language's set, so the page has no grouping by language.
 */
@Composable
internal fun DownloadsPage(graph: AppGraph) {
    val states by graph.models.states.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var importing by remember { mutableStateOf<ModelSpec?>(null) }
    val cannotOpen = stringResource(R.string.settingstech_cannot_open_file)
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val spec = importing
        if (uri != null && spec != null) scope.launch { graph.models.import(spec) { context.contentResolver.openInputStream(uri) ?: error(cannotOpen) } }
        importing = null
    }
    Note(stringResource(R.string.settingstech_downloads_note))
    RowGroup {
        graph.packModels.all.forEachIndexed { i, spec ->
            if (i > 0) RowGap()
            val state = states[spec.id] ?: ModelState.Missing
            val value = when (state) {
                ModelState.Ready -> stringResource(R.string.settingstech_installed)
                is ModelState.Downloading -> null
                is ModelState.Failed -> stringResource(R.string.settingstech_stopped)
                ModelState.Missing -> null
            }
            ValueRow("${stringResource(spec.titleRes)} · ${spec.size()}", value, stringResource(spec.purposeRes)) {
                when (state) {
                    ModelState.Ready -> PinConfirmButton(graph, stringResource(R.string.settingstech_remove), stringResource(R.string.settingstech_remove_question, stringResource(spec.titleRes).lowercase()), stringResource(R.string.settingstech_remove), quiet = true) { graph.models.delete(spec) }
                    is ModelState.Downloading -> TextButton(onClick = { graph.models.cancel(spec) }) { Text(stringResource(R.string.settingstech_cancel)) }
                    else -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { importing = spec; picker.launch(arrayOf("*/*")) }) { Text(stringResource(R.string.settingstech_from_file)) }
                        QuietButton(stringResource(if (state is ModelState.Failed) R.string.settingstech_retry else R.string.settingstech_download)) { graph.models.download(spec) }
                    }
                }
            }
            // A notice the model's licence asks for (FunctionGemma: the Gemma Terms of Use), whatever its state.
            spec.notice?.let { notice ->
                Column(Modifier.padding24()) {
                    Note(stringResource(notice.textRes))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (link in notice.links) {
                            TextButton(onClick = { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link.url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }) {
                                Text(stringResource(link.labelRes))
                            }
                        }
                    }
                }
            }
            when (state) {
                is ModelState.Downloading -> Column(Modifier.fillMaxWidth().padding24(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    val fraction = state.fraction
                    if (fraction != null && !state.unpacking) {
                        LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth().height(8.dp))
                        Note(stringResource(R.string.settingstech_mb_of, (fraction * spec.sizeMb).toInt(), spec.sizeMb))
                    } else {
                        LinearProgressIndicator(Modifier.fillMaxWidth().height(8.dp))
                        Note(stringResource(if (state.verifying) R.string.settingstech_verifying else if (state.unpacking) R.string.settingstech_unpacking else R.string.settingstech_starting))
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
    val sampleHome = stringResource(R.string.settingstech_sample_home)
    val modelReady = models[graph.packModels.commandTier.id] == ModelState.Ready && graph.llm.isAvailable

    fun run(withModel: Boolean) {
        report = null
        job = scope.launch {
            val real = graph.home.devices.value
            val devices = real.ifEmpty { SampleHome.devices }
            note = if (real.isEmpty()) sampleHome else null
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

    SubHeading(stringResource(R.string.settingstech_check_assistant))
    Note(stringResource(R.string.settingstech_check_assistant_note))
    if (job?.isActive == true) {
        val p = progress
        if (p != null) {
            LinearProgressIndicator(progress = { p.first.toFloat() / p.second }, modifier = Modifier.fillMaxWidth().height(8.dp))
            Note(stringResource(R.string.settingstech_progress, p.first, p.second))
        } else LinearProgressIndicator(Modifier.fillMaxWidth().height(8.dp))
        TextButton(onClick = { job?.cancel(); job = null; progress = null }) { Text(stringResource(R.string.settingstech_stop)) }
    } else {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            QuietButton(stringResource(R.string.settingstech_simple_only)) { run(withModel = false) }
            QuietButton(stringResource(R.string.settingstech_with_model), enabled = modelReady) { run(withModel = true) }
        }
        if (!modelReady) Note(stringResource(R.string.settingstech_install_model))
        else ToggleRow(stringResource(R.string.settingstech_skip_command_model), skipUnderstanding, stringResource(R.string.settingstech_skip_command_model_hint)) { skipUnderstanding = it }
    }
    Problem(note)
    val text = report
    if (text != null) {
        val share = stringResource(R.string.settingstech_share_report)
        QuietButton(share) {
            val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
            runCatching { context.startActivity(Intent.createChooser(send, share).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
        Text(text, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
    }
}
