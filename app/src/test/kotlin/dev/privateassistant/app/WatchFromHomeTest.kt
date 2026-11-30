package dev.privateassistant.app

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureRoboImage
import dev.privateassistant.app.testing.FakeDriver
import dev.privateassistant.app.testing.readyTablet
import dev.privateassistant.app.ui.AppRoot
import dev.privateassistant.app.ui.HomeLayout
import dev.privateassistant.app.voice.VoicePhase
import dev.privateassistant.app.voice.VoiceUiState
import dev.privateassistant.core.Capability
import dev.privateassistant.core.Device
import dev.privateassistant.core.DeviceKind
import dev.privateassistant.core.DeviceState
import dev.privateassistant.core.ListBook
import dev.privateassistant.core.Playback
import kotlinx.coroutines.flow.update
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * What to watch from Home (docs/UX.md, docs/TV.md): the TV strip's own button, in every Home layout, upright, and at
 * Android's larger font sizes. It is whole, at least 56 dp each way, a button to TalkBack with its name, and it opens
 * the panel straight away (its set-up card while What to watch is off). Only for a paired TV that opens app links, and
 * only while the strip is shown. Images: `71-home-strip-watch-*.png`. The TV and lights are fakes; nothing is sent.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w1280dp-h800dp-land-hdpi")
class WatchFromHomeTest {
    @get:Rule
    val compose = createComposeRule()

    private val graph get() = ApplicationProvider.getApplicationContext<App>().graph

    private lateinit var tv: FakeDriver

    private fun populate(layout: HomeLayout, links: Boolean = true) {
        readyTablet(graph) {
            it.copy(voiceEnabled = true, theme = "midnight", roomTaps = 1, firstUseAtMillis = 1L, voiceFeedback = "bar", homeLayout = layout.key)
        }
        val dim = setOf(Capability.ON_OFF, Capability.DIM)
        fun light(n: Int, name: String, room: String, on: Boolean) =
            Device("casambi:unit:$n", name, DeviceKind.LIGHT, dim, DeviceState(online = true, on = on, level = 0.6f), room = room)
        graph.home.addDriver(
            FakeDriver(
                "casambi",
                listOf(
                    light(1, "Kitchen Island", "Kitchen", true),
                    light(2, "Floor Lamp", "Living Room", true),
                    light(3, "Bedside Lamp", "Bedroom", false),
                    light(4, "Hallway", "Hall", false),
                    Device("casambi:scene:1", "Movie Night", DeviceKind.SCENE, setOf(Capability.ACTIVATE)),
                    Device("casambi:scene:2", "Dinner", DeviceKind.SCENE, setOf(Capability.ACTIVATE)),
                ),
            ),
        )
        // As TvController's TV: it opens app links. Without them there is nothing for What to watch to send.
        val caps = setOf(Capability.ON_OFF, Capability.MEDIA_REMOTE, Capability.VOLUME) + if (links) setOf(Capability.APP_LAUNCH) else emptySet()
        tv = FakeDriver(
            "androidtv",
            listOf(Device("androidtv:main", "Living room TV", DeviceKind.TV, caps, DeviceState(on = true, currentApp = "Netflix", playback = Playback.PLAYING, mediaApp = "Netflix"))),
        )
        graph.home.addDriver(tv)
        graph.timeAndLists.lists.clear(ListBook.SHOPPING)
        val agenda = graph.timeAndLists.agenda
        agenda.alarms.value.forEach { agenda.cancelAlarm(it.id) }
        graph.voice.showForPreview(VoiceUiState(phase = VoicePhase.IDLE, micActive = true))
    }

