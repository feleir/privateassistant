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
 * resets, one brightness for (idle, night), bar icons for the palette, the home-app request order,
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
        val nav = LauncherState(startIdle = true)
        nav.screen = Screen.SETTINGS
        nav.section = SettingsSection.PRIVACY
        nav.rerunSetup = true
        val resets = nav.resets
        nav.goHome()
        assertEquals(Screen.HOME, nav.screen)
        assertEquals(SettingsSection.STATUS, nav.section)
        assertFalse(nav.idle)
        assertFalse(nav.rerunSetup)
        assertEquals("panels and dialogs are composed afresh", resets + 1, nav.resets)
        assertFalse("Home locks Settings again", PinSession.isUnlocked())
    }

    @Test
    fun returningWakesWithoutClosingAnything() {
        val nav = LauncherState(startIdle = true)
        nav.screen = Screen.APPS
        nav.idle = false
        val resets = nav.resets
        nav.returned()
        assertEquals("awake on Apps: stays on Apps", Screen.APPS, nav.screen)
        assertEquals(resets, nav.resets)
        nav.idle = true
        nav.returned()
        assertFalse(nav.idle)
        assertEquals(Screen.HOME, nav.screen)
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
        assertNull("the dashboard by day follows the system", ScreenBrightness.level(idle = false, night = false))
        assertEquals(ScreenBrightness.IDLE_DAY, ScreenBrightness.level(idle = true, night = false))
        assertEquals(ScreenBrightness.IDLE_NIGHT, ScreenBrightness.level(idle = true, night = true))
        assertEquals("a night touch does not bring back full brightness", ScreenBrightness.NIGHT, ScreenBrightness.level(idle = false, night = true))
        // Never brighter than the household set it, and never fully black.
        assertEquals(0.1f, ScreenBrightness.level(idle = true, night = false, system = 0.1f)!!, 1e-6f)
        assertEquals(ScreenBrightness.IDLE_NIGHT, ScreenBrightness.level(idle = true, night = true, system = 0.8f))
        assertEquals(0.01f, ScreenBrightness.level(idle = true, night = true, system = 0f)!!, 1e-6f)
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

    /** The audit's case: a quiet night left the clock at 5% all morning, and idling at 21:59 left it at 30% all night. */
    @Test
    fun theIdleClockFollowsNightAsItChanges() {
        graph.settings.update { it.copy(onboardingDone = true, theme = "midnight", firstUseAtMillis = 1L, voiceEnabled = false) }
        val levels = mutableListOf<Float?>()
        val nav = LauncherState(startIdle = true)
        var night by mutableStateOf(false)
        compose.setContent { AppRoot(graph, onVoiceSettingChanged = {}, onScreenBrightness = { levels += it }, nightOverride = night, launcher = nav) }
        compose.waitForIdle()
        assertEquals(ScreenBrightness.IDLE_DAY, levels.last())

        night = true
        compose.waitForIdle()
        assertEquals("22:00 while idle", ScreenBrightness.IDLE_NIGHT, levels.last())

        night = false
        compose.waitForIdle()
        assertEquals("07:00 while idle", ScreenBrightness.IDLE_DAY, levels.last())

        night = true
        compose.waitForIdle()
        compose.runOnUiThread { nav.touched() }
        compose.waitForIdle()
        assertEquals("a touch at night", ScreenBrightness.NIGHT, levels.last())

        night = false
        compose.waitForIdle()
        assertNull("morning on the dashboard: back to the system's brightness", levels.last())
    }

    // --- System bars ---

    @Test
    fun barIconsSuitThePalette() {
        assertEquals(SystemBars(darkIcons = true, hidden = false), SystemBars.of(Palettes.Paper, idleClock = false, ringing = false))
        assertEquals(SystemBars(darkIcons = false, hidden = false), SystemBars.of(Palettes.Midnight, idleClock = false, ringing = false))
        assertEquals(SystemBars(darkIcons = false, hidden = false), SystemBars.of(Palettes.Dusk, idleClock = false, ringing = false))
        assertEquals(SystemBars(darkIcons = false, hidden = false), SystemBars.of(Palettes.Night, idleClock = false, ringing = false))
        // The idle clock is black whatever the theme; it and the ringing screen hide the bars.
        assertEquals(SystemBars(darkIcons = false, hidden = true), SystemBars.of(Palettes.Paper, idleClock = true, ringing = false))
        assertEquals(SystemBars(darkIcons = true, hidden = true), SystemBars.of(Palettes.Paper, idleClock = false, ringing = true))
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
