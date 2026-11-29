package dev.privateassistant.app

import android.Manifest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureRoboImage
import dev.privateassistant.app.models.ModelCatalog
import dev.privateassistant.app.models.ModelState
import dev.privateassistant.app.ui.AppRoot
import dev.privateassistant.app.voice.SpeakingSpeed
import dev.privateassistant.app.voice.TabletVoice
import dev.privateassistant.app.voice.TabletVoices
import dev.privateassistant.app.voice.VoiceChoice
import dev.privateassistant.app.voice.VoicePhase
import dev.privateassistant.app.voice.VoiceUiState
import dev.privateassistant.app.voice.voiceChoice
import dev.privateassistant.app.voice.withVoice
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
import java.util.Locale

/**
 * Settings → Voice → Speech → Spoken answers: the natural voices (the bundled one, one downloaded and chosen, one
 * downloading, one whose download stopped, each with its licence) and the tablet's own voices, with those that need the internet left out.
 * Images: app/build/screenshots/88-settings-spoken-answers-*.png.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w1280dp-h800dp-land-hdpi")
class SpokenAnswersScreenshotTest {
    @get:Rule
    val compose = createComposeRule()

    private val app get() = ApplicationProvider.getApplicationContext<App>()
    private val graph get() = app.graph

    private val norman = ModelCatalog.naturalVoices.single { it.displayName == "Norman" }
    private val alba = ModelCatalog.naturalVoices.single { it.displayName == "Alba" }
    private val northern = ModelCatalog.naturalVoices.single { it.displayName == "Northern English" }

    private fun populate(theme: String) {
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS)
        for (spec in listOf(ModelCatalog.WAKE, ModelCatalog.VAD, ModelCatalog.STT, ModelCatalog.TTS, northern.spec)) graph.models.showReadyForPreview(spec)
        graph.models.showStateForPreview(norman.spec, ModelState.Downloading(0.4f))
        graph.models.showStateForPreview(alba.spec, ModelState.Failed("The connection was lost"))
        graph.settings.update {
            it.copy(onboardingDone = true, lookupChoiceMade = true, voiceEnabled = true, theme = theme, roomTaps = 1, firstUseAtMillis = 1L, speechEngine = "moonshine")
                .withVoice(VoiceChoice.Natural(northern.spec.id))
        }
        graph.speaker.showTabletVoicesForPreview(
            TabletVoices.of(
                app,
                listOf(
                    TabletVoice("en-gb-x-gba-local", Locale.UK, 400, needsNetwork = false),
                    TabletVoice("en-us-x-sfg-local", Locale.US, 500, needsNetwork = false),
                    TabletVoice("en-us-x-iol-network", Locale.US, 500, needsNetwork = true),
                    TabletVoice("en-gb-x-rjs-network", Locale.UK, 400, needsNetwork = true),
                    TabletVoice("en-au-x-aua-local", Locale.forLanguageTag("en-AU"), 400, needsNetwork = false, installed = false),
                ),
                defaultName = "en-us-x-sfg-local",
            ),
        )
        graph.voice.showForPreview(VoiceUiState(phase = VoicePhase.IDLE, micActive = true))
    }

    private fun show() {
        compose.setContent { AppRoot(graph, onVoiceSettingChanged = {}, nightOverride = false) }
        compose.waitForIdle()
        compose.onNodeWithText("Settings").performClick()
        compose.waitForIdle()
        compose.onAllNodesWithText("Voice")[0].performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Speech").performClick()
        compose.waitForIdle()
    }

    private fun shot(name: String) {
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("build/screenshots/$name.png")
    }

    private fun assertNotCut(node: SemanticsNodeInteraction, what: String) {
        val layouts = mutableListOf<TextLayoutResult>()
        node.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
        val text = layouts.single()
        val last = text.lineCount - 1
        val shown = text.getLineEnd(last, visibleEnd = true)
        assertFalse(
            "$what is cut short: shows ${text.layoutInput.text.take(shown)}",
            shown < text.layoutInput.text.length || text.isLineEllipsized(last) || text.getLineRight(last) > text.size.width + 1,
        )
    }

    private fun exists(text: String, substring: Boolean = false) =
        compose.onAllNodesWithText(text, substring = substring).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun theVoiceList() {
        populate("midnight")
        show()
        compose.onNodeWithText("Natural voices").performScrollTo()
        shot("88-settings-spoken-answers-midnight")

        for (v in ModelCatalog.naturalVoices) {
            assertNotCut(compose.onNodeWithText(v.title(app), useUnmergedTree = true).performScrollTo(), v.title(app))
        }
        // Each state says what it is: on the tablet, downloading, not downloaded, stopped.
        assertTrue(exists("Comes with the app", substring = true))
        assertTrue(exists("Downloading", substring = true))
        assertTrue(exists("The download stopped", substring = true))
        // Each voice says its licence; the two built on Lessac say so.
        assertTrue(exists("Comes with the app · Public domain"))
        assertTrue(exists("Downloaded · ${northern.spec.sizeMb} MB · CC BY-SA 4.0, built on Lessac, a research-only voice"))
        assertTrue(exists("research use only", substring = true))
        assertTrue("an installed voice can be heard", compose.onAllNodesWithText("Hear it").fetchSemanticsNodes().size >= 2)

        graph.models.showStateForPreview(norman.spec, ModelState.Missing)
        compose.waitForIdle()
        assertTrue(exists("${norman.spec.sizeMb} MB download · Public domain"))
        graph.models.showStateForPreview(norman.spec, ModelState.Downloading(0.4f))

        compose.onNodeWithText("Open Android's voice settings").performScrollTo()
        shot("88-settings-spoken-answers-tablet-voices-midnight")
        for (title in listOf("Android's default voice", "American English · SFG", "British English · GBA")) {
            assertNotCut(compose.onNodeWithText(title, useUnmergedTree = true).performScrollTo(), title)
        }
        // Voices that need the internet are not offered at all, and the page says why.
        assertFalse(exists("IOL", substring = true))
        assertFalse(exists("RJS", substring = true))
        assertTrue(exists("2 voices that need the internet are not offered", substring = true))
        assertTrue(exists("Open Android's voice settings"))
    }

    @Test
    fun choosingAVoiceSavesItAndTheSummaryNamesIt() {
        populate("paper")
        show()
        // Down to the licence note under the natural voices.
        compose.onNodeWithText("Licences are those", substring = true).performScrollTo()
        shot("88-settings-spoken-answers-paper")
        compose.onNodeWithText("British English · GBA").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(VoiceChoice.Tablet("en-gb-x-gba-local"), graph.settings.value.voiceChoice)

        compose.onNodeWithText(norman.title(app)).performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals("a voice that is not downloaded cannot be chosen", VoiceChoice.Tablet("en-gb-x-gba-local"), graph.settings.value.voiceChoice)

        compose.onNodeWithText(ModelCatalog.naturalVoices.first().title(app)).performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(VoiceChoice.Natural(ModelCatalog.TTS.id), graph.settings.value.voiceChoice)

        compose.onNodeWithText(app.getString(SpeakingSpeed.SLOWER.labelRes)).performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(SpeakingSpeed.SLOWER.rate, graph.settings.value.speechRate)

        // On Voice (from the list of groups), the Speech row names the voice.
        compose.onAllNodesWithText("Voice")[0].performClick()
        compose.waitForIdle()
        assertTrue(exists("Moonshine · Cori"))
    }

    /** A chosen voice that was removed: the bundled one speaks, and the list shows that. */
    @Test
    fun aRemovedVoiceShowsTheBundledOneSpeaking() {
        populate("midnight")
        graph.models.showStateForPreview(northern.spec, ModelState.Missing)
        show()
        compose.onNodeWithText(ModelCatalog.naturalVoices.first().title(app)).performScrollTo().assertIsSelected()
        compose.onNodeWithText(northern.title(app)).performScrollTo().assertIsNotSelected()
        compose.onAllNodesWithText("Voice")[0].performClick()
        compose.waitForIdle()
        assertTrue(exists("Moonshine · Cori"))
    }
}
