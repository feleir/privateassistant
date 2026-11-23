package dev.privateassistant.app

import android.Manifest
import androidx.compose.ui.test.junit4.createComposeRule
import dev.privateassistant.app.models.ModelCatalog
import org.robolectric.Shadows
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureRoboImage
import dev.privateassistant.app.ui.AmbientScreen
import dev.privateassistant.app.ui.AppRoot
import dev.privateassistant.app.ui.HomeTheme
import dev.privateassistant.app.voice.VoicePhase
import dev.privateassistant.app.voice.VoiceUiState
import dev.privateassistant.core.Capability
import dev.privateassistant.core.Command
import dev.privateassistant.core.Device
import dev.privateassistant.core.DeviceDriver
import dev.privateassistant.core.DeviceKind
import dev.privateassistant.core.DeviceState
import dev.privateassistant.core.DriverStatus
import dev.privateassistant.core.WeatherDay
import dev.privateassistant.core.WeatherNow
import dev.privateassistant.core.WeatherReport
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.LocalDate

/**
 * Renders the real Compose screens to PNG without a device, at the tablet's
 * landscape size (1280x800 dp). Run with `./gradlew :app:testDebugUnitTest`;
 * images land in `docs/ux/proposed`.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w1280dp-h800dp-land-hdpi")
class ScreenshotTest {
    @get:Rule
    val compose = createComposeRule()

    private val graph get() = ApplicationProvider.getApplicationContext<App>().graph

    /** Behaves like real lights for power and brightness, so screenshots show the result of a tap. */
    private class FakeDriver(override val id: String, list: List<Device>) : DeviceDriver {
        override val devices = MutableStateFlow(list)
        override val status = MutableStateFlow(DriverStatus.CONNECTED)
        override suspend fun execute(deviceId: String, command: Command) {
            devices.update { all ->
                val target = all.firstOrNull { it.id == deviceId } ?: return@update all
                val ids = if (target.memberIds.isNotEmpty()) target.memberIds.toSet() else setOf(deviceId)
                all.map { d ->
                    if (d.id !in ids) d else when (command) {
                        is Command.SetPower -> d.copy(state = d.state.copy(on = command.on))
                        is Command.SetLevel -> d.copy(state = d.state.copy(on = command.level > 0f, level = command.level))
                        else -> d
                    }
                }
            }
        }
    }

    private lateinit var lights: FakeDriver

    private fun populate(done: Boolean = true) {
        // A set-up tablet has these permissions; without them every shot would show permission warnings.
        Shadows.shadowOf(ApplicationProvider.getApplicationContext<App>()).grantPermissions(
            Manifest.permission.RECORD_AUDIO, Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.POST_NOTIFICATIONS,
        )
        for (spec in listOf(ModelCatalog.WAKE, ModelCatalog.VAD, ModelCatalog.STT)) graph.models.showReadyForPreview(spec)
        // Screenshots of the main screens use Midnight explicitly; the app's own default is Automatic.
        graph.settings.update { it.copy(onboardingDone = done, voiceEnabled = true, theme = "midnight", roomTaps = 0) }
        val full = setOf(Capability.ON_OFF, Capability.DIM, Capability.COLOR_TEMP, Capability.COLOR)
        val white = setOf(Capability.ON_OFF, Capability.DIM, Capability.COLOR_TEMP)
        val dim = setOf(Capability.ON_OFF, Capability.DIM)
        fun light(n: Int, name: String, room: String, caps: Set<Capability>, on: Boolean, level: Float = 0.8f, online: Boolean = true, kelvin: Int? = null) =
            Device("casambi:unit:$n", name, DeviceKind.LIGHT, caps, DeviceState(online = online, on = on, level = level, colorTempK = kelvin), room = room, colorTempRangeK = 2200..6000)
        lights = FakeDriver(
            "casambi",
            listOf(
                light(1, "Kitchen Island", "Kitchen", full, true, 0.8f, kelvin = 4000),
                light(2, "Kitchen Ceiling", "Kitchen", white, false),
                light(3, "Floor Lamp", "Living Room", full, true, 0.35f, kelvin = 2700),
                light(4, "Sofa Spots", "Living Room", white, true, 0.6f, kelvin = 2700),
                light(5, "Dining Pendant", "Living Room", dim, false),
                light(6, "Bedside Lamp", "Bedroom", full, false),
                light(7, "Wardrobe", "Bedroom", dim, false, online = false),
                light(8, "Hallway", "Hall", dim, false),
                Device("casambi:scene:1", "Movie Night", DeviceKind.SCENE, setOf(Capability.ACTIVATE)),
                Device("casambi:scene:2", "Dinner", DeviceKind.SCENE, setOf(Capability.ACTIVATE)),
                Device("casambi:scene:3", "Relax", DeviceKind.SCENE, setOf(Capability.ACTIVATE)),
            ),
        )
        graph.home.addDriver(lights)
        graph.home.addDriver(
            FakeDriver(
                "androidtv",
                listOf(Device("androidtv:main", "Living room TV", DeviceKind.TV, setOf(Capability.MEDIA_REMOTE), DeviceState(on = true, currentApp = "Netflix"))),
            ),
        )
        val today = LocalDate.of(2026, 11, 23)
        graph.showWeatherForPreview(
            WeatherReport(
                "Madrid", "°C", WeatherNow(12.0, 10.0, 2, 9.0),
                listOf(WeatherDay(today, 7.0, 14.0, 2, 30), WeatherDay(today.plusDays(1), 5.0, 11.0, 61, 80), WeatherDay(today.plusDays(2), 4.0, 12.0, 3, 20), WeatherDay(today.plusDays(3), 6.0, 15.0, 0, 0)),
            ),
        )
        idleVoice()
    }

    private fun idleVoice() = graph.voice.showForPreview(VoiceUiState(phase = VoicePhase.IDLE, micActive = true))

    private fun show() {
        compose.setContent { AppRoot(graph, onVoiceSettingChanged = {}) }
        compose.waitForIdle()
    }

    /** Moves past a setup step, whichever button it currently offers. */
    private fun advance() {
        compose.waitForIdle()
        val skip = compose.onAllNodesWithText("Skip for now")
        if (skip.fetchSemanticsNodes().isNotEmpty()) skip[0].performClick() else compose.onNodeWithText("Next").performClick()
    }

    private fun shot(name: String) {
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("../docs/ux/proposed/$name.png")
    }

    @Test
    fun home() {
        populate()
        show()
        shot("01-home")

        graph.timers.start(540, "pasta")
        compose.onNodeWithText("Movie Night").performClick()
        shot("02-home-scene-and-timer")

        compose.onNodeWithText("All lights off").performClick()
        shot("03-home-all-off-undo")
    }

    @Test
    fun themes() {
        populate()
        graph.timers.start(540, "pasta")
        show()
        compose.onNodeWithText("Movie Night").performClick()
        for (theme in listOf("midnight", "dusk", "paper")) {
            graph.settings.update { it.copy(theme = theme) }
            shot("23-theme-$theme")
        }
        graph.voice.showForPreview(VoiceUiState(phase = VoicePhase.LISTENING, micActive = true, level = 0.7f))
        shot("24-theme-paper-listening")
        idleVoice()
        compose.onNodeWithText("3 lights").performClick()
        shot("25-theme-paper-room-panel")
    }

    @Test
    fun paperProblemsAndSettings() {
        populate()
        graph.settings.update { it.copy(theme = "paper") }
        lights.status.value = DriverStatus.DISCONNECTED
        lights.devices.update { all -> all.map { if (it.kind == DeviceKind.LIGHT) it.copy(state = it.state.copy(online = false)) else it } }
        show()
        shot("26-theme-paper-no-signal")
        compose.onNodeWithText("Settings").performClick()
        compose.onAllNodesWithText("This tablet")[0].performClick()
        shot("27-settings-appearance")
    }

    @Test
    fun roomIconChooser() {
        populate()
        show()
        compose.onNodeWithText("3 lights").performClick()
        compose.onNodeWithContentDescription("Picture: Living room").performClick()
        shot("28-room-icon-chooser")
    }

    @Test
    fun roomPanel() {
        populate()
        show()
        compose.onNodeWithText("3 lights").performClick()
        shot("04-room-panel")
    }

    @Test
    fun remotePanel() {
        populate()
        show()
        compose.onNodeWithText("Remote").performClick()
        shot("05-tv-remote")
    }

    @Test
    fun assistantStates() {
        populate()
        show()
        graph.voice.showForPreview(VoiceUiState(phase = VoicePhase.LISTENING, micActive = true, level = 0.7f))
        shot("06-assistant-listening")
        graph.voice.showForPreview(VoiceUiState(phase = VoicePhase.THINKING, heard = "make the living room cosy", slow = true, micActive = true))
        shot("07-assistant-working")
        graph.act("casambi:unit:1", Command.SetPower(false))
        graph.voice.showForPreview(VoiceUiState(phase = VoicePhase.SPEAKING, heard = "turn off the kitchen", reply = "Kitchen off.", micActive = true))
        shot("08-assistant-answer")
        graph.voice.showForPreview(VoiceUiState(phase = VoicePhase.IDLE, notice = "Didn't catch that. Say it again.", micActive = true))
        shot("09-assistant-didnt-catch")
    }

    @Test
    fun lightsNotResponding() {
        populate()
        lights.status.value = DriverStatus.DISCONNECTED
        lights.devices.update { all -> all.map { if (it.kind == DeviceKind.LIGHT) it.copy(state = it.state.copy(online = false)) else it } }
        show()
        shot("10-home-lights-not-responding")
    }

    @Test
    fun idleClock() {
        populate()
        graph.timers.start(540, "pasta")
        compose.setContent { HomeTheme { AmbientScreen(graph, nightOverride = false) {} } }
        shot("11-idle-day")
    }

    @Test
    fun idleClockAtNight() {
        populate()
        compose.setContent { HomeTheme { AmbientScreen(graph, nightOverride = true) {} } }
        shot("12-idle-night")
    }

    @Test
    fun firstRun() {
        show()
        shot("13-setup-welcome")
        compose.onNodeWithText("Start").performClick()
        shot("14-setup-lights")
        advance()
        advance()
        shot("15-setup-voice")
        advance()
        advance()
        advance()
        shot("16-setup-ready")
        compose.onNodeWithText("Go to the dashboard").performClick()
        shot("17-home-nothing-set-up")
    }

    @Test
    fun settings() {
        populate()
        show()
        compose.onNodeWithText("Settings").performClick()
        shot("18-settings-status")
        compose.onAllNodesWithText("Voice")[0].performClick()
        shot("19-settings-voice")
        compose.onAllNodesWithText("Privacy")[0].performClick()
        shot("20-settings-privacy")
        compose.onAllNodesWithText("Advanced")[0].performClick()
        shot("21-settings-advanced")
    }

    @Test
    fun apps() {
        populate()
        show()
        compose.onNodeWithText("Apps").performClick()
        shot("22-apps")
    }
}
