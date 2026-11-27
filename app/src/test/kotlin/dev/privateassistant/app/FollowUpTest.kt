package dev.privateassistant.app

import dev.privateassistant.app.data.SettingsStore
import dev.privateassistant.app.voice.Conversation
import dev.privateassistant.app.voice.FollowUp
import dev.privateassistant.app.voice.VoicePhase
import dev.privateassistant.assistant.Assistant
import dev.privateassistant.assistant.AssistantReply
import dev.privateassistant.assistant.AssistantReply.Outcome
import dev.privateassistant.assistant.AssistantReply.Route
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

/** "Listen for a follow-up": when the microphone reopens after an answer, and what ends the conversation. */
class FollowUpTest {
    private val answer = AssistantReply("Kitchen off.", Route.FAST_PATH)

    private fun spokenTurn(c: Conversation, followUps: Boolean = true) = c.apply { begin(enabled = followUps) }

    @Test
    fun aSpokenAnswerOpensTheWindow() {
        val c = spokenTurn(Conversation())
        assertTrue(c.opensWindow(spoken = true, reply = answer))
    }

    @Test
    fun noWindowWhenSwitchedOffTypedOrFailed() {
        assertFalse("setting off", spokenTurn(Conversation(), followUps = false).opensWindow(spoken = true, reply = answer))
        // A typed request never opens the microphone.
        assertFalse("typed", spokenTurn(Conversation()).opensWindow(spoken = false, reply = answer))
        assertFalse("no answer (something went wrong)", spokenTurn(Conversation()).opensWindow(spoken = true, reply = null))
        // Nothing started by voice: no conversation to continue.
        assertFalse("never begun", Conversation().opensWindow(spoken = true, reply = answer))
    }

    @Test
    fun aConversationIsCapped() {
        val c = spokenTurn(Conversation(maxFollowUps = 3))
        repeat(3) {
            assertTrue("window ${it + 1}", c.opensWindow(spoken = true, reply = answer))
            c.openWindow()
            c.heard(woke = false)
        }
        assertFalse(c.opensWindow(spoken = true, reply = answer))
        // The wake phrase starts a new conversation with a full allowance.
        c.begin(enabled = true)
        assertTrue(c.opensWindow(spoken = true, reply = answer))
    }

    @Test
    fun theModelsDecideWhatIsNotARequest() {
        // The command model's or FunctionGemma's "nothing" (e.g. "thanks", or talk not meant for the tablet).
        assertFalse(FollowUp.isRequest(AssistantReply("Okay, I'll leave it.", Route.MODEL, outcome = Outcome.DECLINED)))
        assertFalse(FollowUp.isRequest(AssistantReply("Okay, I'll leave things as they are.", Route.FAST_PATH, outcome = Outcome.DECLINED)))
        // Nothing could place it: the command model handed it on and no language model took it, or the model's answer made no sense.
        assertFalse(FollowUp.isRequest(AssistantReply(Assistant.DIDNT_UNDERSTAND, Route.UNAVAILABLE)))
        assertFalse(FollowUp.isRequest(AssistantReply(Assistant.DIDNT_UNDERSTAND, Route.MODEL)))
        // Everything else was something the assistant did or answered, including a question back.
        assertTrue(FollowUp.isRequest(answer))
        assertTrue(FollowUp.isRequest(AssistantReply("Which one do you mean?", Route.FAST_PATH, outcome = Outcome.ASKED)))
        assertTrue(FollowUp.isRequest(AssistantReply("You're welcome.", Route.MODEL)))
    }

