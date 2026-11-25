package dev.privateassistant.app

import android.content.Context
import android.content.Intent
import android.os.PowerManager
import dev.privateassistant.app.voice.VoicePhase
import dev.privateassistant.app.voice.VoiceUiState

/**
 * When the screen must be on without anyone touching it: the wake phrase, a ringing alarm. The screen
 * timeout and the screen saver are otherwise Android's (no keep-screen-on while idle), so these are
 * the only exceptions.
 */
object ScreenWake {
    /** On an intent to [MainActivity]: switch the screen on as it comes forward. */
    const val EXTRA_TURN_SCREEN_ON = "dev.privateassistant.app.extra.TURN_SCREEN_ON"

    private const val WAKE_MILLIS = 10_000L

    /** Keep the screen on while someone is talking to the tablet, an answer is showing or something rings. */
    fun keepOn(ringing: Boolean, voice: VoiceUiState): Boolean =
        ringing || voice.phase in BUSY || voice.reply.isNotEmpty() || voice.notice != null

    /** Whether the activity switches the screen on when it comes forward (and shows over the lock screen awake). */
    fun turnOn(ringing: Boolean, voice: VoiceUiState): Boolean = ringing || voice.phase in BUSY

    private val BUSY = setOf(VoicePhase.LISTENING, VoicePhase.THINKING, VoicePhase.SPEAKING)

    /**
     * Switches the screen on and brings the dashboard forward, from the screen being off or from a
     * screen saver. A short screen wake lock does the waking (it also ends a screen saver, and leaves the
     * screen on for the usual timeout when released); the activity, which has turn-screen-on set while
     * the assistant is busy, comes forward over the lock screen.
     */
    fun wake(context: Context, reason: String) {
        runCatching {
            val power = context.getSystemService(PowerManager::class.java)
            @Suppress("DEPRECATION")
            power.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP or PowerManager.ON_AFTER_RELEASE,
                "PrivateAssistant:$reason",
            ).acquire(WAKE_MILLIS)
        }
        runCatching { context.startActivity(intent(context)) }
    }

    /** True while the screen is off or dozing; a screen saver counts as on. */
    fun screenOff(context: Context): Boolean = runCatching { !context.getSystemService(PowerManager::class.java).isInteractive }.getOrDefault(false)

    fun intent(context: Context): Intent = Intent(context, MainActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        .putExtra(EXTRA_TURN_SCREEN_ON, true)
}
