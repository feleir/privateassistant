package dev.privateassistant.app.ui

import android.content.Intent
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.RadioButtonChecked
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import dev.privateassistant.app.R
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.privateassistant.app.AppGraph
import dev.privateassistant.app.models.ModelState
import dev.privateassistant.app.models.ModelCatalog
import dev.privateassistant.app.models.NaturalVoice
import dev.privateassistant.app.voice.SpeakingSpeed
import dev.privateassistant.app.voice.SpeechRoute
import dev.privateassistant.app.voice.TabletVoices
import dev.privateassistant.app.voice.VoiceChoice
import dev.privateassistant.app.voice.speechRoute
import dev.privateassistant.app.voice.voiceChoice
import dev.privateassistant.app.voice.withVoice
import dev.privateassistant.app.voice.pipeline.InterruptBy
import kotlinx.coroutines.launch

// Settings → Voice → Speech → Spoken answers: the voice that speaks answers, chosen here rather than in Android's
// settings. Natural voices are made on the tablet (Piper, ModelCatalog.naturalVoices); tablet voices are Android's
// own, and only those that work without the internet are offered, since a network voice would send every answer off
// the tablet. The choice is saved at once and speaks the next answer.

// Settings → Voice → Speech → "Let me interrupt it": what it does, in one line, is spokenanswers_interrupt_hint.

/** Under "Let me interrupt it": the choice of what interrupts it by voice, as the chips say it. */
@StringRes
fun InterruptBy.labelRes(): Int = when (this) {
    InterruptBy.SPEAKING -> R.string.spokenanswers_interrupt_by_speaking
    InterruptBy.WAKE_PHRASE -> R.string.spokenanswers_interrupt_by_wake_phrase
}

/** What the chosen way does, under the chips; [wakeOn]: the wake phrase is listened for at all. */
@StringRes
fun InterruptBy.wordsRes(wakeOn: Boolean): Int = when (this) {
    InterruptBy.SPEAKING -> R.string.spokenanswers_interrupt_speaking_words
    InterruptBy.WAKE_PHRASE -> if (wakeOn) R.string.spokenanswers_interrupt_wake_words else R.string.spokenanswers_interrupt_wake_off_words
}

/** Android's text-to-speech settings: the only place more of its voices can be installed. */
private const val TTS_SETTINGS = "com.android.settings.TTS_SETTINGS"

/** "Public domain", "CC BY 4.0, built on Lessac, a research-only voice": the voice catalogue's own words. */
private val NaturalVoice.licenceWords: String
    @Composable get() {
        val context = LocalContext.current
        val licence = licence(context)
        return lineage(context)?.let { stringResource(R.string.spokenanswers_licence_and_lineage, licence, it) } ?: licence
    }

