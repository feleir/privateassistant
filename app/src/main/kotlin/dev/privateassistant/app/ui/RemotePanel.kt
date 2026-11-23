package dev.privateassistant.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.FastRewind
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import dev.privateassistant.app.AppGraph
import dev.privateassistant.core.Command
import dev.privateassistant.core.Device
import dev.privateassistant.core.TvKey

/** Navigation, transport and app shortcuts: what is needed to choose something to watch, not while watching. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RemotePanel(tv: Device, graph: AppGraph, onClose: () -> Unit) {
    fun key(k: TvKey) = graph.act(tv.id, Command.PressKey(k))
    SidePanel(tv.name, onClose) {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Dim.Pad), horizontalAlignment = Alignment.CenterHorizontally) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                LabeledButton(Icons.Default.KeyboardArrowUp, "Up", { key(TvKey.UP) })
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    LabeledButton(Icons.Default.KeyboardArrowLeft, "Left", { key(TvKey.LEFT) })
                    Box(
                        Modifier.size(96.dp).clip(CircleShape).background(Ink.Text).clickable(role = Role.Button, onClickLabel = "Select") { key(TvKey.OK) },
                        contentAlignment = Alignment.Center,
                    ) { Text("OK", style = MaterialTheme.typography.headlineSmall, color = Ink.Background) }
                    LabeledButton(Icons.Default.KeyboardArrowRight, "Right", { key(TvKey.RIGHT) })
                }
                LabeledButton(Icons.Default.KeyboardArrowDown, "Down", { key(TvKey.DOWN) })
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                LabeledButton(Icons.AutoMirrored.Filled.ArrowBack, "Back", { key(TvKey.BACK) }, Modifier.weight(1f))
                LabeledButton(Icons.Default.Home, "TV home", { key(TvKey.HOME) }, Modifier.weight(1f))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                LabeledButton(Icons.Default.SkipPrevious, "Previous", { key(TvKey.PREVIOUS) }, Modifier.weight(1f))
                LabeledButton(Icons.Default.FastRewind, "Rewind", { key(TvKey.REWIND) }, Modifier.weight(1f))
                LabeledButton(Icons.Default.PlayArrow, "Play/pause", { key(TvKey.PLAY_PAUSE) }, Modifier.weight(1f))
                LabeledButton(Icons.Default.FastForward, "Forward", { key(TvKey.FAST_FORWARD) }, Modifier.weight(1f))
                LabeledButton(Icons.Default.SkipNext, "Next", { key(TvKey.NEXT) }, Modifier.weight(1f))
            }
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                for (app in listOf("Netflix", "YouTube", "Prime Video", "Disney+", "Spotify")) {
                    Box(
                        Modifier
                            .height(Dim.Touch)
                            .clip(RoundedCornerShape(Dim.ControlRadius))
                            .background(Ink.Raised)
                            .clickable(role = Role.Button, onClickLabel = "Open $app") { graph.act(tv.id, Command.LaunchApp(app)) }
                            .padding(horizontal = 20.dp),
                        contentAlignment = Alignment.Center,
                    ) { Text(app, style = MaterialTheme.typography.labelLarge) }
                }
            }
        }
    }
}
