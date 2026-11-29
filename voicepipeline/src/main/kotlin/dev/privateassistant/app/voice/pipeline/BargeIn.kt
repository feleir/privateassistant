package dev.privateassistant.app.voice.pipeline

import java.util.Locale
import kotlin.math.sqrt

// "Let me interrupt it" (Settings → Voice → Speech): speaking, or saying the wake phrase, while the tablet talks stops it
// and starts listening. Plain Kotlin like the rest of this module, so it is tested with synthetic audio (BargeInTest) and
// can run in speechcheck. docs/SPEECH.md, "Interrupting the tablet", has the design and the measurements behind the numbers.

/** Settings → Voice → Speech → "Let me interrupt it": what interrupts it by voice. A tap always does. Saved by [key]. */
enum class InterruptBy(val key: String) {
    /** Anyone starting to talk over it (and the wake phrase too). */
    SPEAKING("speaking"),

    /** Only the wake phrase, as before this choice existed. */
    WAKE_PHRASE("wake"),
    ;

    companion object {
        /** What the owner asked for: talking over it stops it, with no wake phrase and no tap. */
        val DEFAULT = SPEAKING

        fun fromKey(key: String?): InterruptBy = entries.firstOrNull { it.key == key } ?: DEFAULT
    }
}

/**
 * The bar a voice must clear while the tablet talks, stricter than when it is quiet. The tablet's own voice comes back
 * through its microphone (after the echo canceller, if the tablet's works with our playback), so the detectors hear speech
 * all the time it talks, some of it about computers. Protections:
 *
 * 1. **A higher score for the wake phrase.** Every wake line's threshold is raised to [threshold] of it.
 * 2. **Louder than the echo.** The phrase, or the speech, must be [echoRatio] times louder (RMS) than the median level
 *    the microphone heard in the [floorChunks] tenths of a second before it, i.e. the tablet's echo. A wake made of the
 *    tablet's own voice is at the echo's level; a person talking over it adds to it. With fewer than [minFloorChunks]
 *    heard (it has only just started talking), nothing interrupts by voice; a tap still does.
 * 3. **For speech without the wake phrase: a person, not a noise.** The voice detector (Silero) must call it speech for
 *    [speechMinSeconds] without a break, it must be at least [minSpeechLevel] loud (for when the echo is nothing, as on
 *    the tablet), and most of it must be that loud, not one bang.
 *
 * Internal: tuned from the tablet test's log lines (docs/TESTING.md, "Interrupting the tablet"), not a setting.
 */
data class BargeInBar(
    val thresholdScale: Float,
    val minThreshold: Float,
    val maxThreshold: Float,
    val echoRatio: Float,
    val floorChunks: Int,
    val minFloorChunks: Int,
    /** The barge-in voice detector's `minSpeechDuration`: speech for this long, every 32 ms window of it, before it counts. */
    val speechMinSeconds: Float = 0.3f,
    /** RMS speech must reach to interrupt whatever the echo; 0.01 is "rms x1000 10" in the log. */
    val minSpeechLevel: Float = 0.01f,
) {
    /** A wake line's bar while the tablet talks, from its usual bar [t]. */
    fun threshold(t: Float): Float = (t * thresholdScale).coerceAtLeast(minThreshold).coerceAtMost(maxThreshold).coerceAtLeast(t)

    companion object {
        /**
         * From the Mac measurements with the bundled models (docs/SPEECH.md, "Interrupting the tablet"). Cori reading 25
         * long answers (a third about computers, some with "hey" in them) never fired the wake lines at any bar, even with
         * no echo cancelling at all, so the stricter score costs little safety and is kept modest: 0.25 becomes 0.35, which
         * still caught all six of the owner's takes recorded on the tablet. Where "hey computer" said over Cori was caught
         * at all (her voice 10 dB or more below it), the phrase was at least 2.5 times the echo's level; Cori saying the
         * phrase herself (an answer quoting it, which does fire the detector) was at 0.85–1.48.
         *
         * Speech: Silero at 0.3 s never took a synthetic cough (150–500 ms) for speech, where 0.15 s and 0.25 s took
         * every one; every request of two words or more from four voices counted 400–600 ms after it began (one at
         * 900 ms). One short word on its own ("stop", "wait") mostly does not: say a little more, or the wake phrase.
         * The floor: the tablet's echo measured 0 while it talked, the room after answers 0–2 (once 16, a bang); a
         * person talking across a kitchen is well above 10.
         */
        val DEFAULT = BargeInBar(
            thresholdScale = 1.4f,
            minThreshold = 0.35f,
            maxThreshold = 0.6f,
            echoRatio = 2.0f,
            floorChunks = 15,
            minFloorChunks = 3,
            speechMinSeconds = 0.3f,
            minSpeechLevel = 0.01f,
        )
    }
}

