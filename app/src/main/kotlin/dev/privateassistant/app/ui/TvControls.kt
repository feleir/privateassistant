package dev.privateassistant.app.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.privateassistant.app.AppGraph
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.privateassistant.app.R
import dev.privateassistant.core.Playback
import dev.privateassistant.core.TvKey

/**
 * The play/pause button wherever it appears (the TV card in every Home layout, the remote panel). The owner's rule:
 * playing, or about to, shows Pause; paused, stopped or nothing playing shows Play; only when the state is not known
 * (the playback link is off or not set up) is it the combined button, which sends the toggle. [after] is what the TV
 * should show once the key has worked, shown at once after a tap until the next reading says otherwise.
 */
data class PlayPause(val label: String, val key: TvKey, val look: Look, val after: Playback?) {
    enum class Look { PLAY, PAUSE, BOTH }
}

fun playPause(context: Context, playback: Playback?): PlayPause = when {
    playback == null -> PlayPause(context.getString(R.string.tvcontrols_play_pause), TvKey.PLAY_PAUSE, PlayPause.Look.BOTH, after = null)
    playback.isPlaying -> PlayPause(context.getString(R.string.tvcontrols_pause), TvKey.PAUSE, PlayPause.Look.PAUSE, after = Playback.PAUSED)
    else -> PlayPause(context.getString(R.string.tvcontrols_play), TvKey.PLAY, PlayPause.Look.PLAY, after = Playback.PLAYING)
}

/** The mute key flips the sound, so the button says what it will do. */
fun muteLabel(context: Context, muted: Boolean?): String = context.getString(if (muted == true) R.string.tvcontrols_unmute else R.string.tvcontrols_mute)

fun muteIcon(muted: Boolean?): ImageVector = if (muted == true) Icons.AutoMirrored.Filled.VolumeUp else Icons.AutoMirrored.Filled.VolumeOff

/** "playing", "paused", "loading"; null when stopped or not known (the app's name says enough). */
fun playbackWord(context: Context, playback: Playback?): String? = when (playback) {
    Playback.PLAYING -> context.getString(R.string.tvcontrols_playing)
    Playback.PAUSED -> context.getString(R.string.tvcontrols_paused)
    Playback.BUFFERING -> context.getString(R.string.tvcontrols_loading)
    Playback.STOPPED, null -> null
}

/**
 * The playback state to show: what the TV reports, or right after a tap what the tap should lead to
 * ([AppGraph.tvGuess], shared so the Home card and the remote panel agree).
 */
@Composable
fun shownPlayback(graph: AppGraph, reported: Playback?): Playback? {
    val guess by graph.tvGuess.guess.collectAsStateWithLifecycle()
    return guess ?: reported
}

/** The remote panel's play/pause, in the shape of [LabeledButton]. */
@Composable
fun PlayPauseButton(button: PlayPause, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Column(
        modifier
            .widthIn(min = 72.dp)
            .heightIn(min = 72.dp)
            .clip(RoundedCornerShape(Dim.ControlRadius))
            .background(Ink.Raised)
            .focusRing()
            .clickable(role = Role.Button, onClickLabel = if (button.look == PlayPause.Look.BOTH) stringResource(R.string.tvcontrols_play_or_pause) else button.label, onClick = onClick)
            .padding(horizontal = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        PlayPauseIcon(button.look, Ink.Text, 28.dp)
        Text(button.label, style = MaterialTheme.typography.labelSmall, color = Ink.Text, maxLines = 1, softWrap = false)
    }
}

/** The button's icon: Play, Pause, or both side by side for the toggle. */
@Composable
fun PlayPauseIcon(look: PlayPause.Look, tint: Color, size: Dp) {
    when (look) {
        PlayPause.Look.PLAY -> Icon(Icons.Default.PlayArrow, contentDescription = null, tint = tint, modifier = Modifier.size(size))
        PlayPause.Look.PAUSE -> Icon(Icons.Default.Pause, contentDescription = null, tint = tint, modifier = Modifier.size(size))
        PlayPause.Look.BOTH -> Row(horizontalArrangement = Arrangement.spacedBy((-4).dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.PlayArrow, contentDescription = null, tint = tint, modifier = Modifier.size(size * 0.75f))
            Icon(Icons.Default.Pause, contentDescription = null, tint = tint, modifier = Modifier.size(size * 0.75f))
        }
    }
}
