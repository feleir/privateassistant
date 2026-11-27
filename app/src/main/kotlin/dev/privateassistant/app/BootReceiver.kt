package dev.privateassistant.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Brings the app back after a reboot or an app update. Creating the Application reconnects the
 * drivers and restores timers, alarms and reminders; this then sets the system alarms again,
 * because Android forgets them at a reboot, and starts voice again ([dev.privateassistant.app.voice.VoiceRestart]).
 * Android 14+ refuses a microphone service started from here; the app, as the tablet's home app, then brings
 * its dashboard forward, which starts voice (docs/SPEECH.md, "Voice comes back by itself").
 *
 * BOOT_COMPLETED reaches each Android user only once that user is unlocked. On a tablet where the
 * app lives in a secondary user (user 10 on the test tablet) nothing here runs, and nothing rings,
 * until someone switches to and unlocks that user after the restart (docs/TESTING.md, "Reboot and power cut").
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in HANDLED) return
        val graph = (context.applicationContext as? App)?.graph ?: return
        graph.rescheduleAlarms()
        graph.voiceRestart.afterBroadcast(if (intent.action == Intent.ACTION_BOOT_COMPLETED) "a reboot" else "an app update")
    }

    companion object {
        val HANDLED = setOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED)
    }
}
