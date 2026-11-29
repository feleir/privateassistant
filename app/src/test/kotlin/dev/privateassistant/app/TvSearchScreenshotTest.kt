package dev.privateassistant.app

import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureRoboImage
import dev.privateassistant.app.testing.readyTablet
import dev.privateassistant.app.ui.AppRoot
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
import dev.privateassistant.core.i18n.Say
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The remote panel's "Search YouTube" (docs/TV.md, "Search on the TV"): shown for a TV that opens app links, it sends
 * YouTube's results link with the words through `search_tv`, and shows what was done or why not. A fake TV only:
 * nothing is paired, nothing is reached.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w1280dp-h800dp-land-hdpi")
class TvSearchScreenshotTest {
    @get:Rule
    val compose = createComposeRule()

    private fun str(id: Int): String = ApplicationProvider.getApplicationContext<android.content.Context>().getString(id)

    private val graph get() = ApplicationProvider.getApplicationContext<App>().graph

    /** Opens app links, as TvController's TV does; [fails]: what the driver throws instead (the TV not answering). */
    private class FakeTv(private val fails: String? = null) : DeviceDriver {
        override val id = "androidtv"
        override val devices = MutableStateFlow(
            listOf(
                Device(
                    "androidtv:main", "Living room TV", DeviceKind.TV,
                    setOf(Capability.ON_OFF, Capability.MEDIA_REMOTE, Capability.APP_LAUNCH),
                    DeviceState(on = true, currentApp = "Netflix"),
                ),
            ),
        )
        override val status = MutableStateFlow(DriverStatus.CONNECTED)
        val sent = ArrayList<Command>()
        override suspend fun execute(deviceId: String, command: Command) {
            sent += command
            fails?.let { throw CommandException(it) }
        }
    }

    private fun open(tv: FakeTv) {
        readyTablet(graph) { it.copy(voiceEnabled = true, theme = "midnight", roomTaps = 1, firstUseAtMillis = 1L) }
        graph.home.addDriver(tv)
        graph.voice.showForPreview(VoiceUiState(phase = VoicePhase.IDLE, micActive = true))
        compose.setContent { AppRoot(graph, onVoiceSettingChanged = {}, nightOverride = false) }
        compose.waitForIdle()
        compose.onNodeWithText("More").performClick()
        compose.onNodeWithText("Remote").performClick()
        compose.waitForIdle()
    }

    private val button get() = compose.onNode(hasText(str(R.string.remote_search_button)) and hasClickAction())

    private fun searchFor(words: String) {
        compose.onNode(hasSetTextAction()).performScrollTo().performTextInput(words)
        button.performScrollTo().performClick()
        compose.waitForIdle()
    }

    @Test
    fun searchYouTube() {
        val tv = FakeTv()
        open(tv)
        // Labelled for YouTube, on screen and for TalkBack.
        compose.onNodeWithText("Search YouTube").assertExists()
        compose.onNode(hasContentDescription("Search YouTube on the TV") and hasClickAction()).assertExists()
        // Nothing to search for yet: the button waits for words.
        button.performScrollTo().assertIsNotEnabled()
        searchFor("the bear")
        // YouTube's results link, once: no SEARCH key, no typing on the TV.
        assertEquals(listOf<Command>(Command.LaunchApp("https://www.youtube.com/results?search_query=the+bear")), tv.sent)
        compose.onNodeWithText("Searching YouTube for the bear.").assertExists()
        compose.onRoot().captureRoboImage("build/screenshots/60-tv-remote-search.png")
    }

    @Test
    fun aTvThatDoesNotAnswerIsSaidInWords() {
        val tv = FakeTv(fails = Say.Driver.tvUnreachable())
        open(tv)
        searchFor("the bear")
        compose.onNodeWithText(Say.Driver.tvUnreachable()).assertExists()
    }

    @Test
    fun aTvThatCannotOpenLinksHasNoSearchField() {
        val tv = object : DeviceDriver {
            override val id = "androidtv"
            override val devices = MutableStateFlow(listOf(Device("androidtv:main", "Living room TV", DeviceKind.TV, setOf(Capability.MEDIA_REMOTE), DeviceState(on = true))))
            override val status = MutableStateFlow(DriverStatus.CONNECTED)
            override suspend fun execute(deviceId: String, command: Command) {}
        }
        readyTablet(graph) { it.copy(voiceEnabled = true, roomTaps = 1, firstUseAtMillis = 1L) }
        graph.home.addDriver(tv)
        compose.setContent { AppRoot(graph, onVoiceSettingChanged = {}, nightOverride = false) }
        compose.waitForIdle()
        compose.onNodeWithText("More").performClick()
        compose.onNodeWithText("Remote").performClick()
        compose.waitForIdle()
        assertTrue(compose.onAllNodesWithText(str(R.string.remote_search_label)).fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodes(hasContentDescription(str(R.string.remote_search_action))).fetchSemanticsNodes().isEmpty())
    }
}
