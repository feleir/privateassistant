package dev.privateassistant.app.ui

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import dev.privateassistant.app.R
import dev.privateassistant.app.diag.PinSession

/**
 * Where a tap or the app itself wants to go, as far as the lock screen is concerned. The [sensitive]
 * ones show passwords, change the home or leave the app, so they never open over Android's lock
 * screen; [pinGated] ones ask for the app's own PIN on a tablet without a screen lock.
 */
enum class Destination(val sensitive: Boolean, val pinGated: Boolean) {
    DASHBOARD(false, false),
    /** Voice answers and the assistant bar. */
    ASSISTANT(false, false),
    /** A ringing timer, alarm or reminder and its Stop button. */
    RINGING(false, false),
    SETTINGS(true, true),
    /** The tablet's other apps (the list itself, and choosing favourites). */
    APPS(true, true),
    /** First-run setup or running it again: network passwords, the TV pairing. */
    SETUP(true, true),
    /** Starting another app. Only reachable from Apps, which has already asked for the PIN. */
    OTHER_APP(true, false),
}

enum class Access {
    ALLOWED,
    /** Android's own unlock first (the PIN, pattern or password; a swipe lock just goes away). */
    UNLOCK_DEVICE,
    /** The app's own PIN: only on a tablet without a screen lock. */
    ENTER_PIN,
}

/** [keyguardLocked]: the lock screen is up (the app may be shown over it). [deviceSecure]: it needs a PIN, pattern or password. */
data class LockState(val keyguardLocked: Boolean, val deviceSecure: Boolean) {
    companion object {
        /** A tablet without any lock screen; also the state assumed in previews. */
        val NONE = LockState(keyguardLocked = false, deviceSecure = false)

        fun of(context: Context): LockState {
            val km = context.getSystemService(KeyguardManager::class.java) ?: return NONE
            return LockState(keyguardLocked = km.isKeyguardLocked, deviceSecure = km.isDeviceSecure)
        }
    }
}

/**
 * The one rule for what opens over the lock screen. The dashboard, voice and alarms always do: the
 * household uses them without unlocking, as with an alarm clock or smart display. Anything sensitive
 * needs the lock screen gone first. With a screen lock, Android's lock replaces the app's PIN; without
 * one the PIN guards Settings and Apps as before.
 */
object LockPolicy {
    fun access(destination: Destination, lock: LockState, pinSet: Boolean, pinUnlocked: Boolean): Access = when {
        !destination.sensitive -> Access.ALLOWED
        lock.keyguardLocked -> Access.UNLOCK_DEVICE
        lock.deviceSecure -> Access.ALLOWED
        destination.pinGated && pinSet && !pinUnlocked -> Access.ENTER_PIN
        else -> Access.ALLOWED
    }

    fun of(screen: Screen): Destination = when (screen) {
        Screen.HOME -> Destination.DASHBOARD
        Screen.APPS -> Destination.APPS
        Screen.SETTINGS -> Destination.SETTINGS
    }

    /** The app's PIN is used only when the tablet has no screen lock of its own. */
    fun pinApplies(lock: LockState): Boolean = !lock.deviceSecure
}

/**
 * The lock screen as the UI sees it. [state] is read again whenever the activity comes back and
 * before every sensitive step, so a page left open cannot outlast the tablet locking itself.
 */
@Stable
class LockGate(private val read: () -> LockState, private val dismiss: (onResult: (Boolean) -> Unit) -> Unit) {
    var state by mutableStateOf(read())
        private set

    fun refresh() {
        state = read()
    }

    /**
     * Goes to [destination] by running [go]: at once when allowed, after Android's unlock when the lock
     * screen is up, and not at all when that unlock is cancelled. A PIN destination still goes: its
     * screen asks for the PIN ([PinGate]).
     */
    fun open(destination: Destination, pinSet: Boolean, beforeUnlock: () -> Unit = {}, go: () -> Unit) {
        refresh()
        when (LockPolicy.access(destination, state, pinSet, PinSession.isUnlocked())) {
            Access.ALLOWED, Access.ENTER_PIN -> go()
            Access.UNLOCK_DEVICE -> {
                beforeUnlock()
                dismiss { ok ->
                    refresh()
                    if (ok) go()
                }
            }
        }
    }

    companion object {
        /** Backed by Android's KeyguardManager; the unlock prompt needs the activity on screen. */
        fun android(activity: Activity?, context: Context): LockGate = LockGate(read = { LockState.of(context) }) { done ->
            val km = context.getSystemService(KeyguardManager::class.java)
            if (activity == null || km == null) {
                done(false)
            } else if (!km.isKeyguardLocked) {
                done(true)
            } else {
                km.requestDismissKeyguard(
                    activity,
                    object : KeyguardManager.KeyguardDismissCallback() {
                        override fun onDismissSucceeded() = done(true)
                        override fun onDismissCancelled() = done(false)
                        override fun onDismissError() = done(false)
                    },
                )
            }
        }

        /** Never locked: previews and screenshots. */
        fun none(): LockGate = LockGate(read = { LockState.NONE }) { it(true) }
    }
}

/** True when Android's screen lock guards the tablet, so the app's PIN steps aside ([PinConfirmButton], [PinSettings]). */
val LocalDeviceSecure = staticCompositionLocalOf { false }

/** Instead of setup over the lock screen: setup shows network passwords, so it waits for the unlock. [title] says why, as a sentence. */
@Composable
fun UnlockToContinue(title: String, onUnlock: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(Dim.Pad),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Dim.Gap, Alignment.CenterVertically),
    ) {
        Text(title, style = MaterialTheme.typography.headlineSmall)
        Text(
            stringResource(R.string.lockgate_why),
            style = MaterialTheme.typography.bodyLarge,
            color = Ink.TextSecondary,
            modifier = Modifier.widthIn(max = Dim.Measure),
        )
        BigButton(stringResource(R.string.lockgate_unlock), onClick = onUnlock)
    }
}
