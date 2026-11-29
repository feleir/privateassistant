package dev.privateassistant.app.voice.pipeline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The follow-up window's pre-roll ([PreRoll]) with synthetic microphone audio. Every sample's value is the moment it
 * was captured (milliseconds after the tablet stopped talking, divided by 10 000), so a test can check exactly which
 * moments would reach the recogniser: never any before the fence (the tablet's voice and its echo), and the start of
 * speech that began before the window opened.
 */
class PreRollTest {
    private val chunk = SAMPLE_RATE / 10
    private val ms = 1_000_000L

    /** The tablet stopped talking at 10 s on the monotonic clock. */
    private val spokeEnd = 10_000 * ms
    private val fence = spokeEnd + 300 * ms

    /** A microphone that started capturing [startMs] after the tablet stopped, read in 100 ms chunks. */
    private inner class Mic(startMs: Long, private val halMs: Long = 10) {
        var capturedMs = startMs.toDouble()

        /** One chunk, read [lagMs] after it was complete (plus the platform's own [halMs]). */
        fun read(roll: PreRoll, lagMs: Long = 0) {
            val samples = FloatArray(chunk) { i -> ((capturedMs + i * 1000.0 / SAMPLE_RATE) / 10_000).toFloat() }
            capturedMs += chunk * 1000.0 / SAMPLE_RATE
            roll.write(samples, spokeEnd + ((capturedMs + halMs + lagMs) * ms).toLong())
        }
    }

    private fun capturedMs(sample: Float) = sample * 10_000

    @Test
    fun nothingFromBeforeTheFenceIsHandedOn() {
        val roll = PreRoll()
        roll.start(fence)
        val mic = Mic(startMs = 60)
        repeat(6) { mic.read(roll) } // captured 60-660 ms after the tablet stopped
        val audio = roll.take(SAMPLE_RATE)
        assertTrue("some audio after the fence", audio.isNotEmpty())
        assertTrue("first sample at ${capturedMs(audio.first())} ms", capturedMs(audio.first()) >= 300 - 10 - 0.1)
        // Everything captured since the fence is there, up to the newest sample.
        assertEquals(660.0, capturedMs(audio.last()).toDouble(), 0.2)
    }

    @Test
    fun speechThatStartedBeforeTheWindowOpenedIsKept() {
        // Someone starts "Pause the TV" 350 ms after the tablet stopped; the window opens at 600 ms.
        val roll = PreRoll()
        roll.start(fence)
        val mic = Mic(startMs = 40)
        repeat(6) { mic.read(roll) }
        val audio = roll.take(PreRoll.MAX_SAMPLES)
        assertTrue("the first word's start (350 ms) is in the pre-roll", audio.any { capturedMs(it) in 349.0..351.0 })
    }

    @Test
    fun aLateReadDoesNotLetOlderAudioThrough() {
        // The loop stalled: two chunks come out together, 250 ms late. Their read time says nothing about when they were heard.
        val roll = PreRoll()
        roll.start(fence)
        val mic = Mic(startMs = 50)
        mic.read(roll)
        mic.read(roll, lagMs = 250)
        mic.read(roll, lagMs = 150)
        mic.read(roll)
        mic.read(roll)
        val audio = roll.take(SAMPLE_RATE)
        assertTrue("first sample at ${capturedMs(audio.first())} ms", capturedMs(audio.first()) >= 289.9)
    }

    @Test
    fun aLateFirstReadIsCorrectedByTheReadsThatFollow() {
        // Even when every read so far was late, a later prompt read shows when the samples were really heard.
        val roll = PreRoll()
        roll.start(fence)
        val mic = Mic(startMs = 50)
        repeat(3) { mic.read(roll, lagMs = 200) }
        // With only late reads the estimate is late, and audio from before the fence would seem to be after it ...
        repeat(3) { mic.read(roll) }
        // ... until a prompt read: then nothing from before the fence is handed on.
        val audio = roll.take(SAMPLE_RATE)
        assertTrue("first sample at ${capturedMs(audio.first())} ms", capturedMs(audio.first()) >= 289.9)
    }

    @Test
    fun theWindowWaitsUntilTheFenceHasPassed() {
        val roll = PreRoll()
        roll.start(fence)
        assertFalse(roll.pastFence)
        val mic = Mic(startMs = 30)
        repeat(2) { mic.read(roll) } // up to 230 ms
        assertFalse(roll.pastFence)
        assertEquals(0, roll.take(SAMPLE_RATE).size)
        mic.read(roll) // up to 330 ms
        assertTrue(roll.pastFence)
    }

    @Test
    fun thePreRollIsAtMostWhatWasAskedAndWhatTheRingHolds() {
        val roll = PreRoll(capacity = SAMPLE_RATE / 2)
        roll.start(fence)
        val mic = Mic(startMs = 0)
        repeat(20) { mic.read(roll) } // 2 s
        assertEquals(SAMPLE_RATE / 2, roll.take(SAMPLE_RATE).size)
        val last = roll.take(SAMPLE_RATE / 10)
        assertEquals(SAMPLE_RATE / 10, last.size)
        assertEquals(2000.0, capturedMs(last.last()).toDouble(), 0.2)
    }

    @Test
    fun startingAgainForgetsEverything() {
        val roll = PreRoll()
        roll.start(fence)
        val mic = Mic(startMs = 0)
        repeat(8) { mic.read(roll) }
        roll.start(spokeEnd + 5_000 * ms)
        assertFalse(roll.pastFence)
        assertEquals(0, roll.take(SAMPLE_RATE).size)
    }

    @Test
    fun withNoFenceNothingIsHandedOn() {
        val roll = PreRoll()
        Mic(startMs = 400).read(roll)
        assertFalse(roll.pastFence)
        assertEquals(0, roll.take(SAMPLE_RATE).size)
    }

    /** The utterance cut from a window seeded with the pre-roll starts no earlier than the fence, whatever the voice detector says. */
    @Test
    fun theUtteranceCutFromTheWindowCannotReachBehindTheFence() {
        val roll = PreRoll()
        roll.start(fence)
        val mic = Mic(startMs = 40)
        repeat(6) { mic.read(roll) }
        val seed = roll.take(PreRoll.MAX_SAMPLES)
        val vad = object : SpeechSegmenter {
            var fed = 0
            override val speaking = false
            override fun accept(samples: FloatArray) {
                fed += samples.size
            }
            override fun flush() {}
            // Speech from the very first sample: listening widens it by 0.3 s, which must not reach before the seed.
            override fun drain(): List<IntRange> = if (fed >= seed.size + chunk) listOf(0 until fed) else emptyList()
            override fun reset() {
                fed = 0
            }
        }
        val session = ListeningSession(vad)
        session.begin(0, seed)
        var result: ListenResult = ListenResult.Continue
        while (result == ListenResult.Continue) {
            val next = FloatArray(chunk) { 0.07f }
            result = session.accept(next, 100)
        }
        val utterance = (result as ListenResult.Utterance).audio
        assertTrue("starts at ${capturedMs(utterance.first())} ms", capturedMs(utterance.first()) >= 289.9)
    }
}
