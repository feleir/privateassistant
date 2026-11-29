package dev.privateassistant.app.voice.pipeline

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sqrt

/**
 * A take started by a cue tone rather than a tap ([CuedTake]), for teaching from where you stand. The tone and its echo
 * must never be in the take (the voice detection would count them as speech, and the scorer would hear them), and the
 * take must be cut exactly as a tap's ([TapTake]): 0.3 s of room sound before the speech, 0.2 s after.
 *
 * Time is the microphone's: chunk k is read at (k + 1) × 100 ms and holds the 100 ms before that. Every sample's value
 * says what it is: 0.0x is room sound, numbered by chunk; 0.5 is speech; 0.9 is the cue tone or its echo.
 */
class CuedTakeTest {
    private val chunk = SAMPLE_RATE / 10

    /** Silero, simplified (as TapTakeTest): speech is a loud chunk; a stretch closes after 7 quiet chunks (0.7 s). */
    private class EnergySegmenter : SpeechSegmenter {
        private var fed = 0
        private var start = -1
        private var lastLoudEnd = 0
        private var quiet = 0
        private val done = ArrayList<IntRange>()
        override val speaking: Boolean get() = start >= 0

        override fun accept(samples: FloatArray) {
            val loud = sqrt(samples.fold(0.0) { s, v -> s + v * v } / samples.size) > 0.2
            fed += samples.size
            if (loud) {
                if (start < 0) start = fed - samples.size
                lastLoudEnd = fed
                quiet = 0
            } else if (start >= 0 && ++quiet >= 7) {
                close()
            }
        }

        private fun close() {
            done += start until lastLoudEnd
            start = -1
            quiet = 0
        }

        override fun flush() {
            if (start >= 0) close()
        }

        override fun drain(): List<IntRange> = ArrayList(done).also { done.clear() }

        override fun reset() {
            fed = 0
            start = -1
            quiet = 0
            done.clear()
        }
    }

    private fun room(n: Int) = FloatArray(chunk) { 0.001f * n }
    private val speech get() = FloatArray(chunk) { 0.5f }
    private val tone get() = FloatArray(chunk) { 0.9f }

    private fun ms(v: Long) = v * 1_000_000L
    private fun readAt(k: Int) = ms((k + 1) * 100L)

    /** Feeds chunks from [first] on until the take is over; [make] gives chunk k. Returns the result and the last chunk. */
    private fun finish(t: CuedTake, first: Int, make: (Int) -> FloatArray): Pair<ListenResult, Int> {
        var k = first
        while (k < first + 200) {
            val r = t.accept(make(k), readAt(k))
            if (r != ListenResult.Continue) return r to k
            k++
        }
        error("the take never ended")
    }

    @Test
    fun theCueAndItsEchoAreNeverInTheTake() {
        val t = CuedTake(EnergySegmenter())
        // 1 s of room sound, then the tone from 1.0 s to 1.2 s and its echo until 1.35 s (the guard).
        for (k in 0..9) t.idle(room(k + 1), readAt(k))
        t.idle(tone, readAt(10))
        t.idle(tone, readAt(11))
        t.idle(tone, readAt(12))
        t.start(cueStartsAt = ms(1000), notBefore = ms(1350))
        // The chunk across the guard: echo until 1.35 s, room sound after.
        val across = FloatArray(chunk) { if (it < chunk / 2) 0.9f else 0.014f }
        assertEquals(ListenResult.Continue, t.accept(across, readAt(13)))
        // Room sound until 1.6 s, then 1 s of "hey computer" (chunks 16-25), then room sound until it closes.
        val (r, _) = finish(t, 14) { k -> if (k in 16..25) speech else room(k + 1) }
        val audio = (r as ListenResult.Utterance).audio
        assertFalse("the tone or its echo is in the take", audio.any { it == 0.9f })
        assertEquals(10 * chunk, audio.count { it == 0.5f })
        // Cut as a tap's take is: 0.3 s before the speech (part of it from before the tone), 0.2 s after.
        val first = audio.indexOfFirst { it == 0.5f }
        assertEquals(TapTake.PRE_ROLL, first)
        assertEquals(SAMPLE_RATE * 2 / 10, audio.size - 1 - audio.indexOfLast { it == 0.5f })
        // The lead skips the tone: what comes just before the window is room sound from just before the cue (chunk 10).
        assertTrue(audio.take(first).all { it < 0.1f })
        val beforeCue = room(10)[0]
        assertTrue(audio.take(first).any { it == beforeCue })
    }

