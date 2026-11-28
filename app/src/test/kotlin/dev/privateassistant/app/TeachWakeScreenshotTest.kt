package dev.privateassistant.app

import android.Manifest
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.captureScreenRoboImage
import dev.privateassistant.app.models.ModelCatalog
import dev.privateassistant.app.ui.AppRoot
import dev.privateassistant.app.voice.CuedRecorder
import dev.privateassistant.app.voice.VoicePhase
import dev.privateassistant.app.voice.VoiceUiState
import dev.privateassistant.app.voice.wake.PersonalWake
import dev.privateassistant.app.voice.wake.TeachUi
import dev.privateassistant.app.voice.wake.WakeLine
import dev.privateassistant.app.voice.wake.WakeKeywords
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Settings → Voice → Teach it your voice (86-teach-*): each stage of the flow, and the page once taught. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w1280dp-h800dp-land-hdpi")
class TeachWakeScreenshotTest {
    @get:Rule
    val compose = createComposeRule()

    private val graph get() = ApplicationProvider.getApplicationContext<App>().graph

    private val taught = PersonalWake(
        "hey computer", "▁HE Y ▁COMP U TER",
        listOf(WakeLine("▁HE Y ▁COMP U TER", null), WakeLine("▁HIGH ▁COMP LE TE", 0.31f), WakeLine("▁ Y ET ▁COMP U TER", 0.27f)),
        takes = 6, caught = 6, madeAtMillis = 1L, beam = WakeKeywords.BEAM,
    )

    private fun open(fontScale: Float = 1f) {
        Shadows.shadowOf(ApplicationProvider.getApplicationContext<App>()).grantPermissions(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS)
        for (spec in listOf(ModelCatalog.WAKE, ModelCatalog.VAD, ModelCatalog.STT)) graph.models.showReadyForPreview(spec)
        graph.settings.update { it.copy(onboardingDone = true, lookupChoiceMade = true, voiceEnabled = true, theme = "midnight", roomTaps = 1, firstUseAtMillis = 1L) }
        graph.voice.showForPreview(VoiceUiState(phase = VoicePhase.IDLE, micActive = true))
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                AppRoot(graph, onVoiceSettingChanged = {}, nightOverride = false)
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Settings").performClick()
        compose.onAllNodesWithText("Voice")[0].performClick()
        compose.waitForIdle()
    }

    private fun teachPage() {
        compose.onNodeWithText("Teach it your voice").performClick()
        compose.waitForIdle()
    }

    private fun shot(name: String) {
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("../docs/ux/proposed/$name.png")
    }

    /** Every character on a visible line, none traded for "…", none past the right edge (as HomeLayoutsScreenshotTest). */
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

    private fun none(text: String) = assertTrue("\"$text\" is shown", compose.onAllNodesWithText(text).fetchSemanticsNodes().isEmpty())

    @Test
    fun beforeTeaching() {
        open()
        compose.onNodeWithText("Not yet").assertIsDisplayed()
        shot("86-teach-voice-row")
        teachPage()
        compose.onNodeWithText("Start").assertIsDisplayed()
        // Nothing to reset or delete yet.
        none("Reset to standard")
        none("Delete my recordings")
        shot("86-teach-intro")
    }

