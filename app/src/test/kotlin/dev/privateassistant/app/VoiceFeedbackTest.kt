package dev.privateassistant.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import dev.privateassistant.app.ui.VoiceFeedbackStyle
import dev.privateassistant.app.ui.VoiceStage
import dev.privateassistant.app.ui.announcement
import dev.privateassistant.app.ui.headline
import dev.privateassistant.app.ui.lingerMillis
import dev.privateassistant.app.ui.paginate
import dev.privateassistant.app.ui.preparingProgress
import dev.privateassistant.app.ui.subline
import dev.privateassistant.app.ui.voiceViewOf
import dev.privateassistant.app.voice.VoiceDone
import dev.privateassistant.app.voice.VoiceNotice
import dev.privateassistant.app.voice.VoicePhase
import dev.privateassistant.app.voice.VoiceUiState
import dev.privateassistant.assistant.AssistantReply
import dev.privateassistant.core.LightsTool
import dev.privateassistant.core.TimerTool
import dev.privateassistant.core.ToolCall
import dev.privateassistant.core.ToolResult
import dev.privateassistant.core.jsonArgs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The voice feedback's state model, shared by the three directions (docs/ux/VOICE-FEEDBACK.md). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class VoiceFeedbackTest {
    /** The app's own string resources (docs/I18N-PLAN.md, step 0.3), so the words below are the screen's. */
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test
    fun everyPhaseMapsToOneStage() {
        assertNull(voiceViewOf(VoiceUiState(phase = VoicePhase.IDLE, micActive = true)))
        assertNull(voiceViewOf(VoiceUiState(phase = VoicePhase.OFF)))
        assertEquals(VoiceStage.LISTENING, voiceViewOf(VoiceUiState(phase = VoicePhase.LISTENING, level = 0.5f))?.stage)
        assertEquals(VoiceStage.WORKING, voiceViewOf(VoiceUiState(phase = VoicePhase.THINKING))?.stage)
        assertEquals(VoiceStage.HEARD, voiceViewOf(VoiceUiState(phase = VoicePhase.THINKING, heard = "set a timer"))?.stage)
        assertEquals(VoiceStage.WORKING, voiceViewOf(VoiceUiState(phase = VoicePhase.THINKING, heard = "set a timer", slow = true))?.stage)
        assertEquals(VoiceStage.PREPARING, voiceViewOf(VoiceUiState(phase = VoicePhase.THINKING, heard = "x", slow = true, preparing = true))?.stage)
        assertEquals(VoiceStage.ANSWER, voiceViewOf(VoiceUiState(phase = VoicePhase.SPEAKING, reply = "Ten past six."))?.stage)
        assertEquals(VoiceStage.DONE, voiceViewOf(VoiceUiState(phase = VoicePhase.SPEAKING, reply = "Kitchen off.", done = VoiceDone(VoiceDone.Kind.LIGHTS, "kitchen", false)))?.stage)
        // The answer stays after the tablet has finished saying it, until it is cleared.
        assertEquals(VoiceStage.ANSWER, voiceViewOf(VoiceUiState(phase = VoicePhase.IDLE, reply = "Ten past six."))?.stage)
        assertEquals(VoiceStage.MISSED, voiceViewOf(VoiceUiState(phase = VoicePhase.IDLE, notice = VoiceNotice("Didn't catch that. Say it again.", VoiceNotice.Kind.MISHEAR)))?.stage)
        assertEquals(VoiceStage.MISSED, voiceViewOf(VoiceUiState(phase = VoicePhase.IDLE, notice = VoiceNotice("I didn't hear anything.", VoiceNotice.Kind.NO_SPEECH)))?.stage)
        assertEquals(VoiceStage.PROBLEM, voiceViewOf(VoiceUiState(phase = VoicePhase.IDLE, notice = VoiceNotice("Something went wrong. Try again.", VoiceNotice.Kind.FAILURE)))?.stage)
        // Listening again after a mishear keeps the notice as a hint, not as the state.
        assertEquals(VoiceStage.LISTENING, voiceViewOf(VoiceUiState(phase = VoicePhase.LISTENING, notice = VoiceNotice("Didn't catch that. Say it again.", VoiceNotice.Kind.MISHEAR)))?.stage)
    }

    @Test
    fun theWordsSayWhatToDo() {
        val missed = voiceViewOf(VoiceUiState(phase = VoicePhase.IDLE, notice = VoiceNotice("Didn't catch that. Say it again.", VoiceNotice.Kind.MISHEAR)))!!
        assertEquals("Didn't catch that", headline(context, missed))
        assertTrue(subline(context, missed, "hey computer")!!.startsWith("Say it again."))
        val problem = voiceViewOf(VoiceUiState(phase = VoicePhase.IDLE, notice = VoiceNotice("Voice isn't available right now.", VoiceNotice.Kind.FAILURE)))!!
        assertTrue(subline(context, problem, "hey computer")!!.contains("Hey computer"))
    }

    @Test
    fun aConfirmationComesFromWhatTheAssistantDid() {
        val off = AssistantReply("Kitchen off.", AssistantReply.Route.FAST_PATH, listOf(ToolCall(LightsTool.NAME, jsonArgs("target" to "kitchen", "action" to "off")) to ToolResult(true, "Kitchen off.")))
        assertEquals(VoiceDone(VoiceDone.Kind.LIGHTS, "kitchen", false), VoiceDone.of(off))
        val timer = AssistantReply("Timer set.", AssistantReply.Route.FAST_PATH, listOf(ToolCall(TimerTool.NAME, jsonArgs("action" to "start", "seconds" to 600)) to ToolResult(true, "Timer set.")))
        assertEquals(VoiceDone.Kind.TIMER, VoiceDone.of(timer)?.kind)
        // A question, a status check, a failure and a question back are answers, not confirmations.
        assertNull(VoiceDone.of(AssistantReply("It's ten past six.", AssistantReply.Route.FAST_PATH)))
        assertNull(VoiceDone.of(AssistantReply("No timer.", AssistantReply.Route.FAST_PATH, listOf(ToolCall(TimerTool.NAME, jsonArgs("action" to "status")) to ToolResult(true, "No timer.")))))
        assertNull(VoiceDone.of(off.copy(actions = listOf(off.actions[0].first to ToolResult(false, "The lights didn't respond.")))))
        assertNull(VoiceDone.of(off.copy(outcome = AssistantReply.Outcome.ASKED)))
    }

    @Test
    fun longAnswersSplitIntoPagesAtSentences() {
        val text = "One two three. Four five six seven. Eight nine."
        val pages = paginate(text) { it.split(' ').size <= 5 }
        assertEquals(listOf("One two three.", "Four five six seven.", "Eight nine."), pages)
        assertEquals(text, pages.joinToString(" "))
        assertEquals(listOf(text), paginate(text) { true })
    }

    @Test
    fun gettingReadyAlwaysMovesAndNeverFinishes() {
        var last = -1f
        for (s in 0..120) {
            val p = preparingProgress(s * 1000L)
            assertTrue("moves at $s s", p > last)
            assertTrue(p < 1f)
            last = p
        }
        assertTrue(preparingProgress(7_000) > 0.5f)
    }

    @Test
    fun resultsGiveTheScreenBack() {
        assertEquals(1_500L, lingerMillis(VoiceStage.DONE))
        assertEquals("a typed request is read, not heard", 3_000L, lingerMillis(VoiceStage.DONE, spoken = false))
        assertNull("an answer stays to be read", lingerMillis(VoiceStage.ANSWER))
        // The owner chose Full screen as the default (25 November): an unknown or missing setting falls back to it.
        assertEquals(VoiceFeedbackStyle.WASH, VoiceFeedbackStyle.DEFAULT)
        assertEquals(VoiceFeedbackStyle.WASH, VoiceFeedbackStyle.fromKey("nonsense"))
        assertEquals(VoiceFeedbackStyle.BAR, VoiceFeedbackStyle.fromKey("bar"))
    }

    @Test
    fun theAnswerStaysWhileItListensForAFollowUp() {
        val window = VoiceUiState(phase = VoicePhase.LISTENING, heard = "what's the weather like", reply = "Twelve degrees and cloudy.", followUp = true, level = 0.4f, micActive = true)
        val v = voiceViewOf(window)!!
        // Still the answer, readable, with the voice level for a quieter listening cue.
        assertEquals(VoiceStage.ANSWER, v.stage)
        assertEquals("Twelve degrees and cloudy.", headline(context, v))
        assertTrue(v.followUp)
        assertEquals(0.4f, v.level)
        // Not busy: a tap anywhere or Close ends it, rather than the Stop of a request in progress.
        assertTrue(!v.busy)
        // TalkBack is not read the answer a second time when the window opens.
        assertEquals("Twelve degrees and cloudy.", announcement(context, v))
        assertEquals("Listening for a follow-up…", context.getString(R.string.voicefeedback_follow_up_cue))
        val done = voiceViewOf(window.copy(reply = "Kitchen off.", done = VoiceDone(VoiceDone.Kind.LIGHTS, "kitchen", false)))!!
        assertEquals(VoiceStage.DONE, done.stage)
        assertTrue(done.followUp)
        // The same result as just before, so it is not shown again after being put away.
        assertEquals(voiceViewOf(window.copy(phase = VoicePhase.IDLE, followUp = false))!!.resultKey, v.resultKey)
        // Ordinary listening is unchanged.
        assertEquals(VoiceStage.LISTENING, voiceViewOf(VoiceUiState(phase = VoicePhase.LISTENING, level = 0.4f))?.stage)
    }

    @Test
    fun aConfirmationStaysUpWhileTheWindowIsOpen() {
        assertNull(lingerMillis(VoiceStage.DONE, followUp = true))
        assertEquals(1_500L, lingerMillis(VoiceStage.DONE, followUp = false))
    }
}
