package dev.privateassistant.app.voice.pipeline

import java.util.Locale
import kotlin.math.sqrt

// "Let me interrupt it" (Settings → Voice → Speech): the wake phrase said while the tablet talks stops it and starts listening.
// Plain Kotlin like the rest of this folder, so it is tested with synthetic audio (BargeInTest) and can run in speechcheck.
// docs/SPEECH.md, "Interrupting the tablet", has the design and the measurements behind the numbers here.

/**
 * The bar a wake phrase must clear while the tablet talks, stricter than when it is quiet. The tablet's own voice comes
 * back through its microphone (after the echo canceller, if the tablet's works with our playback), so the wake detector
 * hears speech all the time it talks, some of it about computers. Two protections:
 *
 * 1. **A higher score.** Every wake line's threshold is raised to [threshold] of it (the detector's own bar).
 * 2. **Louder than the echo.** The phrase must be [echoRatio] times louder (RMS) than the median level the microphone
 *    heard in the [floorChunks] tenths of a second before it, i.e. the tablet's echo. A wake made of the tablet's own
 *    voice is at the echo's level; a person talking over it adds to it. With fewer than [minFloorChunks] heard (it has
 *    only just started talking), nothing interrupts by voice; a tap still does.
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
         */
        val DEFAULT = BargeInBar(
            thresholdScale = 1.4f,
            minThreshold = 0.35f,
            maxThreshold = 0.6f,
            echoRatio = 2.0f,
            floorChunks = 15,
            minFloorChunks = 3,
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
 * Listens for the wake phrase while the tablet talks, at [bar] ([spotter] is the detector at the stricter score).
 * Fed every chunk the microphone hears from the moment the tablet starts talking ([begin]). Keeps the last seconds of
 * audio and the level of each 100 ms, so a wake can be checked against the echo just before it and the request can
 * start with the phrase. Counts what it heard, for the log (numbers only, never audio or words).
 */
class BargeIn(private val bar: BargeInBar, private val spotter: WakeSpotter) {
    /** The wake phrase cleared the bar: [seed] is the start of the request, from the phrase on. */
    class Interrupt(val seed: WakeSeed.Seed, val phrase: Float, val echo: Float) {
        val ratio: Float get() = if (echo > 0f) phrase / echo else Float.POSITIVE_INFINITY
    }

    private val ring = AudioRing(RING)
    private val levels = FloatArray(LEVELS)
    private val ends = LongArray(LEVELS)
    private var count = 0
    private var fed = 0L

    /** Wakes heard at the stricter score while it talked, since [begin]. */
    var heard = 0
        private set

    /** Of those, too quiet against the echo (the tablet itself, or a voice too far away). */
    var tooQuiet = 0
        private set

    /** Of those, too soon after it started talking for an echo level to be known. */
    var tooSoon = 0
        private set

    var interrupts = 0
        private set

    // For the log line: the loudest phrase-to-echo ratio of a wake that did not interrupt.
    private var bestRejected = 0f

    /** The tablet has started talking (an answer, or its next part after a pause): forget what was heard before. */
    fun begin() {
        spotter.reset()
        ring.clear()
        count = 0
        fed = 0
        heard = 0
        tooQuiet = 0
        tooSoon = 0
        interrupts = 0
        bestRejected = 0f
    }

    /** The median level of the last chunks heard, the echo of the tablet's voice; 0 before any. */
    val echoLevel: Float get() = floorBefore(fed)?.first ?: 0f

    /** One chunk heard while the tablet talks. An [Interrupt] when the wake phrase was heard and cleared the bar. */
    fun accept(samples: FloatArray): Interrupt? {
        if (samples.isEmpty()) return null
        ring.write(samples)
        fed += samples.size
        val i = count % LEVELS
        levels[i] = rms(samples, 0, samples.size)
        ends[i] = fed
        count++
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
        val limit = echo * bar.echoRatio
        var end = audio.size
        while (end - CHUNK >= phraseEnd) {
            if (rms(audio, end - CHUNK, end) < limit) audio.fill(0f, end - CHUNK, end)
            end -= CHUNK
        }
        val wakeEnd = (length - hit.endAgo + WAKE_TAIL).coerceIn(0, length)
        return Interrupt(WakeSeed.Seed(audio, wakeEnd), phrase, echo)
    }

    /**
     * Listening has just begun after [hit]: a chunk no louder than the echo bar is the end of the tablet's voice and the
     * room's echo of it (the speaker's last buffer, [cleanMs][CLEAN_MS] at most), silenced; the person's words are kept.
     */
    fun clean(samples: FloatArray, hit: Interrupt): FloatArray =
        if (rms(samples, 0, samples.size) < hit.echo * bar.echoRatio) FloatArray(samples.size) else samples

    /** Numbers only, for the log: how loud the echo was and what was heard while it talked. */
    fun summary(): String = String.format(
        Locale.ROOT, "echo rms x1000 %d over %d chunks; heard %d at the stricter bar, too quiet %d (best %.2f of %.2f), too soon %d, interrupted %d",
        (echoLevel * 1000).toInt(), count, heard, tooQuiet, bestRejected, bar.echoRatio, tooSoon, interrupts,
    )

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

        /** How long listening after an interruption has its echo silenced ([clean]): as FollowUp.ECHO_MS. */
        const val CLEAN_MS = 300L

        internal fun rms(a: FloatArray, from: Int, to: Int): Float {
            if (to <= from) return 0f
            var sum = 0.0
            for (j in from until to) sum += a[j] * a[j]
            return sqrt(sum / (to - from)).toFloat()
        }
    }
}

/**
 * The voice loop's side of "Let me interrupt it", without Android. While the tablet talks with the switch on (and the
 * wake phrase on), the microphone stays open and what it hears goes to [bargeIn] only, never to the recogniser. A wake
 * phrase that clears the bar, or a tap on the answer, stops the speech ([stopSpeaking]: the speaker and the request
 * that is being said) and starts listening ([listen], with the phrase as the start of the request, or null after a tap).
 */
class Interruption(
    private val enabled: () -> Boolean,
    val bargeIn: BargeIn,
    private val stopSpeaking: () -> Unit,
    private val listen: (WakeSeed.Seed?) -> Unit,
) {
    /** The last interruption by voice, for [BargeIn.clean] while listening begins. */
    @Volatile var last: BargeIn.Interrupt? = null
        private set

    /** Whether the microphone records while the tablet talks. */
    fun micNeeded(speaking: Boolean, wakeOn: Boolean): Boolean = speaking && wakeOn && enabled()

    /** The tablet has started talking. */
    fun speakingStarted() = bargeIn.begin()

    /** One chunk heard while the tablet talks: true when it interrupted. */
    fun hear(samples: FloatArray): Boolean {
        if (!enabled()) return false
        val hit = bargeIn.accept(samples) ?: return false
        last = hit
        stopSpeaking()
        listen(hit.seed)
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
