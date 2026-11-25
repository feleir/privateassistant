package dev.privateassistant.app

import dev.privateassistant.app.ui.Access
import dev.privateassistant.app.ui.Destination
import dev.privateassistant.app.ui.LockPolicy
import dev.privateassistant.app.ui.LockState
import dev.privateassistant.app.ui.Screen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Which parts of the app open over Android's lock screen. The dashboard, voice answers and a ringing
 * alarm always do; Settings, Apps, setup and leaving for another app need Android's unlock while the
 * lock screen is up, and the app's own PIN only on a tablet without a screen lock.
 */
class LockPolicyTest {
    private val lockedSecure = LockState(keyguardLocked = true, deviceSecure = true)
    private val unlockedSecure = LockState(keyguardLocked = false, deviceSecure = true)
    private val swipeLocked = LockState(keyguardLocked = true, deviceSecure = false)
    private val noLock = LockState(keyguardLocked = false, deviceSecure = false)

    private val sensitive = listOf(Destination.SETTINGS, Destination.APPS, Destination.SETUP, Destination.OTHER_APP)
    private val open = listOf(Destination.DASHBOARD, Destination.ASSISTANT, Destination.RINGING)

    private fun access(d: Destination, lock: LockState, pinSet: Boolean = false, pinUnlocked: Boolean = false) =
        LockPolicy.access(d, lock, pinSet, pinUnlocked)

    @Test
    fun theDashboardVoiceAndAlarmsWorkOverTheLockScreen() {
        for (lock in listOf(lockedSecure, unlockedSecure, swipeLocked, noLock)) {
            for (d in open) {
                assertEquals("$d with $lock", Access.ALLOWED, access(d, lock, pinSet = true))
            }
        }
    }

    @Test
    fun nothingSensitiveOpensWhileLocked() {
        for (d in sensitive) {
            assertEquals("$d while locked", Access.UNLOCK_DEVICE, access(d, lockedSecure))
            // A PIN unlocked a minute ago does not get past Android's lock.
            assertEquals("$d while locked, PIN open", Access.UNLOCK_DEVICE, access(d, lockedSecure, pinSet = true, pinUnlocked = true))
        }
    }

    @Test
    fun androidsLockReplacesThePin() {
        for (d in sensitive) {
            assertEquals("$d once unlocked", Access.ALLOWED, access(d, unlockedSecure, pinSet = true, pinUnlocked = false))
        }
    }

    @Test
    fun withoutAScreenLockThePinStillGuardsSettingsAndApps() {
        assertEquals(Access.ENTER_PIN, access(Destination.SETTINGS, noLock, pinSet = true))
        assertEquals(Access.ENTER_PIN, access(Destination.APPS, noLock, pinSet = true))
        assertEquals(Access.ENTER_PIN, access(Destination.SETUP, noLock, pinSet = true))
        assertEquals(Access.ALLOWED, access(Destination.SETTINGS, noLock, pinSet = true, pinUnlocked = true))
        assertEquals("no PIN set: open", Access.ALLOWED, access(Destination.SETTINGS, noLock, pinSet = false))
        // Launching an app happens from the Apps screen, which already asked for the PIN.
        assertEquals(Access.ALLOWED, access(Destination.OTHER_APP, noLock, pinSet = true))
    }

    @Test
    fun aSwipeLockIsDismissedFirstThenThePinApplies() {
        // The app shows over a swipe-only lock screen too; anything behind it needs the lock screen gone.
        for (d in sensitive) assertEquals("$d", Access.UNLOCK_DEVICE, access(d, swipeLocked, pinSet = true))
        // After dismissing, the tablet has no screen lock, so the PIN is asked for as before.
        assertEquals(Access.ENTER_PIN, access(Destination.SETTINGS, noLock, pinSet = true))
    }

    @Test
    fun screensMapToDestinations() {
        assertEquals(Destination.DASHBOARD, LockPolicy.of(Screen.HOME))
        assertEquals(Destination.APPS, LockPolicy.of(Screen.APPS))
        assertEquals(Destination.SETTINGS, LockPolicy.of(Screen.SETTINGS))
        assertTrue(Screen.entries.all { s -> LockPolicy.of(s) in open || LockPolicy.of(s) in sensitive })
    }

    @Test
    fun thePinAppliesOnlyWithoutAScreenLock() {
        assertTrue(LockPolicy.pinApplies(noLock))
        assertTrue(LockPolicy.pinApplies(swipeLocked))
        assertFalse(LockPolicy.pinApplies(lockedSecure))
        assertFalse(LockPolicy.pinApplies(unlockedSecure))
    }
}
