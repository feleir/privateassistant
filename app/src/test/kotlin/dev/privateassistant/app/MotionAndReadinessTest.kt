package dev.privateassistant.app

import android.Manifest
import android.provider.Settings
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureRoboImage
import dev.privateassistant.app.models.ModelCatalog
import dev.privateassistant.app.ui.AppRoot
import dev.privateassistant.app.ui.Motion
import dev.privateassistant.app.voice.VoiceController
import dev.privateassistant.app.voice.VoicePhase
import dev.privateassistant.app.voice.VoiceUiState
import dev.privateassistant.assistant.AssistantReply
import dev.privateassistant.core.Capability
import dev.privateassistant.core.Command
import dev.privateassistant.core.Device
import dev.privateassistant.core.DeviceDriver
import dev.privateassistant.core.DeviceKind
import dev.privateassistant.core.DeviceState
import dev.privateassistant.core.DriverStatus
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import androidx.compose.runtime.snapshots.Snapshot
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Tier 2 item 5 and S-10: "Getting ready…" while the language model loads, and motion that can be turned off. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w1280dp-h800dp-land-hdpi")
class MotionAndReadinessTest {
    @get:Rule
    val compose = createComposeRule()

    private val app get() = ApplicationProvider.getApplicationContext<App>()
    private val graph get() = app.graph

    private class FakeDriver(override val id: String, list: List<Device>) : DeviceDriver {
        override val devices = MutableStateFlow(list)
        override val status = MutableStateFlow(DriverStatus.CONNECTED)
        override suspend fun execute(deviceId: String, command: Command) {}
    }

    private lateinit var lights: FakeDriver

