package dev.privateassistant.app

import android.Manifest
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.test.core.app.ApplicationProvider
import dev.privateassistant.app.models.ModelCatalog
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
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Typing a request (assistant bar → Type → text → Enter), as on the tablet on 25 November: the field that
 * Type opens must have the focus, so the keys typed go into it and Enter sends the request. Without the
 * focus the keys went to the dashboard instead: the first scene chip took the focus and Space and Enter
 * activated that scene, while the request itself was never sent (no answer, no voice feedback).
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w1280dp-h800dp-land-hdpi")
class TypedRequestTest {
    @get:Rule
    val compose = createComposeRule()

    private val app get() = ApplicationProvider.getApplicationContext<App>()
    private val graph get() = app.graph

    private class FakeDriver(override val id: String, list: List<Device>) : DeviceDriver {
        override val devices = MutableStateFlow(list)
        override val status = MutableStateFlow(DriverStatus.CONNECTED)
        val log = ArrayList<Pair<String, Command>>()
        override suspend fun execute(deviceId: String, command: Command) {
            log += deviceId to command
        }
    }

    @Test
    fun typeFocusesTheFieldAndEnterSendsTheRequest() {
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO, Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.POST_NOTIFICATIONS)
        for (spec in listOf(ModelCatalog.WAKE, ModelCatalog.VAD, ModelCatalog.STT)) graph.models.showReadyForPreview(spec)
        graph.settings.update { it.copy(onboardingDone = true, lookupChoiceMade = true, voiceEnabled = true, roomTaps = 1, firstUseAtMillis = 1L) }
        val dim = setOf(Capability.ON_OFF, Capability.DIM)
        // As in nlu/data/near-names-quirks.json: a room "Bedroom" and a scene spelled "beedrom", first in the scene row.
        val lights = FakeDriver(
            "casambi",
            listOf(
                Device("casambi:unit:1", "Bed light", DeviceKind.LIGHT, dim, DeviceState(online = true, on = true, level = 0.4f), room = "Bedroom"),
                Device("casambi:unit:2", "TV light", DeviceKind.LIGHT, dim, DeviceState(online = true, on = true, level = 0.5f), room = "TV"),
                Device("casambi:scene:1", "beedrom", DeviceKind.SCENE, setOf(Capability.ACTIVATE)),
                Device("casambi:scene:2", "TV", DeviceKind.SCENE, setOf(Capability.ACTIVATE)),
            ),
        )
        graph.home.addDriver(lights)
        graph.voice.showForPreview(VoiceUiState(phase = VoicePhase.IDLE, micActive = true))
        compose.setContent { AppRoot(graph, onVoiceSettingChanged = {}) }
        compose.waitForIdle()

        compose.onNodeWithText("Type").performClick()
        compose.waitForIdle()
        val field = compose.onNode(hasSetTextAction())
        field.assertIsFocused()

        // Keys as a hardware keyboard (or adb input) sends them: they reach the focused field.
        field.performKeyInput {
            for (key in listOf(Key.T, Key.V, Key.Spacebar, Key.O, Key.N)) pressKey(key)
            pressKey(Key.Enter)
        }
        compose.waitForIdle()
        assertEquals("tv on", graph.voice.state.value.heard)
        assertNull("no scene was activated by the keys", graph.activeScene.value)
        assertEquals(emptyList<Pair<String, Command>>(), lights.log.filter { it.second == Command.Activate })
    }
}
