package dev.privateassistant.app

import android.Manifest
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureRoboImage
import dev.privateassistant.app.drivers.SwitchPress
import dev.privateassistant.app.models.ModelCatalog
import dev.privateassistant.app.routines.ButtonBinding
import dev.privateassistant.app.ui.AppRoot
import dev.privateassistant.app.voice.VoicePhase
import dev.privateassistant.app.voice.VoiceUiState
import dev.privateassistant.core.Capability
import dev.privateassistant.core.Command
import dev.privateassistant.core.Device
import dev.privateassistant.core.DeviceDriver
import dev.privateassistant.core.DeviceKind
import dev.privateassistant.core.DeviceState
import dev.privateassistant.core.DriverStatus
import dev.privateassistant.core.RoutineTrigger
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.Calendar

/** Settings → Routines, the routine editor, "press the button now" and switch presses under Lights, in Midnight and Paper. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w1280dp-h800dp-land-hdpi")
class RoutinesScreenshotTest {
    @get:Rule
    val compose = createComposeRule()

    private val graph get() = ApplicationProvider.getApplicationContext<App>().graph

    private class FakeDriver(override val id: String, list: List<Device>) : DeviceDriver {
        override val devices = MutableStateFlow(list)
        override val status = MutableStateFlow(DriverStatus.CONNECTED)
        override suspend fun execute(deviceId: String, command: Command) {}
    }

    private fun populate() {
        Shadows.shadowOf(ApplicationProvider.getApplicationContext<App>()).grantPermissions(
            Manifest.permission.RECORD_AUDIO, Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.POST_NOTIFICATIONS,
        )
        for (spec in listOf(ModelCatalog.WAKE, ModelCatalog.VAD, ModelCatalog.STT)) graph.models.showReadyForPreview(spec)
        // No weather location: these tests never reach the network, so a forecast would only show as failing.
        graph.settings.update { it.copy(onboardingDone = true, lookupChoiceMade = true, voiceEnabled = true, theme = "midnight") }
        val caps = setOf(Capability.ON_OFF, Capability.DIM, Capability.COLOR_TEMP)
        fun light(n: Int, name: String, room: String, on: Boolean) =
            Device("casambi:unit:$n", name, DeviceKind.LIGHT, caps, DeviceState(on = on, level = 0.6f), room = room, colorTempRangeK = 2200..6000)
        graph.home.addDriver(
            FakeDriver(
                "casambi",
                listOf(
                    light(1, "Kitchen Island", "Kitchen", true), light(2, "Floor Lamp", "Living Room", false),
                    light(3, "Bedside Lamp", "Bedroom", false), light(4, "Hallway", "Hall", false),
                    Device("casambi:scene:1", "Movie Night", DeviceKind.SCENE, setOf(Capability.ACTIVATE)),
                    Device("casambi:scene:2", "Dinner", DeviceKind.SCENE, setOf(Capability.ACTIVATE)),
                ),
            ),
        )
        graph.home.addDriver(FakeDriver("androidtv", listOf(Device("androidtv:main", "TV", DeviceKind.TV, setOf(Capability.MEDIA_REMOTE), DeviceState(on = false)))))
        graph.voice.showForPreview(VoiceUiState(phase = VoicePhase.IDLE, micActive = true))
        compose.setContent { AppRoot(graph, onVoiceSettingChanged = {}, nightOverride = false) }
        compose.waitForIdle()
        compose.onNodeWithText("Settings").performClick()
    }

    private fun shot(name: String) {
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("../docs/ux/proposed/$name.png")
    }

    /** The same state in both themes. */
    private fun shots(name: String) {
        shot("$name-midnight")
        graph.settings.update { it.copy(theme = "paper") }
        shot("$name-paper")
        graph.settings.update { it.copy(theme = "midnight") }
    }

    private fun openRoutines() = compose.onAllNodesWithText("Routines")[0].performClick()

    @Test
    fun routineList() {
        populate()
        openRoutines()
        shots("40-routines-list")
    }

    @Test
    fun wakeUpLightEditor() {
        populate()
        openRoutines()
        // With the Do Not Disturb row and the larger type, the routine sits below the fold: scroll, then tap.
        compose.onNodeWithText("Wake-up light").performScrollTo().performClick()
        shots("41-routine-editor-wake-up")
        compose.onNodeWithText("Finish the fade at this time").performScrollTo()
        shots("41-routine-editor-wake-up-when")
    }

    /** Goodnight: Do Not Disturb until 07:00, the bedroom on low, everything else fading off, TV off. */
    @Test
    fun goodnightEditor() {
        populate()
        openRoutines()
        compose.onNodeWithText("Goodnight").performClick()
        compose.onNodeWithText("Add a step").performScrollTo()
        shots("52-routine-editor-goodnight")
    }

    /** The Do Not Disturb step: the same hour and minute steppers as a time trigger, and the permission it needs. */
    @Test
    fun doNotDisturbStep() {
        populate()
        openRoutines()
        compose.onNodeWithText("Goodnight").performClick()
        compose.onAllNodesWithText("Change")[0].performScrollTo().performClick()
        compose.onNodeWithText("Allow Do Not Disturb access").performScrollTo()
        compose.onNodeWithText("Keep this step").performScrollTo()
        shots("53-routine-step-do-not-disturb")
    }

    /** Fading every light except the bedroom from where it is now to off. */
    @Test
    fun fadeEverythingExceptTheBedroom() {
        populate()
        openRoutines()
        compose.onNodeWithText("Goodnight").performClick()
        compose.onAllNodesWithText("Change")[2].performScrollTo().performClick()
        compose.onNodeWithText("Keep this step").performScrollTo()
        shots("54-routine-step-fade-except")
    }

    @Test
    fun pressTheButtonNow() {
        populate()
        openRoutines()
        compose.onNodeWithText("Goodnight").performClick()
        compose.onNodeWithText("Wall switch").performScrollTo().performClick()
        graph.routines.showBindingForPreview(ButtonBinding.Listening(24))
        compose.onNodeWithText("Stop listening").performScrollTo()
        shots("42-routine-press-button-now")
        graph.routines.showBindingForPreview(ButtonBinding.Heard(RoutineTrigger.WallSwitch(12, "Hall switch", 2, RoutineTrigger.SHORT_PRESS)))
        compose.onNodeWithText("Choose another button").performScrollTo()
        shots("42-routine-button-heard")
    }

    @Test
    fun statusShowsSwitchPresses() {
        populate()
        // Settings → Your home → Lights, under the lights.
        compose.onAllNodesWithText("Your home")[0].performClick()
        compose.onNodeWithText("Lights").performClick()
        compose.onNodeWithText("No button presses have reached this tablet", substring = true).performScrollTo()
        shot("43-status-no-switch-presses-midnight")
        val base = Calendar.getInstance().apply { set(2026, Calendar.NOVEMBER, 24, 21, 4, 10); set(Calendar.MILLISECOND, 0) }.timeInMillis
        graph.routines.showPressForPreview(SwitchPress(12, "Hall switch", 2, SwitchPress.PRESS, base))
        graph.routines.showPressForPreview(SwitchPress(12, "Hall switch", 2, SwitchPress.RELEASE, base + 300))
        graph.routines.showPressForPreview(SwitchPress(7, "Kitchen switch", 1, SwitchPress.HOLD, base + 65_000))
        graph.routines.showPressForPreview(SwitchPress(7, "Kitchen switch", 1, SwitchPress.RELEASE_AFTER_HOLD, base + 66_200))
        compose.waitForIdle()
        compose.onAllNodesWithText("Kitchen switch, button 1").onLast().performScrollTo()
        shots("43-status-switch-presses")
    }
}