/** The wake detector's keyword file at the stricter bar: each line's `#threshold` raised by [BargeInBar.threshold]. */
object BargeInKeywords {
    private val bar = Regex("#([0-9]*\\.?[0-9]+)")

    fun stricter(file: String, b: BargeInBar): String = file.lines().joinToString("\n") { line ->
        bar.replace(line) { m -> "#" + String.format(Locale.ROOT, "%.4f", b.threshold(m.groupValues[1].toFloat())) }
    }
}

/** The wake phrase spotter as [BargeIn] needs it: the app's detector at the stricter bar, or a fake in tests. */
interface WakeSpotter {
    /** Feeds audio; where the wake phrase was when it has just been heard, else null. */
    fun accept(samples: FloatArray): WakeHit?

    fun reset()
}

/**
 * Listens for the wake phrase ([spotter], the detector at the stricter score) and for someone talking ([speech], a voice
 * detector set to [BargeInBar.speechMinSeconds]; null listens for the wake phrase only) while the tablet talks, at [bar].
 * Fed every chunk the microphone hears from the moment the tablet starts talking ([begin]). Keeps the last seconds of
 * audio and the level of each 100 ms, so what is heard can be checked against the echo just before it and the request can
 * start where the voice did. Counts what it heard, for the log (numbers only, never audio or words).
 */
class BargeIn(private val bar: BargeInBar, private val spotter: WakeSpotter, private val speech: SpeechSegmenter? = null) {
    /**
     * A voice cleared the bar: [seed] is the start of the request, from the phrase or the speech on. [phrase] is its
     * level, [echo] the echo's before it. By speech ([bySpeech]), [ms] is how long it had been talking when it stopped.
     */
    class Interrupt(val seed: WakeSeed.Seed, val phrase: Float, val echo: Float, val bySpeech: Boolean = false, val ms: Int = 0) {
        val ratio: Float get() = if (echo > 0f) phrase / echo else Float.POSITIVE_INFINITY
    }

    private val ring = AudioRing(RING)
    private val levels = FloatArray(LEVELS)
    private val ends = LongArray(LEVELS)
    private var count = 0
    private var fed = 0L
    private var wasSpeech = false

    /** Wakes heard at the stricter score while it talked, since [begin]. */
    var heard = 0
        private set

    /** Of those, too quiet against the echo (the tablet itself, or a voice too far away). */
    var tooQuiet = 0
        private set

    /** Of those, too soon after it started talking for an echo level to be known. */
    var tooSoon = 0
        private set

    /** Times the voice detector heard enough speech to be a person, since [begin]; each is judged by its level. */
    var speechHeard = 0
        private set

    /** Of those, below [BargeInBar.minSpeechLevel]: the tablet's faint leftovers, or a voice far off. */
    var speechTooSoft = 0
        private set

    /** Of those, too quiet against the echo: the tablet itself (or a steady TV), at its own level. */
    var speechTooQuiet = 0
        private set

    /** Of those, loud for only a moment of it: a bang the detector took for speech. */
    var speechTooShort = 0
        private set

    /** Of those, too soon after it started talking for an echo level to be known. */
    var speechTooSoon = 0
        private set

    var interrupts = 0
        private set

    // For the log line: the loudest phrase-to-echo ratio of a wake that did not interrupt, and of speech that did not.
    private var bestRejected = 0f
    private var bestSpeechRatio = 0f
    private var loudestTooSoft = 0f

