package dev.privateassistant.app.voice.pipeline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sqrt

/**
 * The catch-up pass for the spotter's blind slot (docs/WAKE-WORD.md). The real spotter (sherpa-onnx 1.13.8) misses a
 * phrase whose speech starts 1.4-1.6 s into a stretch of silence, every 1.6 s; [BlindSpotter] behaves the same way, so
 * these tests fail without the catch-up pass. voice-lab/kws_dead_zone.py measures the real model.
 */
class WakeCatchUpTest {
    private val chunk = SAMPLE_RATE / 10

    private fun quiet(chunks: Int) = List(chunks) { FloatArray(chunk) { 0.001f } }

    private fun voice(chunks: Int) = List(chunks) { FloatArray(chunk) { i -> if (i % 2 == 0) 0.3f else -0.3f } }

    /**
     * A spotter stream with the real one's blind slot: a phrase (6 or more chunks of voice, then 3 quiet ones) is heard
     * unless its first chunk starts in the last 0.2 s of a 1.6 s period of the stream's time. After a wake it starts
     * afresh, as WakeDetector does.
     */
    private class BlindSpotter : WakeSpotter {
        private val chunk = SAMPLE_RATE / 10
        var fed = 0
        private var onset = -1
        private var voiced = 0
        private var quietAfter = 0

        override fun accept(samples: FloatArray): WakeHit? {
            val loud = sqrt(samples.fold(0.0) { s, v -> s + v * v } / samples.size) > 0.05
            fed += samples.size
            if (loud) {
                if (voiced == 0) onset = fed - samples.size
                voiced++
                quietAfter = 0
                return null
            }
            if (voiced == 0) return null
            if (++quietAfter < 3) return null
            val start = onset
            val long = voiced >= 6
            voiced = 0
            quietAfter = 0
            val period = (SAMPLE_RATE * 16) / 10
            val blind = start % period >= SAMPLE_RATE * 14 / 10
            if (!long || blind) return null
            val hit = WakeHit(startAgo = fed - start, endAgo = 3 * chunk)
            reset()
            return hit
        }

        override fun reset() {
            fed = 0
            onset = -1
            voiced = 0
            quietAfter = 0
        }
    }

    /** The second look: a fresh [BlindSpotter] over just this audio, then 0.6 s of silence; where the phrase is, from its end. */
    private fun freshCheck(calls: MutableList<Int> = mutableListOf()): (FloatArray) -> WakeHit? = { audio ->
        calls += audio.size
        val s = BlindSpotter()
        var found: WakeHit? = null
        var i = 0
        val padded = audio + FloatArray(chunk * 6)
        while (i < padded.size && found == null) {
            s.accept(padded.copyOfRange(i, minOf(i + chunk, padded.size)))?.let { hit ->
                // The spotter counts back from what it has been fed; the caller counts back from the end of the audio.
                val beyond = audio.size - (i + chunk)
                found = WakeHit(startAgo = hit.startAgo + beyond, endAgo = (hit.endAgo + beyond).coerceAtLeast(0))
            }
            i += chunk
        }
        found
    }

    /** Silero as the idle loop runs it, simplified: speech is a loud chunk; a stretch closes after 7 quiet chunks (0.7 s). */
    private class EnergySegmenter : SpeechSegmenter {
        private val chunk = SAMPLE_RATE / 10
        private var fed = 0
        private var start = -1
        private var lastLoudEnd = 0
        private var quiet = 0
        private val done = ArrayList<IntRange>()
        override val speaking: Boolean get() = start >= 0

        override fun accept(samples: FloatArray) {
            val loud = sqrt(samples.fold(0.0) { s, v -> s + v * v } / samples.size) > 0.05
            fed += samples.size
            if (loud) {
                if (start < 0) start = fed - samples.size
                lastLoudEnd = fed
                quiet = 0
            } else if (start >= 0 && ++quiet >= 7) {
                done += start until lastLoudEnd
                start = -1
                quiet = 0
            }
        }

        override fun flush() {}

        override fun drain(): List<IntRange> = ArrayList(done).also { done.clear() }

        override fun reset() {
            fed = 0
            start = -1
            quiet = 0
            done.clear()
        }
    }

    private class Run(val spotterHit: Boolean, val seed: WakeSeed.Seed?)

