package dev.privateassistant.app

import android.Manifest
import android.app.NotificationManager
import android.content.Intent
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import dev.privateassistant.app.assist.AssistantLink
import dev.privateassistant.app.voice.VoiceRecovery
import dev.privateassistant.app.voice.VoiceRestart
import dev.privateassistant.app.voice.VoiceService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/**
 * Voice comes back by itself after an app update, a reboot or the process being restarted (docs/SPEECH.md, "Voice
 * comes back by itself"). Android 14+ lets a microphone service start only while the app is in front, so when it
 * refuses, the app (as the tablet's home app, which Android lets open its own screen) brings its dashboard forward,
 * and the dashboard starts voice; otherwise a notification says what to tap.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class VoiceRestartTest {
    private val app get() = ApplicationProvider.getApplicationContext<App>()

    // --- The decisions, without Android

    @Test
    fun aRestartTriesTheServiceOnlyWhenVoiceIsWantedAndNotRunning() {
        var now = 0L
        val r = VoiceRecovery { now }
        assertFalse(r.attempt(wanted = false, running = false))
        assertFalse(r.attempt(wanted = true, running = true))
        assertTrue(r.attempt(wanted = true, running = false))
        // The boot broadcast and the process start both ask within moments: one try.
        now += 2_000
        assertFalse(r.attempt(wanted = true, running = false))
        now += VoiceRecovery.SETTLE_MS
        assertTrue(r.attempt(wanted = true, running = false))
    }

    @Test
    fun aRefusalBringsTheHomeScreenForwardOnceThenNotifies() {
        var now = 100_000L
        val r = VoiceRecovery { now }
        assertEquals(VoiceRecovery.Step.OPEN_HOME, r.refused(isHome = true))
        // Opening it did not help (still refused soon after): say so instead of opening it again and again.
        now += 5_000
        assertEquals(VoiceRecovery.Step.NOTIFY, r.refused(isHome = true))
        now += VoiceRecovery.REOPEN_MS
        assertEquals(VoiceRecovery.Step.OPEN_HOME, r.refused(isHome = true))
    }

    @Test
    fun notTheHomeAppItCanOnlyNotify() {
        assertEquals(VoiceRecovery.Step.NOTIFY, VoiceRecovery { 0L }.refused(isHome = false))
    }

    @Test
    fun someoneUsingTheTabletIsNotInterrupted() {
        // Screen on and unlocked: another app may be in front (where a restart for memory is likeliest). A notice instead.
        assertEquals(VoiceRecovery.Step.NOTIFY, VoiceRecovery { 0L }.refused(isHome = true, inUse = true))
    }

    // --- As the tablet's assistant (docs/SPEECH.md, "The tablet's assistant")

    @Test
    fun theAssistantWaitsForAndroidsBindingInsteadOfLightingTheScreen() {
        var now = 100_000L
        val r = VoiceRecovery { now }
        // Holding the role, not bound yet (a boot or update broadcast came first): wait for the binding.
        assertEquals(VoiceRecovery.Step.WAIT_FOR_ASSISTANT, r.refused(isHome = true, assistant = AssistantLink.PENDING))
        // A second refusal during the wait (the sticky restart, then the process start) joins it, lighting nothing.
        now += 5_000
        assertEquals(VoiceRecovery.Step.KEEP_WAITING, r.refused(isHome = true, assistant = AssistantLink.PENDING))
        // Still refused once the wait is over: the old way (the dashboard, then a notice).
        now += VoiceRecovery.WAIT_MS
        assertEquals(VoiceRecovery.Step.OPEN_HOME, r.refused(isHome = true, assistant = AssistantLink.PENDING))
        // Bound and still refused (a build where the assistant's exemption does not hold): the old way at once.
        now += VoiceRecovery.REOPEN_MS
        assertEquals(VoiceRecovery.Step.OPEN_HOME, VoiceRecovery { now }.refused(isHome = true, assistant = AssistantLink.BOUND))
    }

    @Test
    fun theBindingTriesAgainEvenRightAfterARefusedTry() {
        var now = 0L
        val r = VoiceRecovery { now }
        assertTrue(r.attempt(wanted = true, running = false))
        now += 1_000
        // The binding carries the exemption the earlier try lacked, so it is not "the same ask".
        assertTrue(r.assistantReady(wanted = true, running = false))
        assertFalse(r.assistantReady(wanted = true, running = true))
        assertFalse(r.assistantReady(wanted = false, running = false))
    }

    @Test
    fun theBoundAssistantStartsVoiceWithoutTheScreen() {
        voiceOn()
        shadowOf(app).clearStartedServices()
        shadowOf(app).clearNextStartedActivities()
        val restart = VoiceRestart(app, app.graph.settings, isHome = { true }, inUse = { false }, assistant = { AssistantLink.BOUND })
        restart.assistantReady()
        assertTrue(startedVoiceService())
        assertNull("the dashboard is not brought forward", shadowOf(app).nextStartedActivity)
    }

    @Test
    fun refusedBeforeTheBindingItWaitsThenFallsBack() {
        voiceOn()
        shadowOf(app).clearNextStartedActivities()
        val restart = VoiceRestart(app, app.graph.settings, isHome = { true }, inUse = { false }, assistant = { AssistantLink.PENDING })
        restart.refused()
        assertNull("nothing lights the screen while the binding may come", shadowOf(app).nextStartedActivity)
        // The binding never came and voice is still not running: the dashboard after all.
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(VoiceRestart.ASSISTANT_WAIT_MS + 100))
        assertEquals(MainActivity::class.java.name, shadowOf(app).nextStartedActivity?.component?.className)
    }

    // --- On Android (Robolectric)

    private fun voiceOn(micGranted: Boolean = true) {
        if (micGranted) shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO) else shadowOf(app).denyPermissions(Manifest.permission.RECORD_AUDIO)
        app.graph.settings.update { it.copy(voiceEnabled = true) }
    }

    private fun startedVoiceService(): Boolean {
        while (true) {
            val i = shadowOf(app).nextStartedService ?: return false
            if (i.component?.className == VoiceService::class.java.name) return true
        }
    }

    @Test
    fun anUpdateOrABootStartsVoiceWithoutOpeningTheApp() {
        voiceOn()
        for (action in listOf(Intent.ACTION_MY_PACKAGE_REPLACED, Intent.ACTION_BOOT_COMPLETED)) {
            app.graph.voiceRestart.forgetForTest()
            BootReceiver().onReceive(app, Intent(action))
            assertTrue(action, startedVoiceService())
        }
    }

    @Test
    fun aProcessRestartStartsVoiceAMomentLater() {
        voiceOn()
        shadowOf(app).clearStartedServices()
        app.graph.voiceRestart.forgetForTest()
        app.graph.voiceRestart.afterProcessStart()
        assertFalse("not at once: the dashboard may be on its way", startedVoiceService())
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(VoiceRestart.PROCESS_START_DELAY_MS + 100))
        assertTrue(startedVoiceService())
    }

    @Test
    fun nothingStartsWhenVoiceIsOffOrTheMicrophoneIsNotAllowed() {
        shadowOf(app).clearStartedServices()
        app.graph.voiceRestart.forgetForTest()
        BootReceiver().onReceive(app, Intent(Intent.ACTION_MY_PACKAGE_REPLACED))
        assertFalse(startedVoiceService())
        voiceOn(micGranted = false)
        app.graph.voiceRestart.forgetForTest()
        BootReceiver().onReceive(app, Intent(Intent.ACTION_MY_PACKAGE_REPLACED))
        assertFalse(startedVoiceService())
    }

    @Test
    fun refusedAsTheHomeAppItBringsTheDashboardForward() {
        voiceOn()
        val restart = VoiceRestart(app, app.graph.settings, isHome = { true }, inUse = { false })
        restart.refused()
        val opened = shadowOf(app).nextStartedActivity
        assertNotNull(opened)
        assertEquals(MainActivity::class.java.name, opened.component?.className)
        assertTrue(opened.getBooleanExtra(ScreenWake.EXTRA_TURN_SCREEN_ON, false))
        assertTrue(opened.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        assertTrue(shadowOf(app.getSystemService(NotificationManager::class.java)).allNotifications.isEmpty())
    }

    @Test
    fun refusedAndNotTheHomeAppItShowsANotice() {
        voiceOn()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val restart = VoiceRestart(app, app.graph.settings, isHome = { false }, inUse = { false })
        restart.refused()
        assertNull(shadowOf(app).nextStartedActivity)
        val notices = shadowOf(app.getSystemService(NotificationManager::class.java)).allNotifications
        assertEquals(1, notices.size)
        val text = shadowOf(notices.single()).contentText.toString()
        assertTrue(text, "Tap" in text)
        // Once voice runs again the notice goes.
        restart.started()
        assertTrue(shadowOf(app.getSystemService(NotificationManager::class.java)).allNotifications.isEmpty())
    }
}
