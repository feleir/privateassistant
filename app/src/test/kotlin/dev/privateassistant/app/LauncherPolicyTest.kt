package dev.privateassistant.app

import android.app.AlarmManager
import android.app.role.RoleManager
import android.content.Intent
import android.os.Looper
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import dev.privateassistant.app.diag.PinSession
import dev.privateassistant.app.time.TimeAndLists
import dev.privateassistant.app.ui.AppRoot
import dev.privateassistant.app.ui.LauncherState
import dev.privateassistant.app.ui.Palettes
import dev.privateassistant.app.ui.Screen
import dev.privateassistant.app.ui.ScreenBrightness
import dev.privateassistant.app.ui.SettingsSection
import dev.privateassistant.app.ui.SystemBars
import dev.privateassistant.app.ui.homeAppRequests
import dev.privateassistant.app.voice.VoicePhase
import dev.privateassistant.app.voice.VoiceUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import java.time.ZonedDateTime

/**
 * The launcher's policies (UX-TIER1-AUDIT §4 #1, #3, #6; LCH-01 to LCH-04, LCH-10, LCH-12): what Home
 * resets and where a return lands, one brightness policy for the dashboard and the screen saver, bar icons for the palette, the home-app request order,
 * and the system alarm set again after a reboot.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1280dp-h800dp-land-hdpi")
class LauncherPolicyTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val app get() = ApplicationProvider.getApplicationContext<App>()
    private val graph get() = app.graph

    // --- Home key ---

    @Test
    fun goHomeResetsEverythingAndLocksSettings() {
        PinSession.unlock()
        val nav = LauncherState()
        nav.screen = Screen.SETTINGS
        nav.section = SettingsSection.PRIVACY
        nav.rerunSetup = true
        val resets = nav.resets
        nav.goHome()
        assertEquals(Screen.HOME, nav.screen)
        assertEquals(SettingsSection.STATUS, nav.section)
        assertFalse(nav.rerunSetup)
        assertEquals("panels and dialogs are composed afresh", resets + 1, nav.resets)
        assertFalse("Home locks Settings again", PinSession.isUnlocked())
    }

    /** After the screen saver, the screen being off, the lock screen or another app: the dashboard, as after Home. */
    @Test
    fun returningLandsOnTheDashboard() {
        PinSession.unlock()
        val nav = LauncherState()
        nav.screen = Screen.SETTINGS
        nav.section = SettingsSection.TV
        val resets = nav.resets
        nav.returned()
        assertEquals(Screen.HOME, nav.screen)
        assertEquals(SettingsSection.STATUS, nav.section)
        assertEquals("open panels close", resets + 1, nav.resets)
        assertFalse(PinSession.isUnlocked())
    }

    /** Android's settings screens, a share sheet or the unlock prompt, opened by the app itself, come back to the page. */
    @Test
    fun returningFromWhatTheAppOpenedKeepsThePage() {
        val nav = LauncherState()
        nav.screen = Screen.SETTINGS
        nav.section = SettingsSection.TABLET
        val resets = nav.resets
        nav.leaving()
        nav.returned()
        assertEquals(Screen.SETTINGS, nav.screen)
        assertEquals(SettingsSection.TABLET, nav.section)
        assertEquals(resets, nav.resets)
        // Only that one return: the next one (the screen saver later on) lands on the dashboard.
        nav.returned()
        assertEquals(Screen.HOME, nav.screen)

        // Another app is left as a launcher leaves it.
        nav.screen = Screen.APPS
        nav.leaving(keep = false)
        nav.returned()
        assertEquals(Screen.HOME, nav.screen)

        // A touch after the app opened something means it is back already; a later return is an ordinary one.
        nav.screen = Screen.SETTINGS
        nav.leaving()
        nav.touched()
        nav.returned()
        assertEquals(Screen.HOME, nav.screen)
    }

    @Test
    fun appLaunchesAreToldApartFromSettingsScreens() {
        assertTrue(LauncherState.isAppLaunch(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setClassName("com.example", "com.example.Main")))
        assertFalse(LauncherState.isAppLaunch(Intent(Settings.ACTION_DREAM_SETTINGS)))
        assertFalse(LauncherState.isAppLaunch(Intent.createChooser(Intent(Intent.ACTION_SEND), "Share")))
        assertFalse(LauncherState.isAppLaunch(null))
    }

    @Test
    fun homeIntents() {
        assertTrue(LauncherState.isHomeIntent(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)))
        assertTrue(LauncherState.isHomeIntent(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)))
        assertFalse(LauncherState.isHomeIntent(Intent(Intent.ACTION_MAIN)))
        assertFalse(LauncherState.isHomeIntent(Intent(app, MainActivity::class.java)))
        assertFalse(LauncherState.isHomeIntent(null))
    }

    // --- Brightness ---

    @Test
    fun brightnessPolicy() {
        assertNull("the dashboard by day follows the system", ScreenBrightness.dashboard(night = false))
        assertEquals("the dashboard at night", ScreenBrightness.NIGHT, ScreenBrightness.dashboard(night = true))
        assertEquals(ScreenBrightness.IDLE_DAY, ScreenBrightness.dream(night = false))
        assertEquals(ScreenBrightness.IDLE_NIGHT, ScreenBrightness.dream(night = true))
        // Never brighter than the household set it, and never fully black.
        assertEquals(0.1f, ScreenBrightness.dream(night = false, system = 0.1f), 1e-6f)
        assertEquals(ScreenBrightness.IDLE_NIGHT, ScreenBrightness.dream(night = true, system = 0.8f))
        assertEquals(0.01f, ScreenBrightness.dream(night = true, system = 0f), 1e-6f)
    }

    @Test
    fun systemBrightnessIsReadOnlyWhenSetByHand() {
        val resolver = app.contentResolver
        Settings.System.putInt(resolver, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
        Settings.System.putInt(resolver, Settings.System.SCREEN_BRIGHTNESS, 51)
        assertEquals(0.2f, ScreenBrightness.system(resolver)!!, 1e-6f)
        Settings.System.putInt(resolver, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC)
        assertNull(ScreenBrightness.system(resolver))
    }

    /** The awake dashboard dims at 22:00 and comes back to the system's own brightness at 07:00. */
    @Test
    fun theDashboardFollowsNightAsItChanges() {
        graph.settings.update { it.copy(onboardingDone = true, lookupChoiceMade = true, theme = "midnight", firstUseAtMillis = 1L, voiceEnabled = false) }
        val levels = mutableListOf<Float?>()
        var night by mutableStateOf(false)
        compose.setContent { AppRoot(graph, onVoiceSettingChanged = {}, onScreenBrightness = { levels += it }, nightOverride = night) }
        compose.waitForIdle()
        assertNull("by day: the system's brightness", levels.last())

        night = true
        compose.waitForIdle()
        assertEquals("22:00", ScreenBrightness.NIGHT, levels.last())

        night = false
        compose.waitForIdle()
        assertNull("07:00", levels.last())
    }

    /** No keep-screen-on while idle, so Android's timeout and screen saver apply; on while talking or ringing. */
    @Test
    fun theScreenIsKeptOnOnlyWhileBusy() {
        graph.settings.update { it.copy(onboardingDone = true, lookupChoiceMade = true, theme = "midnight", firstUseAtMillis = 1L, voiceEnabled = false) }
        val keep = mutableListOf<Boolean>()
        compose.setContent { AppRoot(graph, onVoiceSettingChanged = {}, onKeepScreenOn = { keep += it }) }
        compose.waitForIdle()
        assertFalse(keep.last())
        graph.voice.showForPreview(VoiceUiState(phase = VoicePhase.LISTENING))
        compose.waitForIdle()
        assertTrue("listening", keep.last())
        graph.voice.showForPreview(VoiceUiState(phase = VoicePhase.IDLE))
        compose.waitForIdle()
        assertFalse(keep.last())
    }

    // --- System bars ---

    @Test
    fun barIconsSuitThePalette() {
        assertEquals(SystemBars(darkIcons = true, hidden = false), SystemBars.of(Palettes.Paper, ringing = false))
        assertEquals(SystemBars(darkIcons = false, hidden = false), SystemBars.of(Palettes.Midnight, ringing = false))
        assertEquals(SystemBars(darkIcons = false, hidden = false), SystemBars.of(Palettes.Dusk, ringing = false))
        assertEquals(SystemBars(darkIcons = false, hidden = false), SystemBars.of(Palettes.Night, ringing = false))
        // The ringing screen hides the bars. (The screen saver is fullscreen by itself.)
        assertEquals(SystemBars(darkIcons = true, hidden = true), SystemBars.of(Palettes.Paper, ringing = true))
    }

    // --- Home app ---

    @Test
    fun homeAppRequestAsksForTheRoleFirstThenFallsBack() {
        val roles = shadowOf(app.getSystemService(RoleManager::class.java))
        roles.addAvailableRole(RoleManager.ROLE_HOME)
        val requests = app.homeAppRequests()
        assertNotNull("Android's own question comes first", requests.ask)
        assertEquals(
            listOf(Settings.ACTION_HOME_SETTINGS, Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS, Settings.ACTION_SETTINGS),
            requests.settings.map { it.action },
        )
        roles.addHeldRole(RoleManager.ROLE_HOME)
        assertNull("nothing to ask once held", app.homeAppRequests().ask)
        roles.removeAvailableRole(RoleManager.ROLE_HOME)
        assertNull("builds without the role go straight to the settings", app.homeAppRequests().ask)
    }

    // --- Reboot ---

    private fun dueAlarms(manager: AlarmManager) =
        shadowOf(manager).scheduledAlarms.filter { a -> a.operation?.let { shadowOf(it).savedIntent.action } == TimeAndLists.ACTION_DUE }

    @Test
    fun bootSetsTheAlarmAgain() {
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        val manager = app.getSystemService(AlarmManager::class.java)
        val alarm = graph.timeAndLists.agenda.addAlarm(ZonedDateTime.now().plusHours(3))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(alarm.atMillis, dueAlarms(manager).single().triggerAtTime)

        // A reboot: Android forgets every alarm, while the saved alarm list survives.
        for (a in dueAlarms(manager)) manager.cancel(a.operation!!)
        assertTrue(dueAlarms(manager).isEmpty())

        BootReceiver().onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))
        assertEquals(alarm.atMillis, dueAlarms(manager).single().triggerAtTime)
    }

    @Test
    fun bootIgnoresOtherBroadcasts() {
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        val manager = app.getSystemService(AlarmManager::class.java)
        graph.timeAndLists.agenda.addAlarm(ZonedDateTime.now().plusHours(3))
        shadowOf(Looper.getMainLooper()).idle()
        for (a in dueAlarms(manager)) manager.cancel(a.operation!!)
        BootReceiver().onReceive(app, Intent("something.else"))
        assertTrue(dueAlarms(manager).isEmpty())
    }
}