    /** The idle loop: the spotter first, the catch-up pass only for audio the spotter did not wake on. */
    private fun idle(audio: List<FloatArray>, catchUp: WakeCatchUp, spotter: WakeSpotter = BlindSpotter()): Run {
        for (piece in audio) {
            if (spotter.accept(piece) != null) return Run(true, null)
            catchUp.accept(piece)?.let { return Run(false, it) }
        }
        return Run(false, null)
    }

    /** The regression: a phrase started 1.45 s after silence is missed by the spotter, and found by the second look. */
    @Test
    fun aPhraseInTheBlindSlotIsCaughtByTheSecondLook() {
        val audio = quiet(14) + quiet(1).map { FloatArray(chunk / 2) { 0.001f } } + voice(9) + quiet(12)
        // Without the catch-up pass the spotter alone hears nothing: the slot is real in this fake as on the tablet.
        val alone = BlindSpotter()
        assertTrue(audio.none { alone.accept(it) != null })
        val catchUp = WakeCatchUp(EnergySegmenter(), freshCheck())
        val run = idle(audio, catchUp)
        assertTrue("the spotter misses it", !run.spotterHit)
        assertNotNull("the second look finds it", run.seed)
        val seed = run.seed!!
        assertEquals(1, catchUp.caught)
        // The seed covers the phrase, which ended before the seed's wake end (so listening drops it, keeps what follows).
        assertTrue("seed ${seed.audio.size}, wake end ${seed.wakeEnd}", seed.wakeEnd in 1..seed.audio.size)
        val phraseInSeed = seed.audio.count { kotlin.math.abs(it) > 0.2f }
        assertEquals(9 * chunk, phraseInSeed)
    }

    /** Outside the slot the spotter wakes by itself, and the second look is never needed. */
    @Test
    fun outsideTheSlotTheSpotterWakesAndNothingIsCheckedAgain() {
        val calls = mutableListOf<Int>()
        val catchUp = WakeCatchUp(EnergySegmenter(), freshCheck(calls))
        val run = idle(quiet(20) + voice(9) + quiet(12), catchUp)
        assertTrue(run.spotterHit)
        assertTrue(calls.isEmpty())
    }

    /** Talk longer than a wake phrase is not looked at again: that is conversation, and it costs nothing. */
    @Test
    fun longTalkIsNotCheckedAgain() {
        val calls = mutableListOf<Int>()
        val catchUp = WakeCatchUp(EnergySegmenter(), freshCheck(calls))
        idle(quiet(15) + voice(40) + quiet(12), catchUp, spotter = object : WakeSpotter {
            override fun accept(samples: FloatArray): WakeHit? = null
            override fun reset() {}
        })
        assertTrue(calls.isEmpty())
        assertEquals(0, catchUp.checks)
    }

    /** A short stretch that is not the phrase is looked at once and wakes nothing. */
    @Test
    fun aShortNoiseIsCheckedOnceAndWakesNothing() {
        val catchUp = WakeCatchUp(EnergySegmenter(), { null })
        val run = idle(quiet(15) + voice(7) + quiet(12), catchUp, spotter = object : WakeSpotter {
            override fun accept(samples: FloatArray): WakeHit? = null
            override fun reset() {}
        })
        assertNull(run.seed)
        assertEquals(1, catchUp.checks)
        assertEquals(0, catchUp.caught)
    }

    /** The second look starts 0.3 s before the speech, so the fresh stream never starts inside the slot. */
    @Test
    fun theSecondLookStartsJustBeforeTheSpeech() {
        val calls = mutableListOf<Int>()
        val catchUp = WakeCatchUp(EnergySegmenter(), freshCheck(calls))
        idle(quiet(14) + quiet(1).map { FloatArray(chunk / 2) { 0.001f } } + voice(9) + quiet(12), catchUp)
        // 0.3 s before, the 0.9 s phrase, and the 0.7 s of silence that closed the stretch.
        assertEquals(listOf(3 * chunk + 9 * chunk + 7 * chunk), calls)
    }

    /** After a reset (the microphone restarted, a wake was taken) nothing heard before it is looked at again. */
    @Test
    fun aResetForgetsWhatCameBefore() {
        val calls = mutableListOf<Int>()
        val segmenter = EnergySegmenter()
        val catchUp = WakeCatchUp(segmenter, freshCheck(calls))
        val never = object : WakeSpotter {
            override fun accept(samples: FloatArray): WakeHit? = null
            override fun reset() {}
        }
        idle(quiet(10) + voice(8), catchUp, never)
        catchUp.reset()
        idle(quiet(12), catchUp, never)
        assertTrue(calls.isEmpty())
    }
}
