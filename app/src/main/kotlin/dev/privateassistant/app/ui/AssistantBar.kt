package dev.privateassistant.app.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.privateassistant.app.AppGraph
import dev.privateassistant.app.voice.VoicePhase

/**
 * The assistant, on every screen. One line when idle; it grows and changes
 * colour while listening, working or answering so its state can be read from
 * across the room, and it always says in words what the microphone is doing.
 */
@Composable
fun AssistantBar(graph: AppGraph, modifier: Modifier = Modifier, onTurnOnVoice: () -> Unit) {
    val voice by graph.voice.state.collectAsStateWithLifecycle()
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    var typing by remember { mutableStateOf(false) }
    var typed by remember { mutableStateOf("") }

    val phase = voice.phase
    val busy = phase == VoicePhase.LISTENING || phase == VoicePhase.THINKING || phase == VoicePhase.SPEAKING
    val hasResult = voice.reply.isNotEmpty() || voice.notice != null
    val expanded = busy || hasResult
    val accent = when {
        voice.notice != null -> Ink.Alert
        busy -> Ink.Assistant
        else -> Ink.Hairline
    }
    val wakeArmed = phase == VoicePhase.IDLE && settings.wakeWordEnabled && voice.micActive

    fun send() {
        if (typed.isNotBlank()) graph.voice.submitText(typed)
        typed = ""
        typing = false
    }

    Column(
        modifier
            .fillMaxWidth()
            .animateContentSize()
            .clip(RoundedCornerShape(Dim.CardRadius))
            .background(Ink.Card)
            .border(if (expanded) 3.dp else 1.dp, accent, RoundedCornerShape(Dim.CardRadius))
            .heightIn(min = 72.dp)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            // The round button always does the obvious thing: talk when idle, stop when busy.
            Box(
                Modifier
                    .size(Dim.Touch)
                    .clip(CircleShape)
                    .background(if (busy) Ink.Assistant else Ink.Raised)
                    .clickable(role = Role.Button, onClickLabel = if (busy) "Stop" else "Talk") {
                        if (busy) graph.voice.cancel() else if (phase == VoicePhase.OFF && !settings.voiceEnabled) onTurnOnVoice() else graph.voice.listenNow()
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    when {
                        phase == VoicePhase.THINKING || phase == VoicePhase.SPEAKING -> Icons.Default.Stop
                        phase == VoicePhase.OFF -> Icons.Default.MicOff
                        else -> Icons.Default.Mic
                    },
                    contentDescription = null,
                    tint = if (busy) Ink.Background else Ink.Text,
                    modifier = Modifier.size(28.dp),
                )
            }

            Column(Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite }) {
                when {
                    phase == VoicePhase.LISTENING -> Text("Listening…", style = MaterialTheme.typography.headlineMedium, color = Ink.Assistant)
                    phase == VoicePhase.THINKING -> {
                        if (voice.heard.isNotEmpty()) Text("“${voice.heard}”", style = MaterialTheme.typography.headlineSmall)
                        Text(if (voice.slow) "Still working on it…" else "Working on it…", style = MaterialTheme.typography.titleSmall, color = Ink.Assistant)
                    }
                    voice.notice != null -> {
                        if (voice.heard.isNotEmpty()) Text("“${voice.heard}”", style = MaterialTheme.typography.titleSmall, color = Ink.TextSecondary)
                        Text(voice.notice!!, style = MaterialTheme.typography.headlineSmall, color = Ink.Alert)
                    }
                    voice.reply.isNotEmpty() -> {
                        Text("“${voice.heard}”", style = MaterialTheme.typography.titleSmall, color = Ink.TextSecondary)
                        Text(voice.reply, style = MaterialTheme.typography.headlineSmall)
                    }
                    phase == VoicePhase.OFF -> {
                        Text(if (settings.voiceEnabled) "Microphone off" else "Voice is off", style = MaterialTheme.typography.titleMedium)
                        Text(voice.problem ?: "Tap the keyboard to type a request.", style = MaterialTheme.typography.bodySmall, color = Ink.TextSecondary)
                    }
                    wakeArmed -> {
                        Text("Say “${settings.wakePhrase.replaceFirstChar { it.uppercase() }}”", style = MaterialTheme.typography.titleMedium)
                        Text("For example: “turn off the kitchen” or “set a timer for ten minutes”.", style = MaterialTheme.typography.bodySmall, color = Ink.TextSecondary)
                    }
                    else -> {
                        Text("Tap the microphone to talk", style = MaterialTheme.typography.titleMedium)
                        Text("The microphone is off until you tap it.", style = MaterialTheme.typography.bodySmall, color = Ink.TextSecondary)
                    }
                }
            }

            when {
                phase == VoicePhase.SPEAKING || phase == VoicePhase.LISTENING || phase == VoicePhase.THINKING ->
                    OutlinedButton(onClick = { graph.voice.cancel() }, modifier = Modifier.heightIn(min = Dim.Touch)) { Text(if (phase == VoicePhase.LISTENING) "Cancel" else "Stop") }
                voice.notice != null && settings.voiceEnabled ->
                    OutlinedButton(onClick = { graph.voice.listenNow() }, modifier = Modifier.heightIn(min = Dim.Touch)) { Text("Try again") }
                hasResult -> OutlinedButton(onClick = { graph.voice.dismiss() }, modifier = Modifier.heightIn(min = Dim.Touch)) { Text("OK") }
            }
            if (!busy) {
                if (wakeArmed) MicDot()
                IconButton(onClick = { typing = !typing }, modifier = Modifier.size(Dim.Touch)) {
                    Icon(Icons.Default.Keyboard, contentDescription = "Type a request", modifier = Modifier.size(28.dp))
                }
            }
        }
        if (phase == VoicePhase.THINKING) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Ink.Assistant, trackColor = Ink.Raised)
        if (typing && !busy) {
            OutlinedTextField(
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
        }
    }
}

/** A steady dot plus the words "Mic on": the microphone state is never implied by colour alone. */
@Composable
fun MicDot(color: Color = Ink.Assistant) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.size(10.dp).clip(CircleShape).background(color))
        Text("Mic on", style = MaterialTheme.typography.labelSmall, color = Ink.TextSecondary)
    }
}
