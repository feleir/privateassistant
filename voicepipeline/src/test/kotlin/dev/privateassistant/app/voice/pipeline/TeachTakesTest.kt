package dev.privateassistant.app.voice.pipeline

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sqrt

/**
 * Teaching the wake phrase ([TeachTakes]) as the voice loop drives it: the teaching screen asks for a take ([TeachTakes.record])
 * and the microphone thread hears it ([TeachTakes.Loop]). A fake spotter counts its resets; the voice detector is a
 * simplified Silero (a loud chunk is speech). Every sample's value says what it is: 0.0x is room sound, 0.5 is speech.
 */
class TeachTakesTest {
    private val chunk = SAMPLE_RATE / 10
    private val nsPerMs = 1_000_000L

    private class Spotter : WakeSpotter {
        var resets = 0
        override fun accept(samples: FloatArray): WakeHit? = null
        override fun reset() {
            resets++
        }
    }

    /** Speech is a loud chunk; a stretch closes after 7 quiet chunks (0.7 s). */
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

    private fun room(n: Int = 1) = FloatArray(chunk) { 0.001f * n }
    private val speech get() = FloatArray(chunk) { 0.5f }

    /**
     * A loop with a wall clock and a microphone clock that move 100 ms a chunk, and what it reported for the screen. The
     * take's coroutine resumes only once the test waits for it, so a take's end is seen as [ended].
     */
    private inner class Mic(val takes: TeachTakes) {
        val spotter = Spotter()
        var ms = 0L
        var hearing = 0
        var ended = 0
        var changes = 0
        val loop = takes.loop(spotter, EnergySegmenter(), hearing = { hearing++ }, ended = { ended++ }, now = { ms })

        /** One pass of the loop: whether it is teaching, then the chunk (heard as teaching only while it is). */
        fun pass(samples: FloatArray): Boolean {
            ms += 100
            val teaching = loop.teachingNow { changes++ }
            if (teaching) loop.hear(samples, readAt = ms * nsPerMs)
            return teaching
        }
    }

    @Test
    fun startingAndStoppingTeachingResetsTheSpotterOnceEach() {
        val takes = TeachTakes()
        val mic = Mic(takes)
        assertFalse(mic.pass(room()))
        assertEquals(0, mic.spotter.resets)
        takes.teaching = true
        repeat(3) { assertTrue(mic.pass(room())) }
        assertEquals(1, mic.spotter.resets)
        assertEquals(1, mic.changes)
        takes.end()
        assertFalse(mic.pass(room()))
        assertEquals(2, mic.spotter.resets)
        assertEquals(2, mic.changes)
    }

    @Test
    fun aTappedTakeIsWhatWasSaidWithItsPreRoll() = runBlocking {
        val takes = TeachTakes()
        val mic = Mic(takes)
        takes.teaching = true
        // The owner reads the prompt; then "hey" begins 0.2 s before the tap registers.
        repeat(5) { mic.pass(room()) }
        repeat(2) { mic.pass(speech) }
        val got = async(start = CoroutineStart.UNDISPATCHED) { takes.record(cue = null) }
        repeat(8) { mic.pass(speech) }
        var passes = 0
        while (mic.ended == 0 && passes++ < 50) mic.pass(room(0))
        val audio = got.await()
        assertNotNull(audio)
        // All ten chunks of speech, the two from before the tap among them.
        assertEquals(10 * chunk, audio!!.count { it == 0.5f })
        assertEquals(1, mic.ended)
        assertTrue("the level is shown while the take is heard", mic.hearing >= 8)
    }

    @Test
    fun aSecondTapEndsTheTakeAtOnce() = runBlocking {
        val takes = TeachTakes()
        val mic = Mic(takes)
        takes.teaching = true
        mic.pass(room())
        val got = async(start = CoroutineStart.UNDISPATCHED) { takes.record(cue = null) }
        repeat(12) { mic.pass(speech) }
        assertEquals("still going", 0, mic.ended)
        takes.finish()
        mic.pass(speech)
        assertEquals(13 * chunk, got.await()!!.count { it == 0.5f })
    }

    @Test
    fun nothingSaidIsNoTakeAfterTheWait() = runBlocking {
        val takes = TeachTakes()
        val mic = Mic(takes)
        takes.teaching = true
        mic.pass(room())
        val got = async(start = CoroutineStart.UNDISPATCHED) { takes.record(cue = null) }
        val from = mic.ms
        while (mic.ended == 0 && mic.ms - from < 20_000) mic.pass(room())
        assertNull(got.await())
        assertTrue("${mic.ms - from}", mic.ms - from in TeachTakes.TAP_NO_SPEECH_MS..TeachTakes.TAP_NO_SPEECH_MS + 300)
        assertEquals(1, mic.ended)
    }

    @Test
    fun aCuedTakeLeavesTheToneOut() = runBlocking {
        val takes = TeachTakes()
        val mic = Mic(takes)
        takes.teaching = true
        repeat(10) { mic.pass(room()) }
        // The tone plays for 0.3 s from now; the take may start 0.5 s from now.
        val cueStartsAt = mic.ms * nsPerMs
        val notBefore = (mic.ms + 500) * nsPerMs
        val got = async(start = CoroutineStart.UNDISPATCHED) { takes.record(cue = cueStartsAt to notBefore) }
        // The tone (as loud as speech), then the guard, then the phrase.
        repeat(3) { mic.pass(speech) }
        repeat(2) { mic.pass(room()) }
        repeat(8) { mic.pass(speech) }
        var passes = 0
        while (mic.ended == 0 && passes++ < 50) mic.pass(room(0))
        val audio = got.await()!!
        assertEquals("only the phrase, not the tone", 8 * chunk, audio.count { it == 0.5f })
    }

    @Test
    fun endingTeachingOrStoppingTheLoopGivesTheTakeUp() = runBlocking {
        val takes = TeachTakes()
        val mic = Mic(takes)
        takes.teaching = true
        mic.pass(room())
        val first = async(start = CoroutineStart.UNDISPATCHED) { takes.record(cue = null) }
        repeat(3) { mic.pass(speech) }
        // The loop stopped (stop, restart): the screen asks again.
        takes.cancel()
        assertNull(first.await())
        // Teaching ends with a take in progress.
        val second = async(start = CoroutineStart.UNDISPATCHED) { takes.record(cue = null) }
        mic.pass(speech)
        takes.end()
        assertNull(second.await())
        assertFalse(mic.pass(room()))
        // Not teaching: no take at all.
        assertNull(takes.record(cue = null))
    }

    @Test
    fun aNewTakeGivesUpTheOneBefore() = runBlocking {
        val takes = TeachTakes()
        val mic = Mic(takes)
        takes.teaching = true
        mic.pass(room())
        val first = async(start = CoroutineStart.UNDISPATCHED) { takes.record(cue = null) }
        mic.pass(speech)
        val second = async(start = CoroutineStart.UNDISPATCHED) { takes.record(cue = null) }
        assertNull(first.await())
        assertFalse(second.isCompleted)
        takes.cancel()
        assertNull(second.await())
    }
}
