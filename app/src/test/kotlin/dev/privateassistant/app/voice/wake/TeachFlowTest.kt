package dev.privateassistant.app.voice.wake

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TeachFlowTest {
    private fun seconds(s: Float) = FloatArray((s * 16000).toInt()) { 0.1f }

    @Test
    fun sixTakesOfThePhraseThenItsLastWordAloneInASentenceAndOrdinaryTalk() {
        val flow = TeachFlow("hey computer")
        assertEquals(9, flow.steps.size)
        assertEquals("Say “Hey computer”", flow.steps[0].prompt)
        assertEquals("Say “Hey computer”", flow.steps[5].prompt)
        assertEquals("Now say just “Computer”", flow.steps[6].prompt)
        assertEquals("Now say “The computer is over there.”", flow.steps[7].prompt)
        assertEquals("Now say anything, the way you talk in the kitchen", flow.steps[8].prompt)
        assertEquals(TeachFlow.Kind.PHRASE, flow.current!!.kind)
        assertEquals("1 of 6", flow.progress)
    }

    @Test
    fun eachRecordingMovesOnAndTheLastCanBeSaidAgain() {
        val flow = TeachFlow("hey computer")
        assertNull(flow.record(seconds(1.2f)))
        assertNull(flow.record(seconds(1.0f)))
        assertEquals("3 of 6", flow.progress)
        flow.redoLast()
        assertEquals("2 of 6", flow.progress)
        assertTrue(flow.canRedo)
        flow.redoLast()
        assertFalse(flow.canRedo)
    }

    @Test
    fun aMissedOrBadTakeIsAskedForAgainWithTheReason() {
        val flow = TeachFlow("hey computer")
        assertEquals("I didn't hear anything. Say it again.", flow.record(null))
        assertEquals("That was longer than “Hey computer”. Say just the phrase.", flow.record(seconds(4.5f)))
        assertEquals("1 of 6", flow.progress)
        // Ordinary talk may be long.
        repeat(8) { assertNull(flow.record(seconds(1f))) }
        assertNull(flow.record(seconds(6f)))
        assertTrue(flow.done)
        assertNull(flow.current)
    }

    @Test
    fun theTakesAndTheOtherRecordingsComeApart() {
        val flow = TeachFlow("hey computer")
        repeat(6) { flow.record(seconds(1f)) }
        repeat(3) { flow.record(seconds(2f)) }
        assertEquals(6, flow.takes().size)
        assertEquals(3, flow.others().size)
        assertEquals(32000, flow.others()[0].size)
    }

    @Test
    fun theAppsOwnVoiceSaysThePhrasesLastWordAfterTheWordsThatUsuallyComeBeforeIt() {
        val s = WakeCarriers.sentences("Hey  Computer ")
        assertEquals("computer", s.first())
        assertTrue(s.contains("do you have a computer"))
        assertTrue(s.all { "computer" in it })
        assertTrue(s.contains("a new computer"))
        assertEquals(14, s.size)
    }

    @Test
    fun speechIsResampledToTheMicrophoneRate() {
        val tone = FloatArray(22050) { kotlin.math.sin(2 * Math.PI * 440 * it / 22050).toFloat() }
        val out = WakeCarriers.resample(tone, 22050)
        assertEquals(16000, out.size)
        // Still a 440 Hz tone: about 880 zero crossings in one second.
        val crossings = (1 until out.size).count { (out[it - 1] < 0) != (out[it] < 0) }
        assertTrue("$crossings", crossings in 870..890)
        assertEquals(5, WakeCarriers.resample(FloatArray(5) { 1f }, 16000).size)
    }

    @Test
    fun theTaughtPageSaysWhatWasLearntInASentence() {
        fun p(spellings: Int) = PersonalWake("hey computer", "▁HE Y ▁COMP U TER", listOf(WakeLine("▁HE Y ▁COMP U TER", 0.2f)) + List(spellings) { WakeLine("▁X$it Y Z", 0.3f) }, 6, 5, 0L)
        assertEquals("Taught: it caught 5 of 6, and it is tuned to your voice.", dev.privateassistant.app.ui.taughtSummary(p(0)))
        assertEquals("Taught: it caught 5 of 6, and it also listens for 1 more way you say it.", dev.privateassistant.app.ui.taughtSummary(p(1)))
        assertEquals("Taught: it caught 5 of 6, and it also listens for 2 more ways you say it.", dev.privateassistant.app.ui.taughtSummary(p(2)))
    }

    @Test
    fun theOrdinaryTalkCanBeSkipped() {
        val flow = TeachFlow("hello house")
        repeat(8) { flow.record(seconds(1f)) }
        assertEquals(TeachFlow.Kind.TALK, flow.current!!.kind)
        assertTrue(flow.current!!.skippable)
        flow.skip()
        assertTrue(flow.done)
        assertEquals(2, flow.others().size)
        assertEquals("Now say “The house is over there.”", flow.steps[7].prompt)
    }
}
