package dev.privateassistant.app

import android.provider.Settings
import java.time.Clock
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * The app as the JVM tests run it (robolectric.properties): the same [App], on a tablet whose own clock is set to
 * 24-hour. Robolectric's tablet speaks US English, which would make "Like the tablet" (the default clock) 12-hour, so
 * every screenshot would change with its locale. A test of "Like the tablet" sets the tablet's switch itself.
 *
 * The app's clock ([AppClock]) is stopped at [NOW], Thursday 26 November 2026 at 23:34 on the computer's own time zone,
 * so the date, the times and the timers on every screenshot are the same on every run, whenever it is run. It is also
 * offline ([App.offline]): what the weather service would answer today is not in any screenshot.
 */
class TestApp : App() {
    override fun onCreate() {
        Settings.System.putString(contentResolver, Settings.System.TIME_12_24, "24")
        val zone = ZoneId.systemDefault()
        AppClock.fixed = Clock.fixed(NOW.atZone(zone).toInstant(), zone)
        App.offline = true
        super.onCreate()
    }

    companion object {
        val NOW: LocalDateTime = LocalDateTime.of(2026, 11, 26, 23, 34)
    }
}
