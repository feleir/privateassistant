package dev.privateassistant.app.voice.pipeline

// Plain Kotlin with no Android or speech-library types, so the desktop speech check (speechcheck/)
// runs exactly this code (the voicepipeline module) against the bundled models.

import dev.privateassistant.core.Text

const val SAMPLE_RATE = 16000

/** Speech/silence detection as listening needs it. The app and the desktop check wrap the same Silero model. */
interface SpeechSegmenter {
    fun accept(samples: FloatArray)

    /** Ends any speech in progress so it is reported by [drain]. */
    fun flush()

    val speaking: Boolean

    /** Speech segments finished so far, as sample offsets since the last [reset]; each is reported once. */
    fun drain(): List<IntRange>

    fun reset()
}

/** The last few seconds of microphone audio, so words said just before or during wake detection survive. */
class AudioRing(private val capacity: Int) {
    private val data = FloatArray(capacity)
    private var end = 0
    var size = 0
        private set

    fun write(samples: FloatArray) {
        for (v in samples) {
            data[end] = v
            end = (end + 1) % capacity
        }
        size = minOf(capacity, size + samples.size)
    }

    /** The most recent [n] samples (fewer if fewer were written), oldest first. */
    fun last(n: Int): FloatArray {
        val count = n.coerceIn(0, size)
        val start = (end - count + capacity) % capacity
        return FloatArray(count) { data[(start + it) % capacity] }
    }

    fun clear() {
        size = 0
        end = 0
    }
}

/** Where the wake phrase was, in samples before the newest audio fed to the wake detector. */
data class WakeHit(val startAgo: Int, val endAgo: Int)

sealed interface ListenResult {
    data object Continue : ListenResult

    class Utterance(val audio: FloatArray) : ListenResult

    /** Listening is over and nothing usable was said. */
    data object NoSpeech : ListenResult
}

/**
 * One turn of listening: collects audio until the speaker pauses, and guarantees that it ends,
 * either with an utterance or with [ListenResult.NoSpeech] once [maxMs] has passed.
 */
class ListeningSession(
    private val vad: SpeechSegmenter,
    private val noSpeechMs: Long = 6_000,
    private val maxMs: Long = 15_000,
) {
    // Everything heard since listening began. Voice detection reports where speech was, but trims it
    // so tightly that first consonants are lost ("Turn off" was recognised as "Run off"), so the
    // utterance handed on is cut from this recording with a little room either side.
    private var heard = FloatArray(SAMPLE_RATE * 4)
    private var heardSize = 0
    private var startedAt = 0L
    private var wakeEnd = 0

    // A command already complete within the seed, handed on with the next audio.
    private var early: FloatArray? = null

    /** True once speech has been heard that might still become an utterance. */
    var heardSpeech = false
        private set

    /**
     * Starts listening. After a wake phrase, [seed] is the audio from just before it up to now, and
     * [wakeEnd] is where in the seed the phrase ended: a speech segment that ends before that is the
     * wake phrase on its own (the user paused before the command) and is dropped, while one running
     * past it is the command said in the same breath and is kept, wake phrase and all.
     */
    fun begin(now: Long, seed: FloatArray = FloatArray(0), wakeEnd: Int = 0) {
        vad.reset()
        heardSize = 0
        heardSpeech = false
        early = null
        startedAt = now
        this.wakeEnd = wakeEnd
        // In the microphone's 100 ms pieces: the voice detector mislocates speech in one long block
        // (measured: it found speech only in the last 0.2 s of a 1.4 s seed).
        for (from in seed.indices step SAMPLE_RATE / 10) {
            record(seed.copyOfRange(from, minOf(from + SAMPLE_RATE / 10, seed.size)))?.let { early = it }
        }
    }

    /** Keeps listening after an utterance turned out to be only the wake phrase; the time limit still counts from [begin]. */
    fun resume() {
        vad.reset()
        heardSize = 0
        heardSpeech = false
        early = null
        wakeEnd = 0
    }

    fun accept(samples: FloatArray, now: Long): ListenResult {
        early?.let { early = null; return ListenResult.Utterance(it) }
        record(samples)?.let { return ListenResult.Utterance(it) }
        val elapsed = now - startedAt
        if (elapsed > maxMs) {
            // Whatever is in progress is the request. If nothing usable was captured (a click that
            // counted as speech but never became a sentence), listening must still end here:
            // otherwise the microphone stays open and acts on whatever the TV says next.
            vad.flush()
            return take()?.let { ListenResult.Utterance(it) } ?: ListenResult.NoSpeech
        }
        if (!heardSpeech && elapsed > noSpeechMs) return ListenResult.NoSpeech
        return ListenResult.Continue
    }

    /** Ends listening now (the speaker said they are done): whatever speech is in progress is the utterance. */
    fun finish(): ListenResult {
        early?.let { early = null; return ListenResult.Utterance(it) }
        vad.flush()
        return take()?.let { ListenResult.Utterance(it) } ?: ListenResult.NoSpeech
    }

    private fun record(samples: FloatArray): FloatArray? {
        if (heardSize + samples.size > heard.size) heard = heard.copyOf(maxOf(heard.size * 2, heardSize + samples.size))
        samples.copyInto(heard, heardSize)
        heardSize += samples.size
        vad.accept(samples)
        if (vad.speaking) heardSpeech = true
        return take()
    }

    private fun take(): FloatArray? {
        val segments = vad.drain()
        if (segments.isEmpty()) return null
        val kept = segments.filter { it.last >= wakeEnd }
        if (kept.isEmpty()) {
            // Only the wake phrase: wait for the command, and let the no-speech notice apply to it.
            if (!vad.speaking) heardSpeech = false
            return null
        }
        val audio = widen(heard, heardSize, kept.minOf { it.first }, kept.maxOf { it.last + 1 })
        // A click can count as speech; anything this short is not a request.
        return audio.takeIf { it.size >= MIN_UTTERANCE }
    }

    companion object {
        private const val LEAD_IN = SAMPLE_RATE * 3 / 10
        private const val TAIL = SAMPLE_RATE * 2 / 10
        const val MIN_UTTERANCE = SAMPLE_RATE / 4

        /** The detected span plus 0.3 s before and 0.2 s after, taken from the full recording. */
        fun widen(recording: FloatArray, size: Int, from: Int, to: Int): FloatArray {
            val start = (from - LEAD_IN).coerceIn(0, size)
            val end = (to + TAIL).coerceIn(start, size)
            return recording.copyOfRange(start, end)
        }
    }
}

