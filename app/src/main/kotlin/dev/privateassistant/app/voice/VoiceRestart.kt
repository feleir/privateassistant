package dev.privateassistant.app.voice

import android.Manifest
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import dev.privateassistant.app.MainActivity
import dev.privateassistant.app.R
import dev.privateassistant.app.ScreenWake
import dev.privateassistant.app.data.SettingsStore
import dev.privateassistant.app.ui.isDefaultHome

/**
 * When to try starting voice again by itself, and what to do when Android refuses. Plain logic, tested on the JVM.
 *
 * Android 14 and later let an app start a microphone foreground service only while it is in front (or from a few
 * exemptions, none of which a boot or an update is), so a start from a broadcast or a restarted process is refused.
 * Android does let the default home app open its own screen from the background; with the dashboard in front the
 * service may start. So a refusal brings the dashboard forward ([Step.OPEN_HOME]), once a minute at most; a tablet where
 * the app is not the home app, or where that did not help, gets a notification to tap ([Step.NOTIFY]).
 */
class VoiceRecovery(private val clock: () -> Long) {
    enum class Step { OPEN_HOME, NOTIFY }

    private var lastTry: Long? = null
    private var lastOpen: Long? = null

    /** Whether to start the service now; repeated asks within [SETTLE_MS] (a boot broadcast and the process start) count once. */
    @Synchronized
    fun attempt(wanted: Boolean, running: Boolean): Boolean {
        if (!wanted || running) return false
        val now = clock()
        if (lastTry?.let { now - it < SETTLE_MS } == true) return false
        lastTry = now
        return true
    }

    /**
     * Android refused to start the microphone service from the background. [inUse]: the screen is on and unlocked, so
     * someone may be using another app (where a restart for memory is likeliest); they are not interrupted.
     */
    @Synchronized
    fun refused(isHome: Boolean, inUse: Boolean = false): Step {
        val now = clock()
        if (!isHome || inUse || lastOpen?.let { now - it < REOPEN_MS } == true) return Step.NOTIFY
        lastOpen = now
        return Step.OPEN_HOME
    }

    @Synchronized
    fun reset() {
        lastTry = null
        lastOpen = null
    }

    companion object {
        const val SETTLE_MS = 10_000L
        const val REOPEN_MS = 60_000L
    }
}

/**
 * Brings the wake word back without anyone opening the app: after an app update (MY_PACKAGE_REPLACED), a reboot
 * (BOOT_COMPLETED, which a secondary Android user only gets once unlocked) or the process being restarted. See
 * docs/SPEECH.md, "Voice comes back by itself", for what Android allows and the on-tablet checks in docs/TESTING.md.
 */
class VoiceRestart(
    private val context: Context,
    private val settings: SettingsStore,
    private val isHome: () -> Boolean = { context.isDefaultHome() },
    /** Screen on and unlocked: the dashboard is not brought over whatever is in front. */
    private val inUse: () -> Boolean = {
        context.getSystemService(PowerManager::class.java)?.isInteractive == true &&
            context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked != true
    },
    clock: () -> Long = SystemClock::elapsedRealtime,
) {
    private val recovery = VoiceRecovery(clock)
    private val main = Handler(Looper.getMainLooper())

    private fun wanted(): Boolean =
        settings.value.voiceEnabled && context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /** After a boot or an update broadcast: try at once (the broadcast lets a service start, though not the microphone on 14+). */
    fun afterBroadcast(reason: String) = ensure(reason)

    /**
     * The process has started, for whatever reason. A moment later, so that a dashboard on its way (someone opened the
     * app) starts voice itself and nothing here races it.
     */
    fun afterProcessStart() {
        main.postDelayed({ ensure("process start") }, PROCESS_START_DELAY_MS)
    }

    private fun ensure(reason: String) {
        if (!recovery.attempt(wanted(), VoiceService.running)) return
        Log.i(TAG, "Starting voice after $reason")
        if (!VoiceService.start(context)) refused()
    }

    /** Android refused the microphone service from the background (called by [VoiceService] too). */
    fun refused() {
        when (recovery.refused(runCatching(isHome).getOrDefault(false), runCatching(inUse).getOrDefault(true))) {
            VoiceRecovery.Step.OPEN_HOME -> {
                // As the home app it may open its own screen; the screen comes on for the usual timeout, over the lock
                // screen, and the dashboard (MainActivity.onStart) starts voice in front, as Android requires.
                Log.i(TAG, "Voice refused in the background; bringing the dashboard forward")
                ScreenWake.wake(context, "voice-restart")
            }
            VoiceRecovery.Step.NOTIFY -> {
                Log.i(TAG, "Voice refused in the background; showing a notice")
                notifyPaused()
            }
        }
    }

    /** Voice runs again: the notice, if any, goes. */
    fun started() {
        runCatching { context.getSystemService(NotificationManager::class.java)?.cancel(NOTICE_ID) }
    }

    private fun notifyPaused() {
        runCatching {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            manager.createNotificationChannel(NotificationChannel(VoiceService.CHANNEL, "Voice assistant", NotificationManager.IMPORTANCE_LOW))
            val open = PendingIntent.getActivity(
                context, 1,
                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE,
            )
            val notice = Notification.Builder(context, VoiceService.CHANNEL)
                .setContentTitle("The wake phrase is not being listened for")
                .setContentText("Tap to open the assistant: Android lets it use the microphone again once it is on screen.")
                .setSmallIcon(R.drawable.ic_mic)
                .setContentIntent(open)
                .setAutoCancel(true)
                .build()
            manager.notify(NOTICE_ID, notice)
        }
    }

    /** For tests: forget earlier tries, as a new process would. */
    fun forgetForTest() = recovery.reset()

    companion object {
        private const val TAG = "VoiceService"
        const val PROCESS_START_DELAY_MS = 3_000L
        private const val NOTICE_ID = 2
    }
}
