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
import dev.privateassistant.app.voice.wake.PersonalWake
import dev.privateassistant.app.voice.wake.TeachUi
import dev.privateassistant.app.voice.wake.WakeTraining

/**
 * Settings → Voice → Teach it your voice: the wake phrase said six times, then its last word alone and in a
 * sentence and a little ordinary talk; the tablet then also listens for the way this person says it.
 */
@Composable
fun TeachWakePage(graph: AppGraph) {
    val teacher = graph.wakeTeacher
    val ui by teacher.ui.collectAsStateWithLifecycle()
    val profile by teacher.profile.collectAsStateWithLifecycle()
    val recordings by teacher.hasRecordings.collectAsStateWithLifecycle()
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    val voice by graph.voice.state.collectAsStateWithLifecycle()
    val phrase = stringResource(R.string.teachwake_quoted, settings.wakePhrase.replaceFirstChar { it.uppercase() })
    // Leaving the page while recording stops it (nothing is changed); working out the result carries on.
    DisposableEffect(Unit) { onDispose { if (teacher.ui.value.stage == TeachUi.Stage.RECORDING) teacher.cancel() } }

    when (ui.stage) {
        TeachUi.Stage.INTRO -> {
            Text(
                pluralStringResource(R.plurals.teachwake_intro, WakeTraining.TAKES, phrase, WakeTraining.TAKES),
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.widthIn(max = Dim.Measure),
            )
            profile?.let { Text(taughtSummary(it), style = MaterialTheme.typography.bodyLarge, color = Ink.TextSecondary, modifier = Modifier.widthIn(max = Dim.Measure)) }
            Problem(ui.notice)
            BigButton(stringResource(if (profile == null) R.string.teachwake_start else R.string.teachwake_teach_again)) { teacher.start() }
            RowGroup {
                SwitchRow(
                    stringResource(R.string.teachwake_keep_recordings),
                    settings.keepWakeRecordings,
                    stringResource(R.string.teachwake_keep_recordings_hint),
                ) { on ->
                    graph.settings.update { it.copy(keepWakeRecordings = on) }
                    if (!on) teacher.deleteRecordings()
                }
            }
            if (profile != null || recordings) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (profile != null) {
                        ConfirmButton(stringResource(R.string.teachwake_reset), stringResource(R.string.teachwake_reset_question), stringResource(R.string.teachwake_reset_confirm), quiet = true) { teacher.reset() }
                    }
                    if (recordings) ConfirmButton(stringResource(R.string.teachwake_delete_recordings), stringResource(R.string.teachwake_delete_question), stringResource(R.string.teachwake_delete)) { teacher.deleteRecordings() }
                }
            }
            Note(stringResource(R.string.teachwake_sensitivity_note))
        }
        TeachUi.Stage.RECORDING -> {
            Text(if (ui.step <= WakeTraining.TAKES) stringResource(R.string.teachwake_take, ui.progress) else ui.progress, style = MaterialTheme.typography.titleMedium, color = Ink.TextSecondary)
            Text(ui.prompt, style = MaterialTheme.typography.headlineMedium, modifier = Modifier.widthIn(max = Dim.Measure).semantics { liveRegion = LiveRegionMode.Polite })
            if (ui.listening) {
                // From the tap until the pause (or a second tap): what it hears, and how loud.
                Text(stringResource(R.string.teachwake_listening), style = MaterialTheme.typography.titleLarge, color = Ink.Assistant, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                val loudness = stringResource(R.string.teachwake_loudness)
                LinearProgressIndicator(
                    progress = { voice.level },
                    modifier = Modifier.fillMaxWidth().height(12.dp).semantics { contentDescription = loudness },
                )
                BigButton(stringResource(R.string.teachwake_tap_finished)) { teacher.tap() }
            } else {
                // Nothing is recorded until the tap, so the owner can read the prompt first.
                BigButton(ui.tap) { teacher.tap() }
            }
            if (ui.notice != null) Problem(ui.notice) else Note(stringResource(R.string.teachwake_speak_note))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (ui.canRedo) QuietButton(stringResource(R.string.teachwake_redo)) { teacher.redo() }
                if (ui.skippable) QuietButton(stringResource(R.string.teachwake_skip)) { teacher.skip() }
                QuietButton(stringResource(R.string.teachwake_stop)) { teacher.cancel() }
            }
        }
        TeachUi.Stage.WORKING -> {
            Text(stringResource(R.string.teachwake_working), style = MaterialTheme.typography.headlineMedium, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            LinearProgressIndicator(progress = { ui.working }, modifier = Modifier.fillMaxWidth().height(12.dp))
            Note(stringResource(R.string.teachwake_working_note))
        }
        TeachUi.Stage.RESULT -> {
            Text(ui.result.orEmpty(), style = MaterialTheme.typography.headlineMedium, modifier = Modifier.widthIn(max = Dim.Measure).semantics { liveRegion = LiveRegionMode.Polite })
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                BigButton(stringResource(R.string.teachwake_done)) { teacher.close() }
                if (!ui.improved) QuietButton(stringResource(R.string.teachwake_try_again)) { teacher.close(); teacher.start() }
            }
        }
    }
}

/**
 * What was learnt, in a sentence, for the page's top.
 * i18n 0.3: left literal, with its hand-made plural: TeachFlowTest calls it as a plain JVM test, without Android
 * resources. Moving it needs a Resources parameter (or a Robolectric test) and a change to that test.
 */
fun taughtSummary(p: PersonalWake): String {
    // Taught before the wider search (WakeKeywords.BEAM): its bars no longer fit, so it is not listened with.
    if (!p.current) return "It was taught before the wake word was improved, so it listens for the standard phrase until you teach it again."
    val ways = when (p.spellings) {
        0 -> "it is tuned to your voice"
        1 -> "it also listens for 1 more way you say it"
        else -> "it also listens for ${p.spellings} more ways you say it"
    }
    return "Taught: it caught ${p.caught} of ${p.takes}, and $ways."
}