    /** The owner starts the moment the tone ends: the lead comes from just before the cue, as a tap's pre-roll does. */
    @Test
    fun theTakeIsCutExactlyAsATapCutsIt() {
        val tap = TapTake(EnergySegmenter(), noSpeechMs = 8_000, maxMs = 10_000)
        for (k in 0..9) tap.idle(room(k + 1))
        tap.start(now = 0)
        var r: ListenResult = ListenResult.Continue
        var at = 0L
        var k = 0
        while (r == ListenResult.Continue) {
            r = tap.accept(if (k < 10) speech else room(0), at)
            at += 100
            k++
        }
        val tapped = (r as ListenResult.Utterance).audio

        val cued = CuedTake(EnergySegmenter())
        for (c in 0..9) cued.idle(room(c + 1), readAt(c))
        for (c in 10..12) cued.idle(tone, readAt(c))
        cued.start(cueStartsAt = ms(1000), notBefore = ms(1300))
        val (result, _) = finish(cued, 13) { c -> if (c < 23) speech else room(0) }
        assertArrayEquals(tapped, (result as ListenResult.Utterance).audio, 0f)
    }

    @Test
    fun nothingSaidEndsTheWindowAfterThreeSeconds() {
        val t = CuedTake(EnergySegmenter())
        for (k in 0..12) t.idle(if (k < 10) room(1) else tone, readAt(k))
        t.start(cueStartsAt = ms(1000), notBefore = ms(1300))
        val (r, last) = finish(t, 13) { room(1) }
        assertEquals(ListenResult.NoSpeech, r)
        assertEquals(3_000L, CuedTake.WINDOW_MS)
        val endedAt = readAt(last) / 1_000_000L
        assertTrue("ended at $endedAt ms", endedAt in 1300L + 3000L..1300L + 3100L)
    }

    /** The TV talking all through: the window still ends, and what it gives is no longer than a take may be. */
    @Test
    fun speechStillGoingWhenTheWindowRunsOutIsCutAtTheCap() {
        val t = CuedTake(EnergySegmenter())
        for (k in 0..12) t.idle(if (k < 10) room(1) else tone, readAt(k))
        t.start(cueStartsAt = ms(1000), notBefore = ms(1300))
        val (r, last) = finish(t, 13) { speech }
        val audio = (r as ListenResult.Utterance).audio
        val endedAt = readAt(last) / 1_000_000L
        assertTrue("ended at $endedAt ms", endedAt in 1300L + CuedTake.MAX_MS..1300L + CuedTake.MAX_MS + 100)
        // TeachFlow asks again for a take of the phrase over 4 s; a capped window never is one.
        assertTrue("${audio.size} samples", audio.size < SAMPLE_RATE * 4)
        assertFalse(audio.any { it == 0.9f })
    }

    /** The take is asked for a moment after the window opened: what the microphone read meanwhile is kept. */
    @Test
    fun audioReadBeforeTheTakeWasAskedForStillCounts() {
        val t = CuedTake(EnergySegmenter())
        for (k in 0..9) t.idle(room(k + 1), readAt(k))
        for (k in 10..12) t.idle(tone, readAt(k))
        for (k in 13..15) t.idle(speech, readAt(k))
        t.start(cueStartsAt = ms(1000), notBefore = ms(1300))
        val (r, _) = finish(t, 16) { k -> if (k < 23) speech else room(0) }
        val audio = (r as ListenResult.Utterance).audio
        assertEquals(10 * chunk, audio.count { it == 0.5f })
        assertFalse(audio.any { it == 0.9f })
    }

    @Test
    fun theNextTakeStartsAfresh() {
        val t = CuedTake(EnergySegmenter())
        for (k in 0..12) t.idle(if (k < 10) room(1) else tone, readAt(k))
        t.start(cueStartsAt = ms(1000), notBefore = ms(1300))
        val (r, last) = finish(t, 13) { k -> if (k < 23) speech else room(2) }
        assertTrue(r is ListenResult.Utterance)
        // The next cue, after a pause: nothing of the last take comes back.
        var k = last + 1
        repeat(12) { t.idle(room(3), readAt(k)); k++ }
        repeat(3) { t.idle(tone, readAt(k)); k++ }
        t.start(cueStartsAt = readAt(k - 4), notBefore = readAt(k - 1))
        val (next, _) = finish(t, k) { room(3) }
        assertEquals(ListenResult.NoSpeech, next)
    }
}
