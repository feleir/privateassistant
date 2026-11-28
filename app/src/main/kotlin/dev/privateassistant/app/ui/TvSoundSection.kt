package dev.privateassistant.app.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.privateassistant.app.AppGraph
import dev.privateassistant.app.R
import dev.privateassistant.app.drivers.SamsungLinkStatus

// The words are in strings_b.xml (tvsound_*). The hint says what the section is for; the button
// (tvsound_connect) is named apart from What's playing's Connect on the same page.

/** What Settings says for each state of the Samsung link. */
@StringRes
fun tvSoundStatus(status: SamsungLinkStatus): Int = when (status) {
    SamsungLinkStatus.NOT_SET_UP -> R.string.tvsound_status_not_set_up
    SamsungLinkStatus.CHECKING -> R.string.tvsound_status_checking
    SamsungLinkStatus.WAITING_FOR_APPROVAL -> R.string.tvsound_status_waiting
    SamsungLinkStatus.CONNECTED -> R.string.tvsound_status_connected
    SamsungLinkStatus.NOT_ANSWERING -> R.string.tvsound_status_not_answering
    SamsungLinkStatus.ASKS_AGAIN -> R.string.tvsound_status_asks_again
    SamsungLinkStatus.REFUSED -> R.string.tvsound_status_refused
    SamsungLinkStatus.TIMED_OUT -> R.string.tvsound_status_timed_out
    SamsungLinkStatus.NOT_FOUND -> R.string.tvsound_status_not_found
}

/**
 * Settings → TV → TV sound: the Samsung TVs found on the network to connect to, the address as the fallback, then
 * the paired TV's name and Forget (docs/TV.md). Opening it searches once (about 3 s).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TvSoundSection(graph: AppGraph) {
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    val status by graph.tv.sound.status.collectAsStateWithLifecycle()
    val problem by graph.tv.sound.problem.collectAsStateWithLifecycle()
    val found by graph.tv.sound.found.collectAsStateWithLifecycle()
    val searching by graph.tv.sound.searching.collectAsStateWithLifecycle()
    var host by rememberSaveable { mutableStateOf(settings.samsungHost ?: "") }
    var typing by rememberSaveable { mutableStateOf(false) }
    val busy = status == SamsungLinkStatus.CHECKING || status == SamsungLinkStatus.WAITING_FOR_APPROVAL
    val needsConnect = !settings.samsungPaired || status == SamsungLinkStatus.ASKS_AGAIN
    // The address is the fallback: shown when nothing was found, or when asked for.
    val showAddress = needsConnect && (typing || (found.isEmpty() && !searching))

    LaunchedEffect(needsConnect) { graph.tv.sound.settingsOpened(needsConnect) }

    SubHeading(stringResource(R.string.tvsound_title))
    Note(stringResource(R.string.tvsound_hint))
    if (settings.samsungPaired) settings.samsungName?.let { Text(it, style = MaterialTheme.typography.bodyLarge) }
    Text(
        stringResource(tvSoundStatus(status)),
        style = MaterialTheme.typography.bodyLarge,
        modifier = Modifier.widthIn(max = Dim.Measure).semantics { liveRegion = LiveRegionMode.Polite },
    )
    if (needsConnect) {
        when {
            found.isNotEmpty() -> FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                for (tv in found) QuietButton(tv.label, enabled = !busy) { graph.tv.sound.connect(tv.host) }
            }
            searching -> Text(stringResource(R.string.tvsound_looking), style = MaterialTheme.typography.bodyLarge)
            else -> Text(stringResource(R.string.tvsound_none_found), style = MaterialTheme.typography.bodyLarge)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (!searching) TextButton(onClick = { graph.tv.sound.lookForTvs(again = true) }, enabled = !busy) { Text(stringResource(R.string.tvsound_look_again)) }
            if (!showAddress) TextButton(onClick = { typing = true }) { Text(stringResource(R.string.tvsound_enter_address)) }
        }
        if (showAddress) {
            OutlinedTextField(
                value = host,
                onValueChange = { host = it.trim() },
                label = { Text(stringResource(R.string.tvsound_address_label)) },
                singleLine = true,
                enabled = !busy,
                modifier = Modifier.width(420.dp),
            )
        }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (showAddress) {
            BigButton(stringResource(if (busy) R.string.tvsound_connecting else R.string.tvsound_connect), enabled = !busy && host.isNotEmpty()) { graph.tv.sound.connect(host) }
        }
        if (settings.samsungPaired) QuietButton(stringResource(R.string.tvsound_forget)) { graph.tv.sound.forget() }
    }
    Problem(problem)
    if (needsConnect) {
        Note(stringResource(R.string.tvsound_note))
    }
}
