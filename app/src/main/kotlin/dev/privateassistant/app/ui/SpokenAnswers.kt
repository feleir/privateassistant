package dev.privateassistant.app.ui

import android.content.Intent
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

/** Settings → Voice → Speech → "Let me interrupt it": what it does, in one line. */
const val INTERRUPT_HINT = "Stop it mid-answer to ask something else: by voice, or by tapping the screen."

/** Under "Let me interrupt it": the choice of what interrupts it by voice, as the chips say it. */
fun InterruptBy.label(): String = when (this) {
    InterruptBy.SPEAKING -> "By speaking"
    InterruptBy.WAKE_PHRASE -> "Only by the wake phrase"
}

/** What the chosen way does, under the chips; [wakeOn]: the wake phrase is listened for at all. */
fun InterruptBy.words(wakeOn: Boolean): String = when (this) {
    InterruptBy.SPEAKING -> "Start talking and it stops at once; what you say is your next request. " +
        "The TV or someone else talking nearby can stop it too."
    InterruptBy.WAKE_PHRASE -> if (wakeOn) "It stops when you say the wake phrase over it, or tap the screen." else "The wake phrase is off, so only a tap on the screen stops it."
}

/** Android's text-to-speech settings: the only place more of its voices can be installed. */
private const val TTS_SETTINGS = "com.android.settings.TTS_SETTINGS"

/** "Public domain", "CC BY 4.0, built on Lessac, a research-only voice". */
private val NaturalVoice.licenceWords: String get() = licence + (lineage?.let { ", $it" } ?: "")