    /** "Thanks" (the models' REPLIED): "You're welcome." is said, in a follow-up too, and the conversation ends there. */
    @Test
    fun anAcknowledgementIsAnsweredAndEndsTheConversation() {
        val thanks = AssistantReply("You're welcome.", Route.MODEL, outcome = Outcome.REPLIED)
        val c = spokenTurn(Conversation())
        assertFalse(c.endsQuietly(thanks))
        assertFalse("no window after thanks", c.opensWindow(spoken = true, reply = thanks))
        c.openWindow()
        c.heard(woke = false)
        assertFalse("said in a follow-up too", c.endsQuietly(thanks))
        assertFalse(c.opensWindow(spoken = true, reply = thanks))
        assertTrue(c.opensWindow(spoken = true, reply = answer))
    }

    @Test
    fun onlyAFollowUpEndsQuietly() {
        val declined = AssistantReply("Okay, I'll leave it.", Route.MODEL, outcome = Outcome.DECLINED)
        val c = spokenTurn(Conversation())
        // Asked for after the wake phrase, a decline is said as usual.
        assertFalse(c.endsQuietly(declined))
        c.openWindow()
        c.heard(woke = false)
        assertTrue(c.endsQuietly(declined))
        assertFalse(c.endsQuietly(answer))
        assertFalse("no window after a quiet end", c.opensWindow(spoken = true, reply = declined))
        // Said with the wake phrase inside the window, it is addressed to the tablet: answered as usual.
        c.begin(enabled = true)
        c.openWindow()
        c.heard(woke = true)
        assertFalse(c.endsQuietly(declined))
    }

    @Test
    fun theTvStaysDownForTheWholeConversation() {
        val c = Conversation()
        // Follow-ups off (or a typed request): turned down only while listening, as before.
        c.begin(enabled = false)
        assertTrue(c.hookOn(VoicePhase.LISTENING))
        assertFalse(c.hookOn(VoicePhase.THINKING))
        assertFalse(c.hookOn(VoicePhase.SPEAKING))
        // On: from the wake phrase through the answer and every window, so the TV is never heard as a follow-up.
        c.begin(enabled = true)
        for (p in listOf(VoicePhase.LISTENING, VoicePhase.THINKING, VoicePhase.SPEAKING)) assertTrue(p.name, c.hookOn(p))
        // Every way the conversation ends restores it.
        c.end()
        assertFalse(c.hookOn(VoicePhase.THINKING))
        assertFalse(c.hookOn(VoicePhase.SPEAKING))
        assertFalse(c.hookOn(VoicePhase.IDLE))
        assertFalse(c.hookOn(VoicePhase.OFF))
    }

    @Test
    fun whatWasSaidInTheWindow() {
        // Nothing usable: the window closes quietly.
        assertEquals(FollowUp.Heard.Nothing, FollowUp.read("", "hey computer"))
        assertEquals(FollowUp.Heard.Nothing, FollowUp.read("  ", "hey computer"))
        // A follow-up, without the wake phrase.
        assertEquals(FollowUp.Heard.Request("And the bedroom?", woke = false), FollowUp.read("And the bedroom?", "hey computer"))
        // The wake phrase said again is not part of the request.
        assertEquals(FollowUp.Heard.Request("Turn on the hall", woke = true), FollowUp.read("Hey computer, turn on the hall", "hey computer"))
        // Only the wake phrase: an ordinary new request, still to come.
        assertEquals(FollowUp.Heard.WakeOnly, FollowUp.read("Hey, computer.", "hey computer"))
    }

    @Test
    fun theWindowGivesTimeToStartSpeaking() {
        assertTrue(FollowUp.WINDOW_MS in 6_000L..8_000L)
        // Room echo of the tablet's own voice dies away before the microphone opens.
        assertTrue(FollowUp.ECHO_MS in 150L..600L)
        assertTrue(FollowUp.MAX_FOLLOW_UPS in 2..6)
    }

    @Test
    fun onByDefaultAndForOlderSettingsFiles() {
        val f = Files.createTempFile("settings", ".json").toFile().also { it.deleteOnExit() }
        f.writeText("""{"voiceEnabled": true}""")
        assertTrue(SettingsStore(f).value.followUpEnabled)
    }
}
