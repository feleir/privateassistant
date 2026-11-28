package dev.privateassistant.app

import android.Manifest
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.requestFocus
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureRoboImage
import dev.privateassistant.app.models.ModelCatalog
import dev.privateassistant.app.ui.AppRoot
import dev.privateassistant.app.ui.HomeTheme
import dev.privateassistant.app.ui.Problem
import dev.privateassistant.app.ui.SettingsSection
import dev.privateassistant.app.ui.micButtonName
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
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * What TalkBack and a keyboard get (Tier 2 item 4): names, headings, panes, announced problems and a
 * visible focus. Compose semantics only; a walk-through with TalkBack on the tablet is still needed.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w1280dp-h800dp-land-hdpi")
class A11ySemanticsTest {
    @get:Rule
    val compose = createComposeRule()

    /** A string resource's English text (docs/I18N-PLAN.md, step 0.3), as the screen shows it. */
    private fun str(id: Int, vararg args: Any): String = ApplicationProvider.getApplicationContext<android.content.Context>().getString(id, *args)

    private val graph get() = ApplicationProvider.getApplicationContext<App>().graph

    private class FakeDriver(override val id: String, list: List<Device>) : DeviceDriver {
        override val devices = MutableStateFlow(list)
        override val status = MutableStateFlow(DriverStatus.CONNECTED)
        override suspend fun execute(deviceId: String, command: Command) {}
    }

    /** The input mode Compose is in; a test switches it to keyboard as a key press would on the tablet. */
    private var inputModes: InputModeManager? = null

    private fun show() {
        Shadows.shadowOf(ApplicationProvider.getApplicationContext<App>()).grantPermissions(
            Manifest.permission.RECORD_AUDIO, Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.POST_NOTIFICATIONS,
        )
        for (spec in listOf(ModelCatalog.WAKE, ModelCatalog.VAD, ModelCatalog.STT)) graph.models.showReadyForPreview(spec)
        graph.settings.update { it.copy(onboardingDone = true, lookupChoiceMade = true, homeLayout = "classic", voiceEnabled = true, theme = "midnight", roomTaps = 1, firstUseAtMillis = 1L) }
        val dim = setOf(Capability.ON_OFF, Capability.DIM)
        fun light(n: Int, name: String, room: String, on: Boolean) =
            Device("casambi:unit:$n", name, DeviceKind.LIGHT, dim, DeviceState(online = true, on = on, level = 0.8f), room = room)
        graph.home.addDriver(FakeDriver("casambi", listOf(light(1, "Kitchen Island", "Kitchen", true), light(2, "Floor Lamp", "Living Room", false))))
        graph.voice.showForPreview(VoiceUiState(phase = VoicePhase.IDLE, micActive = true))
        compose.setContent {
            inputModes = LocalInputModeManager.current
            AppRoot(graph, onVoiceSettingChanged = {}, nightOverride = false)
        }
        compose.waitForIdle()
    }

    @Test
    fun theMicrophoneButtonHasAName() {
        show()
        compose.onNodeWithContentDescription("Talk to the assistant").assert(hasClickAction())
        graph.voice.showForPreview(VoiceUiState(phase = VoicePhase.LISTENING, micActive = true))
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Stop the assistant").assert(hasClickAction())
        // While it talks with "Let me interrupt it" on (the default), the same button stops it and listens.
        graph.voice.showForPreview(VoiceUiState(phase = VoicePhase.SPEAKING, heard = "what is umami", reply = "Wikipedia says: umami is one of the five basic tastes.", micActive = true))
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Stop the assistant and listen").assert(hasClickAction())
        assertEquals("Stop the assistant", str(micButtonName(busy = true, voiceOff = false, interrupts = false)))
        assertEquals("Turn on voice", str(micButtonName(busy = false, voiceOff = true)))
    }

    @Test
    fun everySettingsPageHasHeadings() {
        show()
        // "What I heard" is offered once its list is switched on.
        graph.settings.update { it.copy(keepHeardLog = true) }
        compose.onNodeWithText("Settings").performClick()
        // Every page, reached as a person would: its group in the list, then (for a page in a group) its row.
        for (section in SettingsSection.entries) {
            compose.onAllNodesWithText(str(section.group.titleRes))[0].performClick()
            compose.waitForIdle()
            // A page behind another page (Advanced's speech test) is reached through it.
            val path = generateSequence(section) { it.parent?.takeIf { p -> !p.isGroupPage } }.toList().reversed()
            if (!section.isGroupPage) for (page in path) {
                compose.onNodeWithText(str(page.titleRes)).performClick()
                compose.waitForIdle()
            }
            // "Settings" and the page's own title at least; TalkBack users jump between them.
            val headings = compose.onAllNodes(isHeading()).fetchSemanticsNodes().size
            assertTrue("${str(section.titleRes)} has $headings headings", headings >= 2)
        }
        compose.onAllNodesWithText("Tablet & privacy")[0].performClick()
        compose.onNodeWithText("Privacy").performClick()
        compose.waitForIdle()
        // Privacy is split into sections, each a heading.
        assertTrue(compose.onAllNodes(isHeading()).fetchSemanticsNodes().size >= 4)
    }

    /** General questions by lookup are switched under Tablet & privacy → Privacy, where the decline says they are. */
    @Test
    fun lookingThingsUpOnlineIsASwitchOnThePrivacyPage() {
        show()
        assertTrue(!graph.settings.value.lookUpOnline)
        compose.onNodeWithText("Settings").performClick()
        compose.onAllNodesWithText("Tablet & privacy")[0].performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Privacy").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Only the words of the question are sent", substring = true).assertExists()
        compose.onNodeWithText("Look things up online").performClick()
        compose.waitForIdle()
        assertTrue(graph.settings.value.lookUpOnline)
        assertTrue("the switch is a choice too", graph.settings.value.lookupChoiceMade)
        assertTrue("the decline names this place", "Tablet and privacy, then Privacy" in dev.privateassistant.assistant.GeneralQuestions.SWITCHED_OFF_REPLY)
        graph.settings.update { it.copy(lookUpOnline = false) }
    }

    @Test
    fun aPanelIsAPaneWithItsTitle() {
        show()
        val pane = SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, "Living Room")
        assertTrue(compose.onAllNodes(pane).fetchSemanticsNodes().isEmpty())
        compose.onNodeWithContentDescription("Open Living Room").performClick()
        compose.waitForIdle()
        assertEquals(1, compose.onAllNodes(pane).fetchSemanticsNodes().size)
        // The panel's title is a heading too.
        assertTrue(compose.onAllNodes(isHeading() and androidx.compose.ui.test.hasText("Living Room")).fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun aProblemIsAnnouncedWhenItAppears() {
        compose.setContent { HomeTheme { Problem("That code didn't work. Check the number on the TV and try again.") } }
        compose.onNodeWithText("That code didn't work.", substring = true)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    @OptIn(ExperimentalComposeUiApi::class)
    @Test
    fun keyboardFocusIsVisible() {
        show()
        // In keyboard mode (a keyboard or switch access) controls take focus; focus the Kitchen card's
        // "›" as Tab would, and it shows the ring.
        compose.runOnIdle { inputModes!!.requestInputMode(InputMode.Keyboard) }
        compose.waitForIdle()
        val open = compose.onNodeWithContentDescription("Open Kitchen")
        open.requestFocus()
        compose.waitForIdle()
        open.assert(isFocused())
        compose.onRoot().captureRoboImage("../docs/ux/proposed/54-keyboard-focus.png")
    }
}