    /** The tablet has started talking (an answer, or its next part after a pause): forget what was heard before. */
    fun begin() {
        spotter.reset()
        speech?.reset()
        wasSpeech = false
        ring.clear()
        count = 0
        fed = 0
        heard = 0
        tooQuiet = 0
        tooSoon = 0
        speechHeard = 0
        speechTooSoft = 0
        speechTooQuiet = 0
        speechTooShort = 0
        speechTooSoon = 0
        interrupts = 0
        bestRejected = 0f
        bestSpeechRatio = 0f
        loudestTooSoft = 0f
    }

    /** The median level of the last chunks heard, the echo of the tablet's voice; 0 before any. */
    val echoLevel: Float get() = floorBefore(fed)?.first ?: 0f

    /**
     * One chunk heard while the tablet talks. An [Interrupt] when the wake phrase was heard ([wake]: listened for) or
     * someone started talking ([speech]: listened for, with a voice detector), and it cleared the bar.
     */
    fun accept(samples: FloatArray, wake: Boolean = true, speech: Boolean = true): Interrupt? {
        if (samples.isEmpty()) return null
        ring.write(samples)
        fed += samples.size
        val i = count % LEVELS
        levels[i] = rms(samples, 0, samples.size)
        ends[i] = fed
        count++
        if (speech) this.speech?.let { vad -> hearSpeech(vad, samples)?.let { return it } }
        if (!wake) return null
        val hit = spotter.accept(samples) ?: return null
        heard++
        val phraseStart = fed - hit.startAgo
        val floor = floorBefore(phraseStart)
        if (floor == null || floor.second < bar.minFloorChunks) {
            tooSoon++
            return null
        }
        val echo = floor.first
        val length = minOf(hit.startAgo, ring.size)
        val audio = ring.last(length)
        // The phrase: from its start to a little after its last piece starts (the detector reports that piece's start).
        val phraseEnd = (length - (hit.endAgo - PIECE)).coerceIn(1, length)
        val phrase = rms(audio, 0, phraseEnd)
        if (phrase < echo * bar.echoRatio) {
            tooQuiet++
            bestRejected = maxOf(bestRejected, if (echo > 0f) phrase / echo else 0f)
            return null
        }
        interrupts++
        // After the phrase, what is no louder than the echo bar is the tablet still talking until it was stopped: silenced,
        // so the recogniser never hears it. Words said in the same breath are louder and stay.
        silenceEcho(audio, phraseEnd, echo * bar.echoRatio)
        val wakeEnd = (length - hit.endAgo + WAKE_TAIL).coerceIn(0, length)
        return Interrupt(WakeSeed.Seed(audio, wakeEnd), phrase, echo)
    }

    /**
     * The voice detector's side: it says speech only once it has heard [BargeInBar.speechMinSeconds] of it without a
     * break. Then, and only then, the sound is judged: loud enough ([BargeInBar.minSpeechLevel]), louder than the echo, and
     * loud through most of it. Refused, the detector starts over, so speech that goes on is judged again a moment later
     * (a person who starts talking over the TV's voice).
     */
    private fun hearSpeech(vad: SpeechSegmenter, samples: FloatArray): Interrupt? {
        vad.accept(samples)
        // Finished stretches of speech are not needed here; dropped so they do not pile up.
        vad.drain()
        val now = vad.speaking
        val onset = now && !wasSpeech
        wasSpeech = now
        if (!onset) return null
        speechHeard++
        val hit = judgeSpeech()
        if (hit == null) {
            vad.reset()
            wasSpeech = false
        }
        return hit
    }

