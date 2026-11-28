package dev.privateassistant.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.VolumeDown
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.FastRewind
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.privateassistant.app.AppGraph
import dev.privateassistant.app.R
import dev.privateassistant.core.Command
import dev.privateassistant.core.Device
import dev.privateassistant.core.TvApp
import dev.privateassistant.core.TvApps
import dev.privateassistant.core.TvKey

/** Navigation, transport and app shortcuts: what is needed to choose something to watch, not while watching. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RemotePanel(tv: Device, graph: AppGraph, onClose: () -> Unit) {
    fun key(k: TvKey) = graph.act(tv.id, Command.PressKey(k))
    SidePanel(tv.name, onClose) {
        Row(horizontalArrangement = Arrangement.spacedBy(Dim.Gap), verticalAlignment = Alignment.CenterVertically) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                LabeledButton(Icons.Default.KeyboardArrowUp, stringResource(R.string.remote_up), { key(TvKey.UP) })
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    LabeledButton(Icons.Default.KeyboardArrowLeft, stringResource(R.string.remote_left), { key(TvKey.LEFT) })
                    Box(
                        Modifier.size(88.dp).clip(CircleShape).background(Ink.Raised).border(2.dp, Ink.Outline, CircleShape)
                            .clickable(role = Role.Button, onClickLabel = stringResource(R.string.remote_select)) { key(TvKey.OK) },
                        contentAlignment = Alignment.Center,
                    ) { Text(stringResource(R.string.remote_ok), style = MaterialTheme.typography.headlineSmall) }
                    LabeledButton(Icons.Default.KeyboardArrowRight, stringResource(R.string.remote_right), { key(TvKey.RIGHT) })
                }
                LabeledButton(Icons.Default.KeyboardArrowDown, stringResource(R.string.remote_down), { key(TvKey.DOWN) })
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    LabeledButton(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.remote_back), { key(TvKey.BACK) }, Modifier.weight(1f))
                    LabeledButton(Icons.Default.Home, stringResource(R.string.remote_tv_home), { key(TvKey.HOME) }, Modifier.weight(1f))
                }
                // The panel covers the TV bar, so volume is repeated here.
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    LabeledButton(Icons.AutoMirrored.Filled.VolumeDown, stringResource(R.string.remote_quieter), { key(TvKey.VOLUME_DOWN) }, Modifier.weight(1f))
                    LabeledButton(Icons.AutoMirrored.Filled.VolumeUp, stringResource(R.string.remote_louder), { key(TvKey.VOLUME_UP) }, Modifier.weight(1f))
                }
                LabeledButton(muteIcon(tv.state.muted), muteLabel(LocalContext.current, tv.state.muted), { key(TvKey.MUTE) }, Modifier.fillMaxWidth())
            }
        }
        val button = playPause(LocalContext.current, shownPlayback(graph, tv.state.playback))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            LabeledButton(Icons.Default.SkipPrevious, stringResource(R.string.remote_previous), { key(TvKey.PREVIOUS) }, Modifier.weight(1f))
            LabeledButton(Icons.Default.FastRewind, stringResource(R.string.remote_rewind), { key(TvKey.REWIND) }, Modifier.weight(1f))
            PlayPauseButton(button, Modifier.weight(1f)) {
                key(button.key)
                graph.tvGuess.expect(button.after)
            }
            LabeledButton(Icons.Default.FastForward, stringResource(R.string.remote_forward), { key(TvKey.FAST_FORWARD) }, Modifier.weight(1f))
            LabeledButton(Icons.Default.SkipNext, stringResource(R.string.remote_next), { key(TvKey.NEXT) }, Modifier.weight(1f))
        }
        TvAppButtons(graph) { app -> graph.act(tv.id, Command.LaunchApp(app.packageName)) }
    }
}

/**
 * The household's TV apps (Settings → Your home → TV apps), most recently used first, or a few well-known ones until the
 * TV has reported any. The order is taken when the panel opens, so a button never moves under a finger.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TvAppButtons(graph: AppGraph, onOpen: (TvApp) -> Unit) {
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    val apps = TvApps.forPanel(settings.home.tvApps)
    val order = remember { apps.map { it.packageName } }
    val shown = apps.sortedBy { order.indexOf(it.packageName).let { i -> if (i < 0) Int.MAX_VALUE else i } }.take(MAX_APP_BUTTONS)
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        for (app in shown) {
            Box(
                Modifier
                    .heightIn(min = Dim.Touch)
                    .widthIn(min = 96.dp, max = 260.dp)
                    .clip(RoundedCornerShape(Dim.ControlRadius))
                    .background(Ink.Raised)
                    .clickable(role = Role.Button, onClickLabel = stringResource(R.string.remote_open_app, app.name)) { onOpen(app) }
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) { Text(app.name, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
    }
}

/** Two rows on the panel; the rest are a voice request away ("open …"). */
private const val MAX_APP_BUTTONS = 8

