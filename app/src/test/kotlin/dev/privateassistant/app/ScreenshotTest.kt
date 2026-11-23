package dev.privateassistant.app

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureRoboImage
import dev.privateassistant.app.ui.AppRoot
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
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.LocalDate

/**
 * Renders the real Compose screens to PNG without a device, at the tablet's
 * landscape size. Run with `./gradlew :app:testDebugUnitTest`; images land in
 * `docs/ux/current`.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w1280dp-h800dp-land-hdpi")
class ScreenshotTest {
    @get:Rule
    val compose = createComposeRule()

    private val graph get() = ApplicationProvider.getApplicationContext<App>().graph

    private class FakeDriver(override val id: String, list: List<Device>) : DeviceDriver {
        override val devices = MutableStateFlow(list)
        override val status = MutableStateFlow(DriverStatus.CONNECTED)
        override suspend fun execute(deviceId: String, command: Command) {}
    }

    private fun populate() {
        val full = setOf(Capability.ON_OFF, Capability.DIM, Capability.COLOR_TEMP, Capability.COLOR)
        val dim = setOf(Capability.ON_OFF, Capability.DIM)
        fun light(n: Int, name: String, room: String, on: Boolean, level: Float = 0.8f, online: Boolean = true) =
            Device("casambi:unit:$n", name, DeviceKind.LIGHT, if (n % 2 == 0) dim else full, DeviceState(online = online, on = on, level = level), room = room)
        graph.home.addDriver(
            FakeDriver(
                "casambi",
                listOf(
                    light(1, "Kitchen Island", "Kitchen", true, 0.8f),
                    light(2, "Kitchen Ceiling", "Kitchen", false),
                    light(3, "Floor Lamp", "Living Room", true, 0.35f),
                    light(4, "Sofa Spots", "Living Room", true, 0.6f),
                    light(5, "Dining Pendant", "Living Room", false),
                    light(6, "Bedside Lamp", "Bedroom", false),
                    light(7, "Wardrobe", "Bedroom", false, online = false),
                    Device("casambi:group:1", "Downstairs", DeviceKind.LIGHT_GROUP, full, DeviceState(on = true, level = 0.6f)),
                    Device("casambi:scene:1", "Movie Night", DeviceKind.SCENE, setOf(Capability.ACTIVATE)),
                    Device("casambi:scene:2", "Dinner", DeviceKind.SCENE, setOf(Capability.ACTIVATE)),
                    Device("casambi:scene:3", "Relax", DeviceKind.SCENE, setOf(Capability.ACTIVATE)),
                ),
            ),
        )
        graph.home.addDriver(
            FakeDriver(
                "androidtv",
                listOf(Device("androidtv:main", "Living room TV", DeviceKind.TV, setOf(Capability.MEDIA_REMOTE), DeviceState(on = true, currentApp = "Netflix"))),
            ),
        )
        val today = LocalDate.of(2026, 11, 23)
        graph.showWeatherForPreview(
            WeatherReport("Madrid", "°C", WeatherNow(12.0, 10.0, 2, 9.0), listOf(WeatherDay(today, 7.0, 14.0, 2, 30), WeatherDay(today.plusDays(1), 5.0, 11.0, 61, 80))),
        )
        graph.timers.start(540, "pasta")
    }

    private fun shot(name: String) = compose.onRoot().captureRoboImage("../docs/ux/current/$name.png")

    @Test
    fun firstRun() {
        compose.setContent { AppRoot(graph, onRequestPermissions = {}, onVoiceSettingChanged = {}) }
        compose.waitForIdle()
        shot("01-first-run")
    }

    @Test
    fun dashboard() {
        populate()
        compose.setContent { AppRoot(graph, onRequestPermissions = {}, onVoiceSettingChanged = {}) }
        compose.waitForIdle()
        shot("02-dashboard")
        graph.voice.submitText("turn off the kitchen")
        compose.waitForIdle()
        shot("03-dashboard-after-command")
    }

    @Test
    fun settings() {
        populate()
        compose.setContent { AppRoot(graph, onRequestPermissions = {}, onVoiceSettingChanged = {}) }
        compose.onNodeWithText("Settings").performClick()
        compose.waitForIdle()
        shot("04-settings-top")
        compose.onNodeWithText("Models").performScrollTo()
        compose.waitForIdle()
        shot("05-settings-models")
        compose.onNodeWithText("Check the assistant").performScrollTo()
        compose.waitForIdle()
        shot("06-settings-bottom")
    }

    @Test
    fun apps() {
        compose.setContent { AppRoot(graph, onRequestPermissions = {}, onVoiceSettingChanged = {}) }
        compose.onNodeWithText("Apps").performClick()
        compose.waitForIdle()
        shot("07-apps")
    }
}
