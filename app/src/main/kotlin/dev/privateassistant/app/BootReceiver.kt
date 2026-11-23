package dev.privateassistant.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Brings the dashboard up after a reboot or an app update. Device connections
 * start with the process; the voice service starts once the activity is visible,
 * because Android does not allow microphone services to start from the background.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // Creating the Application is enough to reconnect the drivers.
    }
}
