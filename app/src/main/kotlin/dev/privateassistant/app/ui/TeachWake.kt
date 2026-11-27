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
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.privateassistant.app.AppGraph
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
    val phrase = "“${settings.wakePhrase.replaceFirstChar { it.uppercase() }}”"
    // Leaving the page while recording stops it (nothing is changed); working out the result carries on.
    DisposableEffect(Unit) { onDispose { if (teacher.ui.value.stage == TeachUi.Stage.RECORDING) teacher.cancel() } }

    when (ui.stage) {
        TeachUi.Stage.INTRO -> {
            Text(
                "If it doesn't wake when you say $phrase, teach it how you say it. You say the phrase ${WakeTraining.TAKES} times, " +
                    "then a few words. It takes about two minutes.",
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.widthIn(max = Dim.Measure),
            )
            profile?.let { Text(taughtSummary(it), style = MaterialTheme.typography.bodyLarge, color = Ink.TextSecondary, modifier = Modifier.widthIn(max = Dim.Measure)) }
            Problem(ui.notice)
            BigButton(if (profile == null) "Start" else "Teach it again") { teacher.start() }
            RowGroup {
                SwitchRow(
                    "Keep the recordings on this tablet",
                    settings.keepWakeRecordings,
                    "Teaching it again then adds to them. They never leave the tablet.",
                ) { on ->
                    graph.settings.update { it.copy(keepWakeRecordings = on) }
                    if (!on) teacher.deleteRecordings()
                }
            }
            if (profile != null || recordings) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (profile != null) {
                        ConfirmButton("Reset to standard", "Forget how you say it and listen only for the standard phrase?", "Reset", quiet = true) { teacher.reset() }
                    }
                    if (recordings) ConfirmButton("Delete my recordings", "Delete your recordings? What it learnt from them stays.", "Delete") { teacher.deleteRecordings() }
                }
            }
            Note("The Sensitivity slider under Wake phrase still works: it moves the bar up or down from what it learnt.")
        }
        TeachUi.Stage.RECORDING -> {
            Text(if (ui.step <= WakeTraining.TAKES) "Take ${ui.progress}" else ui.progress, style = MaterialTheme.typography.titleMedium, color = Ink.TextSecondary)
            Text(ui.prompt, style = MaterialTheme.typography.headlineMedium, modifier = Modifier.widthIn(max = Dim.Measure).semantics { liveRegion = LiveRegionMode.Polite })
            if (ui.listening) {
                // From the tap until the pause (or a second tap): what it hears, and how loud.
                Text("Listening…", style = MaterialTheme.typography.titleLarge, color = Ink.Assistant, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                LinearProgressIndicator(
                    progress = { voice.level },
                    modifier = Modifier.fillMaxWidth().height(12.dp).semantics { contentDescription = "How loud it hears you" },
                )
                BigButton("Tap when you've finished") { teacher.tap() }
            } else {
                // Nothing is recorded until the tap, so the owner can read the prompt first.
                BigButton(ui.tap) { teacher.tap() }
            }
            if (ui.notice != null) Problem(ui.notice) else Note("Speak from where you usually stand, in your normal voice. It stops by itself when you pause.")
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (ui.canRedo) QuietButton("Say the last one again") { teacher.redo() }
                if (ui.skippable) QuietButton("Skip") { teacher.skip() }
                QuietButton("Stop") { teacher.cancel() }
            }
        }
        TeachUi.Stage.WORKING -> {
            Text("Working out how you say it…", style = MaterialTheme.typography.headlineMedium, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            LinearProgressIndicator(progress = { ui.working }, modifier = Modifier.fillMaxWidth().height(12.dp))
            Note("This takes up to a minute. You can leave this page; it carries on.")
        }
        TeachUi.Stage.RESULT -> {
            Text(ui.result.orEmpty(), style = MaterialTheme.typography.headlineMedium, modifier = Modifier.widthIn(max = Dim.Measure).semantics { liveRegion = LiveRegionMode.Polite })
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                BigButton("Done") { teacher.close() }
                if (!ui.improved) QuietButton("Try again") { teacher.close(); teacher.start() }
            }
        }
    }
}

/** What was learnt, in a sentence, for the page's top. */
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
