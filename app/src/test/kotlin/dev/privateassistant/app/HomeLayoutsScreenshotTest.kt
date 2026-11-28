package dev.privateassistant.app

import android.Manifest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureRoboImage
import dev.privateassistant.app.models.ModelCatalog
import dev.privateassistant.app.ui.AppRoot
import dev.privateassistant.app.ui.HomeLayout
import dev.privateassistant.app.voice.VoicePhase
import dev.privateassistant.app.voice.VoiceUiState
import dev.privateassistant.core.Capability
import dev.privateassistant.core.Command
import dev.privateassistant.core.Device
import dev.privateassistant.core.DeviceDriver
import dev.privateassistant.core.DeviceKind
import dev.privateassistant.core.DeviceState
import dev.privateassistant.core.DriverStatus
import dev.privateassistant.core.ListBook
import dev.privateassistant.core.Playback
import dev.privateassistant.core.TvKey
import dev.privateassistant.core.WeatherDay
import dev.privateassistant.core.WeatherNow
import dev.privateassistant.core.WeatherReport
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.LocalDate

/**
 * The two alternative Home layouts (Settings → Display → Home layout) in the same states as the
 * Classic shots 30–36, 40 and 53. Images land in `docs/ux/proposed` as 80-home-clockfirst-*.png and
 * 81-home-bands-*.png.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w1280dp-h800dp-land-hdpi")
class HomeLayoutsScreenshotTest {
    @get:Rule
    val compose = createComposeRule()

    /** A string resource's English text (docs/I18N-PLAN.md, step 0.3), as the screen shows it. */
    private fun str(id: Int, vararg args: Any): String = ApplicationProvider.getApplicationContext<android.content.Context>().getString(id, *args)

    private val graph get() = ApplicationProvider.getApplicationContext<App>().graph

    /** Behaves like real lights for power and brightness, so a shot shows the result of a tap. */
    private class FakeDriver(override val id: String, list: List<Device>) : DeviceDriver {
        override val devices = MutableStateFlow(list)
        override val status = MutableStateFlow(DriverStatus.CONNECTED)
        val sent = ArrayList<Command>()
        override suspend fun execute(deviceId: String, command: Command) {
            sent += command
            devices.update { all ->
                all.map { d ->
                    if (d.id != deviceId) d else when (command) {
                        is Command.SetPower -> d.copy(state = d.state.copy(on = command.on))
                        else -> d
                    }
                }
            }
        }
    }

    private lateinit var lights: FakeDriver
    private lateinit var tv: FakeDriver

    private fun populate(layout: HomeLayout, theme: String = "midnight") {
        Shadows.shadowOf(ApplicationProvider.getApplicationContext<App>()).grantPermissions(
            Manifest.permission.RECORD_AUDIO, Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.POST_NOTIFICATIONS,
        )
        for (spec in listOf(ModelCatalog.WAKE, ModelCatalog.VAD, ModelCatalog.STT)) graph.models.showReadyForPreview(spec)
        graph.settings.update {
            it.copy(onboardingDone = true, lookupChoiceMade = true, voiceEnabled = true, theme = theme, roomTaps = 1, firstUseAtMillis = 1L, voiceFeedback = "bar", homeLayout = layout.key)
        }
        val full = setOf(Capability.ON_OFF, Capability.DIM, Capability.COLOR_TEMP, Capability.COLOR)
        val white = setOf(Capability.ON_OFF, Capability.DIM, Capability.COLOR_TEMP)
        val dim = setOf(Capability.ON_OFF, Capability.DIM)
        fun light(n: Int, name: String, room: String, caps: Set<Capability>, on: Boolean, level: Float = 0.8f) =
            Device("casambi:unit:$n", name, DeviceKind.LIGHT, caps, DeviceState(online = true, on = on, level = level), room = room, colorTempRangeK = 2200..6000)
        lights = FakeDriver(
            "casambi",
            listOf(
                light(1, "Kitchen Island", "Kitchen", full, true, 0.8f),
                light(2, "Kitchen Ceiling", "Kitchen", white, false),
                light(3, "Floor Lamp", "Living Room", full, true, 0.35f),
                light(4, "Sofa Spots", "Living Room", white, true, 0.6f),
                light(5, "Dining Pendant", "Living Room", dim, false),
                light(6, "Bedside Lamp", "Bedroom", full, false),
                light(7, "Wardrobe", "Bedroom", dim, false),
                light(8, "Hallway", "Hall", dim, false),
                Device("casambi:scene:1", "Movie Night", DeviceKind.SCENE, setOf(Capability.ACTIVATE)),
                Device("casambi:scene:2", "Dinner", DeviceKind.SCENE, setOf(Capability.ACTIVATE)),
                Device("casambi:scene:3", "Relax", DeviceKind.SCENE, setOf(Capability.ACTIVATE)),
            ),
        )
        graph.home.addDriver(lights)
        tv = FakeDriver(
            "androidtv",
            listOf(Device("androidtv:main", "Living room TV", DeviceKind.TV, setOf(Capability.MEDIA_REMOTE), DeviceState(on = false, currentApp = "Netflix"))),
        )
        graph.home.addDriver(tv)
        val today = LocalDate.of(2026, 11, 23)
        graph.showWeatherForPreview(
            WeatherReport(
                "Madrid", "°C", WeatherNow(12.0, 10.0, 2, 9.0),
                listOf(WeatherDay(today, 7.0, 14.0, 2, 30), WeatherDay(today.plusDays(1), 5.0, 11.0, 61, 80), WeatherDay(today.plusDays(2), 4.0, 12.0, 3, 20), WeatherDay(today.plusDays(3), 6.0, 15.0, 0, 0)),
            ),
        )
        graph.timeAndLists.lists.clear(ListBook.SHOPPING)
        val agenda = graph.timeAndLists.agenda
        agenda.alarms.value.forEach { agenda.cancelAlarm(it.id) }
        graph.voice.showForPreview(VoiceUiState(phase = VoicePhase.IDLE, micActive = true))
    }

    private fun show(night: Boolean = false) {
        compose.setContent { AppRoot(graph, onVoiceSettingChanged = {}, nightOverride = night) }
        compose.waitForIdle()
    }

    private fun shot(layout: HomeLayout, state: String) {
        compose.waitForIdle()
        val prefix = when (layout) {
            HomeLayout.CLOCK_FIRST -> "80-home-clockfirst"
            HomeLayout.BANDS -> "81-home-bands"
            else -> "82-home-classic"
        }
        compose.onRoot().captureRoboImage("../docs/ux/proposed/$prefix-$state.png")
    }

    private fun setLights(on: Set<Int>) = lights.devices.update { all ->
        all.map { d -> if (d.kind != DeviceKind.LIGHT) d else d.copy(state = d.state.copy(on = d.id.substringAfterLast(':').toInt() in on)) }
    }

    private fun tvOn(on: Boolean) = tv.devices.update { all -> all.map { it.copy(state = it.state.copy(on = on)) } }

    private fun alarmSoon() {
        val agenda = graph.timeAndLists.agenda
        agenda.addAlarm(agenda.now().plusHours(5).withSecond(0).withNano(0))
    }

    private fun shopping(vararg items: String) = graph.timeAndLists.lists.add(ListBook.SHOPPING, items.toList())

    private fun addSixRooms() = lights.devices.update { all ->
        all + listOf(
            Device("casambi:unit:9", "Dining Lamp", DeviceKind.LIGHT, setOf(Capability.ON_OFF, Capability.DIM), DeviceState(online = true, on = true, level = 0.6f), room = "Dining Room"),
            Device("casambi:unit:10", "Desk Lamp", DeviceKind.LIGHT, setOf(Capability.ON_OFF, Capability.DIM), DeviceState(online = true, on = false, level = 0.6f), room = "Office"),
        )
    }

    /** Fails unless [node] is drawn whole: not cut by the list, band or screen it sits in. */
    private fun assertWhole(node: SemanticsNodeInteraction, what: String) {
        val n = node.assertIsDisplayed().fetchSemanticsNode()
        val shown = n.boundsInRoot
        assertTrue("$what is cut off: ${n.size} drawn as ${shown}", shown.width >= n.size.width - 1 && shown.height >= n.size.height - 1)
    }

    /** Fails if [node]'s text is clipped or ends in "…" (a clock cut to "18:1", a room named "Bed…"). */
    private fun assertNotCut(node: SemanticsNodeInteraction, what: String) {
        val layouts = mutableListOf<TextLayoutResult>()
        node.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
        val text = layouts.single()
        // Every character on a visible line (a long clock breaks inside "18:19" and loses the "9"), none
        // traded for "…", none past the right edge. Height is not checked: large digits reach past their line box.
        val last = text.lineCount - 1
        val shown = text.getLineEnd(last, visibleEnd = true)
        assertFalse(
            "$what is cut short: shows ${text.layoutInput.text.take(shown)}",
            shown < text.layoutInput.text.length || text.isLineEllipsized(last) || text.getLineRight(last) > text.size.width + 1,
        )
    }

    private val clock = SemanticsMatcher("the clock") { n ->
        n.config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.text?.matches(Regex("\\d\\d:\\d\\d")) == true
    }

    private fun none(text: String, substring: Boolean = true) =
        assertTrue("\"$text\" is on Home", compose.onAllNodesWithText(text, substring = substring, ignoreCase = true).fetchSemanticsNodes().isEmpty())

    // ---- The states, each drawn in both layouts ----

    private fun nothingOn(layout: HomeLayout) {
        populate(layout)
        setLights(emptySet())
        show()
        shot(layout, "nothing-on")
        // Nothing to switch off, nothing happening: no empty boxes, only the quiet way in to alarms and lists.
        none("All lights off")
        none("Play/pause")
        // With the TV off, one button switches it on, as in Classic.
        compose.onNodeWithText("TV").assertExists()
        compose.onNodeWithText("Alarms and lists").assertExists()
        compose.onNodeWithText("Lights · off").assertExists()
        compose.onNodeWithText("TV · off").assertExists()
    }

    private fun lightsOn(layout: HomeLayout) {
        populate(layout)
        setLights(setOf(1, 2, 3, 4))
        show()
        shot(layout, "lights-on")
        compose.onNodeWithText("Lights · 4 on").assertExists()
        compose.onNodeWithText("On 80%").assertExists()
        compose.onNodeWithText("2 of 3 on").assertExists()
        // No brightness on Home: it lives in the room.
        none("Dim ")
        none("brightness")
    }

    private fun tvPlaying(layout: HomeLayout) {
        populate(layout)
        tvOn(true)
        show()
        shot(layout, "tv-playing")
        compose.onNodeWithText("Living room TV · Netflix").assertExists()
        compose.onNodeWithText("TV · Netflix").assertExists()
        // Without the playback link the state is not known: the combined button, which sends the toggle.
        compose.onNodeWithText("Play/pause").performClick()
        compose.waitForIdle()
        assertEquals(listOf<Command>(Command.PressKey(TvKey.PLAY_PAUSE)), tv.sent)
    }

    private fun tvState(playback: Playback?, muted: Boolean = false, title: String? = null) =
        tv.devices.update { all -> all.map { it.copy(state = it.state.copy(on = true, playback = playback, muted = muted, mediaTitle = title, mediaApp = "Netflix")) } }

    /** With the playback link: Pause while playing, Play while paused, and the TV line says which. */
    private fun tvKnown(layout: HomeLayout) {
        populate(layout)
        tvState(Playback.PLAYING)
        show()
        shot(layout, "tv-known-playing")
        assertNotCut(compose.onNodeWithText("Pause", useUnmergedTree = true), "The Pause button")
        compose.onNodeWithText("Living room TV · Netflix · playing").assertExists()
        if (layout != HomeLayout.CLASSIC) compose.onNodeWithText("TV · Netflix · playing").assertExists()
        none("Play/pause")

        tvState(Playback.PAUSED)
        compose.waitForIdle()
        shot(layout, "tv-known-paused")
        assertNotCut(compose.onNodeWithText("Play", useUnmergedTree = true), "The Play button")
        if (layout != HomeLayout.CLASSIC) compose.onNodeWithText("TV · Netflix · paused").assertExists()
        // The discrete key, not the toggle.
        compose.onNodeWithText("Play").performClick()
        compose.waitForIdle()
        assertEquals(listOf<Command>(Command.PressKey(TvKey.PLAY)), tv.sent)

        tvState(Playback.STOPPED)
        compose.waitForIdle()
        compose.onNodeWithText("Play").assertExists()
        if (layout != HomeLayout.CLASSIC) compose.onNodeWithText("TV · Netflix").assertExists()
    }

    /** Muted: the strip and the TV line say so, and the menu offers Unmute. */
    private fun tvMuted(layout: HomeLayout) {
        populate(layout)
        tvState(Playback.PAUSED, muted = true, title = "The Crown")
        show()
        compose.onNodeWithText("More").performClick()
        compose.waitForIdle()
        shot(layout, "tv-known-paused-muted")
        compose.onNodeWithText("Unmute").assertExists()
        compose.onNodeWithText("Living room TV · Netflix · The Crown · paused · muted").assertExists()
        compose.onNodeWithText("TV · Netflix · paused · muted").assertExists()
    }

    /** A tap shows its result at once; a TV that never follows the key shows its real state again a few seconds later. */
    private fun tvTapIsShownAtOnce(layout: HomeLayout) {
        populate(layout)
        tvState(Playback.PLAYING)
        show()
        compose.onNodeWithText("Pause").performClick()
        compose.waitForIdle()
        // The fake TV ignores the key, yet the button already says what the tap did.
        compose.onNodeWithText("Play").assertExists()
        compose.onNodeWithText("Living room TV · Netflix · paused").assertExists()
        assertEquals(listOf<Command>(Command.PressKey(TvKey.PAUSE)), tv.sent)
        // No reading followed: the real state is back once the guess has run out (on the app's own clock).
        idleMain(dev.privateassistant.app.drivers.PlaybackGuess.HOLD_MILLIS + 200)
        compose.onNodeWithText("Pause").assertExists()

        // A reading that agrees ends the guess at once and stays.
        compose.onNodeWithText("Pause").performClick()
        compose.waitForIdle()
        tvState(Playback.PAUSED)
        idleMain(dev.privateassistant.app.drivers.PlaybackGuess.HOLD_MILLIS + 200)
        compose.onNodeWithText("Play").assertExists()
    }

    private fun idleMain(millis: Long) {
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(millis))
        compose.waitForIdle()
    }

    private fun timerRunning(layout: HomeLayout) {
        populate(layout)
        graph.timers.start(540, "pasta")
        alarmSoon()
        shopping("milk", "eggs", "bread")
        show()
        shot(layout, "timer-running")
        compose.onNodeWithText("Shopping · 3 items").assertExists()
        compose.onNodeWithText("Stop").assertExists()
    }

    private fun lightsUnreachable(layout: HomeLayout) {
        populate(layout)
        lights.status.value = DriverStatus.DISCONNECTED
        lights.devices.update { all -> all.map { if (it.kind == DeviceKind.LIGHT) it.copy(state = it.state.copy(online = false)) else it } }
        show()
        shot(layout, "lights-unreachable")
        // The one fault line, as in Classic; the strip says nothing about the lights beyond their name.
        compose.onNodeWithText("Fix").assertExists()
        compose.onNodeWithText("Lights").assertExists()
        none("No signal")
        none("not answering")
        assertEquals(4, compose.onAllNodesWithText("Unavailable").fetchSemanticsNodes().size)
    }

    private fun silentLightsAreNotAProblem(layout: HomeLayout) {
        populate(layout)
        // Two lights at a wall switch: a Settings matter only.
        lights.devices.update { all -> all.map { if (it.id == "casambi:unit:7" || it.id == "casambi:unit:2") it.copy(state = it.state.copy(online = false)) else it } }
        show()
        none("No signal")
        none("not answering")
        none("Check the wall switch")
        compose.onNodeWithText("Lights · 3 on").assertExists()
    }

    private fun night(layout: HomeLayout) {
        populate(layout)
        tvOn(true)
        graph.timers.start(540, "pasta")
        show(night = true)
        shot(layout, "night")
    }

    private fun paperShoppingAndTimer(layout: HomeLayout) {
        populate(layout, theme = "paper")
        shopping("milk", "eggs", "sourdough bread", "batteries")
        graph.timers.start(540, "pasta")
        show()
        shot(layout, "shopping-list-and-timer-paper")
        compose.onNodeWithText("Shopping · 4 items").assertExists()
        compose.onNodeWithText("Add").performClick()
        compose.waitForIdle()
        assertTrue(compose.onAllNodesWithText("Milk, eggs…").fetchSemanticsNodes().isNotEmpty())
    }

    private fun sixRooms(layout: HomeLayout) {
        populate(layout)
        addSixRooms()
        show()
        shot(layout, "six-rooms")
        // All six fit without scrolling, each whole, and each opens its room.
        none("More below")
        for (room in listOf("Kitchen", "Living Room", "Bedroom", "Hall", "Dining Room", "Office")) {
            assertWhole(compose.onNodeWithText(room), "The name $room")
        }
        if (layout == HomeLayout.BANDS) {
            compose.onNodeWithContentDescription("Open Office").performClick()
        } else {
            compose.onNodeWithText("Office").performClick()
        }
        compose.waitForIdle()
        // The room panel: each light with its brightness.
        compose.onNodeWithText("Desk Lamp").assertExists()
    }

    @Test fun clockFirstNothingOn() = nothingOn(HomeLayout.CLOCK_FIRST)
    @Test fun clockFirstLightsOn() = lightsOn(HomeLayout.CLOCK_FIRST)
    @Test fun clockFirstTvPlaying() = tvPlaying(HomeLayout.CLOCK_FIRST)
    @Test fun clockFirstTimerRunning() = timerRunning(HomeLayout.CLOCK_FIRST)
    @Test fun clockFirstLightsUnreachable() = lightsUnreachable(HomeLayout.CLOCK_FIRST)
    @Test fun clockFirstSilentLights() = silentLightsAreNotAProblem(HomeLayout.CLOCK_FIRST)
    @Test fun clockFirstNight() = night(HomeLayout.CLOCK_FIRST)
    @Test fun clockFirstPaper() = paperShoppingAndTimer(HomeLayout.CLOCK_FIRST)
    @Test fun clockFirstSixRooms() = sixRooms(HomeLayout.CLOCK_FIRST)

    @Test fun bandsNothingOn() = nothingOn(HomeLayout.BANDS)
    @Test fun bandsLightsOn() = lightsOn(HomeLayout.BANDS)
    @Test fun bandsTvPlaying() = tvPlaying(HomeLayout.BANDS)
    @Test fun bandsTimerRunning() = timerRunning(HomeLayout.BANDS)
    @Test fun bandsLightsUnreachable() = lightsUnreachable(HomeLayout.BANDS)
    @Test fun bandsSilentLights() = silentLightsAreNotAProblem(HomeLayout.BANDS)
    @Test fun bandsNight() = night(HomeLayout.BANDS)
    @Test fun bandsPaper() = paperShoppingAndTimer(HomeLayout.BANDS)
    @Test fun bandsSixRooms() = sixRooms(HomeLayout.BANDS)

    @Test fun clockFirstTvKnown() = tvKnown(HomeLayout.CLOCK_FIRST)
    @Test fun clockFirstTvMuted() = tvMuted(HomeLayout.CLOCK_FIRST)
    @Test fun clockFirstTvTap() = tvTapIsShownAtOnce(HomeLayout.CLOCK_FIRST)
    @Test fun bandsTvKnown() = tvKnown(HomeLayout.BANDS)
    @Test fun bandsTvMuted() = tvMuted(HomeLayout.BANDS)
    @Test fun classicTvKnown() = tvKnown(HomeLayout.CLASSIC)

    /** The remote panel follows the same rule: Play while paused, Unmute while muted. */
    @Test
    fun remotePanelPausedAndMuted() {
        populate(HomeLayout.CLOCK_FIRST)
        tvState(Playback.PAUSED, muted = true)
        show()
        compose.onNodeWithText("More").performClick()
        compose.onNodeWithText("Remote").performClick()
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("../docs/ux/proposed/60-tv-remote-paused-muted.png")
        // The panel is drawn over the TV strip, which has its own Play: the panel's is the last.
        val plays = compose.onAllNodesWithText("Play", useUnmergedTree = true)
        for (i in plays.fetchSemanticsNodes().indices) assertNotCut(plays[i], "Play")
        assertNotCut(compose.onNodeWithText("Unmute", useUnmergedTree = true), "The remote's Unmute")
        val buttons = compose.onAllNodesWithText("Play")
        buttons[buttons.fetchSemanticsNodes().size - 1].performClick()
        compose.waitForIdle()
        assertEquals(listOf<Command>(Command.PressKey(TvKey.PLAY)), tv.sent)
        assertTrue(compose.onAllNodesWithText("Pause").fetchSemanticsNodes().isNotEmpty())
    }

    // ---- Clock first on the tablet held upright (800 × 1280 dp), as it stands in the kitchen ----

    /** Upright, the clock gets the full width and the rooms come under it, each name whole. */
    private fun portrait(state: String, rooms: List<String>) {
        shot(HomeLayout.CLOCK_FIRST, "portrait-$state")
        assertNotCut(compose.onNode(clock), "The clock")
        for (room in rooms) assertNotCut(compose.onNodeWithText(room), "The name $room")
        val face = compose.onNode(clock).fetchSemanticsNode().boundsInRoot
        val first = compose.onNodeWithText(rooms.first()).fetchSemanticsNode().boundsInRoot
        assertTrue("The rooms sit beside the clock, not under it: $first vs $face", first.top >= face.bottom && first.left < face.right)
    }

    @Test
    @Config(qualifiers = "w800dp-h1280dp-port-xhdpi")
    fun clockFirstUprightTvPlaying() {
        populate(HomeLayout.CLOCK_FIRST)
        setLights(setOf(1, 3, 4))
        tvOn(true)
        show()
        portrait("tv-playing", listOf("Kitchen", "Living Room", "Bedroom", "Hall"))
        compose.onNodeWithText("Living room TV · Netflix").assertExists()
    }

    @Test
    @Config(qualifiers = "w800dp-h1280dp-port-xhdpi")
    fun clockFirstUprightTvPausedAndMuted() {
        populate(HomeLayout.CLOCK_FIRST)
        setLights(setOf(1, 3, 4))
        tvState(Playback.PAUSED, muted = true)
        show()
        portrait("tv-paused-muted", listOf("Kitchen", "Living Room", "Bedroom", "Hall"))
        assertNotCut(compose.onNodeWithText("Living room TV · Netflix · paused · muted"), "The TV's line")
        assertNotCut(compose.onNodeWithText("Play", useUnmergedTree = true), "The Play button")
    }

    @Test
    @Config(qualifiers = "w800dp-h1280dp-port-xhdpi")
    fun clockFirstUprightSixRoomsAndATimer() {
        populate(HomeLayout.CLOCK_FIRST, theme = "paper")
        addSixRooms()
        graph.timers.start(540, "pasta")
        shopping("milk", "eggs", "bread")
        show()
        portrait("six-rooms-timer-paper", listOf("Kitchen", "Living Room", "Bedroom", "Hall", "Dining Room", "Office"))
        compose.onNodeWithText("Stop").assertExists()
    }

    @Test
    @Config(qualifiers = "w800dp-h1280dp-port-xhdpi")
    fun clockFirstUprightNothingOn() {
        populate(HomeLayout.CLOCK_FIRST)
        setLights(emptySet())
        show()
        portrait("nothing-on", listOf("Kitchen", "Living Room", "Bedroom", "Hall"))
    }

    /** The choice in Settings → This tablet switches Home at once. */
    @Test
    fun theChoiceInSettings() {
        populate(HomeLayout.CLASSIC)
        show()
        compose.onNodeWithText("Settings").performClick()
        compose.onNodeWithText("Display").performClick()
        compose.onNodeWithText("Home layout").performClick()
        compose.onNodeWithText("Clock first").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals("clock_first", graph.settings.value.homeLayout)
        compose.onNodeWithText(str(HomeLayout.CLOCK_FIRST.descriptionRes)).performScrollTo()
        shot(HomeLayout.CLOCK_FIRST, "settings-choice")
    }
}
