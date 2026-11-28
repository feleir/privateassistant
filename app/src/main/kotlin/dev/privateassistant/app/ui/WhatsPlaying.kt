package dev.privateassistant.app.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.privateassistant.androidtv.playback.PlaybackLinkStatus
import dev.privateassistant.app.AppGraph
import dev.privateassistant.app.R

/**
 * The steps on the TV, in the TV's own words (an Android TV box's Settings). Classic network debugging is what this
 * tablet speaks; Android's pairing-code "Wireless debugging" is not supported.
 */
val WHATS_PLAYING_STEPS = listOf(
    R.string.whatsplaying_step_developer,
    R.string.whatsplaying_step_debugging,
    R.string.whatsplaying_step_connect,
)

/** What Settings says for each state of the link. */
@StringRes
fun whatsPlayingStatus(status: PlaybackLinkStatus): Int = when (status) {
    PlaybackLinkStatus.OFF -> R.string.whatsplaying_status_off
    PlaybackLinkStatus.TV_OFF -> R.string.whatsplaying_status_tv_off
    PlaybackLinkStatus.NEEDS_CONNECT -> R.string.whatsplaying_status_needs_connect
    PlaybackLinkStatus.CONNECTING -> R.string.whatsplaying_status_connecting
    PlaybackLinkStatus.WAITING_FOR_APPROVAL -> R.string.whatsplaying_status_waiting
    PlaybackLinkStatus.CONNECTED -> R.string.whatsplaying_status_connected
    PlaybackLinkStatus.NOT_AVAILABLE -> R.string.whatsplaying_status_not_available
    PlaybackLinkStatus.REFUSED -> R.string.whatsplaying_status_refused
    PlaybackLinkStatus.LOST -> R.string.whatsplaying_status_lost
}

/** Settings → TV → What's playing: the TV's debugging link, read-only (docs/TV.md). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun WhatsPlayingSection(graph: AppGraph) {
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    val status by graph.tv.linkStatus.collectAsStateWithLifecycle()
    SubHeading(stringResource(R.string.whatsplaying_title))
    RowGroup {
        // The switch's hint: what it does and that it stays at home.
        SwitchRow(stringResource(R.string.whatsplaying_switch), settings.tvPlaybackLink, stringResource(R.string.whatsplaying_hint)) { on -> graph.tv.setPlaybackLink(on) }
    }
    if (!settings.tvPlaybackLink) return
    Text(
        stringResource(whatsPlayingStatus(status)),
        style = MaterialTheme.typography.bodyLarge,
        modifier = Modifier.widthIn(max = Dim.Measure).semantics { liveRegion = LiveRegionMode.Polite },
    )
    val settled = status == PlaybackLinkStatus.CONNECTED || status == PlaybackLinkStatus.LOST ||
        (status == PlaybackLinkStatus.TV_OFF && settings.tvPlaybackLinkApproved)
    if (!settled) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            WHATS_PLAYING_STEPS.forEachIndexed { i, step ->
                Text(stringResource(R.string.whatsplaying_numbered_step, i + 1, stringResource(step)), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.widthIn(max = Dim.Measure))
            }
        }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (!settled) {
            val busy = status == PlaybackLinkStatus.CONNECTING || status == PlaybackLinkStatus.WAITING_FOR_APPROVAL
            BigButton(stringResource(R.string.whatsplaying_connect), enabled = !busy) { graph.tv.connectPlaybackLink() }
        }
        QuietButton(stringResource(R.string.whatsplaying_forget)) { graph.tv.forgetPlaybackLink() }
    }
    Note(stringResource(R.string.whatsplaying_note))
}
