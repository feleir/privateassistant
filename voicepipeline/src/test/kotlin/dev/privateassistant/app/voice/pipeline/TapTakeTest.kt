package dev.privateassistant.app.voice.pipeline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sqrt

/**
 * A take for "Teach it your voice", started by a tap ([TapTake]): what the microphone heard since the tap, plus a short
 * pre-roll so a quick start is not clipped, ending at the speaker's pause (as listening does) or at a second tap.
 * Every sample's value says what it is: 0.0x is room sound, numbered by chunk; 0.5 is speech.
 */
class TapTakeTest {
    private val chunk = SAMPLE_RATE / 10

    /** Silero, simplified: speech is a loud chunk; a stretch closes after 7 quiet chunks (0.7 s). */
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

    private fun take() = TapTake(EnergySegmenter(), noSpeechMs = 8_000, maxMs = 10_000)

    @Test
    fun beforeTheTapNothingIsRecordedAndOnlyTheLastMomentIsKeptForThePreRoll() {
        val t = take()
        repeat(20) { t.idle(room(it + 1)) } // 2 s of room sound while the owner reads the prompt
        t.start(now = 0)
        var r: ListenResult = ListenResult.Continue
        var ms = 0L
        repeat(10) { r = t.accept(speech, ms); ms += 100 } // 1 s of "hey computer"
        while (r == ListenResult.Continue) { r = t.accept(room(0), ms); ms += 100 }
        val audio = (r as ListenResult.Utterance).audio
        // The utterance starts at most the pre-roll before the speech: chunks 18-20 of the room sound, none older.
        val oldest = audio.filter { it < 0.1f && it > 0f }.minOrNull()!!
        assertTrue("oldest room sound is chunk ${oldest / 0.001f}", oldest >= 0.001f * 18 - 1e-6f)
        assertEquals(SAMPLE_RATE * 3 / 10, TapTake.PRE_ROLL)
    }

    @Test
    fun aQuickStartJustBeforeTheTapLandsIsKept() {
        val t = take()
        repeat(5) { t.idle(room(1)) }
        // The owner starts "hey" 0.2 s before the tap registers.
        repeat(2) { t.idle(speech) }
        t.start(now = 0)
        var r: ListenResult = ListenResult.Continue
        var ms = 0L
        repeat(8) { r = t.accept(speech, ms); ms += 100 }
        while (r == ListenResult.Continue) { r = t.accept(room(0), ms); ms += 100 }
        val audio = (r as ListenResult.Utterance).audio
        // All ten chunks of speech, the two from before the tap among them.
        assertEquals(10 * chunk, audio.count { it == 0.5f })
    }

    @Test
    fun aSecondTapEndsTheTakeAtOnceWithWhatWasSaid() {
        val t = take()
        repeat(3) { t.idle(room(1)) }
        t.start(now = 0)
        var ms = 0L
        repeat(12) { assertEquals(ListenResult.Continue, t.accept(speech, ms)); ms += 100 }
        // No pause yet (the TV is on, or they keep talking): the tap ends it.
        val r = t.accept(speech, ms, finish = true)
        val audio = (r as ListenResult.Utterance).audio
        assertEquals(13 * chunk, audio.count { it == 0.5f })
    }

    @Test
    fun aSecondTapWithNothingSaidIsNothingHeard() {
        val t = take()
        t.start(now = 0)
        assertEquals(ListenResult.Continue, t.accept(room(1), 0))
        assertEquals(ListenResult.NoSpeech, t.accept(room(1), 100, finish = true))
    }

    @Test
    fun aTakeWithNoSpeechEndsAfterTheWait() {
        val t = take()
        t.start(now = 0)
        var r: ListenResult = ListenResult.Continue
        var ms = 0L
        while (r == ListenResult.Continue && ms < 20_000) { r = t.accept(room(1), ms); ms += 100 }
        assertEquals(ListenResult.NoSpeech, r)
        assertTrue("$ms", ms in 8_000..8_300)
    }

    @Test
    fun theNextTakesPreRollIsOnlyWhatCameAfterTheLastOne() {
        val t = take()
        t.start(now = 0)
        var r: ListenResult = ListenResult.Continue
        var ms = 0L
        repeat(8) { r = t.accept(speech, ms); ms += 100 }
        while (r == ListenResult.Continue) { r = t.accept(room(0), ms); ms += 100 }
        // Straight on to the next tap: nothing of the last take comes back as pre-roll.
        t.start(now = ms)
        r = ListenResult.Continue
        repeat(8) { r = t.accept(room(2), ms); ms += 100 }
        assertEquals(ListenResult.NoSpeech, t.accept(room(2), ms, finish = true))
    }
}
