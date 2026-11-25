package dev.privateassistant.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Brings the app back after a reboot or an app update. Creating the Application reconnects the
 * drivers and restores timers, alarms and reminders; this then sets the system alarms again,
 * because Android forgets them at a reboot. The voice service starts once the activity is visible,
 * because Android does not allow microphone services to start from the background.
 *
 * BOOT_COMPLETED reaches each Android user only once that user is unlocked. On a tablet where the
 * app lives in a secondary user (user 10 on the test tablet) nothing here runs, and nothing rings,
 * until someone switches to and unlocks that user after the restart (docs/TESTING.md, "Reboot and power cut").
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in HANDLED) return
        (context.applicationContext as? App)?.graph?.rescheduleAlarms()
    }

    companion object {
        val HANDLED = setOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED)
    }
}
