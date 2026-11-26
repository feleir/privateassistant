package dev.privateassistant.app.ui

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
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.privateassistant.androidtv.playback.PlaybackLinkStatus
import dev.privateassistant.app.AppGraph

/** The switch's hint: what it does and that it stays at home. */
const val WHATS_PLAYING_HINT =
    "Shows whether the TV is playing or paused, so Play and Pause do the right thing. It reads only that, over your home network."

/**
 * The steps on the TV, in the TV's own words (an Android TV box's Settings). Classic network debugging is what this
 * tablet speaks; Android's pairing-code "Wireless debugging" is not supported.
 */
val WHATS_PLAYING_STEPS = listOf(
    "On the TV, open Settings → Device Preferences → About, and press Build 7 times until it says you are a developer.",
    "Go back to Device Preferences → Developer options. Turn on USB debugging, and Network debugging (it may be called ADB debugging).",
    "Press Connect here. On the TV, tick “Always allow from this computer” and choose Allow.",
)

/** What Settings says for each state of the link. */
fun whatsPlayingStatus(status: PlaybackLinkStatus): String = when (status) {
    PlaybackLinkStatus.OFF -> "Off"
    PlaybackLinkStatus.TV_OFF -> "Waiting for the TV to be on"
    PlaybackLinkStatus.NEEDS_CONNECT -> "Not connected yet: follow the steps, then press Connect"
    PlaybackLinkStatus.CONNECTING -> "Connecting…"
    PlaybackLinkStatus.WAITING_FOR_APPROVAL -> "Waiting for you to allow it on the TV"
    PlaybackLinkStatus.CONNECTED -> "Connected — reading what's playing"
    PlaybackLinkStatus.NOT_AVAILABLE -> "Not available: turn on network debugging on the TV"
    PlaybackLinkStatus.REFUSED -> "Not allowed on the TV. Press Connect and choose Allow"
    PlaybackLinkStatus.LOST -> "Lost the connection. Trying again…"
}

/** Settings → TV → What's playing: the TV's debugging link, read-only (docs/TV.md). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun WhatsPlayingSection(graph: AppGraph) {
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    val status by graph.tv.linkStatus.collectAsStateWithLifecycle()
    SubHeading("What's playing")
    RowGroup {
        SwitchRow("Show what's playing", settings.tvPlaybackLink, WHATS_PLAYING_HINT) { on -> graph.tv.setPlaybackLink(on) }
    }
    if (!settings.tvPlaybackLink) return
    Text(
        whatsPlayingStatus(status),
        style = MaterialTheme.typography.bodyLarge,
        modifier = Modifier.widthIn(max = Dim.Measure).semantics { liveRegion = LiveRegionMode.Polite },
    )
    val settled = status == PlaybackLinkStatus.CONNECTED || status == PlaybackLinkStatus.LOST ||
        (status == PlaybackLinkStatus.TV_OFF && settings.tvPlaybackLinkApproved)
    if (!settled) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            WHATS_PLAYING_STEPS.forEachIndexed { i, step ->
                Text("${i + 1}. $step", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.widthIn(max = Dim.Measure))
            }
        }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (!settled) {
            val busy = status == PlaybackLinkStatus.CONNECTING || status == PlaybackLinkStatus.WAITING_FOR_APPROVAL
            BigButton("Connect", enabled = !busy) { graph.tv.connectPlaybackLink() }
        }
        QuietButton("Disconnect and forget the key") { graph.tv.forgetPlaybackLink() }
    }
    Note("It runs one command on the TV, which lists what is playing, and never sends keys or changes anything there. Nothing leaves your home. To remove this tablet from the TV too: Developer options → Revoke USB debugging authorizations.")
}
