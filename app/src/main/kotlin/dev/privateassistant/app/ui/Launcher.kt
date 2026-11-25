package dev.privateassistant.app.ui

import android.content.ContentResolver
import android.content.Intent
import android.provider.Settings
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.privateassistant.app.diag.PinSession

enum class Screen(val label: String) { HOME("Home"), APPS("Apps"), SETTINGS("Settings") }

/**
 * Where the launcher is: the rail destination, the Settings page, and whether the idle clock shows.
 * The activity owns it, so the Home key ([goHome]) and coming back from another app ([returned])
 * reach the same state the screens use.
 */
@Stable
class LauncherState(private val startIdle: Boolean = false) {
    var screen by mutableStateOf(Screen.HOME)
    var section by mutableStateOf(SettingsSection.STATUS)
    var idle by mutableStateOf(startIdle)
    var rerunSetup by mutableStateOf(false)

    /** Changes on every touch, Home press and return; the idle countdown starts again from each change. */
    var activity by mutableIntStateOf(0)
        private set

    /**
     * Bumped by [goHome]. Everything under the rail is composed afresh, so every panel, dialog,
     * sub-view and half-typed field is closed without each one having to listen for Home.
     */
    var resets by mutableIntStateOf(0)
        private set

    /**
     * The idle countdown started again (a touch, voice, a setting): awake until it runs out.
     * A state built with startIdle (a test hook) stays on the idle clock until touched.
     */
    fun countdownRestarted() {
        if (!startIdle) idle = false
    }

    /** A touch: wakes the idle clock and restarts the countdown. */
    fun touched() {
        idle = false
        activity++
    }

    /** The Home key, or the launcher's own icon: the dashboard, awake, with nothing open and Settings locked. */
    fun goHome() {
        screen = Screen.HOME
        section = SettingsSection.STATUS
        rerunSetup = false
        resets++
        PinSession.lock()
        touched()
    }

    /** Back in front after another app or the screen being off: the dashboard rather than the dim clock. */
    fun returned() {
        if (idle) screen = Screen.HOME
        touched()
    }

    companion object {
        /** ACTION_MAIN with the HOME category (the Home key) or LAUNCHER (this app's own icon). */
        fun isHomeIntent(intent: Intent?): Boolean =
            intent?.action == Intent.ACTION_MAIN &&
                (intent.hasCategory(Intent.CATEGORY_HOME) || intent.hasCategory(Intent.CATEGORY_LAUNCHER))
    }
}

/**
 * The one brightness policy for the launcher's window. Every change of idle or night goes through
 * [level], so the screen cannot stay at an idle level after waking, or at a day level into the night.
 *
 * The window override only ever lowers the screen: each level is capped by the household's own
 * brightness setting when it is known, so idling never makes the tablet brighter than they set it.
 */
object ScreenBrightness {
    /** The idle clock by day. */
    const val IDLE_DAY = 0.3f

    /** The idle clock at night (22:00–07:00): enough to read the time, not to light the room. */
    const val IDLE_NIGHT = 0.05f

    /** The dashboard at night after a touch, whether or not idling is on. */
    const val NIGHT = 0.2f

    /** Never fully black: some panels switch the backlight off at 0. */
    private const val FLOOR = 0.01f

    /**
     * 0–1 for the window, or null to follow the system (the dashboard by day).
     * [system] is the household's brightness 0–1, or null when unknown or automatic.
     */
    fun level(idle: Boolean, night: Boolean, system: Float? = null): Float? {
        val cap = when {
            idle && night -> IDLE_NIGHT
            idle -> IDLE_DAY
            night -> NIGHT
            else -> return null
        }
        return (if (system != null) minOf(cap, system) else cap).coerceAtLeast(FLOOR)
    }

    /** The system brightness 0–1 when set by hand; null with automatic brightness or when unreadable. */
    fun system(resolver: ContentResolver): Float? = runCatching {
        if (Settings.System.getInt(resolver, Settings.System.SCREEN_BRIGHTNESS_MODE) == Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC) return null
        Settings.System.getInt(resolver, Settings.System.SCREEN_BRIGHTNESS) / 255f
    }.getOrNull()
}

/**
 * How the status and navigation bars look over a palette. The bars are transparent over the page
 * (edge to edge), so their icons must be dark on a light page and light on a dark one; on the idle
 * clock and the ringing screen they are hidden, a swipe from the edge brings them back.
 */
data class SystemBars(val darkIcons: Boolean, val hidden: Boolean) {
    companion object {
        fun of(palette: Palette, idleClock: Boolean, ringing: Boolean): SystemBars =
            // The idle clock is black in every theme, so a light palette must not leave dark icons on it.
            // The ringing screen is the page colour by day (black at night, when the palette is dark anyway).
            SystemBars(darkIcons = palette.isLight && !idleClock, hidden = idleClock || ringing)
    }
}