    @Test
    fun recordingATake() {
        open()
        teachPage()
        graph.voice.showForPreview(VoiceUiState(phase = VoicePhase.IDLE, micActive = true, level = 0.55f))
        // Waiting for the tap: nothing is recorded yet, and there is no "Listening…".
        graph.wakeTeacher.showForPreview(TeachUi(TeachUi.Stage.RECORDING, prompt = "Say “Hey computer”", progress = "3 of 6", step = 3, steps = 9, canRedo = true, tap = "Tap, then say “Hey computer”"))
        assertNotCut(compose.onAllNodesWithText("Say “Hey computer”")[0], "The prompt")
        compose.onNodeWithText("Take 3 of 6").assertIsDisplayed()
        assertNotCut(compose.onNodeWithText("Tap, then say “Hey computer”"), "The tap button")
        compose.onNodeWithText("Say the last one again").assertIsDisplayed()
        none("Listening…")
        shot("86-teach-tap")
        // After the tap: it says it is listening, shows how loud, and a second tap ends the take.
        graph.wakeTeacher.showForPreview(
            TeachUi(TeachUi.Stage.RECORDING, prompt = "Say “Hey computer”", progress = "3 of 6", step = 3, steps = 9, canRedo = true, tap = "Tap, then say “Hey computer”", listening = true),
        )
        compose.onNodeWithText("Listening…").assertIsDisplayed()
        compose.onNodeWithText("Tap when you've finished").assertIsDisplayed()
        none("Tap, then say “Hey computer”")
        compose.onNodeWithText("Say the last one again").assertIsDisplayed()
        shot("86-teach-take")
        graph.wakeTeacher.showForPreview(
            TeachUi(TeachUi.Stage.RECORDING, prompt = "Say “Hey computer”", progress = "4 of 6", step = 4, steps = 9, canRedo = true, tap = "Tap, then say “Hey computer”", notice = "That was longer than “Hey computer”. Say just the phrase."),
        )
        assertNotCut(compose.onNodeWithText("That was longer than “Hey computer”. Say just the phrase."), "The reason")
        shot("86-teach-take-again")
        graph.wakeTeacher.showForPreview(
            TeachUi(TeachUi.Stage.RECORDING, prompt = "Now say anything, the way you talk in the kitchen", progress = "Almost done", step = 9, steps = 9, canRedo = true, skippable = true, tap = "Tap, then say anything"),
        )
        assertNotCut(compose.onNodeWithText("Now say anything, the way you talk in the kitchen"), "The last prompt")
        compose.onNodeWithText("Tap, then say anything").assertIsDisplayed()
        compose.onNodeWithText("Skip").assertIsDisplayed()
        shot("86-teach-talk")
    }

    @Test
    fun largeTextKeepsThePromptWhole() {
        open(fontScale = 1.5f)
        teachPage()
        graph.wakeTeacher.showForPreview(TeachUi(TeachUi.Stage.RECORDING, prompt = "Now say “The computer is over there.”", progress = "Almost done", step = 8, steps = 9, canRedo = true, tap = "Tap, then say “The computer is over there.”"))
        assertNotCut(compose.onNodeWithText("Now say “The computer is over there.”"), "The prompt at 150 %")
        assertNotCut(compose.onNodeWithText("Tap, then say “The computer is over there.”"), "The tap button at 150 %")
        shot("86-teach-large-text")
    }

    @Test
    fun workingAndTheResult() {
        open()
        teachPage()
        graph.wakeTeacher.showForPreview(TeachUi(TeachUi.Stage.WORKING, working = 0.4f))
        compose.onNodeWithText("Working out how you say it…").assertIsDisplayed()
        shot("86-teach-working")
        val result = "Caught 6 of 6. It now also listens for the way you say it."
        graph.wakeTeacher.showForPreview(TeachUi(TeachUi.Stage.RESULT, result = result, improved = true), profile = taught)
        assertNotCut(compose.onNodeWithText(result), "The result")
        none("Try again")
        shot("86-teach-result")
        val poor = "Caught only 2 of 6, so nothing was changed. Try again from where you usually stand, a little louder, or a step closer."
        graph.wakeTeacher.showForPreview(TeachUi(TeachUi.Stage.RESULT, result = poor, improved = false))
        assertNotCut(compose.onNodeWithText(poor), "The poor result")
        compose.onNodeWithText("Try again").assertIsDisplayed()
        shot("86-teach-result-poor")
    }

