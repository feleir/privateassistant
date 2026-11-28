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
import dev.privateassistant.app.assist.AssistantLink
import dev.privateassistant.app.assist.AssistantService
import dev.privateassistant.app.assist.holdsAssistantRole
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
 *
 * As the tablet's assistant the app has a better way: while Android keeps its VoiceInteractionService bound, a start from
 * the background gets the microphone (docs/SPEECH.md, "The tablet's assistant"). A refusal before that binding (a boot or
 * update broadcast came first) waits for it ([Step.WAIT_FOR_ASSISTANT]) instead of lighting the screen; the binding then
 * tries again ([assistantReady]).
 */
class VoiceRecovery(private val clock: () -> Long) {
    enum class Step { OPEN_HOME, NOTIFY, WAIT_FOR_ASSISTANT, KEEP_WAITING }

    private var lastTry: Long? = null
    private var lastOpen: Long? = null
    private var lastWait: Long? = null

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
     * Android has bound the assistant service: a start now carries the assistant's exemption, so it is tried even right
     * after a refused one ([SETTLE_MS] does not apply).
     */
    @Synchronized
    fun assistantReady(wanted: Boolean, running: Boolean): Boolean {
        if (!wanted || running) return false
        lastTry = clock()
        return true
    }

    /**
     * Android refused to start the microphone service from the background. [inUse]: the screen is on and unlocked, so
     * someone may be using another app (where a restart for memory is likeliest); they are not interrupted.
     * [assistant]: whether the app is the tablet's assistant, and whether Android has bound its service yet.
     */
    @Synchronized
    fun refused(isHome: Boolean, inUse: Boolean = false, assistant: AssistantLink = AssistantLink.NONE): Step {
        val now = clock()
        if (assistant == AssistantLink.PENDING) {
            val since = lastWait?.let { now - it }
            // A new wait; or one under way, which a second refusal (the sticky restart, then the process start) joins.
            if (since == null || since >= REOPEN_MS) {
                lastWait = now
                return Step.WAIT_FOR_ASSISTANT
            }
            if (since < WAIT_MS) return Step.KEEP_WAITING
        }
        if (!isHome || inUse || lastOpen?.let { now - it < REOPEN_MS } == true) return Step.NOTIFY
        lastOpen = now
        return Step.OPEN_HOME
    }

    @Synchronized
    fun reset() {
        lastTry = null
        lastOpen = null
        lastWait = null
    }

    companion object {
        const val SETTLE_MS = 10_000L
        const val REOPEN_MS = 60_000L

        /** How long voice waits for Android to bind the assistant service before the dashboard or the notice. */
        const val WAIT_MS = 20_000L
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
    /** Whether the app is the tablet's assistant and Android has bound its VoiceInteractionService. */
    private val assistant: () -> AssistantLink = { AssistantLink.of(context.holdsAssistantRole(), AssistantService.bound) },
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

    /**
     * Android has bound the app's assistant service ([AssistantService.onReady]): after a boot (once the user is unlocked),
     * an update, or the role being given. Voice starts from here without the screen, as Android documents for the app that
     * provides the VoiceInteractionService.
     */
    fun assistantReady() {
        if (!recovery.assistantReady(wanted(), VoiceService.running)) return
        Log.i(TAG, "Starting voice as the tablet's assistant")
        if (!VoiceService.start(context)) refused()
    }

    /** Android refused the microphone service from the background (called by [VoiceService] too). */
    fun refused() = decide(runCatching(assistant).getOrDefault(AssistantLink.NONE))

    private fun decide(link: AssistantLink) {
        when (recovery.refused(runCatching(isHome).getOrDefault(false), runCatching(inUse).getOrDefault(true), link)) {
            VoiceRecovery.Step.WAIT_FOR_ASSISTANT -> {
                // The binding usually follows within moments and starts voice itself (assistantReady). If it never comes
                // (a build that does not bind the service), the dashboard or the notice after all.
                Log.i(TAG, "Voice refused in the background; waiting for Android to bind the assistant service")
                main.postDelayed({ if (wanted() && !VoiceService.running) decide(AssistantLink.NONE) }, ASSISTANT_WAIT_MS)
            }
            VoiceRecovery.Step.KEEP_WAITING -> Log.i(TAG, "Voice refused in the background; still waiting for the assistant service")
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
            manager.createNotificationChannel(NotificationChannel(VoiceService.CHANNEL, context.getString(R.string.voiceservice_channel), NotificationManager.IMPORTANCE_LOW))
            val open = PendingIntent.getActivity(
                context, 1,
                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE,
            )
            val notice = Notification.Builder(context, VoiceService.CHANNEL)
                .setContentTitle(context.getString(R.string.voicerestart_paused_title))
                .setContentText(context.getString(R.string.voicerestart_paused_text))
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

        /** How long a refusal waits for Android to bind the assistant service before falling back. */
        const val ASSISTANT_WAIT_MS = VoiceRecovery.WAIT_MS
        private const val NOTICE_ID = 2
    }
}