    private fun show(fontScale: Float = 1f) {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                AppRoot(graph, onVoiceSettingChanged = {}, nightOverride = false)
            }
        }
        compose.waitForIdle()
    }

    private fun button(): SemanticsNodeInteraction = compose.onNode(hasText("What to watch") and hasClickAction())

    /** The button is whole on screen, at least 56 dp each way, and a named button to TalkBack. */
    private fun assertUsable(node: SemanticsNodeInteraction, what: String) {
        // Clock first's "happening now" column scrolls; the other layouts' strips are not in a scrolling column.
        runCatching { node.performScrollTo() }
        val n = node.assertIsDisplayed().fetchSemanticsNode()
        val min = with(n.layoutInfo.density) { 56.dp.toPx() } - 1
        assertTrue("$what is ${n.size}, below 56 dp", n.size.width >= min && n.size.height >= min)
        val shown = n.boundsInRoot
        assertTrue("$what is cut off: ${n.size} drawn as $shown", shown.width >= n.size.width - 1 && shown.height >= n.size.height - 1)
        assertEquals(Role.Button, n.config[SemanticsProperties.Role])
        assertEquals(what, n.config[SemanticsActions.OnClick].label)
    }

    private fun stripWithWatch(layout: HomeLayout, name: String, fontScale: Float = 1f) {
        populate(layout)
        show(fontScale)
        assertUsable(button(), "What to watch")
        // The strip's other controls stay whole and touchable beside it.
        for (other in listOf("Pause", "Vol −", "Vol +", "More")) assertUsable(compose.onNode(hasText(other) and hasClickAction()), other)
        compose.onRoot().captureRoboImage("build/screenshots/71-home-strip-watch-$name.png")
        // Straight to the panel: off, it says how to set it up; no remote in between.
        button().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Find something to watch").assertIsDisplayed()
        assertTrue("no remote in between", compose.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, "Living room TV")).fetchSemanticsNodes().isEmpty())
        compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, "What to watch")).assertExists()
        assertTrue("the TV was sent nothing", tv.log.isEmpty())
    }

    @Test
    fun clockFirst() = stripWithWatch(HomeLayout.CLOCK_FIRST, "clockfirst")

    @Test
    fun roomsFirst() = stripWithWatch(HomeLayout.CLASSIC, "classic")

    @Test
    fun bands() = stripWithWatch(HomeLayout.BANDS, "bands")

    @Test
    fun clockFirstText13() = stripWithWatch(HomeLayout.CLOCK_FIRST, "clockfirst-text-13", 1.3f)

    @Test
    fun clockFirstText20() = stripWithWatch(HomeLayout.CLOCK_FIRST, "clockfirst-text-20", 2.0f)

    @Test
    fun roomsFirstText13() = stripWithWatch(HomeLayout.CLASSIC, "classic-text-13", 1.3f)

    @Test
    fun roomsFirstText20() = stripWithWatch(HomeLayout.CLASSIC, "classic-text-20", 2.0f)

    @Test
    fun bandsText13() = stripWithWatch(HomeLayout.BANDS, "bands-text-13", 1.3f)

    @Test
    fun bandsText20() = stripWithWatch(HomeLayout.BANDS, "bands-text-20", 2.0f)

    @Test
    @Config(qualifiers = "w800dp-h1280dp-port-xhdpi")
    fun clockFirstUpright() = stripWithWatch(HomeLayout.CLOCK_FIRST, "clockfirst-port")

    @Test
    @Config(qualifiers = "w800dp-h1280dp-port-xhdpi")
    fun bandsUpright() = stripWithWatch(HomeLayout.BANDS, "bands-port")

    @Test
    fun withWhatToWatchOnTheButtonOpensItsSearch() {
        populate(HomeLayout.CLOCK_FIRST)
        graph.whatToWatch.online = { false }
        assertTrue(graph.whatToWatch.storeKey(WhatToWatchScreenshotTest.KEY))
        graph.whatToWatch.setOn(true)
        try {
            show()
            button().performClick()
            compose.waitForIdle()
            compose.onNodeWithText("Film or series").assertExists()
        } finally {
            graph.whatToWatch.removeKey()
        }
    }

    @Test
    fun aTvThatCannotOpenLinksHasNoButton() {
        populate(HomeLayout.CLOCK_FIRST, links = false)
        show()
        compose.onNodeWithText("Pause").assertExists()
        assertTrue(compose.onAllNodesWithText("What to watch").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun noStripNoButton() {
        // The TV off: no strip (a "TV" button switches it on), so no What to watch on Home.
        populate(HomeLayout.CLOCK_FIRST)
        tv.devices.update { all -> all.map { it.copy(state = it.state.copy(on = false, playback = null)) } }
        show()
        assertTrue(compose.onAllNodesWithText("What to watch").fetchSemanticsNodes().isEmpty())
    }
}
