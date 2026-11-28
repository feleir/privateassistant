package dev.privateassistant.app

import android.app.KeyguardManager
import android.app.role.RoleManager
import android.provider.Settings
import android.view.WindowManager
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import android.content.Intent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.core.view.WindowCompat
import androidx.test.core.app.ApplicationProvider
import dev.privateassistant.app.diag.Pin
import dev.privateassistant.app.diag.PinSession
import dev.privateassistant.app.ui.Screen
import dev.privateassistant.app.ui.ScreenBrightness
import dev.privateassistant.app.ui.SettingsSection
import dev.privateassistant.app.ui.isNight
import dev.privateassistant.core.Capability
import dev.privateassistant.core.Command
import dev.privateassistant.core.Device
import dev.privateassistant.core.DeviceDriver
import dev.privateassistant.core.DeviceKind
import dev.privateassistant.core.DeviceState
import dev.privateassistant.core.DriverStatus
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The launcher's duties in the real [MainActivity] (docs/TESTING.md, "Home key, reboot and power cut"):
 * the Home key and coming back after the screen saver return to the dashboard, the screen timeout is
 * Android's, the bar icons suit the palette, Settings > Tablet & privacy asks Android for the home role, and
 * nothing sensitive opens over Android's lock screen. The policies themselves are in [LauncherPolicyTest]
 * and [LockPolicyTest].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1280dp-h800dp-land-hdpi")
class LauncherDutiesTest {
    private class Lights(list: List<Device>) : DeviceDriver {
        override val id = "casambi"
        override val devices = MutableStateFlow(list)
        override val status = MutableStateFlow(DriverStatus.CONNECTED)
        override suspend fun execute(deviceId: String, command: Command) {}
    }

    /** A set-up home with one room, in place before the activity starts. */
    private val home = object : ExternalResource() {
        override fun before() {
            val app = ApplicationProvider.getApplicationContext<App>()
            // Android's home role exists on this "tablet" and this app does not hold it yet.
            shadowOf(app.getSystemService(RoleManager::class.java)).addAvailableRole(RoleManager.ROLE_HOME)
            app.graph.settings.update { it.copy(onboardingDone = true, lookupChoiceMade = true, homeLayout = "classic", theme = "midnight", roomTaps = 1, firstUseAtMillis = 1L, voiceEnabled = false) }
            val dim = setOf(Capability.ON_OFF, Capability.DIM)
            app.graph.home.addDriver(
                Lights(
                    listOf(
                        Device("casambi:unit:1", "Floor Lamp", DeviceKind.LIGHT, dim, DeviceState(on = true, level = 0.4f), room = "Living Room"),
                        Device("casambi:unit:2", "Dining Pendant", DeviceKind.LIGHT, dim, DeviceState(on = false), room = "Living Room"),
                    ),
                ),
            )
        }

        override fun after() = PinSession.lock()
    }

    private val compose = createEmptyComposeRule()

    /**
     * The real activity, driven by Robolectric directly: under Robolectric ActivityScenario.close() never
     * returned for this singleTask HOME activity (it waits for DESTROYED), so the controller is used instead.
     */
    private val activityRule = object : ExternalResource() {
        lateinit var controller: ActivityController<MainActivity>
        override fun before() {
            controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        }
        override fun after() {
            controller.pause().stop().destroy()
        }
    }

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(home).around(compose).around(activityRule)

    private val graph get() = ApplicationProvider.getApplicationContext<App>().graph
    private val activity get() = activityRule.controller.get()
    private val launcher get() = activity.launcher

    private fun deliver(intent: Intent) {
        compose.runOnUiThread { activityRule.controller.newIntent(intent) }
        compose.waitForIdle()
    }