    private fun judgeSpeech(): Interrupt? {
        val newest = count - 1
        // The echo: the median level before the speech that made the detector sure, which is in about the last 0.5 s.
        val floor = if (newest - ONSET_CHUNKS < 0) null else floorBefore(chunkEnd(newest - ONSET_CHUNKS))
        if (floor == null || floor.second < bar.minFloorChunks) {
            speechTooSoon++
            return null
        }
        val echo = floor.first
        val echoBar = echo * bar.echoRatio
        val limit = maxOf(echoBar, bar.minSpeechLevel)
        val span = minOf(SPAN_CHUNKS, count)
        val level = ring.last((fed - chunkStart(newest - span + 1)).toInt()).let { rms(it, 0, it.size) }
        if (level < bar.minSpeechLevel) {
            speechTooSoft++
            loudestTooSoft = maxOf(loudestTooSoft, level)
            return null
        }
        if (level < echoBar) {
            speechTooQuiet++
            bestSpeechRatio = maxOf(bestSpeechRatio, level / echo)
            return null
        }
        val loud = (0 until span).count { levels[(newest - it) % LEVELS] >= limit }
        if (loud < SPAN_LOUD) {
            speechTooShort++
            return null
        }
        // Where the speech began: back over the loud pieces, across pauses shorter than GAP_CHUNKS, SEED_CHUNKS at most.
        var start = newest
        var quietRun = 0
        var k = newest
        while (k >= 0 && newest - k < SEED_CHUNKS && newest - k < LEVELS) {
            if (levels[k % LEVELS] >= limit) {
                start = k
                quietRun = 0
            } else if (++quietRun >= GAP_CHUNKS) {
                break
            }
            k--
        }
        // One piece before it, for a soft first sound; what in it is no louder than the echo bar is the tablet, silenced.
        val from = maxOf(0, start - LEAD_CHUNKS)
        val audio = ring.last((fed - chunkStart(from)).toInt())
        silenceEcho(audio, 0, echoBar)
        interrupts++
        val ms = ((fed - chunkStart(start)) * 1000 / SAMPLE_RATE).toInt()
        return Interrupt(WakeSeed.Seed(audio, 0), level, echo, bySpeech = true, ms = ms)
    }

    /**
     * Listening has just begun after [hit]: a chunk no louder than the echo bar is the end of the tablet's voice and the
     * room's echo of it (the speaker's last buffer, [cleanMs][CLEAN_MS] at most), silenced; the person's words are kept.
     */
    fun clean(samples: FloatArray, hit: Interrupt): FloatArray =
        if (rms(samples, 0, samples.size) < hit.echo * bar.echoRatio) FloatArray(samples.size) else samples

    /** Numbers only, for the log: how loud the echo was and what was heard while it talked. */
    fun summary(): String = String.format(
        Locale.ROOT,
        "echo rms x1000 %d over %d chunks; heard %d at the stricter bar, too quiet %d (best %.2f of %.2f), too soon %d; " +
            "speech heard %d, too quiet %d (best %.2f), too soft %d (loudest x1000 %d of %d), too short %d, too soon %d; interrupted %d",
        (echoLevel * 1000).toInt(), count, heard, tooQuiet, bestRejected, bar.echoRatio, tooSoon,
        speechHeard, speechTooQuiet, bestSpeechRatio, speechTooSoft, (loudestTooSoft * 1000).toInt(), (bar.minSpeechLevel * 1000).toInt(),
        speechTooShort, speechTooSoon, interrupts,
    )

    /** In [audio] from [from] on, each 100 ms (counted back from the end) quieter than [limit] is silenced. */
    private fun silenceEcho(audio: FloatArray, from: Int, limit: Float) {
        var end = audio.size
        while (end - CHUNK >= from) {
            if (rms(audio, end - CHUNK, end) < limit) audio.fill(0f, end - CHUNK, end)
            end -= CHUNK
        }
    }

    /** Where chunk [k] (counted since [begin]) ended and began, in samples since [begin]; [k] within the last [LEVELS]. */
    private fun chunkEnd(k: Int): Long = if (k < 0) 0L else ends[k % LEVELS]

    private fun chunkStart(k: Int): Long = chunkEnd(k - 1)

    /** (median level, chunks used) of the chunks that ended at or before [position], the last [BargeInBar.floorChunks]; null when none. */
    private fun floorBefore(position: Long): Pair<Float, Int>? {
        val picked = ArrayList<Float>(bar.floorChunks)
        var k = count - 1
        while (k >= 0 && k > count - 1 - LEVELS && picked.size < bar.floorChunks) {
            val j = k % LEVELS
            if (ends[j] <= position) picked += levels[j]
            k--
        }
        if (picked.isEmpty()) return null
        picked.sort()
        return picked[picked.size / 2] to picked.size
    }

