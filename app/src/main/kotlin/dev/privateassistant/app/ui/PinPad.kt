package dev.privateassistant.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.privateassistant.app.AppGraph
import dev.privateassistant.app.diag.Pin
import dev.privateassistant.app.diag.PinSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What to do when the PIN is forgotten; shown wherever the PIN is asked for or set. */
const val FORGOTTEN_PIN =
    "Forgotten the PIN? In the tablet's own settings open Apps → Home → Storage → Clear data. " +
        "That also removes the lights, the TV pairing and the rest of the setup."

/**
 * Big digits on 56 dp keys. [onSubmit] gets the digits once OK is pressed; the pad clears itself
 * when [resetKey] changes, e.g. after a wrong PIN.
 */
@Composable
fun PinPad(title: String, message: String?, onSubmit: (String) -> Unit, resetKey: Any = Unit, enabled: Boolean = true) {
    var digits by remember(resetKey) { mutableStateOf("") }
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(title, style = MaterialTheme.typography.headlineSmall)
        // Dots only: the digits are never shown or read aloud, just how many have been typed.
        Row(
            Modifier.height(32.dp).semantics { contentDescription = "${digits.length} digits entered" },
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            repeat(maxOf(Pin.MIN_LENGTH, digits.length)) { i ->
                Box(Modifier.size(18.dp).clip(CircleShape).background(if (i < digits.length) Ink.Text else Ink.Hairline))
            }
        }
        Problem(message)
        for (row in listOf(listOf("1", "2", "3"), listOf("4", "5", "6"), listOf("7", "8", "9"), listOf("⌫", "0", "OK"))) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                for (key in row) {
                    val keyEnabled = enabled && when (key) {
                        "⌫" -> digits.isNotEmpty()
                        "OK" -> digits.length >= Pin.MIN_LENGTH
                        else -> digits.length < Pin.MAX_LENGTH
                    }
                    val label = when (key) { "⌫" -> "Delete"; "OK" -> "OK"; else -> key }
                    Box(
                        Modifier
                            .size(width = 88.dp, height = Dim.Touch)
                            .clip(RoundedCornerShape(Dim.ControlRadius))
                            .background(if (key == "OK" && keyEnabled) Ink.Text else Ink.Raised)
                            .clickable(enabled = keyEnabled, role = Role.Button, onClickLabel = label) {
                                when (key) {
                                    "⌫" -> digits = digits.dropLast(1)
                                    "OK" -> onSubmit(digits)
                                    else -> digits += key
                                }
                            }
                            .semantics { contentDescription = label },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            key,
                            style = if (key == "OK") MaterialTheme.typography.titleMedium else MaterialTheme.typography.headlineMedium,
                            color = when {
                                key == "OK" && keyEnabled -> Ink.Background
                                keyEnabled -> Ink.Text
                                else -> Ink.TextSecondary
                            },
                        )
                    }
                }
            }
        }
    }
}

/** Checks a typed PIN against the stored hash, with a pause after repeated wrong attempts. */
@Composable
private fun rememberPinCheck(graph: AppGraph, onCorrect: () -> Unit): Triple<String?, Int, (String) -> Unit> {
    val scope = rememberCoroutineScope()
    var message by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    val submit: (String) -> Unit = submit@{ pin ->
        if (busy) return@submit
        val wait = PinSession.waitMillis()
        if (wait > 0) {
            message = "Too many tries. Wait ${(wait + 999) / 1000} seconds."
            attempt++
            return@submit
        }
        busy = true
        scope.launch {
            val stored = graph.settings.value.pinHash
            val ok = stored == null || withContext(Dispatchers.Default) { Pin.verify(pin, stored) }
            busy = false
            if (ok) {
                message = null
                PinSession.unlock()
                onCorrect()
            } else {
                PinSession.recordFailure()
                message = "That is not the PIN. Try again."
                attempt++
            }
        }
    }
    return Triple(message, attempt, submit)
}

/**
 * Shows [content] only when no PIN is set or it was entered in the last five minutes. Leaving keeps it
 * unlocked for another five minutes. [enabled] false skips the PIN: with a screen lock, Android's own
 * unlock guards [what] instead ([LockPolicy]), and the PIN is only the fallback for a tablet without one.
 */
