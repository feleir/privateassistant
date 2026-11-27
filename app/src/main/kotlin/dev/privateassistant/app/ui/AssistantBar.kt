package dev.privateassistant.app.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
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
import androidx.compose.material.icons.filled.HourglassTop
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.privateassistant.app.AppGraph
import dev.privateassistant.app.voice.VoicePhase

/** The slim bar's height while idle, listening or working. */
val AssistantBarHeight = 72.dp

/** The bar grows to this only to show an answer (or "didn't catch that"). */
val AssistantBarAnswerHeight = 112.dp

private const val WEEK_MILLIS = 7 * 24 * 60 * 60_000L
private const val AFTER_MISHEAR_MILLIS = 10 * 60_000L

/**
 * The assistant, on every screen: a slim strip that grows only to show an answer.
 *
 * Idle it is a mic glyph, the wake phrase, "Mic on"/"Mic off" in words and a Type button. An
 * example request appears only in the first week, or for a while after a request it did not
 * understand. Listening fills blue with a meter that moves with your voice; working shows what was
 * heard and a moving bar; the answer is large text. It always says in words what the microphone is doing.
 */
@Composable
fun AssistantBar(graph: AppGraph, modifier: Modifier = Modifier, onTurnOnVoice: () -> Unit) {
    val voice by graph.voice.state.collectAsStateWithLifecycle()
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    var typing by remember { mutableStateOf(false) }
    var typed by remember { mutableStateOf("") }
    var misheardAt by remember { mutableLongStateOf(0L) }
    LaunchedEffect(voice.notice) { if (voice.notice != null) misheardAt = System.currentTimeMillis() }

    val phase = voice.phase
    // The answer has been said and the microphone is open for a follow-up: the answer stays, with a quiet cue.
    val followUp = phase == VoicePhase.LISTENING && voice.followUp && voice.reply.isNotEmpty()
    val listening = phase == VoicePhase.LISTENING && !followUp
    val working = phase == VoicePhase.THINKING
    val speaking = phase == VoicePhase.SPEAKING
    val busy = listening || working || speaking || followUp
    // Settings → Voice → Speech → "Let me interrupt it": while it talks, the round button stops it and listens at once.
    val interrupts = speaking && settings.interruptEnabled
    val hasResult = voice.reply.isNotEmpty() || voice.notice != null
    val wakeArmed = phase == VoicePhase.IDLE && settings.wakeWordEnabled && voice.micActive
    val now = System.currentTimeMillis()
    val showExample = (settings.firstUseAtMillis > 0 && now - settings.firstUseAtMillis < WEEK_MILLIS) || now - misheardAt < AFTER_MISHEAR_MILLIS
    val expanded = hasResult && !typing && !listening && !working
    val shape = RoundedCornerShape(Dim.CardRadius)

    // Type puts the cursor in the field and opens the keyboard. Without the focus the keys went to the
    // dashboard instead: a hardware keyboard (or adb input) moved the focus to the first scene chip and
    // its Space and Enter activated that scene, while the request was never sent (25 November).
    val field = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(typing, busy) {
        if (typing && !busy) {
            runCatching { field.requestFocus() }
            keyboard?.show()
        }
    }

    fun send() {
        if (typed.isNotBlank()) graph.voice.submitText(typed)
        typed = ""
        typing = false
    }

    val motion = rememberMotion()
    Box(
        modifier
            .fillMaxWidth()
            // Grows to an answer and back rather than jumping (no animation when motion is off).
            .then(if (motion) Modifier.animateContentSize(tween(Motion.SHORT_MILLIS, easing = FastOutSlowInEasing)) else Modifier)
            // At least the slim strip (or the answer's height); larger text or a long answer makes it taller
            // rather than cutting it off.
            .heightIn(min = if (expanded) AssistantBarAnswerHeight else AssistantBarHeight)
            .clip(shape)
            .background(if (listening) Ink.ListeningFill else Ink.Card)
            .border(if (listening || working) 3.dp else 1.dp, if (listening || working) Ink.Assistant else Ink.Hairline, shape),
        contentAlignment = Alignment.CenterStart,
    ) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            // The round button always does the obvious thing: talk when idle, stop when busy.
            Box(
                Modifier
                    .size(56.dp)
                    .clip(CircleShape)
                    .background(if (listening || working) Ink.Assistant else Ink.Raised)
                    .focusRing(28.dp)
                    .clickable(role = Role.Button, onClickLabel = if (interrupts) STOP_AND_LISTEN else if (busy) "Stop" else "Talk") {
                        if (interrupts) graph.voice.interrupt()
                        else if (busy) graph.voice.cancel() else if (phase == VoicePhase.OFF && !settings.voiceEnabled) onTurnOnVoice() else graph.voice.listenNow()
                    }
                    // Its name says what a tap does now (WCAG 1.1.1, 4.1.2); the glyph alone is not a name.
                    .semantics { contentDescription = micButtonName(busy, phase == VoicePhase.OFF && !settings.voiceEnabled, interrupts) },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    when {
                        working -> Icons.Default.Stop
                        followUp || interrupts -> Icons.Default.Mic
                        speaking || (hasResult && voice.notice == null) -> Icons.AutoMirrored.Filled.VolumeUp
                        phase == VoicePhase.OFF -> Icons.Default.MicOff
                        else -> Icons.Default.Mic
                    },
                    contentDescription = null,
                    tint = if (listening || working) Ink.Background else Ink.Text,
                    modifier = Modifier.size(30.dp),
                )
            }

            Column(Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite }) {
                when {
                    typing && !busy -> OutlinedTextField(
                        value = typed,
                        onValueChange = { typed = it },
                        modifier = Modifier.fillMaxWidth().focusRequester(field),
                        placeholder = { Text("Type a request") },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyLarge,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(onSend = { send() }),
                        trailingIcon = { IconButton(onClick = { send() }) { Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send") } },
                        shape = RoundedCornerShape(Dim.ControlRadius),
                    )
                    listening -> {
                        Text("Listening…", style = MaterialTheme.typography.headlineLarge, color = Ink.Text, maxLines = 1)
                        if (voice.notice != null) Text(voice.notice!!, style = MaterialTheme.typography.bodySmall, color = Ink.Text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    working && voice.preparing -> {
                        // A cold start of the language model: not stuck, and not the usual short wait.
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Icon(Icons.Default.HourglassTop, contentDescription = null, tint = Ink.Assistant, modifier = Modifier.size(28.dp))
                            Text("Getting ready…", style = MaterialTheme.typography.headlineSmall, maxLines = 1)
                        }
                        Text(
                            "The assistant is starting up, about 40 seconds. Then: “${voice.heard}”",
                            style = MaterialTheme.typography.bodySmall, color = Ink.Text, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        )
                    }
                    working -> {
                        Text("“${voice.heard}”", style = MaterialTheme.typography.headlineSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(if (voice.slow) "Still working on it…" else "Working on it…", style = MaterialTheme.typography.bodySmall, color = Ink.Assistant)
                    }
                    voice.notice != null -> {
                        // A mishear is ordinary, not an alarm: plain text, no red, and an example to follow.
                        Text(voice.notice!!, style = MaterialTheme.typography.headlineMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            if (voice.heard.isNotEmpty()) "Heard: “${voice.heard}”. Try: “turn off the kitchen”." else "Try: “turn off the kitchen” or “set a timer for ten minutes”.",
                            style = MaterialTheme.typography.bodySmall, color = Ink.TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                    voice.reply.isNotEmpty() -> {
                        Text(voice.reply, style = MaterialTheme.typography.headlineMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
                        if (followUp) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                LevelMeter(voice.level, height = 24.dp)
                                Text(FOLLOW_UP_CUE, style = MaterialTheme.typography.bodySmall, color = Ink.Assistant, maxLines = 1)
                            }
                        } else {
                            Text("You said: “${voice.heard}”", style = MaterialTheme.typography.bodySmall, color = Ink.TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    phase == VoicePhase.OFF -> {
                        Text(if (settings.voiceEnabled) "Microphone off" else "Voice is off", style = MaterialTheme.typography.titleLarge, maxLines = 1)
                        Text(voice.problem ?: "Tap Type to write a request instead.", style = MaterialTheme.typography.bodySmall, color = Ink.TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    wakeArmed -> {
                        Text("Say “${settings.wakePhrase.replaceFirstChar { it.uppercase() }}”", style = MaterialTheme.typography.titleLarge, maxLines = 1)
                        if (showExample) Text("For example: “turn off the kitchen” or “set a timer for ten minutes”.", style = MaterialTheme.typography.bodySmall, color = Ink.TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    else -> {
                        Text("Tap the microphone to talk", style = MaterialTheme.typography.titleLarge, maxLines = 1)
                        if (showExample) Text("For example: “turn off the kitchen”.", style = MaterialTheme.typography.bodySmall, color = Ink.TextSecondary, maxLines = 1)
                    }
                }
            }

            when {
                listening -> {
                    LevelMeter(voice.level)
                    OutlinedButton(onClick = { graph.voice.cancel() }, modifier = Modifier.height(Dim.Touch)) { Text("Cancel") }
                }
                working || speaking -> OutlinedButton(onClick = { graph.voice.cancel() }, modifier = Modifier.height(Dim.Touch)) { Text("Stop") }
                // Stops listening for a follow-up and puts the answer away.
                followUp -> OutlinedButton(onClick = { graph.voice.cancel(); graph.voice.dismiss() }, modifier = Modifier.height(Dim.Touch)) { Text("Close") }
                voice.notice != null && settings.voiceEnabled -> OutlinedButton(onClick = { graph.voice.listenNow() }, modifier = Modifier.height(Dim.Touch)) { Text("Try again") }
                hasResult -> OutlinedButton(onClick = { graph.voice.dismiss() }, modifier = Modifier.height(Dim.Touch)) { Text("OK") }
                else -> {
                    // The microphone's state in words, always: trust depends on it.
                    MicState(on = voice.micActive && phase != VoicePhase.OFF)
                    Row(
                        Modifier
                            .height(Dim.Touch)
                            .clip(RoundedCornerShape(Dim.ControlRadius))
                            .background(Ink.Raised)
                            .focusRing()
                            .clickable(role = Role.Button, onClickLabel = if (typing) "Close typing" else "Type a request") { typing = !typing }
                            .padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(Icons.Default.Keyboard, contentDescription = null, tint = Ink.Text, modifier = Modifier.size(24.dp))
                        Text(if (typing) "Close" else "Type", style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
        if (working) LinearProgressIndicator(Modifier.fillMaxWidth().height(6.dp).align(Alignment.BottomCenter), color = Ink.Assistant, trackColor = Ink.Raised)
    }
}

/** The round button's name for TalkBack: what a tap does now. */
fun micButtonName(busy: Boolean, voiceOff: Boolean, interrupts: Boolean = false): String = when {
    interrupts -> "Stop the assistant and listen"
    busy -> "Stop the assistant"
    voiceOff -> "Turn on voice"
    else -> "Talk to the assistant"
}

/** "Mic on" with a filled dot, "Mic off" with a hollow one: words first, the dot only repeats them. */
@Composable
private fun MicState(on: Boolean) {
    if (on) MicDot(textColor = Ink.TextSecondary, small = true)
    else Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.size(12.dp).clip(CircleShape).border(2.dp, Ink.TextSecondary, CircleShape))
        Text("Mic off", style = MaterialTheme.typography.bodySmall, color = Ink.TextSecondary)
    }
}

/** Five bars that rise with the speaker's voice: proof, visible across the room, that it can hear you. Smaller for a follow-up. */
@Composable
private fun LevelMeter(level: Float, height: androidx.compose.ui.unit.Dp = 56.dp) {
    val bar = if (height < 56.dp) 5.dp else 8.dp
    Row(Modifier.height(height), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(bar * 0.75f)) {
        for (i in 0 until 5) {
            // The middle bars react first and most, like a simple sound-level display.
            val weight = listOf(0.5f, 0.8f, 1f, 0.8f, 0.5f)[i]
            val h = height * ((8f + 48f * (level * weight).coerceIn(0f, 1f)) / 56f)
            Box(Modifier.width(bar).height(h).clip(RoundedCornerShape(4.dp)).background(Ink.Assistant))
        }
    }
}

/** A steady dot plus the words "Mic on": the microphone state is never implied by colour alone. */
@Composable
fun MicDot(color: Color = Ink.Assistant, textColor: Color = Ink.Text, small: Boolean = false) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.size(12.dp).clip(CircleShape).background(color))
        Text("Mic on", style = if (small) MaterialTheme.typography.bodySmall else MaterialTheme.typography.titleSmall, color = textColor)
    }
}
