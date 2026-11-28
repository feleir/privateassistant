package dev.privateassistant.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.privateassistant.app.AppGraph
import dev.privateassistant.app.R
import dev.privateassistant.app.voice.SpeechTestUi

/**
 * Settings → Tablet & privacy → Advanced → Record a speech test: kitchen commands with this home's names, one at a
 * time, tap then say, as "Teach it your voice" does. The takes stay on this tablet (no_backup) for SpeechBenchmark,
 * which compares the recognisers on the owner's own voice (docs/TESTING.md).
 */
@Composable
fun SpeechTestPage(graph: AppGraph) {
    val recorder = graph.speechTest
    val ui by recorder.ui.collectAsStateWithLifecycle()
    val saved by recorder.saved.collectAsStateWithLifecycle()
    val voice by graph.voice.state.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { recorder.refresh() }
    // Leaving the page while recording stops it; the takes said so far are kept.
    DisposableEffect(Unit) { onDispose { if (recorder.ui.value.stage == SpeechTestUi.Stage.RECORDING) recorder.stop() } }

    when (ui.stage) {
        SpeechTestUi.Stage.INTRO -> {
            Text(stringResource(R.string.speechtest_intro), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.widthIn(max = Dim.Measure))
            if (saved > 0) Text(pluralStringResource(R.plurals.speechtest_takes_kept, saved, saved), style = MaterialTheme.typography.bodyLarge, color = Ink.TextSecondary)
            Problem(ui.problem)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                BigButton(stringResource(if (saved == 0) R.string.speechtest_start else R.string.speechtest_again)) { recorder.start() }
                if (saved > 0) {
                    ConfirmButton(stringResource(R.string.speechtest_delete), stringResource(R.string.speechtest_delete_question), stringResource(R.string.speechtest_delete_confirm), quiet = true) { recorder.deleteAll() }
                }
            }
            Note(stringResource(R.string.speechtest_privacy))
        }
        SpeechTestUi.Stage.RECORDING -> {
            Text(stringResource(R.string.speechtest_progress, ui.step, ui.total), style = MaterialTheme.typography.titleMedium, color = Ink.TextSecondary)
            Text(stringResource(R.string.speechtest_say, ui.prompt), style = MaterialTheme.typography.headlineMedium, modifier = Modifier.widthIn(max = Dim.Measure).semantics { liveRegion = LiveRegionMode.Polite })
            if (ui.listening) {
                Text(stringResource(R.string.teachwake_listening), style = MaterialTheme.typography.titleLarge, color = Ink.Assistant, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                val loudness = stringResource(R.string.teachwake_loudness)
                LinearProgressIndicator(progress = { voice.level }, modifier = Modifier.fillMaxWidth().height(12.dp).semantics { contentDescription = loudness })
                BigButton(stringResource(R.string.teachwake_tap_finished)) { recorder.tap() }
            } else {
                // Nothing is recorded until the tap, so the command can be read first.
                BigButton(stringResource(R.string.speechtest_tap)) { recorder.tap() }
            }
            if (ui.nothingHeard) Problem(stringResource(R.string.speechtest_nothing_heard)) else Note(stringResource(R.string.speechtest_speak_note))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (ui.step > 1) QuietButton(stringResource(R.string.speechtest_redo)) { recorder.redo() }
                QuietButton(stringResource(R.string.teachwake_skip)) { recorder.skip() }
                QuietButton(stringResource(R.string.teachwake_stop)) { recorder.stop() }
            }
        }
        SpeechTestUi.Stage.DONE -> {
            Text(pluralStringResource(R.plurals.speechtest_done, ui.saved, ui.saved), style = MaterialTheme.typography.headlineMedium, modifier = Modifier.widthIn(max = Dim.Measure).semantics { liveRegion = LiveRegionMode.Polite })
            Note(stringResource(R.string.speechtest_done_note))
            BigButton(stringResource(R.string.teachwake_done)) { recorder.close() }
        }
    }
}
