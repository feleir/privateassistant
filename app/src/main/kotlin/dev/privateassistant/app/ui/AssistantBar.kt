package dev.privateassistant.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.privateassistant.app.AppGraph
import dev.privateassistant.app.voice.VoicePhase

/** Height the bar always occupies, so nothing on the screen moves when the assistant wakes. */
val AssistantBarHeight = 112.dp

/**
 * The assistant, on every screen, in a slot of fixed height.
 *
 * Each state looks different from across the room, not just in its wording:
 * idle is a quiet outlined bar; listening fills blue with large text and a
 * meter that moves with your voice; working shows what was heard and a moving
 * bar; the answer is large white text on a calm bar. It always says in words
 * what the microphone is doing.
 */
@Composable
fun AssistantBar(graph: AppGraph, modifier: Modifier = Modifier, onTurnOnVoice: () -> Unit) {
    val voice by graph.voice.state.collectAsStateWithLifecycle()
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    var typing by remember { mutableStateOf(false) }
    var typed by remember { mutableStateOf("") }

    val phase = voice.phase
    val listening = phase == VoicePhase.LISTENING
    val working = phase == VoicePhase.THINKING
    val speaking = phase == VoicePhase.SPEAKING
    val busy = listening || working || speaking
    val hasResult = voice.reply.isNotEmpty() || voice.notice != null
    val wakeArmed = phase == VoicePhase.IDLE && settings.wakeWordEnabled && voice.micActive
    val shape = RoundedCornerShape(Dim.CardRadius)

    fun send() {
        if (typed.isNotBlank()) graph.voice.submitText(typed)
        typed = ""
        typing = false
    }

    Box(
        modifier
            .fillMaxWidth()
            .height(AssistantBarHeight)
            .clip(shape)
            .background(if (listening) ListeningFill else Ink.Card)
            .border(if (listening || working) 3.dp else 1.dp, if (listening || working) Ink.Assistant else Ink.Hairline, shape),
    ) {
        Row(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            // The round button always does the obvious thing: talk when idle, stop when busy.
            Box(
                Modifier
                    .size(72.dp)
                    .clip(CircleShape)
                    .background(if (listening || working) Ink.Assistant else Ink.Raised)
                    .clickable(role = Role.Button, onClickLabel = if (busy) "Stop" else "Talk") {
                        if (busy) graph.voice.cancel() else if (phase == VoicePhase.OFF && !settings.voiceEnabled) onTurnOnVoice() else graph.voice.listenNow()
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    when {
                        working -> Icons.Default.Stop
                        speaking || (hasResult && voice.notice == null) -> Icons.AutoMirrored.Filled.VolumeUp
                        phase == VoicePhase.OFF -> Icons.Default.MicOff
                        else -> Icons.Default.Mic
                    },
                    contentDescription = null,
                    tint = if (listening || working) Ink.Background else Ink.Text,
                    modifier = Modifier.size(34.dp),
                )
            }

            Column(Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite }) {
                when {
                    typing && !busy -> OutlinedTextField(
                        value = typed,
                        onValueChange = { typed = it },
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = { Text("Type a request") },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyLarge,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(onSend = { send() }),
                        trailingIcon = { IconButton(onClick = { send() }) { Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send") } },
                        shape = RoundedCornerShape(Dim.ControlRadius),
                    )
                    listening -> {
                        Text("Listening…", style = MaterialTheme.typography.displaySmall, color = Ink.Text)
                        if (voice.notice != null) Text(voice.notice!!, style = MaterialTheme.typography.titleSmall, color = Ink.Text)
                    }
                    working -> {
                        Text("“${voice.heard}”", style = MaterialTheme.typography.headlineMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(if (voice.slow) "Still working on it…" else "Working on it…", style = MaterialTheme.typography.titleSmall, color = Ink.Assistant)
                    }
                    voice.notice != null -> {
                        // A mishear is ordinary, not an alarm: plain text, no red.
                        Text(voice.notice!!, style = MaterialTheme.typography.headlineMedium)
                        if (voice.heard.isNotEmpty()) Text("Heard: “${voice.heard}”", style = MaterialTheme.typography.titleSmall, color = Ink.TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    voice.reply.isNotEmpty() -> {
                        Text(voice.reply, style = MaterialTheme.typography.headlineMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text("You said: “${voice.heard}”", style = MaterialTheme.typography.bodySmall, color = Ink.TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    phase == VoicePhase.OFF -> {
                        Text(if (settings.voiceEnabled) "Microphone off" else "Voice is off", style = MaterialTheme.typography.titleLarge)
                        Text(voice.problem ?: "Tap Type to write a request instead.", style = MaterialTheme.typography.bodySmall, color = Ink.TextSecondary)
                    }
                    wakeArmed -> {
                        Text("Say “${settings.wakePhrase.replaceFirstChar { it.uppercase() }}”", style = MaterialTheme.typography.titleLarge)
                        Text("For example: “turn off the kitchen” or “set a timer for ten minutes”.", style = MaterialTheme.typography.bodySmall, color = Ink.TextSecondary)
                    }
                    else -> {
                        Text("Tap the microphone to talk", style = MaterialTheme.typography.titleLarge)
                        Text("The microphone is off until you tap it.", style = MaterialTheme.typography.bodySmall, color = Ink.TextSecondary)
                    }
                }
            }

            when {
                listening -> {
                    LevelMeter(voice.level)
                    OutlinedButton(onClick = { graph.voice.cancel() }, modifier = Modifier.height(Dim.Touch)) { Text("Cancel") }
                }
                working || speaking -> OutlinedButton(onClick = { graph.voice.cancel() }, modifier = Modifier.height(Dim.Touch)) { Text("Stop") }
                voice.notice != null && settings.voiceEnabled -> OutlinedButton(onClick = { graph.voice.listenNow() }, modifier = Modifier.height(Dim.Touch)) { Text("Try again") }
                hasResult -> OutlinedButton(onClick = { graph.voice.dismiss() }, modifier = Modifier.height(Dim.Touch)) { Text("OK") }
                else -> {
                    if (wakeArmed) MicDot()
                    LabeledButton(Icons.Default.Keyboard, if (typing) "Close" else "Type", { typing = !typing }, container = Ink.Raised)
                }
            }
        }
        if (working) LinearProgressIndicator(Modifier.fillMaxWidth().height(6.dp).align(Alignment.BottomCenter), color = Ink.Assistant, trackColor = Ink.Raised)
    }
}

private val ListeningFill = Color(0xFF12304A)

/** Five bars that rise with the speaker's voice: proof, visible across the room, that it can hear you. */
@Composable
private fun LevelMeter(level: Float) {
    Row(Modifier.height(56.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (i in 0 until 5) {
            // The middle bars react first and most, like a simple sound-level display.
            val weight = listOf(0.5f, 0.8f, 1f, 0.8f, 0.5f)[i]
            val h = (8 + 48 * (level * weight).coerceIn(0f, 1f)).dp
            Box(Modifier.width(8.dp).height(h).clip(RoundedCornerShape(4.dp)).background(Ink.Assistant))
        }
    }
}

/** A steady dot plus the words "Mic on": the microphone state is never implied by colour alone. */
@Composable
fun MicDot(color: Color = Ink.Assistant, textColor: Color = Ink.Text) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.size(12.dp).clip(CircleShape).background(color))
        Text("Mic on", style = MaterialTheme.typography.titleSmall, color = textColor)
    }
}
