package dev.privateassistant.app.ui

import android.content.ContentResolver
import android.content.Intent
import android.provider.Settings
import androidx.annotation.StringRes
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.privateassistant.app.R
import dev.privateassistant.app.diag.PinSession

enum class Screen(@StringRes val label: Int) { HOME(R.string.launcher_home), APPS(R.string.launcher_apps), SETTINGS(R.string.launcher_settings) }

/**
 * Where the launcher is: the rail destination, the Settings page, and whether a setup run was asked for.
 * The activity owns it, so the Home key ([goHome]) and coming back from another app, the screen saver
 * or the lock screen ([returned]) reach the same state the screens use. Idling is Android's: after the
 * screen timeout it starts the app's screen saver ([dev.privateassistant.app.ClockDream]).
 */
@Stable
class LauncherState {
    var screen by mutableStateOf(Screen.HOME)
    var section by mutableStateOf(SettingsSection.STATUS)
    var rerunSetup by mutableStateOf(false)

    /**
     * Bumped by [goHome]. Everything under the rail is composed afresh, so every panel, dialog,
     * sub-view and half-typed field is closed without each one having to listen for Home.
     */
    var resets by mutableIntStateOf(0)
        private set

    /** Set by [leaving]: the next [returned] keeps the page, because the app itself went away for a moment. */
    private var keepPage = false

    /** A touch. Anything the app opened has come back by now, so a later return is an ordinary one. */
    fun touched() {
        keepPage = false
    }

    /**
     * The app itself opens something on top and expects to come back to the same page: one of
     * Android's settings screens, a share sheet, Android's unlock prompt. [keep] false for another app,
     * which is left as a launcher leaves it: coming back lands on the dashboard.
     */
    fun leaving(keep: Boolean = true) {
        keepPage = keep
    }

    /** The Home key, or the launcher's own icon: the dashboard, with nothing open and Settings locked. */
    fun goHome() {
        screen = Screen.HOME
        section = SettingsSection.STATUS
        rerunSetup = false
        resets++
        PinSession.lock()
        touched()
    }

    /**
     * Back in front. After the screen saver, the screen being off, the lock screen or another app it is
     * the dashboard, as after Home. Only a return from something the app opened itself ([leaving])
     * stays on the page it was on.
     */
    fun returned() {
        val keep = keepPage
        keepPage = false
        if (!keep) goHome()
    }

    companion object {
        /** ACTION_MAIN with the HOME category (the Home key) or LAUNCHER (this app's own icon). */
        fun isHomeIntent(intent: Intent?): Boolean =
            intent?.action == Intent.ACTION_MAIN &&
                (intent.hasCategory(Intent.CATEGORY_HOME) || intent.hasCategory(Intent.CATEGORY_LAUNCHER))

        /** Another app's launcher entry, as opposed to a settings screen or share sheet the app opens for a moment. */
        fun isAppLaunch(intent: Intent?): Boolean = intent?.action == Intent.ACTION_MAIN && intent.hasCategory(Intent.CATEGORY_LAUNCHER)
    }
}

/**
 * The one brightness policy, for the dashboard's window and the screen saver's. Each level is a cap:
 * the window override only ever lowers the screen, never above the household's own brightness setting
 * when it is known. Both are recomputed as night begins and ends.
 */
object ScreenBrightness {
    /** The screen saver by day. */
    const val IDLE_DAY = 0.3f

    /** The screen saver at night (22:00–07:00): enough to read the time, not to light the room. */
    const val IDLE_NIGHT = 0.05f

    /** The awake dashboard at night. */
    const val NIGHT = 0.2f

    /** Never fully black: some panels switch the backlight off at 0. */
    private const val FLOOR = 0.01f

    /**
     * The dashboard: 0–1 at night, or null to follow the system by day.
     * [system] is the household's brightness 0–1, or null when unknown or automatic.
     */
    fun dashboard(night: Boolean, system: Float? = null): Float? = if (night) capped(NIGHT, system) else null

    /** The screen saver ([dev.privateassistant.app.ClockDream]): always dimmed, more so at night. */
    fun dream(night: Boolean, system: Float? = null): Float = capped(if (night) IDLE_NIGHT else IDLE_DAY, system)

    private fun capped(cap: Float, system: Float?): Float = (if (system != null) minOf(cap, system) else cap).coerceAtLeast(FLOOR)

    /** The system brightness 0–1 when set by hand; null with automatic brightness or when unreadable. */
    fun system(resolver: ContentResolver): Float? = runCatching {
        if (Settings.System.getInt(resolver, Settings.System.SCREEN_BRIGHTNESS_MODE) == Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC) return null
        Settings.System.getInt(resolver, Settings.System.SCREEN_BRIGHTNESS) / 255f
    }.getOrNull()
}

/**
 * How the status and navigation bars look over a palette. The bars are transparent over the page
 * (edge to edge), so their icons must be dark on a light page and light on a dark one; on the ringing
 * screen they are hidden, a swipe from the edge brings them back. The screen saver is fullscreen itself.
 */
data class SystemBars(val darkIcons: Boolean, val hidden: Boolean) {
    companion object {
        // The ringing screen is the page colour by day (black at night, when the palette is dark anyway).
        fun of(palette: Palette, ringing: Boolean): SystemBars = SystemBars(darkIcons = palette.isLight, hidden = ringing)
    }
}
