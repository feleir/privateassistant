package dev.privateassistant.app.time

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import dev.privateassistant.app.App
import dev.privateassistant.app.MainActivity
import dev.privateassistant.app.R
import dev.privateassistant.app.data.DurableFiles
import dev.privateassistant.app.voice.Speaker
import dev.privateassistant.core.Agenda
import dev.privateassistant.core.AlarmTool
import dev.privateassistant.core.ClockWords
import dev.privateassistant.core.ListBook
import dev.privateassistant.core.ListTool
import dev.privateassistant.core.ReminderTool
import dev.privateassistant.core.RingKind
import dev.privateassistant.core.Ringing
import dev.privateassistant.core.TextStore
import dev.privateassistant.core.TimerManager
import dev.privateassistant.core.Tool
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException

/** A [TextStore] in one file, written crash-safely with the previous version kept as a backup. */
class FileTextStore(private val file: File) : TextStore {
    override fun read(): String? =
        runCatching { file.takeIf { it.isFile }?.readText() }.getOrNull()
            ?: runCatching { DurableFiles.backupOf(file).takeIf { it.isFile }?.readText() }.getOrNull()

    override fun write(text: String) {
        try {
            DurableFiles.write(file, text.toByteArray(Charsets.UTF_8))
        } catch (e: IOException) {
            // Kept in memory; the next change writes again.
        }
    }
}

/**
 * Timers, alarms, reminders and the lists: their stores, their tools, the system alarm that wakes
 * the tablet for them, and the sound while something rings.
 *
 * Everything is in `files/time/`, separate from the settings.
 */
class TimeAndLists(private val context: Context, private val scope: CoroutineScope, val timers: TimerManager) {
    val agenda = Agenda(scope, timers, FileTextStore(File(dir(context), "agenda.json")))
    val lists = ListBook(FileTextStore(File(dir(context), "lists.json")))

    /** For the tool registry, beside TimerTool. */
    val tools: List<Tool> = listOf(AlarmTool(agenda), ReminderTool(agenda), ListTool(lists))

    private val alarms by lazy { context.getSystemService(AlarmManager::class.java) }
    private val notifications by lazy { context.getSystemService(NotificationManager::class.java) }
    private val wakeLock by lazy {
        context.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "privateassistant:ringing").apply { setReferenceCounted(false) }
    }

    /** Starts scheduling and ringing. Call once, after the speaker exists. */
    fun start(speaker: Speaker) {
        scope.launch(start = CoroutineStart.UNDISPATCHED) { agenda.started.collect { announce(it, speaker) } }
        agenda.start()

        // One system alarm, always for the earliest thing due. It fires even if the CPU slept or the app was stopped.
        scope.launch {
            combine(timers.timers, agenda.alarms, agenda.reminders) { _, _, _ -> agenda.nextWakeMillis() }
                .distinctUntilChanged()
                .collect { schedule(it) }
        }

        // Timers and alarms sound until stopped, snoozed or the limit passes (the agenda ends them).
        scope.launch {
            agenda.ringing.map { list -> list.any { it.kind != RingKind.REMINDER } }.distinctUntilChanged().collectLatest { loud ->
                if (!loud) {
                    runCatching { if (wakeLock.isHeld) wakeLock.release() }
                    runCatching { notifications.cancel(NOTIFICATION_ID) }
                    return@collectLatest
                }
                runCatching { wakeLock.acquire(Agenda.RING_LIMIT_MILLIS + 30_000) }
                try {
                    while (true) {
                        speaker.alarm()
                        delay(RING_PERIOD_MILLIS)
                    }
                } finally {
                    runCatching { if (wakeLock.isHeld) wakeLock.release() }
                }
            }
        }
    }

    /**
     * Sets the system alarm for the earliest thing due again. Android forgets every alarm at a reboot,
     * and the schedule above only reacts to changes, so the boot receiver calls this.
     */
    fun reschedule() {
        schedule(agenda.nextWakeMillis())
    }

    /** The system alarm went off: ring whatever is due now. */
    fun onSystemAlarm() {
        agenda.checkDue()
    }

    private fun announce(r: Ringing, speaker: Speaker) {
        bringToFront()
        notify(r)
        scope.launch {
            // Timers and alarms say what rang between tones; a reminder chimes once and is read out.
            if (r.kind == RingKind.REMINDER) speaker.alarm()
            delay(1_700)
            val sentence = when (r.kind) {
                RingKind.ALARM -> "It's ${ClockWords.hm(agenda.now())}." + (r.detail?.let { " $it." } ?: "")
                else -> r.spoken
            }
            if (agenda.ringing.value.contains(r)) speaker.speak(sentence)
        }
    }

    private fun schedule(atMillis: Long?) {
        val operation = PendingIntent.getBroadcast(
            context, 0, Intent(context, AlarmReceiver::class.java).setAction(ACTION_DUE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        runCatching {
            if (atMillis == null) {
                alarms.cancel(operation)
            } else if (alarms.canScheduleExactAlarms()) {
                val show = PendingIntent.getActivity(context, 1, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
                alarms.setAlarmClock(AlarmManager.AlarmClockInfo(atMillis, show), operation)
            } else {
                // Without the exact-alarm permission Android may deliver this some minutes late.
                alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMillis, operation)
            }
        }
    }

    /** As the home app the activity may usually be started from here; the notification covers the cases where it may not. */
    private fun bringToFront() {
        runCatching {
            context.startActivity(
                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),
            )
        }
    }

    private fun notify(r: Ringing) {
        runCatching {
            notifications.createNotificationChannel(
                NotificationChannel(CHANNEL, "Timers, alarms and reminders", NotificationManager.IMPORTANCE_HIGH).apply { setSound(null, null) },
            )
            val open = PendingIntent.getActivity(context, 2, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            val n = Notification.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_alarm)
                .setContentTitle(r.title)
                .setContentText(r.detail ?: ClockWords.hm(agenda.now()))
                .setCategory(if (r.kind == RingKind.REMINDER) Notification.CATEGORY_REMINDER else Notification.CATEGORY_ALARM)
                .setContentIntent(open)
                .setFullScreenIntent(open, true)
                .setAutoCancel(true)
                .build()
            notifications.notify(NOTIFICATION_ID, n)
        }
    }

    /** While something rings, the activity shows over the lock screen and switches the screen on. */
    fun attach(activity: ComponentActivity) {
        activity.lifecycleScope.launch {
            activity.repeatOnLifecycle(Lifecycle.State.CREATED) {
                agenda.ringing.map { it.isNotEmpty() }.distinctUntilChanged().collect { on ->
                    activity.setShowWhenLocked(on)
                    activity.setTurnScreenOn(on)
                }
            }
        }
    }

    companion object {
        const val ACTION_DUE = "dev.privateassistant.app.action.TIME_DUE"
        private const val CHANNEL = "ringing"
        private const val NOTIFICATION_ID = 7
        private const val RING_PERIOD_MILLIS = 2_500L

        private fun dir(context: Context) = File(context.filesDir, "time")

        /** Where running timers are kept, so [TimerManager] can be built before the rest. */
        fun timerStore(context: Context): TextStore = FileTextStore(File(dir(context), "timers.json"))
    }
}

/** Woken by the system alarm at the time something is due, even if the app's process had been stopped. */
class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // Creating the Application restores and rings what is due; this makes sure it happens now.
        (context.applicationContext as App).graph.timeAndLists.onSystemAlarm()
    }
}
