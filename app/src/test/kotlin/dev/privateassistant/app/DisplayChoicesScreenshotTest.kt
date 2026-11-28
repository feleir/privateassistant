package dev.privateassistant.app

import android.Manifest
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureRoboImage
import dev.privateassistant.app.models.ModelCatalog
import dev.privateassistant.app.ui.AppRoot
import dev.privateassistant.app.ui.HomeLayout
import dev.privateassistant.app.ui.VoiceFeedbackStyle
import dev.privateassistant.app.voice.VoicePhase
import dev.privateassistant.app.voice.VoiceUiState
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
 * Settings → Display → Home layout and Voice feedback, chosen by eye like the theme: each choice a card with a
 * small picture of the screen. Shots land in `docs/ux/proposed` as 87-settings-*.png, by day (Paper) and in the
 * dark (Midnight), and on a narrow page where the cards wrap.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w1280dp-h800dp-land-hdpi")
class DisplayChoicesScreenshotTest {
    @get:Rule
    val compose = createComposeRule()

    /** A string resource's English text (docs/I18N-PLAN.md, step 0.3), as the screen shows it. */
    private fun str(id: Int, vararg args: Any): String = ApplicationProvider.getApplicationContext<android.content.Context>().getString(id, *args)

    private val graph get() = ApplicationProvider.getApplicationContext<App>().graph

    private fun open(page: String, theme: String, layout: HomeLayout = HomeLayout.CLOCK_FIRST, feedback: VoiceFeedbackStyle = VoiceFeedbackStyle.WASH) {
        Shadows.shadowOf(ApplicationProvider.getApplicationContext<App>()).grantPermissions(
            Manifest.permission.RECORD_AUDIO, Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.POST_NOTIFICATIONS,
        )
        for (spec in listOf(ModelCatalog.WAKE, ModelCatalog.VAD, ModelCatalog.STT)) graph.models.showReadyForPreview(spec)
        graph.settings.update {
            it.copy(
                onboardingDone = true, lookupChoiceMade = true, voiceEnabled = true, theme = theme, roomTaps = 1, firstUseAtMillis = 1L,
                homeLayout = layout.key, voiceFeedback = feedback.key,
            )
        }
        graph.voice.showForPreview(VoiceUiState(phase = VoicePhase.IDLE, micActive = true))
        compose.setContent { AppRoot(graph, onVoiceSettingChanged = {}, nightOverride = false) }
        compose.onNodeWithText("Settings").performClick()
        compose.onAllNodesWithText("Display")[0].performClick()
        compose.onNodeWithText(page).performClick()
        compose.waitForIdle()
    }

    private fun shot(name: String) {
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("../docs/ux/proposed/$name.png")
    }

    private val radio = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)

    /**
     * One card per choice, each a radio button of at least 48 dp that says its name and what it does, the
     * chosen one (and only it) selected.
     */
    private fun assertCards(labels: List<String>, descriptions: List<String>, chosen: String) {
        val cards = compose.onAllNodes(radio).fetchSemanticsNodes()
        assertEquals(labels.size, cards.size)
        val min = with(compose.density) { 48.dp.toPx() }
        for ((i, card) in cards.withIndex()) {
            val said = card.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().joinToString()
            assertTrue("Card ${labels[i]} says its name: $said", said.startsWith(labels[i]))
            assertTrue("Card ${labels[i]} says what it does: $said", said.contains(descriptions[i]))
            assertEquals("Only ${chosen} is selected", labels[i] == chosen, card.config.getOrNull(SemanticsProperties.Selected))
            assertTrue("Card ${labels[i]} is big enough to touch", card.boundsInRoot.width >= min && card.boundsInRoot.height >= min)
        }
        // The pictures are pictures only: nothing in them is read out on its own.
        assertTrue(compose.onAllNodesWithText("Listening…").fetchSemanticsNodes().isEmpty())
    }

    private fun homeLayout(theme: String) {
        open("Home layout", theme)
        assertCards(HomeLayout.entries.map { str(it.labelRes) }, HomeLayout.entries.map { str(it.descriptionRes) }, str(HomeLayout.CLOCK_FIRST.labelRes))
        shot("87-settings-home-layout-$theme")
        compose.onNodeWithText(str(HomeLayout.BANDS.labelRes)).performClick()
        compose.waitForIdle()
        assertEquals("bands", graph.settings.value.homeLayout)
        compose.onNodeWithText(str(HomeLayout.BANDS.descriptionRes)).assertExists()
    }

    private fun voiceFeedback(theme: String) {
        open("Voice feedback", theme)
        val labels = VoiceFeedbackStyle.entries.map { str(it.labelRes) }
        assertCards(labels, VoiceFeedbackStyle.entries.map { str(it.descriptionRes) }, str(VoiceFeedbackStyle.WASH.labelRes))
        // The recommended one says so, on its card and to a screen reader.
        compose.onNodeWithText("Recommended").assertExists()
        shot("87-settings-voice-feedback-$theme")
        compose.onNodeWithText(str(VoiceFeedbackStyle.SPOTLIGHT.labelRes)).performClick()
        compose.waitForIdle()
        assertEquals("spotlight", graph.settings.value.voiceFeedback)
        compose.onNodeWithText(str(VoiceFeedbackStyle.SPOTLIGHT.descriptionRes)).assertExists()
    }

    @Test fun homeLayoutMidnight() = homeLayout("midnight")
    @Test fun homeLayoutPaper() = homeLayout("paper")
    @Test fun voiceFeedbackMidnight() = voiceFeedback("midnight")
    @Test fun voiceFeedbackPaper() = voiceFeedback("paper")

    /** The voice pictures are drawn over the household's own layout: here Rooms first, with Edge glow chosen. */
    @Test
    fun voiceFeedbackOverRoomsFirst() {
        open("Voice feedback", "dusk", layout = HomeLayout.CLASSIC, feedback = VoiceFeedbackStyle.EDGE)
        assertCards(VoiceFeedbackStyle.entries.map { str(it.labelRes) }, VoiceFeedbackStyle.entries.map { str(it.descriptionRes) }, str(VoiceFeedbackStyle.EDGE.labelRes))
        shot("87-settings-voice-feedback-rooms-first-dusk")
    }

    /** Upright, the page is narrow: the cards wrap two to a row rather than shrinking. */
    @Test
    @Config(qualifiers = "w800dp-h1280dp-port-xhdpi")
    fun narrowPageWraps() {
        open("Voice feedback", "midnight")
        val cards = compose.onAllNodes(radio).fetchSemanticsNodes()
        assertEquals(4, cards.size)
        val tops = cards.map { it.boundsInRoot.top }.distinct()
        assertTrue("The cards wrap onto more than one row: $tops", tops.size > 1)
        compose.onNodeWithText(str(VoiceFeedbackStyle.BAR.labelRes)).performScrollTo()
        shot("87-settings-voice-feedback-narrow")
    }
}
