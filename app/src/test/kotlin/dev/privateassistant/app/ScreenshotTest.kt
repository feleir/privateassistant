package dev.privateassistant.app

import android.Manifest
import android.os.Looper
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import java.time.Duration
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import dev.privateassistant.app.models.ModelCatalog
import org.robolectric.Shadows
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureRoboImage
import dev.privateassistant.app.ui.ScreenSaverContent
import dev.privateassistant.app.ui.weatherAsOf
import dev.privateassistant.app.ui.AppRoot
import dev.privateassistant.app.ui.HomeTheme
import dev.privateassistant.app.ui.LockGate
import dev.privateassistant.app.ui.LockState
import dev.privateassistant.app.voice.VoiceNotice
import dev.privateassistant.app.voice.VoicePhase
import dev.privateassistant.app.voice.VoiceUiState
import dev.privateassistant.core.Capability
import dev.privateassistant.core.Command
import dev.privateassistant.core.CommandException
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
import dev.privateassistant.core.ListBook
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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
        /** Devices whose commands fail at once, as a Bluetooth write that isn't acknowledged does. */
        val failing = mutableSetOf<String>()
        /** Devices that take a command without ever reporting the result. */
        val ignoring = mutableSetOf<String>()
        override suspend fun execute(deviceId: String, command: Command) {
            if (deviceId in failing) throw CommandException("The lights didn't respond.")
            if (deviceId in ignoring) return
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
        // The card hint and the assistant's example are for a household's first days; most shots show the settled screen.
        // These shots document the assistant bar itself; the full-screen feedback is VoiceFeedbackScreenshotTest.
        graph.settings.update { it.copy(onboardingDone = done, lookupChoiceMade = true, homeLayout = "classic", voiceEnabled = true, theme = "midnight", roomTaps = 1, firstUseAtMillis = 1L, voiceFeedback = "bar") }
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

    private fun show(night: Boolean = false, fontScale: Float = 1f) {
        compose.setContent {
            // The system font size, as Settings → Display → Font size sets it: every sp grows, dp do not.
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                AppRoot(graph, onVoiceSettingChanged = {}, nightOverride = night)
            }
        }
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
        compose.onNodeWithContentDescription("Open Living Room").performClick()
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
        group("Display")
        shot("27-settings-appearance")
    }

    /** Over Android's lock screen: the whole dashboard works; Apps and Settings carry a padlock and ask for the unlock. */
    @Test
    fun dashboardOverTheLockScreen() {
        populate()
        val locked = LockGate(read = { LockState(keyguardLocked = true, deviceSecure = true) }) { it(false) }
        compose.setContent { AppRoot(graph, onVoiceSettingChanged = {}, nightOverride = false, lockGate = locked) }
        shot("63-dashboard-over-lock-screen")
        // Settings stays shut: the unlock was cancelled.
        compose.onNodeWithText("Settings").performClick()
        compose.waitForIdle()
        assertTrue(compose.onAllNodesWithText("Tablet & privacy").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun setupWaitsForTheUnlock() {
        populate(done = false)
        val locked = LockGate(read = { LockState(keyguardLocked = true, deviceSecure = true) }) { it(false) }
        compose.setContent { AppRoot(graph, onVoiceSettingChanged = {}, nightOverride = false, lockGate = locked) }
        shot("64-setup-unlock-first")
    }

    @Test
    fun settingsScreenSaverRow() {
        populate()
        show()
        compose.onNodeWithText("Settings").performClick()
        group("Display")
        compose.onNodeWithText("Screen saver").performClick()
        compose.onNodeWithText("Open screen saver settings").assertIsDisplayed()
        shot("65-settings-screen-saver")
    }

    @Test
    fun roomIconChooser() {
        populate()
        show()
        compose.onNodeWithContentDescription("Open Living Room").performClick()
        compose.onNodeWithContentDescription("Picture: Living room").performClick()
        shot("28-room-icon-chooser")
    }

    @Test
    fun roomPanel() {
        populate()
        show()
        compose.onNodeWithContentDescription("Open Living Room").performClick()
        shot("04-room-panel")
    }

    @Test
    fun remotePanel() {
        populate()
        show()
        compose.onNodeWithText("More").performClick()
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
        graph.sendToLights("casambi:unit:1", Command.SetPower(false), setOf("casambi:unit:1"), "Kitchen Island")
        graph.voice.showForPreview(VoiceUiState(phase = VoicePhase.SPEAKING, heard = "turn off the kitchen", reply = "Kitchen off.", micActive = true))
        shot("08-assistant-answer")
        graph.voice.showForPreview(VoiceUiState(phase = VoicePhase.IDLE, notice = VoiceNotice("Didn't catch that. Say it again.", VoiceNotice.Kind.MISHEAR), micActive = true))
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
        alarmSoon()
        compose.setContent { HomeTheme { ScreenSaverContent(graph, nightOverride = false) } }
        shot("11-idle-day")
    }

    @Test
    fun idleClockAtNight() {
        populate()
        compose.setContent { HomeTheme { ScreenSaverContent(graph, nightOverride = true) } }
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
        shot("15-setup-lookups")
        noScrollCue("The lookup step")
        advance()
        shot("15-setup-weather-units")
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
        // The silent light that Home no longer mentions is reported here, on its tile, not as an action card.
        compose.onNodeWithText("No signal from Wardrobe. Check the wall switch.").assertExists()
        group("Voice")
        shot("19-settings-voice")
        group("Tablet & privacy")
        compose.onNodeWithText("Privacy").performClick()
        shot("20-settings-privacy")
        group("Tablet & privacy")
        compose.onNodeWithText("Advanced").performClick()
        shot("21-settings-advanced")
    }

    /** A group in Settings' list. Its name is also the page's title and the way back from its pages, so the list's comes first. */
    private fun group(name: String) {
        compose.onAllNodesWithText(name)[0].performClick()
        compose.waitForIdle()
    }

    private fun dndAllowed(allowed: Boolean) {
        val nm = ApplicationProvider.getApplicationContext<App>().getSystemService(android.app.NotificationManager::class.java)
        Shadows.shadowOf(nm).setNotificationPolicyAccessGranted(allowed)
    }

    private fun openSettings() {
        compose.onNodeWithText("Settings").performClick()
        compose.waitForIdle()
    }

    private fun noScrollCue(what: String) = assertTrue("$what fits without scrolling", compose.onAllNodesWithText("More below").fetchSemanticsNodes().isEmpty())

    /** Settings in five groups (85-settings-*): Overview with nothing to do, then each group's page and a few of their pages. */
    @Test
    fun settingsGroups() {
        populate()
        allOnline()
        dndAllowed(true)
        show()
        openSettings()
        compose.onNodeWithText("Everything is working").assertIsDisplayed()
        // No action cards, and no per-row "Open ›" or "Working" labels: each tile's value is its state.
        assertTrue(compose.onAllNodesWithText("›", substring = true).fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodesWithText("Working").fetchSemanticsNodes().isEmpty())
        noScrollCue("Overview")
        shot("85-settings-overview")
        for ((name, file) in listOf("Your home" to "home", "Voice" to "voice", "Display" to "display", "Tablet & privacy" to "tablet")) {
            group(name)
            noScrollCue(name)
            shot("85-settings-$file")
        }
        // A row opens its page, with the way back above its title; Back goes there too.
        group("Your home")
        compose.onNodeWithText("Lights").performClick()
        shot("85-settings-lights")
        group("Your home")
        compose.onNodeWithText("This tablet's room").performClick()
        shot("85-settings-tablet-room")
        group("Voice")
        compose.onNodeWithText("Wake phrase").performClick()
        noScrollCue("Wake phrase")
        shot("85-settings-wake-phrase")
        group("Display")
        compose.onNodeWithText("Voice feedback").performClick()
        shot("85-settings-voice-feedback")
        group("Your home")
        compose.onNodeWithText("Units and clock").performClick()
        shot("85-settings-units")
        group("Tablet & privacy")
        compose.onNodeWithText("Downloads").performClick()
        shot("85-settings-downloads")
        // Above a page's title, its group's name is the way back: the list's entry, then that link.
        compose.onAllNodesWithText("Tablet & privacy")[1].performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Downloads").assertIsDisplayed()
        compose.onNodeWithText("Advanced").assertIsDisplayed()
    }

    /** A real fault (the microphone taken away) and a permission request: both first, each with its one action. */
    @Test
    fun settingsOverviewWhenSomethingNeedsYou() {
        populate()
        allOnline()
        dndAllowed(false)
        Shadows.shadowOf(ApplicationProvider.getApplicationContext<App>()).denyPermissions(Manifest.permission.RECORD_AUDIO)
        show()
        openSettings()
        compose.onNodeWithText("2 things need you").assertIsDisplayed()
        compose.onNodeWithText("This app is not allowed to use the microphone.").assertIsDisplayed()
        compose.onNodeWithText("Allow Do Not Disturb access").assertIsDisplayed()
        compose.onNodeWithText("Allow").assertIsDisplayed()
        shot("85-settings-overview-needs-you")
        // The fault's button opens its page.
        compose.onNodeWithText("Fix").performClick()
        compose.onNodeWithText("Allow the microphone").assertExists()
    }

    /** Lights that don't answer: on their tile in neutral words, never an action card. */
    @Test
    fun settingsOverviewWithSilentLights() {
        populate()
        dndAllowed(true)
        show()
        openSettings()
        compose.onNodeWithText("Everything is working").assertIsDisplayed()
        compose.onNodeWithText("7 of 8 answering").assertIsDisplayed()
        compose.onNodeWithText("No signal from Wardrobe. Check the wall switch.").assertIsDisplayed()
        assertTrue(compose.onAllNodesWithText("Fix").fetchSemanticsNodes().isEmpty())
        shot("85-settings-overview-silent-lights")
        // Your home says it the same way, under Lights.
        group("Your home")
        compose.onNodeWithText("No signal from Wardrobe. Check the wall switch.").assertIsDisplayed()
    }

    @Test
    fun settingsInPaper() {
        populate()
        allOnline()
        dndAllowed(true)
        graph.settings.update { it.copy(theme = "paper") }
        show()
        openSettings()
        shot("85-settings-overview-paper")
        group("Your home")
        shot("85-settings-home-paper")
    }

    /** Every light reachable, so the shot shows the state under test and not the Wardrobe fault. */
    private fun allOnline() = lights.devices.update { all -> all.map { it.copy(state = it.state.copy(online = true)) } }

    private fun setLights(on: Set<Int>) = lights.devices.update { all ->
        all.map { d -> if (d.kind != DeviceKind.LIGHT) d else d.copy(state = d.state.copy(on = d.id.substringAfterLast(':').toInt() in on)) }
    }

    private fun tvOn(on: Boolean) {
        val tv = graph.home.driver("androidtv") as FakeDriver
        tv.devices.update { all -> all.map { it.copy(state = it.state.copy(on = on)) } }
    }

    private fun alarmSoon() {
        val agenda = graph.timeAndLists.agenda
        agenda.alarms.value.forEach { agenda.cancelAlarm(it.id) }
        agenda.addAlarm(agenda.now().plusHours(5).withSecond(0).withNano(0))
    }

    @Test
    fun ownRoomsAndTheRoomEditor() {
        populate()
        allOnline()
        // The owner's own room from two Casambi rooms' lights, and the Hallway left off Home.
        graph.settings.update {
            it.copy(home = it.home.copy(rooms = mapOf("casambi:unit:3" to "Reading Corner", "casambi:unit:6" to "Reading Corner"), hiddenOnHome = setOf("casambi:unit:8")))
        }
        show()
        shot("46-home-own-rooms")
        assertTrue(compose.onAllNodesWithText("Hall").fetchSemanticsNodes().isEmpty())

        compose.onNodeWithContentDescription("Open Reading Corner").performClick()
        compose.onNodeWithText("Edit rooms").performClick()
        compose.onNodeWithText("Reading Corner").performClick()
        shot("47-room-editor-midnight")
        graph.settings.update { it.copy(theme = "paper") }
        shot("47-room-editor-paper")
        graph.settings.update { it.copy(theme = "midnight") }

        // Ticking a light moves it here; the Casambi room it left keeps the rest.
        compose.onNodeWithText("Wardrobe").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals("Reading Corner", graph.settings.value.home.rooms["casambi:unit:7"])

        compose.onNodeWithText("Add room").performScrollTo().performClick()
        shot("48-room-editor-add")
        compose.onNodeWithText("Hidden from Home").performScrollTo().performClick()
        shot("49-room-editor-hidden")
    }

    @Test
    fun homeNothingOn() {
        populate()
        allOnline()
        setLights(emptySet())
        tvOn(false)
        show()
        shot("30-home-nothing-on")
        // Nothing is on, so there is nothing to switch off; the TV strip is replaced by one TV button.
        assertTrue(compose.onAllNodesWithText("All lights off").fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodesWithText("Play/pause").fetchSemanticsNodes().isEmpty())
        compose.onNodeWithText("TV").assertExists()
    }

    @Test
    fun homeLightsOn() {
        populate()
        allOnline()
        setLights(setOf(1, 2, 3, 4))
        tvOn(false)
        show()
        shot("31-home-lights-on")
        compose.onNodeWithText("On 80%").assertExists()
        compose.onNodeWithText("2 of 3 on").assertExists()
        compose.onAllNodesWithText("Off")[0].assertExists()
    }

    @Test
    fun homeTvPlaying() {
        populate()
        allOnline()
        show()
        shot("32-home-tv-playing")
        compose.onNodeWithText("Living room TV · Netflix").assertExists()
    }

    @Test
    fun homeTimerRunning() {
        populate()
        allOnline()
        tvOn(false)
        graph.timers.start(540, "pasta")
        alarmSoon()
        graph.timeAndLists.lists.clear(ListBook.SHOPPING)
        graph.timeAndLists.lists.add(ListBook.SHOPPING, listOf("milk", "eggs", "bread"))
        show()
        shot("33-home-timer-running")
        compose.onNodeWithText("Shopping · 3 items").assertExists()
    }

    @Test
    fun homeFaultOneLight() {
        populate()
        show()
        shot("34-home-fault-one-light")
        // One light not reporting (Wardrobe) is for Settings, not Home: no fault line, and the card
        // describes the lights that answer.
        compose.onNodeWithText("No signal from Wardrobe. Check the wall switch.").assertDoesNotExist()
        compose.onNodeWithText("Off · No signal").assertDoesNotExist()
    }

    @Test
    fun homeLightsUnreachable() {
        populate()
        lights.status.value = DriverStatus.DISCONNECTED
        lights.devices.update { all -> all.map { if (it.kind == DeviceKind.LIGHT) it.copy(state = it.state.copy(online = false)) else it } }
        show()
        shot("35-home-lights-unreachable")
        assertEquals(4, compose.onAllNodesWithText("Unavailable").fetchSemanticsNodes().size)
        assertTrue(compose.onAllNodesWithText("Not connected").fetchSemanticsNodes().isEmpty())
        compose.onNodeWithText("Fix").assertExists()
    }

    private fun card(room: String) = compose.onNode(hasText(room) and isToggleable())

    /** Lets the app's own timers run: a light's time to confirm a command is on the main looper, not the Compose clock. */
    private fun waitFor(millis: Long) {
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis))
        compose.waitForIdle()
    }

    @Test
    fun lightsThatDidntRespond() {
        populate()
        allOnline()
        // The Bedroom lights take the command but never report it; the Hallway's and Kitchen Island's
        // commands fail outright. The TV strip stays, so the cards are at their shortest.
        lights.ignoring += setOf("casambi:unit:6", "casambi:unit:7")
        lights.failing += setOf("casambi:unit:8", "casambi:unit:1")
        show()
        card("Bedroom").performClick()
        card("Hall").performClick()
        card("Kitchen").performClick()
        shot("50-home-turning-on-and-didnt-respond")
        // A lit room that didn't switch off still says how it is, and keeps its brightness controls.
        card("Kitchen").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Didn't respond. Still 1 of 2 on"))
        compose.onNodeWithContentDescription("Dim Kitchen").assertExists()

        // Bedroom shows what was asked at once and says it is on its way.
        card("Bedroom").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Turning on…"))
        card("Bedroom").assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On))
        // Hall's command failed: back to what the light reports, said on its card and announced politely.
        card("Hall").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Didn't respond. Still off"))
        card("Hall").assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        card("Hall").assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.Off))
        compose.onNodeWithText("Hall didn't respond").assertDoesNotExist()

        // Bedroom never confirmed: after the timeout it reverts and says so too.
        waitFor(LightRequests.CONFIRM_MILLIS + 100)
        card("Bedroom").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Didn't respond. Still off"))
        card("Bedroom").assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.Off))

        // Retry sends the same command again; this time it works and the message goes.
        lights.failing.clear()
        compose.onNodeWithContentDescription("Retry Hall").performClick()
        compose.waitForIdle()
        card("Hall").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "On 80%"))
        card("Hall").assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
        compose.onNodeWithContentDescription("Retry Hall").assertDoesNotExist()

        // Silent on its own, the Bedroom message clears after a while without anyone touching it.
        waitFor(LightRequests.FAILURE_SHOWN_MILLIS)
        card("Bedroom").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Off"))
    }

    @Test
    fun lightThatDidntRespondWhileAwayFromHome() {
        populate()
        allOnline()
        tvOn(false)
        // "All lights off", then straight to Settings before the Floor Lamp has said anything.
        lights.ignoring += "casambi:unit:3"
        show()
        compose.onNodeWithText("All lights off").performClick()
        compose.onNodeWithText("Settings").performClick()
        waitFor(LightRequests.CONFIRM_MILLIS + 100)
        // No card in view, so a message at the bottom names the light and offers Retry.
        compose.onNodeWithText("Floor Lamp didn't respond").assertExists()
        shot("51-snackbar-light-didnt-respond")
        lights.ignoring.clear()
        compose.onNodeWithText("Retry").performClick()
        compose.waitForIdle()
        assertEquals(false, graph.home.device("casambi:unit:3")!!.state.on)
    }

    @Test
    fun homeAtNight() {
        populate()
        allOnline()
        show(night = true)
        shot("36-home-night")
    }

    @Test
    fun forecast() {
        populate()
        allOnline()
        show()
        compose.onNodeWithContentDescription("12° Partly cloudy · Rain 30% · 7–14°").performClick()
        shot("37-forecast")
    }

    @Test
    fun weatherUnavailable() {
        // Wi-Fi not back yet after a restart and no forecast kept: a quiet line, never a warning.
        populate()
        allOnline()
        graph.settings.update { it.copy(home = it.home.copy(locationName = "Madrid", latitude = 40.4168, longitude = -3.7038)) }
        graph.showWeatherForPreview(null, failed = true)
        show()
        compose.onNodeWithText("Weather unavailable").assertIsDisplayed()
        assertTrue(compose.onAllNodesWithText("Can't reach the weather service", substring = true).fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodesWithContentDescription("Problem").fetchSemanticsNodes().isEmpty())
        shot("37-home-weather-unavailable")

        compose.onNodeWithText("Settings").performClick()
        compose.onNodeWithText("Can't reach the weather service. Check the internet connection.").assertExists()
        shot("37-settings-weather-unreachable")
    }

    @Test
    fun weatherUnavailableOnTheScreenSaver() {
        populate()
        graph.settings.update { it.copy(home = it.home.copy(locationName = "Madrid", latitude = 40.4168, longitude = -3.7038)) }
        graph.showWeatherForPreview(null, failed = true)
        compose.setContent { HomeTheme { ScreenSaverContent(graph, nightOverride = false) } }
        compose.onNodeWithText("Weather unavailable").assertExists()
        assertTrue(compose.onAllNodesWithContentDescription("Problem", substring = true).fetchSemanticsNodes().isEmpty())
        shot("37-idle-weather-unavailable")
    }

    /** A forecast kept from five hours ago, the service unreachable since (the location is set; previews never fetch). */
    private fun oldForecast(): String {
        populate()
        allOnline()
        graph.settings.update { it.copy(home = it.home.copy(locationName = "Madrid", latitude = 40.4168, longitude = -3.7038)) }
        val fetched = AppClock.millis() - 5 * 3_600_000L
        graph.showWeatherForPreview(graph.weather.value, fetchedAtMillis = fetched, failed = true)
        return weatherAsOf(fetched, AppClock.millis())!!
    }

    @Test
    fun anOldForecastSaysWhenItIsFrom() {
        val asOf = oldForecast()
        show()
        // Shown, and said to be old, in words TalkBack reads too. No warning anywhere on Home.
        compose.onNodeWithContentDescription("12° Partly cloudy · Rain 30% · 7–14°, $asOf").assertExists()
        assertTrue(compose.onAllNodesWithContentDescription("Problem").fetchSemanticsNodes().isEmpty())
        shot("37-home-weather-as-of")
        compose.onNodeWithText("Settings").performClick()
        compose.onNodeWithText("Last forecast at", substring = true).assertExists()
        shot("37-settings-weather-last-forecast")
    }

    @Test
    fun anOldForecastInThePanel() {
        val asOf = oldForecast()
        show()
        compose.onNodeWithContentDescription("12° Partly cloudy · Rain 30% · 7–14°", substring = true).performClick()
        compose.onNodeWithText(asOf, substring = true, ignoreCase = true).assertExists()
        shot("37-forecast-as-of")
    }

    @Test
    fun firstWeek() {
        populate()
        allOnline()
        // A new household: the card says what a tap does, and the bar gives an example request.
        graph.settings.update { it.copy(roomTaps = 0, firstUseAtMillis = System.currentTimeMillis()) }
        show()
        shot("38-home-first-week")
        assertEquals(2, compose.onAllNodesWithText("Tap the card to turn off", substring = true).fetchSemanticsNodes().size)
        // One tap on a card and the hint is gone.
        compose.onNodeWithText("Hall").performClick()
        compose.waitForIdle()
        assertTrue(compose.onAllNodesWithText("Tap the card", substring = true).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun idleWithThingsOn() {
        populate()
        alarmSoon()
        compose.setContent { HomeTheme { ScreenSaverContent(graph, nightOverride = false) } }
        compose.onNodeWithText("On: Kitchen, Living Room, TV").assertExists()
        shot("39-idle-on-line")
    }

    /** Fails unless [node] is drawn whole: not cut by the card, panel or screen it sits in. */
    private fun assertWhole(node: SemanticsNodeInteraction, what: String) {
        val n = node.assertIsDisplayed().fetchSemanticsNode()
        val shown = n.boundsInRoot
        assertTrue("$what is cut off: ${n.size} drawn as $shown", shown.width >= n.size.width - 1 && shown.height >= n.size.height - 1)
    }

    /** At least 56 dp each way, the house minimum on Home, whatever the font size. */
    private fun assertTouchTarget(node: SemanticsNodeInteraction, what: String) {
        val n = node.fetchSemanticsNode()
        val min = with(n.layoutInfo.density) { 56.dp.toPx() } - 1
        assertTrue("$what is ${n.size}, below 56 dp", n.size.width >= min && n.size.height >= min)
    }

    @Test
    fun largeText13() = largeText(1.3f)

    @Test
    fun largeText20() = largeText(2.0f)

    /**
     * Larger text (WCAG 1.4.4): Home, a room, Settings and an answer at the font sizes a household picks.
     * Nothing a hand needs is cut off: what does not fit reflows, and a grid that grows scrolls with its cue.
     */
    private fun largeText(scale: Float) {
        run {
            populate()
            allOnline()
            show(fontScale = scale)
            val tag = "52-text-${(scale * 10).toInt()}"
            shot("$tag-home")
            // Every lit card keeps − and + whole and touchable; every card keeps its name and its "›".
            for (room in listOf("Kitchen", "Living Room")) {
                for (button in listOf("Dim $room", "Brighten $room")) {
                    compose.onNodeWithContentDescription(button).performScrollTo()
                    assertWhole(compose.onNodeWithContentDescription(button), button)
                    assertTouchTarget(compose.onNodeWithContentDescription(button), button)
                }
            }
            for (room in listOf("Kitchen", "Living Room", "Bedroom", "Hall")) {
                compose.onNodeWithContentDescription("Open $room").performScrollTo()
                assertWhole(compose.onNodeWithContentDescription("Open $room"), "Open $room")
                assertTouchTarget(compose.onNodeWithContentDescription("Open $room"), "Open $room")
                assertWhole(compose.onNodeWithText(room).performScrollTo(), "The name $room")
            }

            setLights(emptySet())
            tvOn(false)
            compose.waitForIdle()
            shot("$tag-home-nothing-on")
            for (room in listOf("Kitchen", "Living Room", "Bedroom", "Hall")) {
                compose.onNodeWithText(room).performScrollTo()
                assertWhole(compose.onNodeWithText(room), "The name $room")
            }

            setLights(setOf(1, 3, 4))
            compose.onNodeWithContentDescription("Open Living Room").performClick()
            shot("$tag-room-panel")
            assertWhole(compose.onNodeWithText("Done"), "Done")
            compose.onNodeWithText("Done").performClick()

            graph.voice.showForPreview(VoiceUiState(phase = VoicePhase.SPEAKING, heard = "is the hall light on", reply = "The hall light is off. The kitchen island is on at 80%.", micActive = true))
            compose.waitForIdle()
            shot("$tag-assistant-answer")
            assertWhole(compose.onNodeWithText("Stop"), "Stop")
            idleVoice()

            compose.onNodeWithText("Settings").performClick()
            shot("$tag-settings-status")
            compose.onAllNodesWithText("Voice")[0].performClick()
            shot("$tag-settings-voice")
            compose.onNodeWithText("Home").performClick()
            compose.waitForIdle()
        }
    }

    /**
     * Six rooms: two across, as wide as with four, so names, state and − bar + are never squeezed. The
     * third row peeks out under "More below" and the grid scrolls to it.
     */
    @Test
    fun sixRooms() {
        populate()
        allOnline()
        tvOn(false)
        lights.devices.update { all ->
            all + listOf(
                Device("casambi:unit:9", "Dining Lamp", DeviceKind.LIGHT, setOf(Capability.ON_OFF, Capability.DIM), DeviceState(online = true, on = true, level = 0.6f), room = "Dining Room"),
                Device("casambi:unit:10", "Desk Lamp", DeviceKind.LIGHT, setOf(Capability.ON_OFF, Capability.DIM), DeviceState(online = true, on = false, level = 0.6f), room = "Office"),
            )
        }
        show()
        shot("53-home-six-rooms")
        compose.onNodeWithText("More below").assertExists()
        for (room in listOf("Kitchen", "Living Room", "Bedroom", "Hall", "Dining Room", "Office")) {
            compose.onNodeWithContentDescription("Open $room").performScrollTo()
            assertWhole(compose.onNodeWithContentDescription("Open $room"), "Open $room")
            assertWhole(compose.onNodeWithText(room).performScrollTo(), "The name $room")
        }
        for (room in listOf("Kitchen", "Living Room", "Dining Room")) {
            compose.onNodeWithContentDescription("Dim $room").performScrollTo()
            assertWhole(compose.onNodeWithContentDescription("Dim $room"), "Dim $room")
            assertWhole(compose.onNodeWithContentDescription("Brighten $room"), "Brighten $room")
        }
        compose.onNodeWithText("More below").assertDoesNotExist()
        shot("53-home-six-rooms-scrolled")
    }

    @Test
    fun sixRoomsWithLargerText() {
        populate()
        allOnline()
        tvOn(false)
        lights.devices.update { all ->
            all + listOf(
                Device("casambi:unit:9", "Dining Lamp", DeviceKind.LIGHT, setOf(Capability.ON_OFF, Capability.DIM), DeviceState(online = true, on = true, level = 0.6f), room = "Dining Room"),
                Device("casambi:unit:10", "Desk Lamp", DeviceKind.LIGHT, setOf(Capability.ON_OFF, Capability.DIM), DeviceState(online = true, on = false, level = 0.6f), room = "Office"),
            )
        }
        show(fontScale = 1.3f)
        shot("53-home-six-rooms-text-13")
        // With more rooms than fit, the grid scrolls (with its cue); each card the user scrolls to is whole.
        for (room in listOf("Kitchen", "Living Room", "Bedroom", "Hall", "Dining Room", "Office")) {
            compose.onNodeWithContentDescription("Open $room").performScrollTo()
            assertWhole(compose.onNodeWithContentDescription("Open $room"), "Open $room")
        }
        for (room in listOf("Kitchen", "Living Room", "Dining Room")) {
            compose.onNodeWithContentDescription("Dim $room").performScrollTo()
            assertWhole(compose.onNodeWithContentDescription("Dim $room"), "Dim $room")
            assertWhole(compose.onNodeWithContentDescription("Brighten $room"), "Brighten $room")
        }
    }

    // The Apps screen has its own test with installed apps: AppsScreenshotTest.
}
