package dev.privateassistant.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.privateassistant.app.AppGraph
import dev.privateassistant.app.R
import dev.privateassistant.app.voice.CuedRecorder
import dev.privateassistant.app.voice.wake.PersonalWake
import dev.privateassistant.app.voice.wake.TeachUi
import dev.privateassistant.app.voice.wake.WakeTeacher
import dev.privateassistant.app.voice.wake.WakeTraining

/**
 * Settings → Voice → Teach it your voice: the wake phrase said a number of times, then its last word alone and in a
 * sentence and a little ordinary talk; the tablet then also listens for the way this person says it. Two ways to say
 * the takes: from where you stand (the default: one tap on Start, a countdown, a tone before each take, the whole
 * screen readable from across the kitchen) or at the tablet (a tap before each take).
 */
@Composable
fun TeachWakePage(graph: AppGraph) {
    val teacher = graph.wakeTeacher
    val ui by teacher.ui.collectAsStateWithLifecycle()
    val profile by teacher.profile.collectAsStateWithLifecycle()
    val recordings by teacher.hasRecordings.collectAsStateWithLifecycle()
    val handsFree by teacher.handsFree.collectAsStateWithLifecycle()
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    val voice by graph.voice.state.collectAsStateWithLifecycle()
    val phrase = stringResource(R.string.teachwake_quoted, settings.wakePhrase.replaceFirstChar { it.uppercase() })
    // Leaving the page while recording stops it (nothing is changed); working out the result carries on.
    DisposableEffect(Unit) { onDispose { if (teacher.ui.value.stage == TeachUi.Stage.RECORDING) teacher.cancel() } }

    when (ui.stage) {
        TeachUi.Stage.INTRO -> {
            Text(
                if (handsFree) {
                    pluralStringResource(R.plurals.teachwake_intro_away, WakeTraining.TAKES_HANDS_FREE, phrase, WakeTraining.TAKES_HANDS_FREE)
                } else {
                    pluralStringResource(R.plurals.teachwake_intro, WakeTraining.TAKES, phrase, WakeTraining.TAKES)
                },
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.widthIn(max = Dim.Measure),
            )
            profile?.let { Text(taughtSummary(it), style = MaterialTheme.typography.bodyLarge, color = Ink.TextSecondary, modifier = Modifier.widthIn(max = Dim.Measure)) }
            Problem(ui.notice)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                ChoiceChip(stringResource(R.string.teachwake_mode_away), handsFree, { teacher.chooseHandsFree(true) })
                ChoiceChip(stringResource(R.string.teachwake_mode_tap), !handsFree, { teacher.chooseHandsFree(false) })
            }
            Note(stringResource(if (handsFree) R.string.teachwake_mode_away_hint else R.string.teachwake_mode_tap_hint))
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
        TeachUi.Stage.RECORDING -> if (ui.away != null) {
            // The page stays as it was behind; the session fills the screen, to be read from across the kitchen.
            Text(stringResource(R.string.teachwake_mode_away), style = MaterialTheme.typography.titleMedium, color = Ink.TextSecondary)
            QuietButton(stringResource(R.string.teachwake_stop)) { teacher.cancel() }
            TeachFromAfar(ui, voice.level, teacher)
        } else {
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
            if (ui.asked > 0) {
                Text(pluralStringResource(R.plurals.teachwake_heard, ui.asked, ui.heard, ui.asked), style = MaterialTheme.typography.titleMedium, color = Ink.TextSecondary)
            }
            Text(ui.result.orEmpty(), style = MaterialTheme.typography.headlineMedium, modifier = Modifier.widthIn(max = Dim.Measure).semantics { liveRegion = LiveRegionMode.Polite })
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                BigButton(stringResource(R.string.teachwake_done)) { teacher.close() }
                if (!ui.improved) QuietButton(stringResource(R.string.teachwake_try_again)) { teacher.close(); teacher.start() }
            }
        }
    }
}

/**
 * Teaching from where you stand, over the whole screen: the countdown, then "Say it now · 3 of 12" and what to say, in
 * type big enough to read from about 3 m. A tap anywhere pauses; paused, it offers carrying on or stopping. The screen
 * stays on throughout, as the owner is not touching it.
 */
