package dev.privateassistant.app.voice.pipeline

/**
 * One take started by a cue tone rather than a tap (teaching from where you stand, [CuedRecorder]), on the microphone's
 * own clock (System.nanoTime, as the voice loop reads it). The tone and its echo are never in the take, and the take is
 * cut exactly as a tap's ([TapTake]) is:
 *
 * - **Before the window**, the last [PRE_ROLL] of what was heard before the cue began: room sound only, as a tap's
 *   pre-roll is. The tone itself and the guard after it ([Cue.endsAt] to `notBefore`) are left out.
 * - **The window** opens at `notBefore` and runs as a tap's take does ([ListeningSession]), only shorter: it ends at the
 *   speaker's pause, with nothing heard after [WINDOW_MS], or at [MAX_MS] if they (or the TV) are still talking.
 * - **The cut** is the same as listening's ([ListeningSession.widen]): 0.3 s before the speech, 0.2 s after. So a take
 *   said the moment the tone ends gets its lead from just before the cue, as a quick start gets it from the pre-roll.
 *
 * A sample's time is worked out from when its chunk was read: a chunk read at `readAt` holds the chunk's length of audio
 * up to `readAt`, 1/16000 s a sample. The real moment is a little earlier still (the input latency), which errs on the
 * safe side at the start of the tone and is covered by the guard at its end ([CuedRecorder.Timing.guardMs]).
 */
class CuedTake(vad: SpeechSegmenter, windowMs: Long = WINDOW_MS, maxMs: Long = MAX_MS) {
    /** When a cue tone began to play and when its last sample reached the speaker, in System.nanoTime. */
    data class Cue(val startsAt: Long, val endsAt: Long)

    private class Piece(val samples: FloatArray, val from: Long)

    private val session = ListeningSession(vad, noSpeechMs = windowMs, maxMs = maxMs)

    // What the microphone heard while no take was recorded, with when: the last HISTORY of it.
    private val history = ArrayDeque<Piece>()
    private var historySize = 0
    private var notBefore = 0L
    private var started = false

    /** Microphone audio while no take is being recorded, read at [readAt]. */
    fun idle(samples: FloatArray, readAt: Long) {
        history.addLast(Piece(samples.copyOf(), readAt - samples.size * NS_PER_SAMPLE))
        historySize += samples.size
        while (history.size > 1 && historySize - history.first().samples.size >= HISTORY) historySize -= history.removeFirst().samples.size
    }

    /**
     * The take is wanted: its pre-roll is what was heard before [cueStartsAt], and the window opens at [notBefore] (after
     * the tone and its echo). Audio already read after [notBefore] is the start of the window.
     */
    fun start(cueStartsAt: Long, notBefore: Long) {
        this.notBefore = notBefore
        val before = ArrayList<FloatArray>()
        val after = ArrayList<FloatArray>()
        for (p in history) {
            before += p.samples.copyOfRange(0, firstAtOrAfter(p, cueStartsAt))
            after += p.samples.copyOfRange(firstAtOrAfter(p, notBefore), p.samples.size)
        }
        history.clear()
        historySize = 0
        val preRoll = join(before).let { it.copyOfRange(maxOf(0, it.size - PRE_ROLL), it.size) }
        session.begin(notBefore / NS_PER_MS, preRoll + join(after))
        started = true
    }

    /** Audio during the take, read at [readAt]; only what was heard from `notBefore` on counts. Continue until it is over. */
    fun accept(samples: FloatArray, readAt: Long): ListenResult {
        if (!started) return ListenResult.NoSpeech
        val piece = Piece(samples, readAt - samples.size * NS_PER_SAMPLE)
        val from = firstAtOrAfter(piece, notBefore)
        if (from >= samples.size) return ListenResult.Continue
        val r = session.accept(if (from == 0) samples else samples.copyOfRange(from, samples.size), readAt / NS_PER_MS)
        if (r != ListenResult.Continue) started = false
        return r
    }

    fun reset() {
        history.clear()
        historySize = 0
        started = false
    }

    private fun firstAtOrAfter(p: Piece, t: Long): Int {
        if (t <= p.from) return 0
        return ((t - p.from + NS_PER_SAMPLE - 1) / NS_PER_SAMPLE).toInt().coerceAtMost(p.samples.size)
    }

    private fun join(parts: List<FloatArray>): FloatArray {
        val out = FloatArray(parts.sumOf { it.size })
        var at = 0
        for (p in parts) {
            p.copyInto(out, at)
            at += p.size
        }
        return out
    }

    companion object {
        /** How long the window waits for speech: about 3 s, time to hear the tone and start. */
        const val WINDOW_MS = 3_000L

        /** Speech still going at the end of the window (the TV) is cut here, so a take never exceeds TeachFlow's 4 s. */
        const val MAX_MS = 3_500L

        /** As much room sound before the window as a tap's take starts with. */
        const val PRE_ROLL = TapTake.PRE_ROLL

        private const val HISTORY = SAMPLE_RATE * 2
        private const val NS_PER_SAMPLE = 1_000_000_000L / SAMPLE_RATE
        private const val NS_PER_MS = 1_000_000L
    }
}