/** What the row of a natural voice says about it (with its licence while nothing is happening), and what can be done with it. */
@Composable
private fun NaturalVoice.hint(state: ModelState): String = when (state) {
    ModelState.Ready ->
        if (spec.bundled) stringResource(R.string.spokenanswers_bundled, licenceWords)
        else stringResource(R.string.spokenanswers_downloaded, spec.sizeMb, licenceWords)
    is ModelState.Downloading -> when {
        state.verifying -> stringResource(R.string.spokenanswers_verifying)
        state.unpacking -> stringResource(R.string.spokenanswers_unpacking)
        else -> stringResource(R.string.spokenanswers_downloading, ((state.fraction ?: 0f) * spec.sizeMb).toInt(), spec.sizeMb)
    }
    // The reason is the model manager's own words.
    is ModelState.Failed -> stringResource(R.string.spokenanswers_download_stopped, state.reason)
    ModelState.Missing -> stringResource(R.string.spokenanswers_missing, spec.sizeMb, licenceWords)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SpokenAnswersOptions(graph: AppGraph) {
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    val models by graph.models.states.collectAsStateWithLifecycle()
    val tablet by graph.speaker.tabletVoices.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    // Asked again on return, e.g. from Android's settings with a new voice installed.
    LifecycleResumeEffect(Unit) {
        val job = scope.launch { runCatching { graph.speaker.refreshTabletVoices() } }
        onPauseOrDispose { job.cancel() }
    }
    fun choose(choice: VoiceChoice) = graph.settings.update { it.withVoice(choice) }
    fun hear(choice: VoiceChoice) {
        scope.launch { runCatching { graph.speaker.hear(choice) } }
    }

    // What actually speaks: a removed or failed natural voice shows the bundled one chosen, as it is what answers.
    val route = speechRoute(settings.voiceChoice, { models[it.id] == ModelState.Ready }, graph.models::path)

    SubHeading(stringResource(R.string.spokenanswers_title))
    SectionLabel(stringResource(R.string.spokenanswers_natural))
    Note(stringResource(R.string.spokenanswers_natural_note))
    RowGroup {
        ModelCatalog.naturalVoices.forEachIndexed { i, voice ->
            if (i > 0) RowGap()
            val state = models[voice.spec.id] ?: ModelState.Missing
            val choice = VoiceChoice.Natural(voice.spec.id)
            VoiceRow(
                voice.title(context), voice.hint(state),
                selected = route is SpeechRoute.Natural && route.spec == voice.spec,
                enabled = state == ModelState.Ready,
                onSelect = { choose(choice) },
                progress = (state as? ModelState.Downloading)?.let { if (it.unpacking || it.verifying) null else it.fraction ?: 0f },
                downloading = state is ModelState.Downloading,
            ) {
                when (state) {
                    ModelState.Ready -> QuietButton(stringResource(R.string.spokenanswers_hear_it)) { hear(choice) }
                    is ModelState.Downloading -> TextButton(onClick = { graph.models.cancel(voice.spec) }) { Text(stringResource(R.string.spokenanswers_cancel)) }
                    is ModelState.Failed -> QuietButton(stringResource(R.string.spokenanswers_try_again)) { graph.models.download(voice.spec) }
                    ModelState.Missing -> QuietButton(stringResource(R.string.spokenanswers_download)) { graph.models.download(voice.spec) }
                }
            }
        }
    }

    val builtOnLessac = ModelCatalog.naturalVoices.filter { it.lineageRes != null }.map { it.displayName }
    if (builtOnLessac.isNotEmpty()) {
        // The voices' names, joined by spokenanswers_and.
        Note(stringResource(R.string.spokenanswers_lessac_note, builtOnLessac.joinToString(stringResource(R.string.spokenanswers_and))))
    }

    SectionLabel(stringResource(R.string.spokenanswers_tablet))
    Note(stringResource(R.string.spokenanswers_tablet_note))
    TabletVoiceRows(tablet, route, ::choose, ::hear)
    val list = tablet
    if (list != null && (list.online > 0 || list.notInstalled > 0)) {
        val parts = listOfNotNull(
            list.online.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.spokenanswers_online_not_offered, it, it) },
            list.notInstalled.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.spokenanswers_not_installed, it, it) },
        )
        Note(parts.joinToString(" "))
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        TextButton(onClick = { runCatching { context.startActivity(Intent(TTS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }) {
            Text(stringResource(R.string.spokenanswers_open_android))
        }
        Text(stringResource(R.string.spokenanswers_open_android_why), style = MaterialTheme.typography.bodySmall, color = Ink.TextSecondary, modifier = Modifier.weight(1f, fill = false))
    }

    SubHeading(stringResource(R.string.spokenanswers_speed))
    // Seven steps, slowest on the left; the voice that answers says the sample at the chosen speed.
    val speed = SpeakingSpeed.of(settings.speechRate)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        for (s in SpeakingSpeed.entries) ChoiceChip(s.label, speed == s, { graph.settings.update { it.copy(speechRate = s.rate) } })
        QuietButton(stringResource(R.string.spokenanswers_hear_it)) { hear(settings.voiceChoice) }
    }
    Note(stringResource(R.string.spokenanswers_speed_note, speed.words))

    // Next to how it talks: whether it can be stopped mid-answer by voice or a tap (docs/SPEECH.md, "Interrupting the tablet").
    SubHeading(stringResource(R.string.spokenanswers_while_it_talks))
    RowGroup {
        SwitchRow(stringResource(R.string.spokenanswers_interrupt), settings.interruptEnabled, stringResource(R.string.spokenanswers_interrupt_hint)) { on ->
            graph.settings.update { it.copy(interruptEnabled = on) }
        }
    }
    if (settings.interruptEnabled) {
        val by = InterruptBy.fromKey(settings.interruptBy)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            for (b in InterruptBy.entries) ChoiceChip(stringResource(b.labelRes()), by == b, { graph.settings.update { it.copy(interruptBy = b.key) } })
        }
        Note(stringResource(by.wordsRes(settings.wakeWordEnabled)))
    }
}

