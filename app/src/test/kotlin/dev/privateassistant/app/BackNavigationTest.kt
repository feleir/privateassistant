package dev.privateassistant.app

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import dev.privateassistant.app.ui.AppRoot
import dev.privateassistant.core.Capability
import dev.privateassistant.core.Command
import dev.privateassistant.core.Device
import dev.privateassistant.core.DeviceDriver
import dev.privateassistant.core.DeviceKind
import dev.privateassistant.core.DeviceState
import dev.privateassistant.core.DriverStatus
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** System Back closes what is open, one level at a time, before it ever leaves a screen (UX-CRITIQUE-M3 #5). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1280dp-h800dp-land-hdpi")
class BackNavigationTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val graph get() = ApplicationProvider.getApplicationContext<App>().graph

    private class Lights(list: List<Device>) : DeviceDriver {
        override val id = "casambi"
        override val devices = MutableStateFlow(list)
        override val status = MutableStateFlow(DriverStatus.CONNECTED)
        override suspend fun execute(deviceId: String, command: Command) {}
    }

    private fun show() {
        graph.settings.update { it.copy(onboardingDone = true, theme = "midnight", roomTaps = 1, firstUseAtMillis = 1L) }
        val dim = setOf(Capability.ON_OFF, Capability.DIM)
        graph.home.addDriver(
            Lights(
                listOf(
                    Device("casambi:unit:1", "Floor Lamp", DeviceKind.LIGHT, dim, DeviceState(on = true, level = 0.4f), room = "Living Room"),
                    Device("casambi:unit:2", "Dining Pendant", DeviceKind.LIGHT, dim, DeviceState(on = false), room = "Living Room"),
                ),
            ),
        )
        compose.setContent { AppRoot(graph, onVoiceSettingChanged = {}, nightOverride = false) }
        compose.waitForIdle()
    }

    private fun back() {
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
    }

    private fun count(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().size

    @Test
    fun backClosesTheRoomPanelAndStaysOnHome() {
        show()
        compose.onNodeWithContentDescription("Open Living Room").performClick()
        compose.onNodeWithText("Edit rooms").assertIsDisplayed()

        back()
        assertEquals("the room panel is still open", 0, count("Edit rooms"))
        // Home is still there, with the room card the panel came from.
        compose.onNodeWithContentDescription("Open Living Room").assertIsDisplayed()

        // A second Back on Home changes nothing (as the launcher there is nowhere to go back to).
        back()
        compose.onNodeWithContentDescription("Open Living Room").assertIsDisplayed()
    }

    @Test
    fun backStepsFromASettingsPageToStatusThenHome() {
        show()
        compose.onNodeWithText("Settings").performClick()
        compose.onAllNodesWithText("Privacy")[0].performClick()
        compose.waitForIdle()

        back()
        // The Status page names itself in its heading as well as in the list of sections.
        assertEquals(2, count("Status"))
        assertEquals("still on Settings", 1, count("Privacy"))

        back()
        compose.onNodeWithContentDescription("Open Living Room").assertIsDisplayed()
    }
}