    companion object {
        /** Long enough for the echo before a phrase and the phrase itself, with the detector's lag. */
        private const val RING = SAMPLE_RATE * 4
        private const val LEVELS = 60
        private const val CHUNK = SAMPLE_RATE / 10

        /** The phrase's last piece lasts about this long after the start the detector reports for it. */
        private const val PIECE = SAMPLE_RATE / 4

        /** As [WakeSeed]: the phrase is over at most this long after its last piece starts. */
        private const val WAKE_TAIL = SAMPLE_RATE / 2

        /**
         * The 100 ms pieces that hold the speech the voice detector needed to be sure: 0.3 s of 32 ms windows (11 of
         * them, 352 ms) and up to a piece of lag. The echo is measured before them.
         */
        private const val ONSET_CHUNKS = 5

        /** The speech that is judged: the last 400 ms, of which at least [SPAN_LOUD] pieces must clear the bar. */
        private const val SPAN_CHUNKS = 4
        private const val SPAN_LOUD = 3

        /** How far back the request may start (1.5 s), and the pause between words that still counts as the same speech. */
        private const val SEED_CHUNKS = 15
        private const val GAP_CHUNKS = 3
        private const val LEAD_CHUNKS = 1

        /** How long listening after an interruption has its echo silenced ([clean]): as FollowUp.ECHO_MS. */
        const val CLEAN_MS = 300L

        // Double sums (an empty range is 0): BargeInBar.DEFAULT's echo ratio and minimum speech level were measured with
        // this one. WakeSeed and VoiceController keep their Float versions, matching their own thresholds and the level bar.
        internal fun rms(a: FloatArray, from: Int, to: Int): Float {
            if (to <= from) return 0f
            var sum = 0.0
            for (j in from until to) sum += a[j] * a[j]
            return sqrt(sum / (to - from)).toFloat()
        }
    }
}

/**
 * The voice loop's side of "Let me interrupt it", without Android. While the tablet talks with the switch on, the
 * microphone stays open (for the wake phrase when it is on, and for speech when interrupting [by] speaking), and what it
 * hears goes to [bargeIn] only, never to the recogniser. A voice that clears the bar, or a tap on the answer, stops the
 * speech ([stopSpeaking]: the speaker and the request that is being said) and starts listening ([listen], with what was
 * heard as the start of the request, or null after a tap).
 */
class Interruption(
    private val enabled: () -> Boolean,
    private val by: () -> InterruptBy,
    val bargeIn: BargeIn,
    private val stopSpeaking: () -> Unit,
    private val listen: (BargeIn.Interrupt?) -> Unit,
) {
    /** The last interruption by voice, for [BargeIn.clean] while listening begins. */
    @Volatile var last: BargeIn.Interrupt? = null
        private set

    /** Whether someone talking over it interrupts (the switch on, and "By speaking"). */
    fun listensForSpeech(): Boolean = enabled() && by() == InterruptBy.SPEAKING

    /** Whether the microphone records while the tablet talks. */
    fun micNeeded(speaking: Boolean, wakeOn: Boolean): Boolean = speaking && enabled() && (wakeOn || by() == InterruptBy.SPEAKING)

    /** The tablet has started talking. */
    fun speakingStarted() = bargeIn.begin()

    /** One chunk heard while the tablet talks ([wakeOn]: the wake phrase is listened for): true when it interrupted. */
    fun hear(samples: FloatArray, wakeOn: Boolean = true): Boolean {
        if (!enabled()) return false
        val hit = bargeIn.accept(samples, wake = wakeOn, speech = by() == InterruptBy.SPEAKING) ?: return false
        last = hit
        stopSpeaking()
        listen(hit)
        return true
    }

    /** A tap on the answer: while the tablet talks with the switch on it stops and listens (true); otherwise false. */
    fun tap(speaking: Boolean): Boolean {
        if (!speaking || !enabled()) return false
        last = null
        stopSpeaking()
        listen(null)
        return true
    }
}