@Composable
private fun TabletVoiceRows(list: TabletVoices?, route: SpeechRoute, choose: (VoiceChoice) -> Unit, hear: (VoiceChoice) -> Unit) {
    if (list == null) {
        Note(stringResource(R.string.spokenanswers_looking))
        return
    }
    val context = LocalContext.current
    val chosenName = (route as? SpeechRoute.Tablet)?.name?.takeIf { name -> list.offered.any { it.name == name } }
    // An engine that lists no voices at all still has its default voice.
    val noneOffline = list.offered.isEmpty() && (list.online > 0 || list.notInstalled > 0)
    RowGroup {
        val now = list.pick(null)
        VoiceRow(
            stringResource(R.string.spokenanswers_default_voice),
            when {
                noneOffline -> stringResource(R.string.spokenanswers_none_offline)
                now != null -> stringResource(R.string.spokenanswers_default_now, now.title(context))
                else -> stringResource(R.string.spokenanswers_default_whichever)
            },
            selected = route is SpeechRoute.Tablet && chosenName == null,
            enabled = !noneOffline,
            onSelect = { choose(VoiceChoice.TABLET_DEFAULT) },
        ) { if (!noneOffline) QuietButton(stringResource(R.string.spokenanswers_hear_it)) { hear(VoiceChoice.TABLET_DEFAULT) } }
        for (voice in list.offered) {
            RowGap()
            val choice = VoiceChoice.Tablet(voice.name)
            VoiceRow(
                voice.title(context), voice.qualityWords(context),
                selected = chosenName == voice.name,
                enabled = true,
                onSelect = { choose(choice) },
            ) { QuietButton(stringResource(R.string.spokenanswers_hear_it)) { hear(choice) } }
        }
    }
}

/** A part of Spoken answers, under its heading: smaller than a heading, still one to TalkBack. */
@Composable
private fun SectionLabel(text: String) =
    Text(text, style = MaterialTheme.typography.titleSmall, color = Ink.TextSecondary, modifier = Modifier.padding(top = 8.dp).semantics { heading() })

/**
 * One voice: a radio mark, its name and one line about it, and one action ("Hear it", "Download"). The whole row
 * chooses it; a voice that cannot speak yet is shown but cannot be chosen.
 */
@Composable
private fun VoiceRow(
    title: String,
    hint: String,
    selected: Boolean,
    enabled: Boolean,
    onSelect: () -> Unit,
    progress: Float? = null,
    downloading: Boolean = false,
    action: @Composable () -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 72.dp)
                .focusRing()
                .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onSelect)
                .padding(start = 16.dp, end = 24.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Icon(
                if (selected) Icons.Default.RadioButtonChecked else Icons.Default.RadioButtonUnchecked,
                contentDescription = null,
                tint = if (enabled) Ink.Text else Ink.Outline,
                modifier = Modifier.size(28.dp),
            )
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium, color = if (enabled) Ink.Text else Ink.TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(hint, style = MaterialTheme.typography.bodySmall, color = Ink.TextSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            action()
        }
        if (downloading) {
            val modifier = Modifier.fillMaxWidth().padding(start = 60.dp, end = 24.dp, bottom = 12.dp).height(6.dp)
            if (progress != null) LinearProgressIndicator(progress = { progress }, modifier = modifier, trackColor = Ink.Card) else LinearProgressIndicator(modifier, trackColor = Ink.Card)
        }
    }
}
