package dev.privateassistant.app.ui

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.privateassistant.app.ClockDream
import kotlinx.coroutines.delay

enum class ScreenSaverStatus { ON, OFF, OTHER, UNKNOWN }

/**
 * Whether Android uses this app's screen saver. The app cannot choose itself (that needs a system
 * permission), so Settings → Display → Screen saver shows the state and opens Android's screen saver settings.
 */
object ScreenSaver {
    // Android's own keys (Settings.Secure, hidden from the SDK but readable).
    private const val ENABLED = "screensaver_enabled"
    private const val COMPONENTS = "screensaver_components"
    private const val ON_CHARGE = "screensaver_activate_on_sleep"

    /** [components] is Android's comma-separated list; it starts the first one. */
    fun statusOf(enabled: Int?, components: String?, own: ComponentName): ScreenSaverStatus {
        if (enabled == null) return ScreenSaverStatus.UNKNOWN
        if (enabled == 0) return ScreenSaverStatus.OFF
        val first = components?.split(',')?.firstOrNull { it.isNotBlank() }?.trim()?.let(ComponentName::unflattenFromString)
        return if (first == own) ScreenSaverStatus.ON else ScreenSaverStatus.OTHER
    }

    fun status(context: Context): ScreenSaverStatus = runCatching {
        val resolver = context.contentResolver
        val enabled = runCatching { Settings.Secure.getInt(resolver, ENABLED) }.getOrNull()
        statusOf(enabled, Settings.Secure.getString(resolver, COMPONENTS), ComponentName(context, ClockDream::class.java))
    }.getOrDefault(ScreenSaverStatus.UNKNOWN)

    /** True when Android starts the screen saver while charging; null when it cannot be read. */
    fun whileCharging(context: Context): Boolean? = runCatching { Settings.Secure.getInt(context.contentResolver, ON_CHARGE) == 1 }.getOrNull()

    /** Android's screen saver page, then Display, then the settings home on builds without it. */
    fun settingsIntents(): List<Intent> = listOf(Settings.ACTION_DREAM_SETTINGS, Settings.ACTION_DISPLAY_SETTINGS, Settings.ACTION_SETTINGS)
        .map { Intent(it).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
}

/** The screen saver's state in a word, for Settings → Display. Read again whenever it is shown. */
@Composable
fun rememberScreenSaverStatus(): ScreenSaverStatus {
    val context = LocalContext.current
    var status by remember { mutableStateOf(ScreenSaver.status(context)) }
    LaunchedEffect(Unit) {
        while (true) {
            status = ScreenSaver.status(context)
            delay(1500)
        }
    }
    return status
}

fun ScreenSaverStatus.word(): String = when (this) {
    ScreenSaverStatus.ON -> "On"
    ScreenSaverStatus.OFF -> "Off"
    ScreenSaverStatus.OTHER -> "Another one"
    ScreenSaverStatus.UNKNOWN -> "Can't tell"
}

/** Settings → Display → Screen saver: whether the clock is the screen saver, and the way to Android's setting. */
@Composable
fun ScreenSaverSetup() {
    val context = LocalContext.current
    val status = rememberScreenSaverStatus()
    var charging by remember { mutableStateOf(ScreenSaver.whileCharging(context)) }
    // Read again while shown, so coming back from Android's settings shows the new choice.
    LaunchedEffect(Unit) {
        while (true) {
            charging = ScreenSaver.whileCharging(context)
            delay(1500)
        }
    }
    RowGroup {
        ValueRow(
            "Private Assistant clock",
            if (status == ScreenSaverStatus.OTHER) "Another is chosen" else status.word(),
            when (status) {
                ScreenSaverStatus.ON -> if (charging == false) "Android starts it only while docked." else "The time, weather and what is on, when idle."
                ScreenSaverStatus.UNKNOWN -> "Check in Android's screen saver settings."
                else -> "Choose it in Android's screen saver settings."
            },
        )
    }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        QuietButton("Open screen saver settings") {
            ScreenSaver.settingsIntents().firstOrNull { runCatching { context.startActivity(it) }.isSuccess }
        }
    }
    MoreInfo(
        "After Android's screen timeout the tablet shows the time, the weather, what is on and the next alarm, dimmer at night. " +
            "A touch brings the dashboard back; so do the wake phrase and a ringing alarm. From 22:00 to 07:00 the dashboard is dimmer too. " +
            "For a tablet that is always plugged in, choose “While charging” in Android's setting.",
    )
}