/**
 * Keeping the words said in the same breath as the wake phrase ("hey computer turn off the kitchen").
 * The wake detector fires up to about 0.7 s after the phrase ends, so the start of the command is
 * already in the past by then. The utterance is therefore seeded with recent audio from just before
 * the wake phrase: the recogniser hears a natural sentence (cutting mid-word made it mishear "turn" as
 * "burn"), and the wake phrase is removed from the text afterwards.
 */
object WakeSeed {
    /** How much recent audio is kept while waiting for the wake phrase. */
    const val RING = SAMPLE_RATE * 3 / 2
    private const val LEAD = SAMPLE_RATE / 4

    // The detector's timestamp for the last piece of the phrase is roughly where that piece starts;
    // the phrase is over at most this much later.
    private const val TAIL = SAMPLE_RATE / 2

    class Seed(val audio: FloatArray, val wakeEnd: Int)

    fun seed(ring: AudioRing, hit: WakeHit): Seed {
        val length = minOf(ring.size, hit.startAgo + LEAD)
        return Seed(ring.last(length), (length - hit.endAgo + TAIL).coerceIn(0, length))
    }

    /**
     * True when the user is still talking at the moment the wake phrase was detected, i.e. saying the
     * command in one go. The start chime is then skipped: it would play over the command, and the user
     * has evidently not been waiting for it.
     */
    fun stillTalking(seed: Seed): Boolean {
        val audio = seed.audio
        val tail = SAMPLE_RATE / 4
        if (audio.size < tail * 2) return false
        val recent = rms(audio, audio.size - tail, audio.size)
        var loudest = 0f
        var i = 0
        while (i + SAMPLE_RATE / 10 <= audio.size - tail) {
            loudest = maxOf(loudest, rms(audio, i, i + SAMPLE_RATE / 10))
            i += SAMPLE_RATE / 20
        }
        return recent > 0.005f && recent > loudest * 0.25f
    }

    // A range of the seed with Float sums (an empty range is 0): stillTalking's 0.005 and 0.25 were set with this one.
    // Left apart from BargeIn.rms (Double sums), since changing the sum would shift those thresholds.
    private fun rms(a: FloatArray, from: Int, to: Int): Float {
        var sum = 0f
        for (j in from until to) sum += a[j] * a[j]
        return kotlin.math.sqrt(sum / (to - from).coerceAtLeast(1))
    }

    /**
     * Removes a leading wake phrase from a transcript, fuzzily ("Hey, computer.", "A computer", "Computer,"),
     * as the recogniser spells it in many ways. Returns "" when the transcript was only the wake phrase.
     */
    fun strip(transcript: String, wakePhrase: String): String {
        val wake = Text.fold(wakePhrase).split(Regex("[^\\p{L}']+")).map { it.filter(Char::isLetter) }.filter { it.isNotEmpty() }
        if (wake.isEmpty()) return transcript.trim()
        val words = Regex("[\\p{L}\\p{M}']+").findAll(transcript).toList()
        // The recogniser may also split a word ("compute her"), so up to one word more than the phrase
        // is considered; the closest match wins, so a real first word such as "on" is never eaten.
        var best = 0
        var bestDistance = Int.MAX_VALUE
        for (j in 1..minOf(words.size, wake.size + 1)) {
            val said = words.take(j).joinToString("") { w -> Text.fold(w.value).filter(Char::isLetter) }
            // Compare with the whole phrase and with its tail, since the start can be cut off.
            for (m in 1..wake.size) {
                val expected = wake.takeLast(m).joinToString("")
                val d = editDistance(said, expected)
                if (d <= maxOf(1, expected.length / 3) && d < bestDistance) {
                    best = j
                    bestDistance = d
                }
            }
        }
        if (best == 0) return transcript.trim()
        val rest = transcript.substring(words[best - 1].range.last + 1).trimStart { !it.isLetterOrDigit() }.trim()
        return rest.replaceFirstChar { it.uppercaseChar() }
    }

    internal fun editDistance(a: String, b: String): Int {
        var prev = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val cur = IntArray(b.length + 1)
            cur[0] = i
            for (j in 1..b.length) {
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
            }
            prev = cur
        }
        return prev[b.length]
    }
}
