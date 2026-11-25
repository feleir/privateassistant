package dev.privateassistant.app

import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import android.service.dreams.DreamService
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import dev.privateassistant.core.RingKind
import dev.privateassistant.core.Ringing
import dev.privateassistant.app.ui.HomeTheme
import dev.privateassistant.app.ui.ScreenBrightness
import dev.privateassistant.app.ui.ScreenSaver
import dev.privateassistant.app.ui.ScreenSaverContent
import dev.privateassistant.app.ui.ScreenSaverStatus
import dev.privateassistant.app.voice.VoicePhase
import dev.privateassistant.app.voice.VoiceUiState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The app's screen saver ([ClockDream]): declared so Android lists it, what it shows, how bright it is,
 * when it hands over to the app (wake phrase, a ringing alarm), and how Settings reports whether it is chosen.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1280dp-h800dp-land-hdpi")
class ScreenSaverTest {
    @get:Rule
    val compose = createComposeRule()

    private val app get() = ApplicationProvider.getApplicationContext<App>()
    private val graph get() = app.graph
    private val own get() = ComponentName(app, ClockDream::class.java)

    @After
    fun quiet() {
        graph.timeAndLists.agenda.showRingingForPreview(null)
        graph.voice.showForPreview(VoiceUiState())
    }

    // --- Declaration ---

    @Test
    fun androidCanFindAndBindTheDream() {
        val found = app.packageManager.queryIntentServices(Intent(DreamService.SERVICE_INTERFACE), PackageManager.GET_META_DATA)
            .map { it.serviceInfo }
            .firstOrNull { it.packageName == app.packageName }
        assertNotNull("the dream is not declared for android.service.dreams.DreamService", found)
        assertEquals(ClockDream::class.java.name, found!!.name)
        assertEquals("only the system may bind it", android.Manifest.permission.BIND_DREAM_SERVICE, found.permission)
        assertTrue("exported, or the system cannot bind it", found.exported)
        assertNotNull("the dream meta-data", found.metaData?.getInt(DreamService.DREAM_META_DATA)?.takeIf { it != 0 })
    }

    // --- Brightness ---

    @Test
    fun theDreamIsDimAndDimmerAtNight() {
        assertEquals(ScreenBrightness.IDLE_DAY, ScreenBrightness.dream(night = false))
        assertEquals(ScreenBrightness.IDLE_NIGHT, ScreenBrightness.dream(night = true))
        // Never brighter than the household set it, never fully black.
        assertEquals(0.1f, ScreenBrightness.dream(night = false, system = 0.1f), 1e-6f)
        assertEquals(ScreenBrightness.IDLE_NIGHT, ScreenBrightness.dream(night = true, system = 0.9f))
        assertEquals(0.01f, ScreenBrightness.dream(night = true, system = 0f), 1e-6f)
    }

    @Test
    fun theAwakeDashboardDimsOnlyAtNight() {
        assertNull("by day the system's own brightness", ScreenBrightness.dashboard(night = false))
        assertEquals(ScreenBrightness.NIGHT, ScreenBrightness.dashboard(night = true))
        assertEquals(0.1f, ScreenBrightness.dashboard(night = true, system = 0.1f)!!, 1e-6f)
    }

    // --- Handing over to the app ---

    @Test
    fun theDreamEndsForTheWakePhraseAndForARingingAlarm() {
        assertFalse(ClockDream.shouldEnd(VoiceUiState(phase = VoicePhase.IDLE, micActive = true), ringing = false))
        assertFalse(ClockDream.shouldEnd(VoiceUiState(phase = VoicePhase.OFF), ringing = false))
        assertTrue("the wake phrase was heard", ClockDream.shouldEnd(VoiceUiState(phase = VoicePhase.LISTENING), ringing = false))
        assertTrue(ClockDream.shouldEnd(VoiceUiState(phase = VoicePhase.THINKING), ringing = false))
        assertTrue(ClockDream.shouldEnd(VoiceUiState(phase = VoicePhase.SPEAKING), ringing = false))
        assertTrue("an alarm rings", ClockDream.shouldEnd(VoiceUiState(phase = VoicePhase.IDLE), ringing = true))
    }

