package dev.privateassistant.app.voice

import dev.privateassistant.assistant.Hypothesis
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * What the microphone loop does with a recognised utterance ([HeardTurn]): in a follow-up window, after the wake phrase
 * heard with the request's start (seeded), and after a tap. Pins the rules as they were inside the loop.
 */
class HeardTurnTest {
    private val wake = "hey computer"

    private fun heard(raw: String, vararg others: String, inWindow: Boolean = false, wakeSeeded: Boolean = false) =
        HeardTurn.of(raw, listOf(Hypothesis(raw)) + others.map { Hypothesis(it) }, wake, inWindow = inWindow, wakeSeeded = wakeSeeded)

    @Test
    fun inAWindowNothingClosesItQuietly() {
        assertEquals(HeardTurn.CloseWindow, heard("", inWindow = true))
        assertEquals(HeardTurn.CloseWindow, heard("   ", inWindow = true))
        // Even when listening began seeded: in a window, the window's rules.
        assertEquals(HeardTurn.CloseWindow, heard("", inWindow = true, wakeSeeded = true))
    }

    @Test
    fun inAWindowTheWakePhraseAloneListensForTheRequest() {
        assertEquals(HeardTurn.ListenForRequest, heard("Hey computer.", inWindow = true))
    }

    @Test
    fun inAWindowARequestSaysWhetherItWasAddressed() {
        assertEquals(HeardTurn.FollowUpRequest(listOf(Hypothesis("Pause the TV")), woke = false), heard("Pause the TV", inWindow = true))
        // With the wake phrase: removed from every alternative, and addressed to the tablet.
        assertEquals(
            HeardTurn.FollowUpRequest(listOf(Hypothesis("Pause the TV"), Hypothesis("Play the TV")), woke = true),
            heard("Hey computer, pause the TV", "hey computer play the TV", inWindow = true),
        )
    }

    @Test
    fun seededByTheWakePhraseOnlyThePhraseResumesListening() {
        assertEquals(HeardTurn.ResumeListening, heard("Hey computer", wakeSeeded = true))
        // A request after it: the phrase is removed from each alternative.
        assertEquals(
            HeardTurn.Request(listOf(Hypothesis("Turn off the kitchen"), Hypothesis("Turn of the kitchen"))),
            heard("Hey computer, turn off the kitchen", "hey computer turn of the kitchen", wakeSeeded = true),
        )
    }

    @Test
    fun nothingMadeOutIsAMishearing() {
        assertEquals(HeardTurn.Misheard, heard("", wakeSeeded = true))
        assertEquals(HeardTurn.Misheard, heard(""))
        assertEquals(HeardTurn.Misheard, heard("  "))
    }

    @Test
    fun afterATapTheWordsAreTakenAsTheyWereHeard() {
        // Not seeded: nothing is removed, not even the wake phrase.
        assertEquals(HeardTurn.Request(listOf(Hypothesis("hey computer"))), heard("hey computer"))
        assertEquals(
            HeardTurn.Request(listOf(Hypothesis("what time is it"), Hypothesis("what time is in"))),
            heard("what time is it", "what time is in"),
        )
    }
}
