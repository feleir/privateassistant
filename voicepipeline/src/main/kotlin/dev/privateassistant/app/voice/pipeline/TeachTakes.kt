package dev.privateassistant.app.voice.pipeline

import kotlinx.coroutines.CompletableDeferred

/**
 * Teaching the wake phrase (Settings → Voice → Teach it your voice): while [teaching], the voice loop keeps the microphone
 * on but does not listen for the wake phrase, and [record] gets one take from the same audio the detector hears: started
 * by a tap ([TapTake]) or by a cue tone ([CuedTake]). The teaching screen's side ([record], [finish], [cancel], [end])
 * is called from any thread; the microphone thread hears the takes through its [Loop] ([loop]).
 */
class TeachTakes {
    /** True while the teaching screen is open: the wake phrase is not listened for. */
    @Volatile var teaching = false

    // The take wanted, completed by the microphone thread with what was said (null: nothing, or given up).
    @Volatile private var take: CompletableDeferred<FloatArray?>? = null

    // A second tap on the teaching screen: the take in progress ends with what was said (TapTake).
    @Volatile private var finishWanted = false

    // Teaching from where you stand (CuedTake): when the cue tone began, and the first moment after it that may be in the
    // take (System.nanoTime). Null for a take started by a tap. Set before [take], so the loop reads the pair that goes with it.
    @Volatile private var cue: Pair<Long, Long>? = null

    /** Teaching is over: the take in progress, if any, ends with nothing. */
    fun end() {
        teaching = false
        take?.complete(null)
        take = null
    }

    /**
     * One take, from a tap ([cue] null) or a cue tone ([cue]: when the tone began, and the first moment after it that may
     * be in the take, System.nanoTime). Null when not teaching, when nothing was said in time, or when it was given up.
     */
    suspend fun record(cue: Pair<Long, Long>?): FloatArray? {
        if (!teaching) return null
        finishWanted = false
        val wanted = CompletableDeferred<FloatArray?>()
        take?.complete(null)
        this.cue = cue
        take = wanted
        return wanted.await()
    }

    /** The second tap: the take being recorded ends now with what was said. */
    fun finish() {
        if (take != null) finishWanted = true
    }

    /** Ends the take being recorded, if any, with nothing: the screen asked for it again, or the loop stopped. */
    fun cancel() {
        take?.complete(null)
    }

    /**
     * The microphone thread's side for one run of the voice loop: [wake] is its wake phrase spotter (reset when teaching
     * starts or stops, so nothing heard while teaching counts towards a wake), [vad] its voice detection. [hearing] is
     * called with each chunk of a take being recorded, before it is heard, and [ended] once the take is over (for the
     * level on screen); [now] is the wall clock the tapped takes run on.
     */
    fun loop(
        wake: WakeSpotter,
        vad: SpeechSegmenter,
        hearing: (FloatArray) -> Unit = {},
        ended: () -> Unit = {},
        now: () -> Long = System::currentTimeMillis,
    ): Loop = Loop(wake, vad, hearing, ended, now)

    inner class Loop internal constructor(
        private val wake: WakeSpotter,
        vad: SpeechSegmenter,
        private val hearing: (FloatArray) -> Unit,
        private val ended: () -> Unit,
        private val now: () -> Long,
    ) {
        // A take started by a tap, with a short pre-roll: the same voice detection, and short.
        private val tapTake = TapTake(vad, noSpeechMs = TAP_NO_SPEECH_MS, maxMs = TAP_MAX_MS)

        // A take started by a cue tone (teaching from where you stand): the same voice detection and cut, the tone left out.
        private val cuedTake = CuedTake(vad)
        private var cued = false
        private var taking: CompletableDeferred<FloatArray?>? = null
        private var wasTeaching = false

        /**
         * Whether the loop is teaching this time round. When that has just changed, the spotter and the takes start
         * afresh, and [changed] lets the loop clear its own audio; once teaching stops, a take in progress ends with nothing.
         */
        fun teachingNow(changed: () -> Unit): Boolean {
            val on = teaching
            if (on != wasTeaching) {
                wasTeaching = on
                wake.reset()
                changed()
                tapTake.reset()
                cuedTake.reset()
                if (!on) {
                    taking?.complete(null)
                    taking = null
                }
            }
            return on
        }

        /** A chunk heard while teaching, read at [readAt] (System.nanoTime): the pre-roll between takes, or the take. */
        fun hear(samples: FloatArray, readAt: Long) {
            if (taking == null) take?.let { wanted ->
                taking = wanted
                val given = cue
                cued = given != null
                if (given != null) cuedTake.start(cueStartsAt = given.first, notBefore = given.second) else tapTake.start(now())
            }
            val current = taking
            if (current == null) {
                // Waiting for the tap or the cue: only the pre-roll is kept.
                tapTake.idle(samples)
                cuedTake.idle(samples, readAt)
                return
            }
            hearing(samples)
            val finish = finishWanted
            if (finish) finishWanted = false
            val result = if (cued) cuedTake.accept(samples, readAt) else tapTake.accept(samples, now(), finish)
            when (result) {
                ListenResult.Continue -> {}
                ListenResult.NoSpeech -> current.complete(null)
                is ListenResult.Utterance -> current.complete(result.audio)
            }
            if (current.isCompleted) {
                taking = null
                if (take === current) take = null
                ended()
            }
        }
    }

    companion object {
        /** A tapped take: how long to wait for speech, and the longest it may run. */
        const val TAP_NO_SPEECH_MS = 8000L
        const val TAP_MAX_MS = 10_000L
    }
}