    private fun homeKey() = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)

    private fun count(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().size

    private val keyguard get() = shadowOf(activity.getSystemService(KeyguardManager::class.java))

    /** The tablet's lock screen: up or not, and whether it needs a PIN, pattern or password. */
    private fun lockScreen(locked: Boolean, secure: Boolean = true) {
        keyguard.setIsDeviceSecure(secure)
        keyguard.setIsKeyguardSecure(secure)
        keyguard.setKeyguardLocked(locked)
        compose.runOnUiThread { activity.lockGate.refresh() }
        compose.waitForIdle()
    }

    /** The screen saver ran, or the screen was off: the activity was stopped and started again. */
    private fun awayAndBack() {
        compose.runOnUiThread { activityRule.controller.pause().stop().restart().resume() }
        compose.waitForIdle()
    }

    private fun openSettings() {
        compose.onNodeWithText("Settings").performClick()
        compose.waitForIdle()
    }

    private fun settingsShown() = count("Tablet & privacy") > 0

    @Test
    fun homeKeyClosesTheRoomPanel() {
        compose.onNodeWithContentDescription("Open Living Room").performClick()
        compose.onNodeWithText("Edit rooms").assertIsDisplayed()

        deliver(homeKey())
        assertEquals("the room panel is still open", 0, count("Edit rooms"))
        compose.onNodeWithContentDescription("Open Living Room").assertIsDisplayed()
    }

    @Test
    fun homeKeyLeavesSettingsForTheDashboardAndForgetsThePage() {
        compose.onNodeWithText("Settings").performClick()
        compose.onAllNodesWithText("Tablet & privacy")[0].performClick()
        compose.onNodeWithText("Privacy").performClick()
        compose.waitForIdle()

        deliver(homeKey())
        compose.onNodeWithContentDescription("Open Living Room").assertIsDisplayed()
        assertEquals(Screen.HOME, launcher.screen)
        assertEquals("Settings opens on Status again, not on the page left open", SettingsSection.STATUS, launcher.section)
    }

    @Test
    fun otherIntentsLeaveThePanelOpen() {
        compose.onNodeWithContentDescription("Open Living Room").performClick()
        // A ringing alarm brings the activity forward with a plain intent: that must not close what is open.
        deliver(Intent(activity, MainActivity::class.java))
        compose.onNodeWithText("Edit rooms").assertIsDisplayed()
    }

    @Test
    fun comingBackAfterTheScreenSaverShowsTheDashboard() {
        openSettings()
        compose.onAllNodesWithText("Tablet & privacy")[0].performClick()
        compose.onNodeWithText("Privacy").performClick()
        compose.waitForIdle()
        awayAndBack()
        assertEquals(Screen.HOME, launcher.screen)
        compose.onNodeWithContentDescription("Open Living Room").assertIsDisplayed()
    }

    @Test
    fun comingBackFromAndroidsScreenSaverSettingsKeepsThePage() {
        openSettings()
        compose.onAllNodesWithText("Display")[0].performClick()
        compose.onNodeWithText("Screen saver").performClick()
        compose.onNodeWithText("Open screen saver settings").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(Settings.ACTION_DREAM_SETTINGS, shadowOf(activity).nextStartedActivity?.action)
        awayAndBack()
        assertEquals(Screen.SETTINGS, launcher.screen)
        assertEquals(SettingsSection.SCREEN_SAVER, launcher.section)
    }

    @Test
    fun theScreenTimeoutIsAndroidsAndTheDashboardShowsOverTheLockScreen() {
        val flags = activity.window.attributes.flags
        assertEquals("no keep-screen-on while idle, or the screen saver never starts", 0, flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        assertTrue(shadowOf(activity).showWhenLocked)
        assertFalse("only a wake phrase or an alarm switches the screen on", shadowOf(activity).turnScreenOn)
        // A wake from the screen saver or the screen off (ScreenWake) asks for the screen on.
        deliver(ScreenWake.intent(activity))
        assertTrue(shadowOf(activity).turnScreenOn)
    }

    @Test
    fun theDashboardBrightnessIsTheSystemsByDayAndDimAtNight() {
        val level = activity.window.attributes.screenBrightness
        if (isNight()) assertEquals(ScreenBrightness.NIGHT, level) else assertTrue("by day no override ($level)", level < 0f)
    }

    // --- The lock screen ---

    @Test
    fun overTheLockScreenSettingsAsksForAndroidsUnlock() {
        lockScreen(locked = true)
        openSettings()
        assertFalse("Settings opened over the lock screen", settingsShown())
        assertEquals(Screen.HOME, launcher.screen)
        compose.onNodeWithContentDescription("Open Living Room").assertIsDisplayed()

        // The owner unlocks on Android's prompt: Settings opens, without the app's PIN.
        keyguard.setKeyguardLocked(false)
        compose.waitForIdle()
        assertEquals(Screen.SETTINGS, launcher.screen)
        assertTrue(settingsShown())
    }

    @Test
    fun aCancelledUnlockStaysOnTheDashboard() {
        lockScreen(locked = true)
        compose.onNodeWithText("Apps").performClick()
        compose.waitForIdle()
        // Still locked when the prompt goes away: cancelled.
        keyguard.setKeyguardLocked(true)
        compose.waitForIdle()
        assertEquals(Screen.HOME, launcher.screen)
        assertEquals("the apps list opened over the lock screen", 0, count("All apps"))
    }

    @Test
    fun theRailMarksWhatNeedsTheUnlock() {
        val locked = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Locked")
        assertEquals(0, compose.onAllNodes(locked).fetchSemanticsNodes().size)
        lockScreen(locked = true)
        assertEquals("Apps and Settings", 2, compose.onAllNodes(locked).fetchSemanticsNodes().size)
    }

    @Test
    fun aPageLeftOpenWhenTheTabletLocksGoesBackToTheDashboard() {
        openSettings()
        assertTrue(settingsShown())
        // The tablet locks itself (screen timeout); the activity is shown over the lock screen again.
        lockScreen(locked = true)
        assertFalse("Settings stayed open over the lock screen", settingsShown())
        assertEquals(Screen.HOME, launcher.screen)
    }

    @Test
    fun withAScreenLockThePinIsNotAskedFor() {
        graph.settings.update { it.copy(pinHash = Pin.hash("4321")) }
        lockScreen(locked = false, secure = true)
        openSettings()
        assertEquals(0, count("Enter the PIN to open Settings"))
        assertTrue(settingsShown())
    }

    @Test
    fun withoutAScreenLockThePinGuardsSettingsAndApps() {
        graph.settings.update { it.copy(pinHash = Pin.hash("4321")) }
        lockScreen(locked = false, secure = false)
        openSettings()
        assertEquals(1, count("Enter the PIN to open Settings"))
        assertFalse(settingsShown())
        compose.onNodeWithText("Apps").performClick()
        compose.waitForIdle()
        assertEquals(1, count("Enter the PIN to open Apps"))
    }

    @Test
    fun setupWaitsForTheUnlock() {
        graph.settings.update { it.copy(onboardingDone = false) }
        lockScreen(locked = true)
        compose.onNodeWithText("Unlock the tablet to set it up").assertIsDisplayed()
        compose.onNodeWithText("Unlock").performClick()
        keyguard.setKeyguardLocked(false)
        compose.waitForIdle()
        assertEquals(0, count("Unlock the tablet to set it up"))
    }

    @Test
    fun barIconsFollowThePalette() {
        graph.settings.update { it.copy(theme = "paper") }
        compose.waitForIdle()
        val window = activity.window
        val bars = WindowCompat.getInsetsController(window, window.decorView)
        // From 22:00 to 07:00 the dashboard is dark whatever the theme, so the light-page check holds only by day.
        val night = isNight()
        assertEquals("status bar icons on Paper", !night, bars.isAppearanceLightStatusBars)
        assertEquals("navigation bar icons on Paper", !night, bars.isAppearanceLightNavigationBars)

        graph.settings.update { it.copy(theme = "midnight") }
        compose.waitForIdle()
        assertFalse("status bar icons light on Midnight", bars.isAppearanceLightStatusBars)
        assertFalse("navigation bar icons light on Midnight", bars.isAppearanceLightNavigationBars)
    }

    @Test
    fun thisTabletAsksAndroidForTheHomeRole() {
        compose.onNodeWithText("Settings").performClick()
        compose.onAllNodesWithText("Tablet & privacy")[0].performClick()
        compose.onNodeWithText("Make this the home screen").performScrollTo().performClick()
        compose.waitForIdle()
        val started = shadowOf(activity).nextStartedActivityForResult
        assertNotNull("the role request was not started", started)
        val expected = activity.getSystemService(RoleManager::class.java).createRequestRoleIntent(RoleManager.ROLE_HOME)
        assertEquals(expected.action, started.intent.action)
    }
}
