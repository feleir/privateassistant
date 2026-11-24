package dev.privateassistant.speechcheck

import dev.privateassistant.app.voice.pipeline.AudioRing
import dev.privateassistant.app.voice.pipeline.ListenResult
import dev.privateassistant.app.voice.pipeline.ListeningSession
import dev.privateassistant.app.voice.pipeline.MicRunner
import dev.privateassistant.app.voice.pipeline.SAMPLE_RATE
import dev.privateassistant.app.voice.pipeline.SpeechSegmenter
import dev.privateassistant.app.voice.pipeline.WakeHit
import dev.privateassistant.app.voice.pipeline.WakeSeed
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** The app's voice-loop logic without models: fast, and exact about the corner cases. */
class VoiceLogicTest {
    /** A voice detector scripted by the test. */
    private class FakeSegmenter : SpeechSegmenter {
        var fed = 0
        override var speaking = false
        val pending = ArrayList<IntRange>()
        var onFlush: () -> Unit = {}
        override fun accept(samples: FloatArray) {
            fed += samples.size
        }
        override fun flush() = onFlush()
        override fun drain(): List<IntRange> = ArrayList(pending).also { pending.clear() }
        override fun reset() {
            fed = 0
            speaking = false
            pending.clear()
        }
    }

    private val chunk = FloatArray(1600)

    @Test
    fun aClickThatNeverBecomesASentenceStillEndsListening() {
        val vad = FakeSegmenter()
        val session = ListeningSession(vad, noSpeechMs = 6_000, maxMs = 15_000)
        session.begin(0)
        // A click: the detector reports speech once, and nothing usable ever comes of it.
        vad.speaking = true
        assertEquals(ListenResult.Continue, session.accept(chunk, 100))
        vad.speaking = false
        var t = 100L
        var result: ListenResult = ListenResult.Continue
        while (result == ListenResult.Continue && t < 60_000) {
            t += 100
            result = session.accept(chunk, t)
        }
        assertEquals(ListenResult.NoSpeech, result, "listening must end")
        assertTrue(t in 15_000..15_200, "ended at $t ms, expected at the 15 s cap")
    }

    @Test
    fun aTooShortSegmentAtTheCapEndsWithNoSpeech() {
        val vad = FakeSegmenter()
        val session = ListeningSession(vad, maxMs = 1_000)
        session.begin(0)
        vad.speaking = true
        vad.onFlush = { vad.pending += 0 until 100 }
        for (t in 100L..1_000L step 100) assertEquals(ListenResult.Continue, session.accept(chunk, t))
        assertEquals(ListenResult.NoSpeech, session.accept(chunk, 1_100))
    }

    @Test
    fun silenceEndsListeningAfterTheNoSpeechDelay() {
        val vad = FakeSegmenter()
        val session = ListeningSession(vad, noSpeechMs = 6_000)
        session.begin(0)
        for (t in 100L..6_000L step 100) assertEquals(ListenResult.Continue, session.accept(chunk, t))
        assertEquals(ListenResult.NoSpeech, session.accept(chunk, 6_100))
    }

    @Test
    fun speechInProgressAtTheCapIsUsed() {
        val vad = FakeSegmenter()
        val session = ListeningSession(vad, maxMs = 2_000)
        session.begin(0)
        vad.speaking = true
        vad.onFlush = { vad.pending += 1_600 until vad.fed }
        var result: ListenResult = ListenResult.Continue
        var t = 0L
        while (result == ListenResult.Continue) {
            t += 100
            result = session.accept(chunk, t)
        }
        assertIs<ListenResult.Utterance>(result)
    }

    @Test
    fun theWakePhraseOnItsOwnIsDroppedAndTheCommandAfterItKept() {
        val vad = FakeSegmenter()
        val session = ListeningSession(vad)
        // Seed: 1 s of audio, the wake phrase in its first 0.6 s.
        val seed = FloatArray(SAMPLE_RATE) { if (it < SAMPLE_RATE * 6 / 10) 0.5f else 0f }
        session.begin(0, seed, wakeEnd = SAMPLE_RATE * 7 / 10)
        // The detector reports the wake phrase as a segment of its own (the user paused).
        vad.pending += 0 until SAMPLE_RATE * 6 / 10
        assertEquals(ListenResult.Continue, session.accept(chunk, 100))
        assertFalse(session.heardSpeech, "the wake phrase must not count as the command")
        // Then the command.
        val start = vad.fed
        repeat(10) { session.accept(FloatArray(1600) { 0.3f }, 200L + it * 100) }
        vad.pending += start until vad.fed
        val result = session.accept(chunk, 1_300)
        assertIs<ListenResult.Utterance>(result)
        assertTrue(result.audio.any { it == 0.3f } && result.audio.none { it == 0.5f }, "the utterance is the command only")
    }

