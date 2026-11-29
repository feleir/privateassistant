package dev.privateassistant.app

import android.Manifest
import android.provider.Settings
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureRoboImage
import dev.privateassistant.app.models.ModelCatalog
import dev.privateassistant.app.ui.AppRoot
import dev.privateassistant.app.voice.VoiceDone
import dev.privateassistant.app.voice.VoiceNotice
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
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import dev.privateassistant.core.RingKind
import dev.privateassistant.core.Ringing
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.text.TextLayoutResult
import dev.privateassistant.app.ui.labelRes
import dev.privateassistant.app.ui.wordsRes
import dev.privateassistant.app.voice.pipeline.InterruptBy
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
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
 * The three proposed voice feedback directions (docs/ux/VOICE-FEEDBACK.md), every state, by day (Paper) and at
 * night, over the real dashboard. The clock is paused so each frame is taken at a known point of its animation.
 * Images: docs/ux/proposed/70-voice-<direction>-<state>-<palette>.png.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w1280dp-h800dp-land-hdpi")
class VoiceFeedbackScreenshotTest {
    @get:Rule
    val compose = createComposeRule()

    /** A string resource's English text (docs/I18N-PLAN.md, step 0.3), as the screen shows it. */
    private fun str(id: Int, vararg args: Any): String = ApplicationProvider.getApplicationContext<android.content.Context>().getString(id, *args)

    private val app get() = ApplicationProvider.getApplicationContext<App>()
    private val graph get() = app.graph

    private class FakeDriver(override val id: String, list: List<Device>) : DeviceDriver {
        override val devices = MutableStateFlow(list)
        override val status = MutableStateFlow(DriverStatus.CONNECTED)
        override suspend fun execute(deviceId: String, command: Command) {}
    }

    private lateinit var lights: FakeDriver

