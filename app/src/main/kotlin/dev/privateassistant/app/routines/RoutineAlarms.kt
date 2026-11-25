package dev.privateassistant.app.routines

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import dev.privateassistant.app.App
import dev.privateassistant.core.RoutineAlarm
import java.time.Instant

/**
 * One system alarm for the soonest routine run. Its own request code and receiver, so it never
 * collides with the timer and alarm-clock alarms.
 *
 * Exactness: `setExactAndAllowWhileIdle` fires on time even in Doze. It needs the exact-alarm
 * permission; this app declares `USE_EXACT_ALARM`, which Android grants at install with no prompt
 * (allowed for apps whose core function includes alarms; there is no Play review for a private
 * APK). Should a build of Android withhold it anyway, [canExact] is false and the alarm falls back
 * to `setAndAllowWhileIdle`, which Android may delay by several minutes, and the Routines page says so.
 * `setAlarmClock` is not used: it would show an alarm-clock icon for "lights at sunset".
 */
class RoutineAlarms(private val context: Context) {
    private val alarms = context.getSystemService(AlarmManager::class.java)

    fun canExact(): Boolean = runCatching { alarms?.canScheduleExactAlarms() == true }.getOrDefault(false)

    fun set(alarm: RoutineAlarm?) {
        val manager = alarms ?: return
        val intent = PendingIntent.getBroadcast(context, REQUEST_CODE, fireIntent(alarm), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        if (alarm == null) {
            manager.cancel(intent)
            return
        }
        val at = alarm.at.toEpochMilli()
        try {
            if (canExact()) manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent)
            else manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent)
        } catch (e: SecurityException) {
            manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent)
        }
        Log.i(TAG, "Next routine run at ${alarm.at} for ${alarm.routineIds.size} routine(s)${if (canExact()) "" else " (inexact)"}")
    }

    /** The end of a night's Do Not Disturb (DoNotDisturbKeeper), or none. Its own request code, beside the routine alarm. */
    fun setDndEnd(at: Instant?) {
        val manager = alarms ?: return
        val intent = PendingIntent.getBroadcast(
            context, DND_REQUEST_CODE, Intent(context, RoutineAlarmReceiver::class.java).setAction(ACTION_DND_END),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        if (at == null) {
            manager.cancel(intent)
            return
        }
        try {
            if (canExact()) manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at.toEpochMilli(), intent)
            else manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at.toEpochMilli(), intent)
        } catch (e: SecurityException) {
            manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at.toEpochMilli(), intent)
        }
        Log.i(TAG, "Do Not Disturb ends at $at")
    }

    private fun fireIntent(alarm: RoutineAlarm?) = Intent(context, RoutineAlarmReceiver::class.java).setAction(ACTION_FIRE).apply {
        if (alarm != null) {
            putExtra(EXTRA_AT, alarm.at.toEpochMilli())
            putExtra(EXTRA_IDS, alarm.routineIds.toTypedArray())
        }
    }

    companion object {
        const val ACTION_FIRE = "dev.privateassistant.app.ROUTINE_ALARM"
        const val EXTRA_AT = "at"
        const val EXTRA_IDS = "ids"
        const val ACTION_DND_END = "dev.privateassistant.app.DND_END"
        private const val REQUEST_CODE = 0x5254 // "RT"
        private const val DND_REQUEST_CODE = 0x444E // "DN"
        private const val TAG = "Routines"
    }
}

/**
 * The routine alarm and the Do Not Disturb end, plus the system events after which the next run must be worked out
 * again: the clock or time zone changed, or exact alarms were allowed or withdrawn. After a reboot
 * or an app update the app process starts (BootReceiver) and reschedules from scratch, so runs
 * missed while the tablet was off are not made up for.
 */
class RoutineAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val routines = (context.applicationContext as? App)?.graph?.routines ?: return
        when (intent.action) {
            RoutineAlarms.ACTION_FIRE -> {
                val at = intent.getLongExtra(RoutineAlarms.EXTRA_AT, 0L).takeIf { it > 0 } ?: return routines.reschedule()
                val ids = intent.getStringArrayExtra(RoutineAlarms.EXTRA_IDS)?.toList().orEmpty()
                val pending = goAsync()
                routines.onAlarm(Instant.ofEpochMilli(at), ids) { runCatching { pending.finish() } }
            }
            // The morning time of a night's Do Not Disturb.
            RoutineAlarms.ACTION_DND_END -> routines.onDndEnd()
            else -> routines.reschedule()
        }
    }
}