    @Test
    fun aCommandRunningOnFromTheWakePhraseKeepsItsStart() {
        val vad = FakeSegmenter()
        val session = ListeningSession(vad)
        val seed = FloatArray(SAMPLE_RATE) { 0.5f }
        session.begin(0, seed, wakeEnd = SAMPLE_RATE / 2)
        // One segment from the wake phrase straight into the command.
        session.accept(chunk, 100)
        vad.pending += 0 until SAMPLE_RATE + 800
        val result = session.accept(chunk, 200)
        assertIs<ListenResult.Utterance>(result)
        assertEquals(seed.size, result.audio.count { it == 0.5f }, "all of the seed is kept")
    }

    @Test
    fun ringKeepsTheMostRecentAudio() {
        val ring = AudioRing(5)
        ring.write(floatArrayOf(1f, 2f, 3f))
        assertContentEquals(floatArrayOf(2f, 3f), ring.last(2))
        ring.write(floatArrayOf(4f, 5f, 6f, 7f))
        assertEquals(5, ring.size)
        assertContentEquals(floatArrayOf(3f, 4f, 5f, 6f, 7f), ring.last(9))
        ring.clear()
        assertEquals(0, ring.last(3).size)
    }

    @Test
    fun seedStartsJustBeforeTheWakePhrase() {
        val ring = AudioRing(WakeSeed.RING)
        ring.write(FloatArray(WakeSeed.RING))
        val seed = WakeSeed.seed(ring, WakeHit(startAgo = SAMPLE_RATE, endAgo = SAMPLE_RATE / 2))
        assertEquals(SAMPLE_RATE + SAMPLE_RATE / 4, seed.audio.size)
        assertTrue(seed.wakeEnd in SAMPLE_RATE / 2..seed.audio.size)
        // Never more than the ring holds.
        assertEquals(WakeSeed.RING, WakeSeed.seed(ring, WakeHit(SAMPLE_RATE * 5, SAMPLE_RATE)).audio.size)
    }

    @Test
    fun wakePhraseIsRemovedFromTheTranscriptFuzzily() {
        val p = "hey computer"
        assertEquals("Turn off the kitchen island.", WakeSeed.strip("Hey computer, turn off the kitchen island.", p))
        assertEquals("Turn off the kitchen.", WakeSeed.strip("Hey, Computer. Turn off the kitchen.", p))
        assertEquals("Turn off the kitchen.", WakeSeed.strip("A computer turn off the kitchen.", p))
        assertEquals("Turn off the kitchen.", WakeSeed.strip("Computer, turn off the kitchen.", p))
        assertEquals("What's the weather?", WakeSeed.strip("Hey computers, what's the weather?", p))
        assertEquals("", WakeSeed.strip("Hey computer.", p))
        // Nothing like the wake phrase: unchanged.
        assertEquals("Turn off the kitchen.", WakeSeed.strip("Turn off the kitchen.", p))
        assertEquals("Pause.", WakeSeed.strip("Pause.", p))
        // A real first word that merely follows the wake phrase is not eaten.
        assertEquals("On the lights.", WakeSeed.strip("Hey computer, on the lights.", p))
        assertEquals("Lights off.", WakeSeed.strip("Hello house, lights off.", "hello house"))
    }

    @Test
    fun repeatedRestartsLeaveExactlyOneMicrophoneLoop() {
        val runner = MicRunner(handOverMs = 5_000)
        val concurrent = AtomicInteger(0)
        val maxConcurrent = AtomicInteger(0)
        val loop: (MicRunner.Run) -> Unit = { run ->
            val now = concurrent.incrementAndGet()
            maxConcurrent.accumulateAndGet(now) { a, b -> maxOf(a, b) }
            try {
                // A loop that, like the microphone's, notices it was replaced within one 100 ms read.
                while (run.current) Thread.sleep(20)
            } finally {
                concurrent.decrementAndGet()
            }
        }
        val started = System.nanoTime()
        var last: MicRunner.Run? = null
        // Wake-phrase chips and the sensitivity slider restart voice many times in a row.
        repeat(30) {
            runner.stop()
            last = runner.start(loop)
        }
        // The caller never waits for the old loop.
        assertTrue((System.nanoTime() - started) / 1_000_000 < 500, "starting must not block")
        Thread.sleep(800)
        assertEquals(1, runner.aliveLoops, "exactly one loop after repeated restarts")
        assertEquals(1, maxConcurrent.get(), "two loops ran at the same time")
        assertTrue(last!!.current && runner.running)
        runner.stop()
        Thread.sleep(200)
        assertEquals(0, runner.aliveLoops)
        assertFalse(runner.running)
    }

    @Test
    fun aSupersededLoopStopsEvenWhenItWasStillStarting() {
        val runner = MicRunner()
        val ran = AtomicInteger(0)
        val first = runner.start { run -> while (run.current) Thread.sleep(10); ran.incrementAndGet() }
        val second = runner.start { run -> while (run.current) Thread.sleep(10); ran.incrementAndGet() }
        assertFalse(first.current)
        assertTrue(second.current)
        runner.stop()
        Thread.sleep(300)
        assertEquals(0, runner.aliveLoops)
    }
}
