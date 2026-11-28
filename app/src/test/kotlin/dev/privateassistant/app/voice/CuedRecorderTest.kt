package dev.privateassistant.app.voice

import dev.privateassistant.app.voice.CuedRecorder.Phase
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The hands-free session ([CuedRecorder]): one tap on Start, a countdown to walk away, then for each take a cue tone, a
 * fixed listening window, and a short pause; a tap anywhere pauses it, and a take with nothing heard is asked for once
 * more with a hint, then given up. On the test's virtual clock.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CuedRecorderTest {
    private fun clip(n: Int) = FloatArray(16_000) { n / 100f }

    private fun TestScope.cues(vararg takes: FloatArray?) = FakeCues(takes.toList(), now = { currentTime })

    @Test
    fun countdownThenForEachTakeACueAWindowAndAPause() = runTest {
        val cues = cues(clip(1), clip(2))
        val states = mutableListOf<CuedRecorder.State>()
        val recorder = CuedRecorder(cues, onState = { states += it })
        val summary = recorder.run(FakeScript(2))

        // Eight soft ticks, one a second, then the cue; the window opens 150 ms after the tone ends (300 ms after it began).
        assertEquals(List(8) { "tick" } + listOf("cue", "record 300", "cue", "record 300"), cues.log)
        assertEquals(
            (8 downTo 1).map { Phase.COUNTDOWN to it } + listOf(Phase.CUE to 0, Phase.LISTENING to 0, Phase.BETWEEN to 0, Phase.CUE to 0, Phase.LISTENING to 0, Phase.DONE to 0),
            states.map { it.phase to it.secondsLeft },
        )
        // 8 s of countdown, two cues and windows, one pause between them.
        assertEquals(8_000L + 2 * (150 + 2_000) + CuedRecorder.Timing().betweenMs, currentTime)
        assertEquals(CuedRecorder.Summary(kept = 2, givenUp = 0, stopped = false), summary)
    }

    @Test
    fun aTapPausesItAndResumingCountsDownAgainForTheSameTake() = runTest {
        val cues = cues(clip(1), clip(2))
        val recorder = CuedRecorder(cues)
        val script = FakeScript(2)
        val run = async { recorder.run(script) }
        advanceTimeBy(8_000 + 150 + 1_000) // a second into the first window
        assertEquals(Phase.LISTENING, recorder.state.value.phase)
        recorder.tap()
        runCurrent()
        // The take in progress is dropped, not handed on, and nothing happens until they resume.
        assertEquals(Phase.PAUSED, recorder.state.value.phase)
        assertEquals(1, cues.cancelledTakes)
        assertTrue(script.received.isEmpty())
        val logged = cues.log.size
        advanceTimeBy(60_000)
        assertEquals(logged, cues.log.size)
        // A tap while paused does not resume: the paused screen has its own buttons.
        recorder.tap()
        runCurrent()
        assertEquals(Phase.PAUSED, recorder.state.value.phase)

        recorder.resume()
        runCurrent()
        assertEquals(Phase.COUNTDOWN, recorder.state.value.phase)
        assertEquals(8, recorder.state.value.secondsLeft)
        val summary = run.await()
        assertEquals(List(8) { "tick" } + listOf("cue", "record 300") + List(8) { "tick" } + listOf("cue", "record 300", "cue", "record 300"), cues.log)
        // The first take is the one asked for after resuming.
        assertEquals(listOf(0.01f, 0.02f), script.received.map { it[0] })
        assertEquals(CuedRecorder.Summary(kept = 2, givenUp = 0, stopped = false), summary)
    }

    @Test
    fun stopEndsItWhilePaused() = runTest {
        val cues = cues(clip(1))
        val recorder = CuedRecorder(cues)
        val script = FakeScript(3)
        val run = async { recorder.run(script) }
        advanceTimeBy(3_000)
        recorder.tap()
        runCurrent()
        assertEquals(Phase.PAUSED, recorder.state.value.phase)
        recorder.stop()
        val summary = run.await()
        assertTrue(summary.stopped)
        assertEquals(Phase.STOPPED, recorder.state.value.phase)
        // Stopped during the countdown: no cue was ever played.
        assertFalse(cues.log.contains("cue"))
        assertTrue(script.received.isEmpty())
    }

    @Test
    fun stopEndsItAtOnceWhileRunning() = runTest {
        val cues = cues(clip(1), clip(2))
        val recorder = CuedRecorder(cues)
        val run = async { recorder.run(FakeScript(2)) }
        advanceTimeBy(8_000 + 150 + 500)
        recorder.stop()
        runCurrent()
        assertTrue(run.isCompleted)
        assertTrue(run.await().stopped)
        assertEquals(1, cues.cancelledTakes)
    }

    @Test
    fun nothingHeardIsAskedForOnceMoreWithAHintThenGivenUp() = runTest {
        val cues = cues(null, null, clip(2))
        val states = mutableListOf<CuedRecorder.State>()
        val recorder = CuedRecorder(cues, onState = { states += it })
        val script = FakeScript(2, why = "I didn't hear anything. Once more, a little louder.")
        val summary = recorder.run(script)
        assertEquals(
            List(8) { "tick" } + listOf("cue", "record 300", "hint I didn't hear anything. Once more, a little louder.", "cue", "record 300", "cue", "record 300"),
            cues.log,
        )
        // The hint is on screen while it is said, and through the retry; the next take starts without it.
        val retry = states.filter { it.phase == Phase.CUE }
        assertEquals(listOf(null, "I didn't hear anything. Once more, a little louder.", null), retry.map { it.notice })
        assertEquals(listOf(false, true, false), retry.map { it.retry })
        assertTrue(states.any { it.phase == Phase.HINT })
        assertEquals(1, script.givenUp)
        assertEquals(CuedRecorder.Summary(kept = 1, givenUp = 1, stopped = false), summary)
    }

    @Test
    fun aRetryThatIsHeardIsKept() = runTest {
        val cues = cues(null, clip(1))
        val script = FakeScript(1)
        val summary = CuedRecorder(cues).run(script)
        assertEquals(0, script.givenUp)
        assertEquals(listOf(0.01f), script.received.map { it[0] })
        assertEquals(CuedRecorder.Summary(kept = 1, givenUp = 0, stopped = false), summary)
    }

    /** Scoring gets each take as the recorder gave it: the very same samples, nothing added or cut on the way. */
    @Test
    fun everyTakeReachesTheScriptExactlyAsRecorded() = runTest {
        val takes = listOf(clip(1), clip(2), clip(3))
        val script = FakeScript(3)
        CuedRecorder(FakeCues(takes, now = { currentTime })).run(script)
        assertEquals(3, script.received.size)
        for (i in takes.indices) assertSame(takes[i], script.received[i])
    }
}