    private fun show(night: Boolean = false) {
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO, Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.POST_NOTIFICATIONS)
        for (spec in listOf(ModelCatalog.WAKE, ModelCatalog.VAD, ModelCatalog.STT)) graph.models.showReadyForPreview(spec)
        // These shots document the assistant bar itself; the full-screen feedback is VoiceFeedbackScreenshotTest.
        graph.settings.update { it.copy(onboardingDone = true, lookupChoiceMade = true, homeLayout = "classic", voiceEnabled = true, theme = "midnight", roomTaps = 1, firstUseAtMillis = 1L, voiceFeedback = "bar") }
        val dim = setOf(Capability.ON_OFF, Capability.DIM)
        fun light(n: Int, name: String, room: String, on: Boolean) =
            Device("casambi:unit:$n", name, DeviceKind.LIGHT, dim, DeviceState(online = true, on = on, level = 0.8f), room = room)
        lights = FakeDriver(
            "casambi",
            listOf(light(1, "Kitchen Island", "Kitchen", true), light(2, "Floor Lamp", "Living Room", true), light(3, "Bedside Lamp", "Bedroom", false), light(4, "Hallway", "Hall", false)),
        )
        graph.home.addDriver(lights)
        graph.voice.showForPreview(VoiceUiState(phase = VoicePhase.IDLE, micActive = true))
        compose.setContent { AppRoot(graph, onVoiceSettingChanged = {}, nightOverride = night) }
        compose.waitForIdle()
    }

    private fun shot(name: String) {
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("../docs/ux/proposed/$name.png")
    }

    @Test
    fun removeAnimationsTurnsMotionOff() {
        assertTrue(Motion.enabled(app))
        // What Settings → Accessibility → Remove animations sets.
        Settings.Global.putFloat(app.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        assertFalse(Motion.enabled(app))
        // Panels still open and close at once, without waiting for a slide.
        show()
        compose.mainClock.autoAdvance = false
        compose.onNodeWithContentDescription("Open Kitchen").performClick()
        // With the clock paused nothing pumps the main looper, so a tap's state change is never announced
        // to the recomposer unless something else is; announce it, as the running looper does on the tablet.
        Snapshot.sendApplyNotifications()
        compose.mainClock.advanceTimeBy(50)
        compose.onNodeWithText("Done").performClick()
        Snapshot.sendApplyNotifications()
        compose.mainClock.advanceTimeBy(50)
        compose.onNodeWithText("Done").assertDoesNotExist()
        Settings.Global.putFloat(app.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
    }

    @Test
    fun aPanelSlidesInAndOut() {
        show()
        compose.mainClock.autoAdvance = false
        compose.onNodeWithContentDescription("Open Kitchen").performClick()
        compose.mainClock.advanceTimeBy(Motion.SHORT_MILLIS / 2L)
        // Half way in: already there to read and touch, still moving.
        shot("55-panel-sliding-in")
        compose.mainClock.advanceTimeBy(Motion.SHORT_MILLIS.toLong() * 2)
        compose.onNodeWithText("Done").performClick()
        compose.mainClock.advanceTimeBy(Motion.SHORT_MILLIS / 2L)
        compose.onNodeWithText("Done").assertExists()
        compose.mainClock.advanceTimeBy(Motion.SHORT_MILLIS.toLong() * 3)
        compose.onNodeWithText("Done").assertDoesNotExist()
    }

    @Test
    fun theCardAVoiceCommandChangedPulsesOnce() {
        show()
        graph.voice.showForPreview(VoiceUiState(phase = VoicePhase.SPEAKING, heard = "turn on the bedroom", reply = "Bedroom on.", micActive = true))
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        lights.devices.update { all -> all.map { if (it.room == "Bedroom") it.copy(state = it.state.copy(on = true)) else it } }
        compose.mainClock.advanceTimeBy(150)
        shot("55-voice-changed-card-pulse")
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
    }

    @Test
    fun gettingReadyWhileTheModelLoads() {
        show()
        graph.voice.showForPreview(VoiceUiState(phase = VoicePhase.THINKING, heard = "what should I cook tonight", preparing = true, micActive = true))
        compose.waitForIdle()
        compose.onNodeWithText("Getting ready…").assertExists()
        shot("55-assistant-getting-ready")
        // Once loaded it is the ordinary "Working on it…".
        graph.voice.showForPreview(VoiceUiState(phase = VoicePhase.THINKING, heard = "what should I cook tonight", micActive = true))
        compose.waitForIdle()
        compose.onNodeWithText("Getting ready…").assertDoesNotExist()
        compose.onNodeWithText("Working on it…").assertExists()
    }

    @Test
    fun voiceStatesAtNight() {
        show(night = true)
        graph.voice.showForPreview(VoiceUiState(phase = VoicePhase.LISTENING, micActive = true, level = 0.6f))
        shot("55-night-listening")
        graph.voice.showForPreview(VoiceUiState(phase = VoicePhase.THINKING, heard = "what should I cook tonight", preparing = true, micActive = true))
        shot("55-night-getting-ready")
        graph.voice.showForPreview(VoiceUiState(phase = VoicePhase.SPEAKING, heard = "turn off the kitchen", reply = "Kitchen off.", micActive = true))
        shot("55-night-answer")
    }

    /** The controller says "preparing" exactly while the model is loading for a request, and never after. */
    @Test
    fun theVoiceStateFollowsTheModelLoading() = runBlocking {
        val loading = MutableStateFlow(false)
        val loaded = CompletableDeferred<Unit>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val voice = VoiceController(app, graph.settings, graph.models, graph.speaker, scope, modelLoading = loading) {
            loading.value = true
            loaded.await()
            loading.value = false
            AssistantReply("Pasta.", AssistantReply.Route.MODEL)
        }
        voice.submitText("what should I cook tonight")
        withTimeout(5_000) { voice.state.first { it.phase == VoicePhase.THINKING && it.preparing } }
        loaded.complete(Unit)
        val done = withTimeout(5_000) { voice.state.first { it.reply == "Pasta." && it.phase != VoicePhase.THINKING } }
        assertFalse(done.preparing)
        scope.cancel()
    }
}
