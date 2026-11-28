package dev.privateassistant.app

import android.provider.Settings

/**
 * The app as the JVM tests run it (robolectric.properties): the same [App], on a tablet whose own clock is set to
 * 24-hour. Robolectric's tablet speaks US English, which would make "Like the tablet" (the default clock) 12-hour, so
 * every screenshot would change with its locale. A test of "Like the tablet" sets the tablet's switch itself.
 */
class TestApp : App() {
    override fun onCreate() {
        Settings.System.putString(contentResolver, Settings.System.TIME_12_24, "24")
        super.onCreate()
    }
}
