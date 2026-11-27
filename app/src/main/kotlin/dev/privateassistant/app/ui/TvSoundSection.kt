package dev.privateassistant.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.privateassistant.app.AppGraph
import dev.privateassistant.app.drivers.SamsungLinkStatus

/** What the section is for. */
const val TV_SOUND_HINT =
    "With a Samsung TV, “TV volume” and mute go to the TV, and through it to the soundbar. Without it they change only the box's own volume."

/** The button, named apart from What's playing's Connect on the same page. */
const val CONNECT_SAMSUNG = "Connect the Samsung TV"

/** What Settings says for each state of the Samsung link. */
fun tvSoundStatus(status: SamsungLinkStatus): String = when (status) {
    SamsungLinkStatus.NOT_SET_UP -> "Not connected: volume changes the box's own volume"
    SamsungLinkStatus.CHECKING -> "Looking for the TV…"
    SamsungLinkStatus.WAITING_FOR_APPROVAL -> "On the TV, choose Allow with its remote"
    SamsungLinkStatus.CONNECTED -> "Connected — volume and mute go to the TV"
    SamsungLinkStatus.NOT_ANSWERING -> "The TV isn't answering. Volume goes to the box until it does."
    SamsungLinkStatus.ASKS_AGAIN -> "The TV no longer allows this tablet. Press Connect the Samsung TV and choose Allow."
    SamsungLinkStatus.REFUSED -> "Not allowed on the TV. Press Connect the Samsung TV and choose Allow."
    SamsungLinkStatus.TIMED_OUT -> "Nobody answered on the TV. Press Connect the Samsung TV and choose Allow."
    SamsungLinkStatus.NOT_FOUND -> "No Samsung TV answered at that address"
}

/** Settings → TV → TV sound: pairing with the Samsung TV for volume and mute (docs/TV.md). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TvSoundSection(graph: AppGraph) {
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    val status by graph.tv.sound.status.collectAsStateWithLifecycle()
    val problem by graph.tv.sound.problem.collectAsStateWithLifecycle()
    var host by rememberSaveable { mutableStateOf(settings.samsungHost ?: "") }
    val busy = status == SamsungLinkStatus.CHECKING || status == SamsungLinkStatus.WAITING_FOR_APPROVAL

    SubHeading("TV sound")
    Note(TV_SOUND_HINT)
    if (settings.samsungPaired) settings.samsungName?.let { Text(it, style = MaterialTheme.typography.bodyLarge) }
    Text(
        tvSoundStatus(status),
        style = MaterialTheme.typography.bodyLarge,
        modifier = Modifier.widthIn(max = Dim.Measure).semantics { liveRegion = LiveRegionMode.Polite },
    )
    val needsConnect = !settings.samsungPaired || status == SamsungLinkStatus.ASKS_AGAIN
    if (needsConnect) {
        OutlinedTextField(
            value = host,
            onValueChange = { host = it.trim() },
            label = { Text("Samsung TV's network address, e.g. 192.168.1.54") },
            singleLine = true,
            enabled = !busy,
            modifier = Modifier.width(420.dp),
        )
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (needsConnect) BigButton(if (busy) "Connecting…" else CONNECT_SAMSUNG, enabled = !busy && host.isNotEmpty()) { graph.tv.sound.connect(host) }
        if (settings.samsungPaired) QuietButton("Forget the Samsung TV") { graph.tv.sound.forget() }
    }
    Problem(problem)
    if (needsConnect) {
        Note("The TV must be on. It asks once whether to allow “Home tablet”; choose Allow with the TV's remote. The address is in the TV's Settings → General → Network → Network Status → IP Settings.")
    }
}
