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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.privateassistant.app.ClockDream
import dev.privateassistant.app.R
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

@Composable
fun ScreenSaverStatus.word(): String = stringResource(
    when (this) {
        ScreenSaverStatus.ON -> R.string.screensaver_on
        ScreenSaverStatus.OFF -> R.string.screensaver_off
        ScreenSaverStatus.OTHER -> R.string.screensaver_another_one
        ScreenSaverStatus.UNKNOWN -> R.string.screensaver_cant_tell
    },
)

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
            stringResource(R.string.dream_name),
            if (status == ScreenSaverStatus.OTHER) stringResource(R.string.screensaver_another_chosen) else status.word(),
            stringResource(
                when (status) {
                    ScreenSaverStatus.ON -> if (charging == false) R.string.screensaver_docked_only else R.string.screensaver_what_it_shows
                    ScreenSaverStatus.UNKNOWN -> R.string.screensaver_check
                    else -> R.string.screensaver_choose
                },
            ),
        )
    }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        QuietButton(stringResource(R.string.screensaver_open_settings)) {
            ScreenSaver.settingsIntents().firstOrNull { runCatching { context.startActivity(it) }.isSuccess }
        }
    }
    MoreInfo(stringResource(R.string.screensaver_about))
}