@Composable
fun PinGate(graph: AppGraph, enabled: Boolean = true, what: String = "Settings", content: @Composable () -> Unit) {
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    var unlocked by remember { mutableStateOf(settings.pinHash == null || PinSession.isUnlocked()) }
    DisposableEffect(Unit) { onDispose { PinSession.extendIfUnlocked() } }
    if (!enabled || settings.pinHash == null || unlocked) {
        content()
        return
    }
    val (message, attempt, submit) = rememberPinCheck(graph) { unlocked = true }
    Column(Modifier.fillMaxSize().padding(Dim.Pad), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Dim.Gap, Alignment.CenterVertically)) {
        PinPad("Enter the PIN to open $what", message, submit, resetKey = attempt)
        Box(Modifier.width(560.dp)) { Note(FORGOTTEN_PIN) }
    }
}

/**
 * [ConfirmButton], but when a PIN is set the confirmation also asks for it. With a screen lock the
 * tablet was unlocked to get here, so a plain confirmation is enough.
 */
@Composable
fun PinConfirmButton(graph: AppGraph, label: String, question: String, confirmLabel: String, onConfirm: () -> Unit) {
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    if (settings.pinHash == null || LocalDeviceSecure.current) {
        ConfirmButton(label, question, confirmLabel, onConfirm)
        return
    }
    var asking by remember { mutableStateOf(false) }
    TextButton(onClick = { asking = true }) { Text(label, color = Ink.Alert) }
    if (asking) {
        val (message, attempt, submit) = rememberPinCheck(graph) { asking = false; onConfirm() }
        AlertDialog(
            onDismissRequest = { asking = false },
            title = { Text(question) },
            text = { PinPad("Enter the PIN to $confirmLabel".lowercase().replaceFirstChar { it.uppercase() }, message, submit, resetKey = attempt) },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { asking = false }) { Text("Cancel") } },
        )
    }
}

/** Settings → Privacy: set, change or remove the PIN. */
@Composable
fun PinSettings(graph: AppGraph) {
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var setting by remember { mutableStateOf(false) }
    var first by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableStateOf(0) }
    var saved by remember { mutableStateOf(false) }

    val secure = LocalDeviceSecure.current
    Text("PIN for Settings", style = MaterialTheme.typography.titleMedium)
    Note(
        when {
            secure -> "The tablet's own screen lock protects Settings, Apps and other apps: over the lock screen only the dashboard, voice and alarms work. " +
                "This PIN is used only if the screen lock is removed." + if (settings.pinHash == null) "" else " A PIN is set."
            settings.pinHash == null -> "Optional. With a PIN, opening Settings or Apps and removing the lights, TV or downloads asks for it. They then stay open for five minutes. " +
                "A screen lock set in Android's settings does this instead, and keeps the dashboard usable over the lock screen."
            else -> "Set. Settings and Apps ask for it, and stay open for five minutes after. Removing the lights, the TV or a download also asks for it."
        },
    )
    if (saved) Text("PIN saved.", style = MaterialTheme.typography.bodyMedium, color = Ink.Timer)
    if (!setting) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            QuietButton(if (settings.pinHash == null) "Set a PIN" else "Change PIN") { setting = true; first = null; message = null; saved = false }
            if (settings.pinHash != null) {
                PinConfirmButton(graph, "Remove PIN", "Remove the PIN? Anyone at the tablet can then open Settings.", "Remove") {
                    graph.settings.update { it.copy(pinHash = null) }
                    saved = false
                }
            }
        }
        if (settings.pinHash != null) Note(FORGOTTEN_PIN)
        return
    }
    // Changing an existing PIN happens inside Settings, which was already unlocked with the old one.
    PinPad(
        if (first == null) "Choose a PIN of 4 to 8 digits" else "Type the same PIN again",
        message,
        onSubmit = { pin ->
            val chosen = first
            when {
                chosen == null -> { first = pin; message = null; attempt++ }
                chosen != pin -> { first = null; message = "The two PINs were different. Start again."; attempt++ }
                else -> scope.launch {
                    val hash = withContext(Dispatchers.Default) { Pin.hash(pin) }
                    graph.settings.update { it.copy(pinHash = hash) }
                    PinSession.unlock()
                    setting = false
                    first = null
                    saved = true
                }
            }
        },
        resetKey = attempt,
    )
    TextButton(onClick = { setting = false; first = null; message = null }) { Text("Cancel") }
    Note(FORGOTTEN_PIN)
}
