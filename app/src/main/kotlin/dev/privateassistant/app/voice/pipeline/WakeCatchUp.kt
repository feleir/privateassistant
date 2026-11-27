package dev.privateassistant.app.voice.pipeline

// Plain Kotlin with no Android or speech-library types, like the rest of the pipeline.

/**
 * A second look for the wake phrase when the always-on spotter missed it (docs/WAKE-WORD.md, "The spotter's blind
 * slot"). sherpa-onnx's keyword spotter resets its own stream after 1.5 s of silence, and a phrase whose speech starts
 * just before such a reset is lost: in a quiet room that is a 0.2 s slot every 1.6 s, about one wake in eight.
 *
 * Fed the same microphone audio as the spotter while the tablet waits for the wake phrase. Voice detection
 * ([segmenter], the idle loop's Silero) closes each stretch of speech; a stretch as long as a wake phrase
 * ([shortest]-[longest]) is run, from [lead] before its start, through [check]: a fresh spotter stream over just that
 * audio. A stream that starts just before the speech is never in the slot. [check] reports where the phrase is,
 * counted back from the end of the audio it was given, which is also the newest audio fed here, so the returned
 * [WakeSeed.Seed] starts listening exactly as a wake from the spotter does. The voice loop calls this only for audio
 * the spotter has not woken on (a wake leaves the waiting state), and never while the tablet talks.
 */
class WakeCatchUp(
    private val segmenter: SpeechSegmenter,
    private val check: (FloatArray) -> WakeHit?,
    private val shortest: Int = SAMPLE_RATE * 2 / 5,
    private val longest: Int = SAMPLE_RATE * 3,
    private val lead: Int = SAMPLE_RATE * 3 / 10,
) {
    // The longest stretch, its lead, the voice detector's 0.7 s of silence before it closes the stretch, and room to spare.
    private val ring = AudioRing(SAMPLE_RATE * 6)
    private var fed = 0L

    /** Stretches looked at again, and wakes found that way, since the voice loop started (counts for the log). */
    var checks = 0
        private set
    var caught = 0
        private set

    /** Feeds audio the spotter did not wake on; a seed for listening when a second look finds the phrase. */
    fun accept(samples: FloatArray): WakeSeed.Seed? {
        ring.write(samples)
        fed += samples.size
        segmenter.accept(samples)
        for (segment in segmenter.drain()) {
            val length = segment.last - segment.first + 1
            if (length < shortest || length > longest) continue
            val back = fed - maxOf(0L, segment.first.toLong() - lead)
            if (back > ring.size) continue
            checks++
            val hit = check(ring.last(back.toInt())) ?: continue
            caught++
            return WakeSeed.seed(ring, hit)
        }
        return null
    }

    /** Forgets what was heard: whenever the spotter starts afresh (the voice detector is shared with listening). */
    fun reset() {
        ring.clear()
        fed = 0
        segmenter.reset()
    }
}