    @Test
    fun onceTaughtWithRecordingsKept() {
        open()
        graph.settings.update { it.copy(keepWakeRecordings = true) }
        graph.wakeTeacher.showForPreview(TeachUi(), profile = taught, recordings = true)
        compose.onNodeWithText("Taught").assertIsDisplayed()
        teachPage()
        val summary = "Taught: it caught 6 of 6, and it also listens for 2 more ways you say it."
        assertNotCut(compose.onNodeWithText(summary), "The summary")
        compose.onNodeWithText("Teach it again").assertIsDisplayed()
        compose.onNodeWithText("Reset to standard").assertIsDisplayed()
        compose.onNodeWithText("Delete my recordings").assertIsDisplayed()
        shot("86-teach-taught")
    }

    /** The whole screen, the session's full-screen window over the page among it. */
    @OptIn(ExperimentalRoborazziApi::class)
    private fun screen(name: String) {
        compose.waitForIdle()
        captureScreenRoboImage("../docs/ux/proposed/$name.png")
    }

    /**
     * Teaching from where you stand (the default): one tap on Start, a countdown to walk away, then "Say it now" and what
     * to say over the whole screen, readable from across the kitchen; a tap anywhere pauses.
     */
    @Test
    fun teachingFromWhereYouStand() {
        open()
        teachPage()
        compose.onNodeWithText("From where you stand").assertIsDisplayed()
        compose.onNodeWithText("At the tablet").assertIsDisplayed()
        assertNotCut(compose.onNodeWithText("Tap Start once, then go to where you usually stand when you talk to it. After each tone, say what the screen shows. Leave the TV on if it usually is."), "The way it works")
        shot("86-teach-intro-hands-free")

        val first = TeachUi(TeachUi.Stage.RECORDING, prompt = "Say “Hey computer”", progress = "1 of 12", step = 1, steps = 15)
        graph.wakeTeacher.showForPreview(first.copy(away = CuedRecorder.Phase.COUNTDOWN, secondsLeft = 8))
        compose.onNodeWithText("Go to where you usually stand").assertIsDisplayed()
        compose.onNodeWithText("8").assertIsDisplayed()
        assertNotCut(compose.onNodeWithText("At each tone: Say “Hey computer”"), "The first prompt")
        compose.onNodeWithText("Tap anywhere to pause").assertIsDisplayed()
        screen("86-teach-away-countdown")

        graph.voice.showForPreview(VoiceUiState(phase = VoicePhase.IDLE, micActive = true, level = 0.55f))
        graph.wakeTeacher.showForPreview(first.copy(progress = "3 of 12", step = 3, listening = true, away = CuedRecorder.Phase.LISTENING))
        assertNotCut(compose.onNodeWithText("Say it now · 3 of 12"), "Say it now")
        none("Go to where you usually stand")
        screen("86-teach-away-say-now")

        graph.wakeTeacher.showForPreview(first.copy(progress = "3 of 12", step = 3, away = CuedRecorder.Phase.PAUSED))
        compose.onNodeWithText("Paused").assertIsDisplayed()
        compose.onNodeWithText("Carry on").assertIsDisplayed()
        none("Tap anywhere to pause")
        screen("86-teach-away-paused")
    }

    /** After teaching from where you stand, the result also says how many takes it heard. */
    @Test
    fun theResultSaysHowManyTakesWereHeard() {
        open()
        teachPage()
        graph.wakeTeacher.showForPreview(TeachUi(TeachUi.Stage.RESULT, result = "Caught 10 of 11. It is now tuned to your voice.", improved = true, heard = 11, asked = 12), profile = taught)
        compose.onNodeWithText("It heard you in 11 of the 12 takes.").assertIsDisplayed()
    }

    /** A profile taught before the wider search is not listened with: the page says so and offers teaching again. */
    @Test
    fun aProfileFromBeforeTheWiderSearchAsksToBeTaughtAgain() {
        open()
        graph.wakeTeacher.showForPreview(TeachUi(), profile = taught.copy(beam = 4), recordings = true)
        teachPage()
        val summary = "It was taught before the wake word was improved, so it listens for the standard phrase until you teach it again."
        assertNotCut(compose.onNodeWithText(summary), "The summary")
        compose.onNodeWithText("Reset to standard").assertIsDisplayed()
    }
}