    private fun populate(direction: String, theme: String) {
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO, Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.POST_NOTIFICATIONS)
        for (spec in listOf(ModelCatalog.WAKE, ModelCatalog.VAD, ModelCatalog.STT)) graph.models.showReadyForPreview(spec)
        graph.settings.update { it.copy(onboardingDone = true, lookupChoiceMade = true, voiceEnabled = true, theme = theme, roomTaps = 1, firstUseAtMillis = 1L, voiceFeedback = direction) }
        val dim = setOf(Capability.ON_OFF, Capability.DIM)
        fun light(n: Int, name: String, room: String, on: Boolean) =
            Device("casambi:unit:$n", name, DeviceKind.LIGHT, dim, DeviceState(online = true, on = on, level = 0.8f), room = room)
        lights = FakeDriver(
            "casambi",
            listOf(
                light(1, "Kitchen Island", "Kitchen", true), light(2, "Floor Lamp", "Living Room", true),
                light(3, "Bedside Lamp", "Bedroom", false), light(4, "Hallway", "Hall", false),
                Device("casambi:scene:1", "Movie Night", DeviceKind.SCENE, setOf(Capability.ACTIVATE)),
                Device("casambi:scene:2", "Dinner", DeviceKind.SCENE, setOf(Capability.ACTIVATE)),
            ),
        )
        graph.home.addDriver(lights)
        val today = LocalDate.of(2026, 11, 23)
        graph.showWeatherForPreview(
            WeatherReport(
                "Madrid", "°C", WeatherNow(12.0, 10.0, 2, 9.0),
                listOf(WeatherDay(today, 7.0, 14.0, 2, 30), WeatherDay(today.plusDays(1), 5.0, 11.0, 61, 80), WeatherDay(today.plusDays(2), 4.0, 12.0, 3, 20), WeatherDay(today.plusDays(3), 6.0, 15.0, 0, 0)),
            ),
        )
        idle()
    }

    private fun idle() = graph.voice.showForPreview(VoiceUiState(phase = VoicePhase.IDLE, micActive = true))

    private fun show(night: Boolean) {
        compose.setContent { AppRoot(graph, onVoiceSettingChanged = {}, nightOverride = night) }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
    }

    private fun advance(millis: Long) = compose.mainClock.advanceTimeBy(millis)

    private fun shot(name: String) = compose.onRoot().captureRoboImage("../docs/ux/proposed/$name.png")

    private fun voice(state: VoiceUiState) {
        graph.voice.showForPreview(state)
        advance(32)
    }

    /** Back to the dashboard between states, so each one starts with its own entrance. */
    private fun reset() {
        idle()
        advance(1_000)
    }

    private fun setLights(room: String, on: Boolean) = lights.devices.update { all -> all.map { if (it.room == room) it.copy(state = it.state.copy(on = on)) else it } }

    /** A voice saying a few words: loud syllables with short dips, 100 ms apart as the microphone reports them. */
    private val speech = floatArrayOf(0.1f, 0.5f, 0.8f, 0.6f, 0.2f, 0.7f, 0.9f, 0.75f, 0.3f, 0.15f, 0.6f, 0.85f, 0.5f, 0.25f, 0.7f, 0.95f, 0.8f, 0.4f, 0.55f, 0.7f)

    private fun speak() {
        for (l in speech) voice(VoiceUiState(phase = VoicePhase.LISTENING, micActive = true, level = l)).also { advance(68) }
    }

    private fun everyState(direction: String, night: Boolean) {
        val palette = if (night) "night" else "paper"
        populate(direction, "paper")
        show(night)
        fun name(state: String) = "70-voice-$direction-$state-$palette"

        // The wake phrase heard: 120 ms in, the overlay is up and its entrance is still moving.
        voice(VoiceUiState(phase = VoicePhase.LISTENING, micActive = true, level = 0.1f))
        advance(90)
        shot(name("wake"))
        speak()
        shot(name("listening"))
        // The same listening state at three voice levels, so the motion can be judged from stills.
        for (l in listOf(0f, 0.4f, 0.9f)) {
            voice(VoiceUiState(phase = VoicePhase.LISTENING, micActive = true, level = l))
            advance(500)
            shot(name("listening-level-${(l * 100).toInt().toString().padStart(2, '0')}"))
        }
        voice(VoiceUiState(phase = VoicePhase.THINKING, heard = "set a timer for ten minutes", micActive = true))
        advance(500)
        shot(name("heard"))
        voice(VoiceUiState(phase = VoicePhase.THINKING, heard = "make the living room cosy", slow = true, micActive = true))
        advance(700)
        shot(name("working"))
        reset()
        voice(VoiceUiState(phase = VoicePhase.THINKING, heard = "what should I cook tonight", preparing = true, micActive = true))
        advance(4_000)
        shot(name("preparing"))

        // Done: the peak, 300 ms after the confirmation appears.
        reset()
        voice(VoiceUiState(phase = VoicePhase.THINKING, heard = "turn off the kitchen", micActive = true))
        advance(400)
        setLights("Kitchen", false)
        voice(VoiceUiState(phase = VoicePhase.SPEAKING, heard = "turn off the kitchen", reply = "Kitchen off.", done = VoiceDone(VoiceDone.Kind.LIGHTS, "kitchen", on = false), micActive = true))
        advance(270)
        shot(name("done"))
        advance(1_200)
        shot(name("done-settled"))
        reset()
        setLights("Kitchen", true)
        voice(VoiceUiState(phase = VoicePhase.THINKING, heard = "turn on the bedroom", micActive = true))
        advance(400)
        setLights("Bedroom", true)
        voice(VoiceUiState(phase = VoicePhase.SPEAKING, heard = "turn on the bedroom", reply = "Bedroom on.", done = VoiceDone(VoiceDone.Kind.LIGHTS, "bedroom", on = true), micActive = true))
        advance(270)
        shot(name("done-on"))
        reset()
        setLights("Bedroom", false)
        voice(VoiceUiState(phase = VoicePhase.SPEAKING, heard = "set a timer for ten minutes", reply = "Timer set for 10 minutes.", done = VoiceDone(VoiceDone.Kind.TIMER, on = true), micActive = true))
        advance(270)
        shot(name("done-timer"))

        reset()
        voice(VoiceUiState(phase = VoicePhase.SPEAKING, heard = "what's the weather like", reply = "It's 12 degrees and partly cloudy. Up to 14 today, with a 30% chance of rain.", micActive = true))
        advance(600)
        shot(name("answer"))
        reset()
        voice(VoiceUiState(phase = VoicePhase.SPEAKING, heard = "how do I make a quick tomato sauce", reply = LONG_ANSWER, micActive = true))
        advance(600)
        shot(name("answer-long"))

        reset()
        voice(VoiceUiState(phase = VoicePhase.IDLE, heard = "", notice = VoiceNotice("Didn't catch that. Say it again.", VoiceNotice.Kind.MISHEAR), micActive = true))
        advance(600)
        shot(name("missed"))
        reset()
        voice(VoiceUiState(phase = VoicePhase.IDLE, notice = VoiceNotice("Something went wrong. Try again.", VoiceNotice.Kind.FAILURE), micActive = true))
        advance(600)
        shot(name("error"))

        // The exit: half way through the fade back to the dashboard.
        reset()
        setLights("Kitchen", false)
        voice(VoiceUiState(phase = VoicePhase.SPEAKING, heard = "turn off the kitchen", reply = "Kitchen off.", done = VoiceDone(VoiceDone.Kind.LIGHTS, "kitchen", on = false), micActive = true))
        advance(1_000)
        voice(VoiceUiState(phase = VoicePhase.IDLE, heard = "turn off the kitchen", reply = "Kitchen off.", done = VoiceDone(VoiceDone.Kind.LIGHTS, "kitchen", on = false), micActive = true))
        advance(1_500 + 200)
        shot(name("exit"))
    }

    /** With "Remove animations" on: still frames that still tell the states apart. */
    private fun stillStates(direction: String) {
        Settings.Global.putFloat(app.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        try {
            populate(direction, "paper")
            show(night = false)
            voice(VoiceUiState(phase = VoicePhase.LISTENING, micActive = true, level = 0.6f))
            advance(100)
            shot("70-voice-$direction-still-listening-paper")
            voice(VoiceUiState(phase = VoicePhase.THINKING, heard = "make the living room cosy", slow = true, micActive = true))
            advance(100)
            shot("70-voice-$direction-still-working-paper")
            voice(VoiceUiState(phase = VoicePhase.SPEAKING, heard = "turn off the kitchen", reply = "Kitchen off.", done = VoiceDone(VoiceDone.Kind.LIGHTS, "kitchen", on = false), micActive = true))
            advance(100)
            shot("70-voice-$direction-still-done-paper")
        } finally {
            Settings.Global.putFloat(app.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        }
    }

    private fun overlays() = compose.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, "Assistant")).fetchSemanticsNodes().size

    /** The overlay appears with listening, steps aside for a ringing alarm, and Close puts a result away. */
    @Test
    fun overlayStepsAsideForAnAlarmAndCloses() {
        populate("edge", "paper")
        show(night = false)
        assertEquals(0, overlays())
        voice(VoiceUiState(phase = VoicePhase.LISTENING, micActive = true, level = 0.3f))
        assertEquals(1, overlays())
        val now = AppClock.millis()
        graph.timeAndLists.agenda.showRingingForPreview(Ringing(RingKind.ALARM, "Alarm", null, now, now))
        advance(600)
        assertEquals("the ringing screen comes first", 0, overlays())
        graph.timeAndLists.agenda.showRingingForPreview(null)
        advance(100)
        assertEquals(1, overlays())
        // A confirmation once the tablet has finished talking: Close gives the screen back at once.
        voice(VoiceUiState(phase = VoicePhase.IDLE, heard = "turn off the kitchen", reply = "Kitchen off.", done = VoiceDone(VoiceDone.Kind.LIGHTS, "kitchen", on = false), micActive = true))
        compose.onNodeWithText("Close").performClick()
        advance(600)
        assertEquals(0, overlays())
    }

    /** Settings → Display → Voice feedback, and choosing one applies it. */
    @Test
    fun theChoiceInSettings() {
        populate("edge", "paper")
        compose.setContent { AppRoot(graph, onVoiceSettingChanged = {}, nightOverride = false) }
        compose.onNodeWithText("Settings").performClick()
        compose.onAllNodesWithText("Display")[0].performClick()
        compose.onNodeWithText("Voice feedback").performClick()
        compose.onNodeWithText("Bar only").performScrollTo()
        compose.onNodeWithText("Spotlight").performClick()
        compose.waitForIdle()
        assertEquals("spotlight", graph.settings.value.voiceFeedback)
        compose.onNodeWithText("Full screen").performClick()
        compose.waitForIdle()
        assertEquals("wash", graph.settings.value.voiceFeedback)
        shot("70-voice-settings-paper")
    }

    @Test fun edgeGlowByDay() = everyState("edge", night = false)
    @Test fun edgeGlowAtNight() = everyState("edge", night = true)
    @Test fun fullScreenByDay() = everyState("wash", night = false)
    @Test fun fullScreenAtNight() = everyState("wash", night = true)
    @Test fun spotlightByDay() = everyState("spotlight", night = false)
    @Test fun spotlightAtNight() = everyState("spotlight", night = true)
    @Test fun edgeGlowStill() = stillStates("edge")
    @Test fun fullScreenStill() = stillStates("wash")
    @Test fun spotlightStill() = stillStates("spotlight")

    // ---- Listening for a follow-up ----

    /** Every character of [node]'s text on a visible line, none traded for "…" (as HomeLayoutsScreenshotTest checks). */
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

    /** The cue's words, wherever they are drawn (the overlay and the bar may both show them). */
    private fun cueNotCut() {
        val cues = compose.onAllNodesWithText(str(R.string.voicefeedback_follow_up_cue), useUnmergedTree = true)
        val n = cues.fetchSemanticsNodes().size
        assertTrue("the follow-up cue is on screen", n > 0)
        for (i in 0 until n) assertNotCut(cues[i], "The follow-up cue")
    }

    private val weather = VoiceUiState(
        phase = VoicePhase.SPEAKING, heard = "what's the weather like", micActive = true,
        reply = "It's 12 degrees and partly cloudy. Up to 14 today, with a 30% chance of rain.",
    )
    private val kitchenOff = VoiceUiState(
        phase = VoicePhase.SPEAKING, heard = "turn off the kitchen", reply = "Kitchen off.", micActive = true,
        done = VoiceDone(VoiceDone.Kind.LIGHTS, "kitchen", on = false),
    )

    /** The answer said, then the microphone open for a follow-up: the answer stays, with the calm cue beside Close. */
    private fun followUp(direction: String, night: Boolean) {
        val palette = if (night) "night" else "paper"
        populate(direction, "paper")
        show(night)
        fun name(state: String) = "70-voice-$direction-$state-$palette"

        voice(weather)
        advance(600)
        voice(weather.copy(phase = VoicePhase.LISTENING, followUp = true, level = 0f))
        advance(600)
        shot(name("followup"))
        assertTrue(compose.onAllNodesWithText("12 degrees", substring = true, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
        cueNotCut()
        // Someone starts a follow-up: the cue moves with the voice, the answer stays put.
        for (l in speech.take(8)) voice(weather.copy(phase = VoicePhase.LISTENING, followUp = true, level = l)).also { advance(68) }
        shot(name("followup-speaking"))

        // A confirmation is not put away while the window is open...
        reset()
        setLights("Kitchen", false)
        voice(kitchenOff)
        advance(600)
        voice(kitchenOff.copy(phase = VoicePhase.LISTENING, followUp = true, level = 0.2f))
        advance(3_000)
        if (direction != "bar") assertEquals("a confirmation stays while it listens", 1, overlays())
        shot(name("followup-done"))
        cueNotCut()
        // ...and once nobody has spoken, it closes quietly: no notice, and the confirmation goes as usual.
        voice(kitchenOff.copy(phase = VoicePhase.IDLE))
        advance(400)
        assertEquals("the cue goes with the window", 0, compose.onAllNodesWithText(str(R.string.voicefeedback_follow_up_cue), useUnmergedTree = true).fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodesWithText("hear anything", substring = true).fetchSemanticsNodes().size)
        advance(1_500)
        assertEquals(0, overlays())
        setLights("Kitchen", true)
    }

    @Test fun followUpEdgeGlowByDay() = followUp("edge", night = false)
    @Test fun followUpEdgeGlowAtNight() = followUp("edge", night = true)
    @Test fun followUpFullScreenByDay() = followUp("wash", night = false)
    @Test fun followUpFullScreenAtNight() = followUp("wash", night = true)
    @Test fun followUpSpotlightByDay() = followUp("spotlight", night = false)
    @Test fun followUpSpotlightAtNight() = followUp("spotlight", night = true)
    @Test fun followUpBarByDay() = followUp("bar", night = false)
    @Test fun followUpBarAtNight() = followUp("bar", night = true)

    /** With "Remove animations" on, the cue still says it is listening, and tapping Close ends it. */
    @Test
    fun followUpStillAndClose() {
        Settings.Global.putFloat(app.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        try {
            populate("wash", "paper")
            show(night = false)
            voice(weather.copy(phase = VoicePhase.LISTENING, followUp = true, level = 0.6f))
            advance(100)
            shot("70-voice-wash-still-followup-paper")
            cueNotCut()
            compose.onAllNodesWithText("Close")[0].performClick()
            advance(600)
            // Close stops listening (the controller goes back to the wake phrase, which a preview cannot show) and puts the answer away.
            assertEquals("", graph.voice.state.value.reply)
        } finally {
            Settings.Global.putFloat(app.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        }
    }

    /** Settings → Voice: the switch, on by default, with its one-line explanation in full. */
    @Test
    fun theFollowUpSwitchInSettings() {
        populate("wash", "paper")
        assertTrue(graph.settings.value.followUpEnabled)
        compose.setContent { AppRoot(graph, onVoiceSettingChanged = {}, nightOverride = false) }
        compose.onNodeWithText("Settings").performClick()
        compose.onAllNodesWithText("Voice")[0].performClick()
        compose.onNodeWithText("Listen for a follow-up").performScrollTo()
        assertNotCut(compose.onNodeWithText(str(R.string.settingsscreen_follow_up_hint), useUnmergedTree = true), "The follow-up hint")
        shot("70-voice-followup-setting-paper")
        compose.onNodeWithText("Listen for a follow-up").performClick()
        compose.waitForIdle()
        assertFalse(graph.settings.value.followUpEnabled)
    }

    /**
     * Settings → Voice → Speech, under the speaking speed: "Let me interrupt it", on by default, its explanation in full,
     * "By speaking" chosen under it (or "Only by the wake phrase"), and it can be switched off. (The Voice page itself is full: Settings' group pages fit without scrolling.)
     */
    @Test
    fun theInterruptSwitchInSettings() {
        populate("wash", "paper")
        assertTrue(graph.settings.value.interruptEnabled)
        compose.setContent { AppRoot(graph, onVoiceSettingChanged = {}, nightOverride = false) }
        compose.onNodeWithText("Settings").performClick()
        compose.onAllNodesWithText("Voice")[0].performClick()
        compose.onNodeWithText("Recognition, the answering voice, interrupting it").assertExists()
        compose.onNodeWithText("Speech").performClick()
        compose.waitForIdle()
        compose.onNodeWithText(str(R.string.spokenanswers_interrupt_hint), useUnmergedTree = true).performScrollTo()
        // To the end of the page, so the switch is clear of the "More below" cue.
        compose.onNode(androidx.compose.ui.test.hasScrollAction() and androidx.compose.ui.test.hasAnyDescendant(androidx.compose.ui.test.hasText("While it talks")))
            .performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 10_000f) }
        compose.waitForIdle()
        assertNotCut(compose.onNodeWithText(str(R.string.spokenanswers_interrupt_hint), useUnmergedTree = true), "The interrupt hint")
        // Under it, what interrupts it by voice: "By speaking" chosen, and what that means, TV included.
        compose.onNodeWithText(str(InterruptBy.SPEAKING.labelRes())).assertIsSelected()
        compose.onNodeWithText(str(InterruptBy.WAKE_PHRASE.labelRes())).assertIsNotSelected()
        assertNotCut(compose.onNodeWithText(str(InterruptBy.SPEAKING.wordsRes(wakeOn = true)), useUnmergedTree = true), "What interrupting by speaking means")
        shot("70-voice-interrupt-setting-paper")
        compose.onNodeWithText(str(InterruptBy.WAKE_PHRASE.labelRes())).performClick()
        compose.waitForIdle()
        assertEquals(InterruptBy.WAKE_PHRASE.key, graph.settings.value.interruptBy)
        compose.onNodeWithText(str(InterruptBy.WAKE_PHRASE.wordsRes(wakeOn = true)), useUnmergedTree = true).assertExists()
        compose.onNodeWithText("Let me interrupt it").performClick()
        compose.waitForIdle()
        assertFalse(graph.settings.value.interruptEnabled)
        // Off: there is nothing to choose.
        assertTrue(compose.onAllNodesWithText(str(InterruptBy.SPEAKING.labelRes())).fetchSemanticsNodes().isEmpty())
    }

    /**
     * While the tablet talks a long answer: "Stop and listen" comes first and a tap anywhere does the same; Stop only
     * stops. With the switch off only Stop is offered, and a tap stops, as before. (What the controller then does is
     * BargeInTest's; a preview has no microphone loop.)
     */
    @Test
    fun stopAndListenWhileItTalks() {
        populate("wash", "paper")
        show(night = false)
        val talking = VoiceUiState(phase = VoicePhase.SPEAKING, heard = "what is umami", reply = LONG_ANSWER, micActive = true)
        voice(talking)
        advance(600)
        assertNotCut(compose.onNodeWithText(str(R.string.voicefeedback_stop_and_listen), useUnmergedTree = true), str(R.string.voicefeedback_stop_and_listen))
        // A tap interrupts now, so the page count no longer offers "tap for more".
        assertTrue(compose.onAllNodesWithText("tap for more", substring = true).fetchSemanticsNodes().isEmpty())
        assertTrue("Stop is still offered", compose.onAllNodesWithText("Stop").fetchSemanticsNodes().isNotEmpty())
        shot("70-voice-wash-interrupt-paper")
        compose.onNodeWithText(str(R.string.voicefeedback_stop_and_listen)).assert(hasClickAction())

        graph.settings.update { it.copy(interruptEnabled = false) }
        voice(talking)
        advance(600)
        assertTrue(compose.onAllNodesWithText(str(R.string.voicefeedback_stop_and_listen)).fetchSemanticsNodes().isEmpty())
        assertTrue("Stop is still offered", compose.onAllNodesWithText("Stop").fetchSemanticsNodes().isNotEmpty())
    }

    private companion object {
        const val LONG_ANSWER = "Warm two spoons of olive oil and soften a sliced garlic clove for a minute. Add a tin of chopped tomatoes, a pinch of salt and a little sugar. " +
            "Let it bubble gently for ten to fifteen minutes, stirring now and then, until it thickens. Tear in some basil at the end and taste for salt. " +
            "If it is too sharp, a knob of butter rounds it off. It keeps for three days in the fridge, or freezes well in portions."
    }
}
