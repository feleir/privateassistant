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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.privateassistant.app.AppGraph
import dev.privateassistant.app.R
import dev.privateassistant.app.diag.Pin
import dev.privateassistant.app.diag.PinSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Big digits on 56 dp keys. [onSubmit] gets the digits once OK is pressed; the pad clears itself
 * when [resetKey] changes, e.g. after a wrong PIN.
 */
@Composable
fun PinPad(title: String, message: String?, onSubmit: (String) -> Unit, resetKey: Any = Unit, enabled: Boolean = true) {
    var digits by remember(resetKey) { mutableStateOf("") }
    val digitsEntered = pluralStringResource(R.plurals.pinpad_digits_entered, digits.length, digits.length)
    val deleteLabel = stringResource(R.string.pinpad_delete)
    val okLabel = stringResource(R.string.pinpad_ok)
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(title, style = MaterialTheme.typography.headlineSmall)
        // Dots only: the digits are never shown or read aloud, just how many have been typed.
        Row(
            Modifier.height(32.dp).semantics { contentDescription = digitsEntered },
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
                    val label = when (key) { "⌫" -> deleteLabel; "OK" -> okLabel; else -> key }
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
                            if (key == "OK") okLabel else key,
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
    val context = LocalContext.current
    var message by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    val submit: (String) -> Unit = submit@{ pin ->
        if (busy) return@submit
        val wait = PinSession.waitMillis()
        if (wait > 0) {
            val seconds = ((wait + 999) / 1000).toInt()
            message = context.resources.getQuantityString(R.plurals.pinpad_too_many_tries, seconds, seconds)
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
                message = context.getString(R.string.pinpad_wrong)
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
fun PinGate(graph: AppGraph, enabled: Boolean = true, what: String = stringResource(R.string.pinpad_what_settings), content: @Composable () -> Unit) {
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    var unlocked by remember { mutableStateOf(settings.pinHash == null || PinSession.isUnlocked()) }
    DisposableEffect(Unit) { onDispose { PinSession.extendIfUnlocked() } }
    if (!enabled || settings.pinHash == null || unlocked) {
        content()
        return
    }
    val (message, attempt, submit) = rememberPinCheck(graph) { unlocked = true }
    Column(Modifier.fillMaxSize().padding(Dim.Pad), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Dim.Gap, Alignment.CenterVertically)) {
        PinPad(stringResource(R.string.pinpad_enter_to_open, what), message, submit, resetKey = attempt)
        Box(Modifier.width(560.dp)) { Note(stringResource(R.string.pinpad_forgotten)) }
    }
}

/**
 * [ConfirmButton], but when a PIN is set the confirmation also asks for it. With a screen lock the
 * tablet was unlocked to get here, so a plain confirmation is enough.
 */
@Composable
fun PinConfirmButton(graph: AppGraph, label: String, question: String, confirmLabel: String, quiet: Boolean = false, onConfirm: () -> Unit) {
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    if (settings.pinHash == null || LocalDeviceSecure.current) {
        ConfirmButton(label, question, confirmLabel, quiet, onConfirm)
        return
    }
    var asking by remember { mutableStateOf(false) }
    if (quiet) QuietButton(label) { asking = true } else TextButton(onClick = { asking = true }) { Text(label, color = Ink.Alert) }
    if (asking) {
        val (message, attempt, submit) = rememberPinCheck(graph) { asking = false; onConfirm() }
        AlertDialog(
            onDismissRequest = { asking = false },
            title = { Text(question) },
            // i18n 0.3: lowercased as before ("Enter the pin to remove"); a language whose words keep capitals needs another way.
            text = { PinPad(stringResource(R.string.pinpad_enter_to, confirmLabel).lowercase().replaceFirstChar { it.uppercase() }, message, submit, resetKey = attempt) },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { asking = false }) { Text(stringResource(R.string.pinpad_cancel)) } },
        )
    }
}

/** Settings → Tablet & privacy → PIN for Settings: set, change or remove the PIN. */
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
    val different = stringResource(R.string.pinpad_different)
    Note(
        stringResource(
            when {
                secure -> if (settings.pinHash == null) R.string.pinpad_screen_lock else R.string.pinpad_screen_lock_pin_set
                settings.pinHash == null -> R.string.pinpad_optional
                else -> R.string.pinpad_set
            },
        ),
    )
    MoreInfo(stringResource(R.string.pinpad_more_info))
    if (saved) Text(stringResource(R.string.pinpad_saved), style = MaterialTheme.typography.bodyMedium, color = Ink.Timer)
    if (!setting) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            QuietButton(stringResource(if (settings.pinHash == null) R.string.pinpad_set_a_pin else R.string.pinpad_change)) { setting = true; first = null; message = null; saved = false }
            if (settings.pinHash != null) {
                PinConfirmButton(graph, stringResource(R.string.pinpad_remove_pin), stringResource(R.string.pinpad_remove_question), stringResource(R.string.pinpad_remove)) {
                    graph.settings.update { it.copy(pinHash = null) }
                    saved = false
                }
            }
        }
        if (settings.pinHash != null) Note(stringResource(R.string.pinpad_forgotten))
        return
    }
    // Changing an existing PIN happens inside Settings, which was already unlocked with the old one.
    PinPad(
        stringResource(if (first == null) R.string.pinpad_choose else R.string.pinpad_again),
        message,
        onSubmit = { pin ->
            val chosen = first
            when {
                chosen == null -> { first = pin; message = null; attempt++ }
                chosen != pin -> { first = null; message = different; attempt++ }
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
    TextButton(onClick = { setting = false; first = null; message = null }) { Text(stringResource(R.string.pinpad_cancel)) }
    Note(stringResource(R.string.pinpad_forgotten))
}
