package dev.privateassistant.app.voice.pipeline

/**
 * One take for "Teach it your voice", started by a tap rather than by open-ended listening. Between takes the
 * microphone audio only fills a short ring ([idle]); [start] (the tap) begins the take with the last [PRE_ROLL] of it,
 * so a phrase begun a moment before the tap registers is not clipped. The take then ends as listening does, at the
 * speaker's pause, with nothing heard after [noSpeechMs], or at [maxMs]; or when [accept] is told to [finish] (a second
 * tap), with what was said so far. The utterance is cut from the recording with the same room either side as
 * listening ([ListeningSession.widen]), so the takes sound exactly like what the detector and the catch-up pass hear.
 */
class TapTake(vad: SpeechSegmenter, noSpeechMs: Long, maxMs: Long) {
    private val session = ListeningSession(vad, noSpeechMs = noSpeechMs, maxMs = maxMs)
    private val ring = AudioRing(PRE_ROLL)

    /** Microphone audio while no take is being recorded: only the last [PRE_ROLL] is kept. */
    fun idle(samples: FloatArray) = ring.write(samples)

    /** The tap: the take starts with the pre-roll, and the ring starts afresh for the next one. */
    fun start(now: Long) {
        session.begin(now, ring.last(PRE_ROLL))
        ring.clear()
    }

    /** Audio during the take; [finish] (a second tap) ends it now. Continue until it is over. */
    fun accept(samples: FloatArray, now: Long, finish: Boolean = false): ListenResult {
        val r = session.accept(samples, now)
        if (r != ListenResult.Continue || !finish) return r
        return session.finish()
    }

    fun reset() = ring.clear()

    companion object {
        /** Audio from before the tap that a take starts with: 0.3 s, as much as listening keeps before speech. */
        const val PRE_ROLL = SAMPLE_RATE * 3 / 10
    }
}