/** What the row of a natural voice says about it (with its licence while nothing is happening), and what can be done with it. */
private fun NaturalVoice.hint(state: ModelState): String = when (state) {
    ModelState.Ready -> (if (spec.bundled) "Comes with the app" else "Downloaded · ${spec.sizeMb} MB") + " · $licenceWords"
    is ModelState.Downloading -> when {
        state.verifying -> "Checking the download…"
        state.unpacking -> "Unpacking…"
        else -> "Downloading… ${((state.fraction ?: 0f) * spec.sizeMb).toInt()} of ${spec.sizeMb} MB"
    }
    is ModelState.Failed -> "The download stopped: ${state.reason}"
    ModelState.Missing -> "${spec.sizeMb} MB download · $licenceWords"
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

    SubHeading("Spoken answers")
    SectionLabel("Natural voices")
    Note("Made by this tablet itself. Extra voices are downloaded once, from GitHub.")
    RowGroup {
        ModelCatalog.naturalVoices.forEachIndexed { i, voice ->
            if (i > 0) RowGap()
            val state = models[voice.spec.id] ?: ModelState.Missing
            val choice = VoiceChoice.Natural(voice.spec.id)
            VoiceRow(
                voice.title, voice.hint(state),
                selected = route is SpeechRoute.Natural && route.spec == voice.spec,
                enabled = state == ModelState.Ready,
                onSelect = { choose(choice) },
                progress = (state as? ModelState.Downloading)?.let { if (it.unpacking || it.verifying) null else it.fraction ?: 0f },
                downloading = state is ModelState.Downloading,
            ) {
                when (state) {
                    ModelState.Ready -> QuietButton("Hear it") { hear(choice) }
                    is ModelState.Downloading -> TextButton(onClick = { graph.models.cancel(voice.spec) }) { Text("Cancel") }
                    is ModelState.Failed -> QuietButton("Try again") { graph.models.download(voice.spec) }
                    ModelState.Missing -> QuietButton("Download") { graph.models.download(voice.spec) }
                }
            }
        }
    }

    val builtOnLessac = ModelCatalog.naturalVoices.filter { it.lineage != null }.map { it.displayName }
    if (builtOnLessac.isNotEmpty()) {
        Note(
            "Licences are those of each voice's recordings. ${builtOnLessac.joinToString(" and ")} were trained from Lessac, " +
                "whose recordings are licensed for research use only: fine on this tablet, not to be passed on.",
        )
    }

    SectionLabel("Tablet voices")
    Note("Android's own voices. Only those that work without the internet are offered, so what the assistant says stays on this tablet.")
    TabletVoiceRows(tablet, route, ::choose, ::hear)
    val list = tablet
    if (list != null && (list.online > 0 || list.notInstalled > 0)) {
        val parts = listOfNotNull(
            list.online.takeIf { it > 0 }?.let { if (it == 1) "1 voice that needs the internet is not offered: it would send what the assistant says off the tablet." else "$it voices that need the internet are not offered: they would send what the assistant says off the tablet." },
            list.notInstalled.takeIf { it > 0 }?.let { if (it == 1) "1 more is not installed yet." else "$it more are not installed yet." },
        )
        Note(parts.joinToString(" "))
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        TextButton(onClick = { runCatching { context.startActivity(Intent(TTS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }) {
            Text("Open Android's voice settings")
        }
        Text("To install more voices. Choose ones that work offline.", style = MaterialTheme.typography.bodySmall, color = Ink.TextSecondary, modifier = Modifier.weight(1f, fill = false))
    }

    SubHeading("Speaking speed")
    // Seven steps, slowest on the left; the voice that answers says the sample at the chosen speed.
    val speed = SpeakingSpeed.of(settings.speechRate)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        for (s in SpeakingSpeed.entries) ChoiceChip(s.label, speed == s, { graph.settings.update { it.copy(speechRate = s.rate) } })
        QuietButton("Hear it") { hear(settings.voiceChoice) }
    }
    Note("${speed.words}. Slower is easier to follow from across the room; it applies to every voice, and to long answers as they are read.")

    // Next to how it talks: whether it can be stopped mid-answer by voice or a tap (docs/SPEECH.md, "Interrupting the tablet").
    SubHeading("While it talks")
    RowGroup {
        SwitchRow("Let me interrupt it", settings.interruptEnabled, INTERRUPT_HINT) { on ->
            graph.settings.update { it.copy(interruptEnabled = on) }
        }
    }
    if (settings.interruptEnabled) {
        val by = InterruptBy.fromKey(settings.interruptBy)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            for (b in InterruptBy.entries) ChoiceChip(b.label(), by == b, { graph.settings.update { it.copy(interruptBy = b.key) } })
        }
        Note(by.words(settings.wakeWordEnabled))
    }
}

@Composable
private fun TabletVoiceRows(list: TabletVoices?, route: SpeechRoute, choose: (VoiceChoice) -> Unit, hear: (VoiceChoice) -> Unit) {
    if (list == null) {
        Note("Looking for the tablet's voices…")
        return
    }
    val chosenName = (route as? SpeechRoute.Tablet)?.name?.takeIf { name -> list.offered.any { it.name == name } }
    // An engine that lists no voices at all still has its default voice.
    val noneOffline = list.offered.isEmpty() && (list.online > 0 || list.notInstalled > 0)
    RowGroup {
        val now = list.pick(null)
        VoiceRow(
            "Android's default voice",
            when {
                noneOffline -> "None of Android's voices works without the internet"
                now != null -> "Now ${now.title}"
                else -> "Whichever voice Android uses"
            },
            selected = route is SpeechRoute.Tablet && chosenName == null,
            enabled = !noneOffline,
            onSelect = { choose(VoiceChoice.TABLET_DEFAULT) },
        ) { if (!noneOffline) QuietButton("Hear it") { hear(VoiceChoice.TABLET_DEFAULT) } }
        for (voice in list.offered) {
            RowGap()
            val choice = VoiceChoice.Tablet(voice.name)
            VoiceRow(
                voice.title, voice.qualityWords,
                selected = chosenName == voice.name,
                enabled = true,
                onSelect = { choose(choice) },
            ) { QuietButton("Hear it") { hear(choice) } }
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
