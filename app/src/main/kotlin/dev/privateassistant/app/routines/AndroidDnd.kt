package dev.privateassistant.app.routines

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import dev.privateassistant.core.DndFilter
import dev.privateassistant.core.DndSystem

/**
 * Android's Do Not Disturb through NotificationManager. Needs ACCESS_NOTIFICATION_POLICY in the
 * manifest and "Do Not Disturb access" granted by the user in system settings. The grant belongs
 * to one Android user: on a tablet with several users it must be given in the user the app runs in.
 *
 * Routines use "alarms only": the household's alarms and timers sound on the alarm stream and post
 * CATEGORY_ALARM notifications (TimeAndLists, Speaker.alarm), which that filter lets through.
 */
class AndroidDnd(private val context: Context) : DndSystem {
    private val notifications get() = context.getSystemService(NotificationManager::class.java)

    override val accessGranted: Boolean
        get() = runCatching { notifications?.isNotificationPolicyAccessGranted == true }.getOrDefault(false)

    override fun current(): DndFilter = when (notifications?.currentInterruptionFilter) {
        NotificationManager.INTERRUPTION_FILTER_ALL -> DndFilter.ALL
        NotificationManager.INTERRUPTION_FILTER_PRIORITY -> DndFilter.PRIORITY
        NotificationManager.INTERRUPTION_FILTER_ALARMS -> DndFilter.ALARMS
        NotificationManager.INTERRUPTION_FILTER_NONE -> DndFilter.NONE
        else -> DndFilter.UNKNOWN
    }

    override fun set(filter: DndFilter) {
        val value = when (filter) {
            DndFilter.ALL -> NotificationManager.INTERRUPTION_FILTER_ALL
            DndFilter.PRIORITY -> NotificationManager.INTERRUPTION_FILTER_PRIORITY
            DndFilter.ALARMS -> NotificationManager.INTERRUPTION_FILTER_ALARMS
            DndFilter.NONE -> NotificationManager.INTERRUPTION_FILTER_NONE
            DndFilter.UNKNOWN -> return
        }
        val manager = notifications ?: throw SecurityException("No notification service")
        manager.setInterruptionFilter(value)
    }

    companion object {
        /**
         * Opens the system list of apps with Do Not Disturb access, or this app's own settings page
         * on a build of Android without that list.
         */
        fun openAccessSettings(context: Context) {
            val list = Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val app = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(list) }.recoverCatching { context.startActivity(app) }
        }
    }
}
