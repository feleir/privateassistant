package dev.privateassistant.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.privateassistant.app.AppGraph
import dev.privateassistant.app.R
import dev.privateassistant.app.diag.DiagnosticsReport
import dev.privateassistant.app.voice.HeardEntry
import dev.privateassistant.app.voice.HeardLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

/**
 * Settings → Voice → "Keep a list of what I heard (on this tablet only)".
 * i18n 0.3: kept as constants for SettingsScreen.kt and HeardListScreenshotTest; the same text is
 * R.string.heardlist_log_title and R.plurals.heardlist_log_hint. Remove these once both read the resources.
 */
const val HEARD_LOG_TITLE = "Keep a list of what I heard (on this tablet only)"

const val HEARD_LOG_HINT = "The last ${HeardLog.MAX} requests, to see how your voice is heard. Switching it off deletes the list."

/** The Voice page's row for the list, while it is kept: how many it holds. */
@Composable
fun heardSummary(count: Int): String =
    if (count == 0) stringResource(R.string.heardlist_nothing_yet) else pluralStringResource(R.plurals.heardlist_requests, count, count)

/**
 * Settings → Voice → What I heard: the kept requests, newest first, each with what was acted on, what else the
 * recogniser heard and what was done. Clearing deletes the file; sharing adds the list to a diagnostics report, which
 * otherwise never has it.
 */
@Composable
fun HeardPage(graph: AppGraph, health: List<HealthItem>) {
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    val entries by graph.heardLog.entries.collectAsStateWithLifecycle()
    if (!settings.keepHeardLog) {
        Note(stringResource(R.string.heardlist_off, stringResource(R.string.heardlist_log_title)))
        return
    }
    Note(stringResource(R.string.heardlist_intro))
    if (entries.isEmpty()) {
        Note(stringResource(R.string.heardlist_empty))
    } else {
        RowGroup {
            entries.forEachIndexed { i, e ->
                if (i > 0) RowGap()
                HeardRow(e)
            }
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        if (entries.isNotEmpty()) {
            ConfirmButton(stringResource(R.string.heardlist_clear), stringResource(R.string.heardlist_clear_question), stringResource(R.string.heardlist_delete), quiet = true) { graph.heardLog.clear() }
            ShareWithHeardButton(graph, health)
        }
    }
}


@Composable
private fun HeardRow(e: HeardEntry) {
    val quoted = stringResource(R.string.heardlist_quoted)
    val clock = LocalClockFormat.current
    // The confidence with the language's decimal separator ("0.87"; "0,87" in Spanish).
    fun said(i: Int) = quoted.format(e.heard[i]) + (e.confidences.getOrNull(i)?.let { " (" + clock.decimal("%.2f".format(Locale.ROOT, it)) + ")" } ?: "")
    Column(
        Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.padding(horizontal = 24.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        val time = LocalClockFormat.current.dateAndClock(Instant.ofEpochMilli(e.at).atZone(ZoneId.systemDefault()))
        Text(listOfNotNull(time, stringResource(R.string.heardlist_follow_up).takeIf { e.followUp }, e.engine).joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = Ink.TextSecondary)
        if (e.chosen in e.heard.indices) {
            Text(said(e.chosen), style = MaterialTheme.typography.titleMedium)
            val others = e.heard.indices.filter { it != e.chosen }
            if (others.isNotEmpty()) {
                val list = others.joinToString(", ") { said(it) }
                Text(stringResource(if (e.chosen == 0) R.string.heardlist_also_heard else R.string.heardlist_chosen_over, list), style = MaterialTheme.typography.bodyMedium, color = Ink.TextSecondary)
            }
        } else {
            Text(stringResource(R.string.heardlist_nothing_recognised), style = MaterialTheme.typography.titleMedium)
        }
        Text(e.outcome.replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.bodySmall, color = Ink.TextSecondary)
    }
}

/** The diagnostics report with this list added: the person sharing chose it. */
@Composable
private fun ShareWithHeardButton(graph: AppGraph, health: List<HealthItem>) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    QuietButton(stringResource(if (busy) R.string.heardlist_preparing else R.string.heardlist_share), enabled = !busy) {
        busy = true
        val rows = health.map { Triple(it.name, it.state.name.lowercase().replace('_', ' '), it.detail) }
        scope.launch {
            val report = withContext(Dispatchers.IO) { DiagnosticsReport.build(DiagnosticsReport.collect(context, graph, rows, includeHeard = true)) }
            busy = false
            DiagnosticsReport.share(context, report)
        }
    }
}
