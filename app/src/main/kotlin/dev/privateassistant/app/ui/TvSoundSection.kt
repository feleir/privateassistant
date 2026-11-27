package dev.privateassistant.app.ui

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

const val LOOKING_FOR_SAMSUNG = "Looking for Samsung TVs on the network…"
const val NO_SAMSUNG_FOUND = "No Samsung TV found on the network."
const val LOOK_AGAIN = "Look again"
const val ENTER_SAMSUNG_ADDRESS = "Enter its address"
const val SAMSUNG_ADDRESS_LABEL = "Samsung TV's network address, e.g. 192.168.1.54"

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

    SubHeading("TV sound")
    Note(TV_SOUND_HINT)
    if (settings.samsungPaired) settings.samsungName?.let { Text(it, style = MaterialTheme.typography.bodyLarge) }
    Text(
        tvSoundStatus(status),
        style = MaterialTheme.typography.bodyLarge,
        modifier = Modifier.widthIn(max = Dim.Measure).semantics { liveRegion = LiveRegionMode.Polite },
    )
    if (needsConnect) {
        when {
            found.isNotEmpty() -> FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                for (tv in found) QuietButton(tv.label, enabled = !busy) { graph.tv.sound.connect(tv.host) }
            }
            searching -> Text(LOOKING_FOR_SAMSUNG, style = MaterialTheme.typography.bodyLarge)
            else -> Text(NO_SAMSUNG_FOUND, style = MaterialTheme.typography.bodyLarge)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (!searching) TextButton(onClick = { graph.tv.sound.lookForTvs(again = true) }, enabled = !busy) { Text(LOOK_AGAIN) }
            if (!showAddress) TextButton(onClick = { typing = true }) { Text(ENTER_SAMSUNG_ADDRESS) }
        }
        if (showAddress) {
            OutlinedTextField(
                value = host,
                onValueChange = { host = it.trim() },
                label = { Text(SAMSUNG_ADDRESS_LABEL) },
                singleLine = true,
                enabled = !busy,
                modifier = Modifier.width(420.dp),
            )
        }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (showAddress) {
            BigButton(if (busy) "Connecting…" else CONNECT_SAMSUNG, enabled = !busy && host.isNotEmpty()) { graph.tv.sound.connect(host) }
        }
        if (settings.samsungPaired) QuietButton("Forget the Samsung TV") { graph.tv.sound.forget() }
    }
    Problem(problem)
    if (needsConnect) {
        Note("The TV must be on and on the same Wi-Fi. Choose it above, or enter its address (the TV shows it in Settings → General → Network → Network Status → IP Settings). It asks once whether to allow “Home tablet”; choose Allow with the TV's remote.")
    }
}