@Composable
private fun TeachFromAfar(ui: TeachUi, level: Float, teacher: WakeTeacher) {
    val phase = ui.away ?: return
    Dialog(
        // Back: pauses a running session, and stops a paused one.
        onDismissRequest = { if (phase == CuedRecorder.Phase.PAUSED) teacher.cancel() else teacher.tap() },
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false),
    ) {
        val view = LocalView.current
        DisposableEffect(view) {
            view.keepScreenOn = true
            onDispose { view.keepScreenOn = false }
        }
        val pause = stringResource(R.string.teachwake_away_pause)
        Box(Modifier.fillMaxSize().background(Ink.Background), contentAlignment = Alignment.Center) {
            // The tap target lies under the words, so they stay their own nodes for TalkBack; a tap on them still lands here.
            Box(Modifier.matchParentSize().clickable(enabled = phase != CuedRecorder.Phase.PAUSED, onClickLabel = pause) { teacher.tap() })
            Column(Modifier.padding(48.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(24.dp)) {
                when (phase) {
                    CuedRecorder.Phase.READY, CuedRecorder.Phase.COUNTDOWN -> {
                        Big(stringResource(R.string.teachwake_away_walk), 56)
                        val left = pluralStringResource(R.plurals.teachwake_away_seconds, ui.secondsLeft, ui.secondsLeft)
                        Text(
                            "${ui.secondsLeft}",
                            fontSize = 240.sp,
                            lineHeight = 250.sp,
                            fontWeight = FontWeight.Bold,
                            color = Ink.Assistant,
                            modifier = Modifier.semantics { contentDescription = left },
                        )
                        Big(stringResource(R.string.teachwake_away_at_the_tone, ui.prompt), 44, Ink.TextSecondary)
                    }
                    CuedRecorder.Phase.CUE, CuedRecorder.Phase.LISTENING -> {
                        Big(stringResource(R.string.teachwake_away_say_now, ui.progress), 96, Ink.Assistant, heading = true)
                        Big(ui.prompt, 64)
                        val loudness = stringResource(R.string.teachwake_loudness)
                        LinearProgressIndicator(
                            progress = { if (phase == CuedRecorder.Phase.LISTENING) level else 0f },
                            modifier = Modifier.widthIn(max = 640.dp).fillMaxWidth().height(16.dp).semantics { contentDescription = loudness },
                        )
                        ui.notice?.let { Big(it, 36, Ink.Alert) }
                    }
                    CuedRecorder.Phase.HINT -> Big(ui.notice.orEmpty(), 56, Ink.Alert, heading = true)
                    CuedRecorder.Phase.BETWEEN -> {
                        Big(stringResource(R.string.teachwake_away_next, ui.progress), 56, Ink.TextSecondary, heading = true)
                        Big(ui.prompt, 64)
                        ui.notice?.let { Big(it, 36, Ink.Alert) }
                    }
                    CuedRecorder.Phase.PAUSED, CuedRecorder.Phase.STOPPED, CuedRecorder.Phase.DONE -> {
                        Big(stringResource(R.string.teachwake_away_paused), 72, heading = true)
                        Big(ui.prompt, 44, Ink.TextSecondary)
                        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                            BigButton(stringResource(R.string.teachwake_away_resume)) { teacher.resume() }
                            QuietButton(stringResource(R.string.teachwake_stop)) { teacher.cancel() }
                        }
                        Note(stringResource(R.string.teachwake_away_resume_note))
                    }
                }
            }
            if (phase != CuedRecorder.Phase.PAUSED) {
                Text(
                    stringResource(R.string.teachwake_away_tap_to_pause),
                    style = MaterialTheme.typography.titleLarge,
                    color = Ink.TextSecondary,
                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 32.dp),
                )
            }
        }
    }
}

/** Centred text at [size] sp, for reading from across the room; a polite live region, so TalkBack follows the session. */
@Composable
private fun Big(text: String, size: Int, color: androidx.compose.ui.graphics.Color = Ink.Text, heading: Boolean = false) {
    Text(
        text,
        fontSize = size.sp,
        lineHeight = (size * 1.15f).sp,
        fontWeight = if (size >= 72) FontWeight.Bold else FontWeight.Medium,
        color = color,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().semantics {
            liveRegion = LiveRegionMode.Polite
            if (heading) heading()
        },
    )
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