    @Test
    fun theScreenStaysOnWhileTalkingOrRinging() {
        assertFalse(ScreenWake.keepOn(ringing = false, voice = VoiceUiState(phase = VoicePhase.IDLE, micActive = true)))
        assertTrue(ScreenWake.keepOn(ringing = true, voice = VoiceUiState()))
        assertTrue(ScreenWake.keepOn(ringing = false, voice = VoiceUiState(phase = VoicePhase.LISTENING)))
        assertTrue(ScreenWake.keepOn(ringing = false, voice = VoiceUiState(phase = VoicePhase.SPEAKING)))
        assertTrue("an answer on screen", ScreenWake.keepOn(ringing = false, voice = VoiceUiState(phase = VoicePhase.IDLE, reply = "It is 12 degrees.")))
    }

    @Test
    fun theDreamIsFullscreenAndATouchEndsIt() {
        val dream = Robolectric.buildService(ClockDream::class.java).create().get()
        assertFalse("a touch must end the dream, not reach it", dream.isInteractive)
        assertTrue(dream.isFullscreen)
    }

    @Test
    fun aRingingAlarmBringsTheAppForward() {
        val controller = Robolectric.buildService(ClockDream::class.java).create()
        val dream = controller.get()
        dream.onDreamingStarted()
        graph.timeAndLists.agenda.showRingingForPreview(Ringing(RingKind.ALARM, "Alarm", null, System.currentTimeMillis(), System.currentTimeMillis()))
        shadowOf(android.os.Looper.getMainLooper()).idle()
        val started = shadowOf(app).nextStartedActivity
        assertNotNull("the dream did not hand over to the app", started)
        assertEquals(MainActivity::class.java.name, started.component?.className)
        assertTrue(started.getBooleanExtra(ScreenWake.EXTRA_TURN_SCREEN_ON, false))
        dream.onDreamingStopped()
        controller.destroy()
    }

    // --- What it shows ---

    @Test
    fun itShowsTheIdleClockAndReportsItsBrightness() {
        val levels = mutableListOf<Float>()
        compose.setContent { HomeTheme { ScreenSaverContent(graph, nightOverride = true, onBrightness = { levels += it }) } }
        compose.waitForIdle()
        assertEquals(ScreenBrightness.IDLE_NIGHT, levels.last())
        // The time, in 24-hour form, is the one thing always shown.
        val time = java.time.LocalTime.now().format(java.time.format.DateTimeFormatter.ofPattern("HH:mm"))
        compose.onNodeWithText(time).assertExists()
    }

    // --- Settings → This tablet ---

    @Test
    fun settingsTellsWhetherThisIsTheChosenScreenSaver() {
        assertEquals(ScreenSaverStatus.OFF, ScreenSaver.statusOf(enabled = 0, components = own.flattenToString(), own = own))
        assertEquals(ScreenSaverStatus.ON, ScreenSaver.statusOf(enabled = 1, components = own.flattenToString(), own = own))
        assertEquals(ScreenSaverStatus.ON, ScreenSaver.statusOf(enabled = 1, components = own.flattenToShortString(), own = own))
        // Android starts the first one listed.
        assertEquals(ScreenSaverStatus.OTHER, ScreenSaver.statusOf(enabled = 1, components = "com.android.deskclock/.Screensaver,${own.flattenToString()}", own = own))
        assertEquals(ScreenSaverStatus.OTHER, ScreenSaver.statusOf(enabled = 1, components = null, own = own))
        assertEquals(ScreenSaverStatus.UNKNOWN, ScreenSaver.statusOf(enabled = null, components = null, own = own))
    }

    @Test
    fun theStatusIsReadFromAndroidsSettings() {
        val resolver = app.contentResolver
        Settings.Secure.putInt(resolver, "screensaver_enabled", 1)
        Settings.Secure.putString(resolver, "screensaver_components", own.flattenToShortString())
        assertEquals(ScreenSaverStatus.ON, ScreenSaver.status(app))
        Settings.Secure.putInt(resolver, "screensaver_enabled", 0)
        assertEquals(ScreenSaverStatus.OFF, ScreenSaver.status(app))
    }

    @Test
    fun theButtonOpensAndroidsScreenSaverSettings() {
        assertEquals(Settings.ACTION_DREAM_SETTINGS, ScreenSaver.settingsIntents().first().action)
    }
}
