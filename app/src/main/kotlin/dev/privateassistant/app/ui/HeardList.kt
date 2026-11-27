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
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.privateassistant.app.AppGraph
import dev.privateassistant.app.diag.DiagnosticsReport
import dev.privateassistant.app.voice.HeardEntry
import dev.privateassistant.app.voice.HeardLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Settings → Voice → "Keep a list of what I heard (on this tablet only)". */
const val HEARD_LOG_TITLE = "Keep a list of what I heard (on this tablet only)"

const val HEARD_LOG_HINT = "The last ${HeardLog.MAX} requests, to see how your voice is heard. Switching it off deletes the list."

/** The Voice page's row for the list, while it is kept: how many it holds. */
fun heardSummary(count: Int): String = when (count) {
    0 -> "Nothing yet"
    1 -> "1 request"
    else -> "$count requests"
}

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
        Note("The list is off. Switch on “$HEARD_LOG_TITLE” on the Voice page.")
        return
    }
    Note("Newest first. It stays on this tablet: it is not backed up, and a diagnostics report has it only if you share it from here.")
    if (entries.isEmpty()) {
        Note("Nothing yet. Say the wake phrase and a request.")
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
            ConfirmButton("Clear the list", "Delete the list of what it heard?", "Delete", quiet = true) { graph.heardLog.clear() }
            ShareWithHeardButton(graph, health)
        }
    }
}

private val TIME = DateTimeFormatter.ofPattern("EEE d MMM, HH:mm", Locale.ENGLISH)

@Composable
private fun HeardRow(e: HeardEntry) {
    fun said(i: Int) = "“${e.heard[i]}”" + (e.confidences.getOrNull(i)?.let { " (%.2f)".format(Locale.ROOT, it) } ?: "")
    Column(
        Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.padding(horizontal = 24.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        val time = TIME.format(Instant.ofEpochMilli(e.at).atZone(ZoneId.systemDefault()))
        Text(listOfNotNull(time, "follow-up".takeIf { e.followUp }, e.engine).joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = Ink.TextSecondary)
        if (e.chosen in e.heard.indices) {
            Text(said(e.chosen), style = MaterialTheme.typography.titleMedium)
            val others = e.heard.indices.filter { it != e.chosen }
            if (others.isNotEmpty()) {
                val which = if (e.chosen == 0) "Also heard" else "Chosen over"
                Text("$which: " + others.joinToString(", ") { said(it) }, style = MaterialTheme.typography.bodyMedium, color = Ink.TextSecondary)
            }
        } else {
            Text("Nothing recognised", style = MaterialTheme.typography.titleMedium)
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
    QuietButton(if (busy) "Preparing…" else "Share diagnostics with this list", enabled = !busy) {
        busy = true
        val rows = health.map { Triple(it.name, it.state.name.lowercase().replace('_', ' '), it.detail) }
        scope.launch {
            val report = withContext(Dispatchers.IO) { DiagnosticsReport.build(DiagnosticsReport.collect(context, graph, rows, includeHeard = true)) }
            busy = false
            DiagnosticsReport.share(context, report)
        }
    }
}
