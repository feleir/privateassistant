package dev.privateassistant.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.privateassistant.app.AppGraph
import dev.privateassistant.app.R
import dev.privateassistant.app.models.ModelState
import dev.privateassistant.app.models.OfflineRecogniser
import dev.privateassistant.app.models.RecogniserFamily

/** The offline recogniser in use now: the one chosen and installed, else Moonshine Base once installed, else Tiny. */
@Composable
fun offlineRecogniserInUse(graph: AppGraph): OfflineRecogniser {
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    val states by graph.models.states.collectAsStateWithLifecycle()
    return graph.languageModels.recogniser(settings.offlineSpeech) { states[it.id] == ModelState.Ready }
}

/** The open-source choice's words: "Moonshine (open source)", or the chosen one's name ("Whisper base.en (open source)"). */
@Composable
fun openSourceLabel(r: OfflineRecogniser): String =
    if (r.family == RecogniserFamily.MOONSHINE) stringResource(R.string.setup_speech_moonshine) else stringResource(R.string.setup_speech_open_source_named, r.name)

/**
 * Settings → Voice → Speech → Other recognisers, folded away until asked for (or while one is chosen): every offline
 * recogniser of the language with its download size, licence and state, to download and choose. The one chosen
 * recognises when "open source" is chosen above, and whenever Android's recogniser fails; Automatic is Moonshine, as
 * before (docs/SPEECH.md, "More recognisers, measured").
 */
@Composable
fun OtherRecognisers(graph: AppGraph) {
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    val states by graph.models.states.collectAsStateWithLifecycle()
    val chosen = settings.offlineSpeech
    var open by rememberSaveable { mutableStateOf(false) }
    if (!open && chosen.isEmpty()) {
        QuietButton(stringResource(R.string.setup_speech_other_show)) { open = true }
        return
    }
    val inUse = graph.languageModels.recogniser(chosen) { states[it.id] == ModelState.Ready }
    fun choose(id: String) {
        graph.settings.update { it.copy(offlineSpeech = id) }
        // The voice loop loads its recogniser when it starts.
        graph.voice.restart()
    }
    SubHeading(stringResource(R.string.setup_speech_other))
    Note(stringResource(R.string.setup_speech_other_note))
    RowGroup {
        ValueRow(
            stringResource(R.string.setup_speech_other_automatic),
            if (chosen.isEmpty()) stringResource(R.string.setup_speech_other_in_use) else null,
            stringResource(R.string.setup_speech_other_automatic_hint),
        ) {
            if (chosen.isNotEmpty()) QuietButton(stringResource(R.string.setup_speech_other_use)) { choose("") }
        }
        for (r in graph.languageModels.recognisers) {
            RowGap()
            val state = states[r.spec.id] ?: ModelState.Missing
            val value = when {
                chosen == r.spec.id && inUse == r -> stringResource(R.string.setup_speech_other_in_use)
                chosen == r.spec.id -> stringResource(R.string.setup_speech_other_chosen_missing)
                state == ModelState.Ready -> stringResource(R.string.settingstech_installed)
                state is ModelState.Failed -> stringResource(R.string.settingstech_stopped)
                else -> null
            }
            val licence = stringResource(r.licenceRes)
            val about = when {
                r.spec.bundled -> stringResource(R.string.setup_speech_other_bundled, licence)
                r.hotwords -> stringResource(R.string.setup_speech_other_hint_hotwords, r.spec.size(), licence)
                else -> stringResource(R.string.setup_speech_other_hint, r.spec.size(), licence)
            }
            ValueRow(r.name, value, about) {
                when (state) {
                    ModelState.Ready -> if (chosen != r.spec.id) QuietButton(stringResource(R.string.setup_speech_other_use)) { choose(r.spec.id) }
                    is ModelState.Downloading -> TextButton(onClick = { graph.models.cancel(r.spec) }) { Text(stringResource(R.string.settingstech_cancel)) }
                    else -> QuietButton(stringResource(if (state is ModelState.Failed) R.string.settingstech_retry else R.string.settingstech_download)) { graph.models.download(r.spec) }
                }
            }
            when (state) {
                is ModelState.Downloading -> Column(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    val fraction = state.fraction
                    if (fraction != null && !state.unpacking) {
                        LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth().height(8.dp))
                        Note(stringResource(R.string.settingstech_mb_of, (fraction * r.spec.sizeMb).toInt(), r.spec.sizeMb))
                    } else {
                        LinearProgressIndicator(Modifier.fillMaxWidth().height(8.dp))
                        Note(stringResource(if (state.verifying) R.string.settingstech_verifying else if (state.unpacking) R.string.settingstech_unpacking else R.string.settingstech_starting))
                    }
                }
                is ModelState.Failed -> Column(Modifier.padding(start = 24.dp, end = 24.dp, bottom = 12.dp)) { Problem(state.reason) }
                else -> {}
            }
        }
    }
}
