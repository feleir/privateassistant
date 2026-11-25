package dev.privateassistant.app.ui

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
 * permission), so Settings → This tablet shows the state and opens Android's screen saver settings.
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

/** Settings → This tablet: whether the clock is the screen saver, and the way to Android's setting. */
@Composable
fun ScreenSaverSetup() {
    val context = LocalContext.current
    var status by remember { mutableStateOf(ScreenSaver.status(context)) }
    var charging by remember { mutableStateOf(ScreenSaver.whileCharging(context)) }
    // Read again while shown, so coming back from Android's settings shows the new choice.
    LaunchedEffect(Unit) {
        while (true) {
            status = ScreenSaver.status(context)
            charging = ScreenSaver.whileCharging(context)
            delay(1500)
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            "Screen saver: Private Assistant clock — " + when (status) {
                ScreenSaverStatus.ON -> "on"
                ScreenSaverStatus.OFF -> "off"
                ScreenSaverStatus.OTHER -> "another screen saver is chosen"
                ScreenSaverStatus.UNKNOWN -> "can't tell"
            },
            style = MaterialTheme.typography.bodyLarge,
        )
        Note(
            when (status) {
                ScreenSaverStatus.ON -> "After the screen timeout the tablet shows the time, the weather, what is on and the next alarm, dimmer at night." +
                    if (charging == false) " Android starts it only while docked; choose “While charging” there for a tablet that is always plugged in." else ""
                ScreenSaverStatus.UNKNOWN -> "Open Android's screen saver settings to check that “Private Assistant clock” is chosen."
                else -> "In Android's screen saver settings, choose “Private Assistant clock” and switch it on, so the tablet shows the time when idle instead of going dark."
            },
        )
        QuietButton("Open screen saver settings") {
            ScreenSaver.settingsIntents().firstOrNull { runCatching { context.startActivity(it) }.isSuccess }
        }
    }
}
