package dev.privateassistant.app.voice.wake

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import dev.privateassistant.app.data.DurableFiles
import dev.privateassistant.app.voice.pipeline.SAMPLE_RATE
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

// "Teach it your voice": the wake phrase as this household member says it (docs/WAKE-WORD.md).
// Everything here is plain Kotlin; WakeTrainer runs the models and VoiceController records the takes.

/** One way of writing the wake phrase in the wake model's pieces; [threshold] null keeps the default bar. */
@Serializable
data class WakeLine(val tokens: String, val threshold: Float?)

/**
 * The personal wake phrase: the standard spelling plus the spellings the model heard in the user's takes, each
 * with the bar chosen from those takes. Tied to the phrase and its standard pieces, so changing the phrase (or a
 * model that splits it differently) makes it stale ([appliesTo]). [beam] is the search width the bars were measured
 * at: a profile from before the wider beam ([WakeKeywords.BEAM]; saved ones without the field were taught at 4) is
 * not [current], is not listened with, and asks to be taught again.
 */
@Serializable
data class PersonalWake(
    val phrase: String,
    val standardTokens: String,
    val lines: List<WakeLine>,
    val takes: Int,
    val caught: Int,
    val madeAtMillis: Long,
    val beam: Int = 4,
) {
    fun appliesTo(phrase: String, standardTokens: String): Boolean = phrase == this.phrase && standardTokens == this.standardTokens

    /** The spellings added for this user (the standard one is always there). */
    val spellings: Int get() = lines.count { it.tokens != standardTokens }

    /** Measured at the beam the detector listens with; an older profile is ignored until taught again. */
    val current: Boolean get() = beam == WakeKeywords.BEAM
}

/**
 * Chooses each keyword line's threshold from the user's takes (the prototype's voice-lab/wakelab.py `calibrate`).
 *
 * pos[l][p] and neg[l][n] are the highest threshold at which line l still fires on take p and on negative n (the
 * user's ordinary talk, the phrase's last word said on its own and in a sentence, the tablet's carrier sentences).
 * Each take goes to the line that separates it best from that line's loudest negative; a take that no line separates
 * by twice [MARGIN] cannot be caught safely and is given up. Lines that catch no take best are left out, except the
 * standard spelling ([standardIndex]), which keeps the default bar (null) for the rest of the household. A kept line's
 * bar sits midway between its loudest negative and the weakest take it separates safely, not below [T_MIN] unless that
 * take needs it, and never above [T_MAX].
 *
 * The standard spelling is the exception to "loudest negative": it listens at its default bar ([standardBar]) for the
 * whole household and one person's takes can only lower it (WakeKeywords.file), so a negative louder than that wakes it
 * whether or not anyone taught it. Its takes are measured against the lower of its loudest negative and a margin below
 * that bar, which is what the detector listens with; a bar midway that would be at or above the default stays the
 * default (null). Without this the owner's own "The computer is over there.", which scores 0.53 on the standard spelling
 * at the wide beam, turned 12 good takes into "Caught 2 of 12" (docs/WAKE-WORD.md).
 */
object WakeCalibration {
    const val MARGIN = 0.04f
    const val T_MIN = 0.05f
    const val T_MAX = 0.6f

    /**
     * The lowest bar a personal spelling may have: the standard spelling's default at the middle of the slider. At the
     * wide beam a lower one fires on the user's own sentences with the phrase's last word in them: "▁TAKE ▁COMP U TER"
     * at 0.16 woke on 12 of 56 of the owner's "The computer is over there." (docs/WAKE-WORD.md, A6). A spelling that
     * would need a lower bar is dropped, and its takes go to the other spellings or are given up.
     */
    const val PERSONAL_MIN = 0.25f

    class Result(val thresholds: Map<Int, Float?>, val caught: Int, val givenUp: Set<Int>)

    fun calibrate(pos: List<List<Float>>, neg: List<List<Float>>, standardIndex: Int = 0, standardBar: Float? = null): Result {
        val excluded = HashSet<Int>()
        while (true) {
            val r = calibrateOnce(pos, neg, standardIndex, excluded, standardBar)
            val low = r.thresholds.filter { (l, t) -> l != standardIndex && t != null && t < PERSONAL_MIN }.keys
            if (low.isEmpty()) return r
            excluded += low
        }
    }

    private fun calibrateOnce(pos: List<List<Float>>, neg: List<List<Float>>, standardIndex: Int, excluded: Set<Int>, standardBar: Float?): Result {
        val lines = pos.size
        val takes = pos.firstOrNull()?.size ?: 0
        val loudest = List(lines) { l ->
            val n = neg.getOrNull(l)?.maxOrNull() ?: 0f
            if (l == standardIndex && standardBar != null) minOf(n, standardBar - MARGIN) else n
        }
        val candidates = (0 until lines).filter { it !in excluded }
        val owner = HashMap<Int, Int>()
        val givenUp = HashSet<Int>()
        for (p in 0 until takes) {
            val best = candidates.maxByOrNull { l -> pos[l][p] - loudest[l] } ?: continue
            if (pos[best][p] - loudest[best] >= 2 * MARGIN) owner[p] = best else givenUp += p
        }
        val thresholds = LinkedHashMap<Int, Float?>()
        for (l in candidates) {
            // A line is kept when it catches some take best; its bar then comes from every take it separates safely.
            if (l !in owner.values) continue
            val weakest = (0 until takes).map { pos[l][it] }.filter { it - loudest[l] >= 2 * MARGIN }.min()
            val t = minOf(maxOf((loudest[l] + weakest) / 2, minOf(T_MIN, weakest - MARGIN)), T_MAX)
            thresholds[l] = if (l == standardIndex && standardBar != null && t >= standardBar) null else t
        }
        if (standardIndex !in thresholds) thresholds[standardIndex] = null
        return Result(thresholds, owner.size, givenUp)
    }

    /**
     * The highest bar at which a line still fires on a clip, 0 when it never does. Firing is monotonic in the bar
     * (the search is the same at every bar; the bar only decides whether a match counts), so halving finds it.
     * Mirrored in voice-lab/teach_check.py (`highest`): change both together.
     */
    fun highest(steps: Int = 7, fires: (Float) -> Boolean): Float {
        if (!fires(FLOOR)) return 0f
        var lo = FLOOR
        var hi = 1f
        repeat(steps) {
            val mid = (lo + hi) / 2
            if (fires(mid)) lo = mid else hi = mid
        }
        return lo
    }

    private const val FLOOR = 0.005f
}

/** What the analysis needs from the wake model: how it hears a clip, and whether one spelling fires at a bar. */
interface WakeModel {
    /** The spellings the model hears in [audio] (as keyword-file pieces), e.g. by greedy and by beam search. */
    fun heard(audio: FloatArray): List<String>

    /** Whether [tokens] at [threshold] fires on [audio] fed to a fresh spotter stream after [lead] samples of silence. */
    fun fires(audio: FloatArray, tokens: String, threshold: Float, lead: Int): Boolean
}

/** The spellings worth listening for: how the model heard the takes, when it heard them that way more than once. */
object WakeVariants {
    /** A spelling heard in fewer takes is a one-off (a cough, a word swallowed) and would only add false wakes. */
    const val MIN_TAKES = 2

    /** Pieces as the recogniser reports them (the word-start mark spelt as a space) → keyword-file pieces. */
    fun fromRecognised(tokens: Array<String>): String =
        tokens.map { if (it.startsWith(" ")) "▁" + it.substring(1) else it }.filter { it.isNotEmpty() }.joinToString(" ")

    /**
     * [heardByTake]: for each take, the spellings the recogniser produced (greedy and beam search). Returns the
     * distinct spellings, in the order first heard, that are not [standard], have at least three pieces (as the
     * shortest phrase the app accepts) and were heard in at least [MIN_TAKES] takes.
     * Mirrored in voice-lab/teach_check.py (`choose`): change both together.
     */
    fun choose(heardByTake: List<List<String>>, standard: String): List<String> {
        val norm = heardByTake.map { take -> take.map { it.trim().split(Regex("\\s+")).filter(String::isNotEmpty).joinToString(" ") } }
        val takesHeard = HashMap<String, Int>()
        for (take in norm) for (s in take.toSet()) takesHeard[s] = (takesHeard[s] ?: 0) + 1
        return norm.flatten().distinct().filter { s ->
            s.isNotEmpty() && s != standard && s.split(' ').size >= 3 && (takesHeard[s] ?: 0) >= MIN_TAKES
        }
    }
}

/** The keyword file the wake detector reads: every spelling under the one name "wake", each with its own bar. */
object WakeKeywords {
    /**
     * The keyword search's width while listening and while teaching (WakeDetector, SherpaWakeModel). 16 caught 69 % of
     * an accented speaker's held-out trials against 46 % at the library's 4, at the same CPU. 32 (28 November) takes
     * the owner's kitchen-like conditions (far, TV, another voice) from 65 % to 80 %, again at no measurable CPU, for
     * about twice the false wakes on Spanish read speech (docs/WAKE-WORD.md, "Other wake-word engines"). A profile
     * taught at another width is not used until the phrase is taught again ([PersonalWake.current]).
     */
    const val BEAM = 32

    /** While the tablet talks (BargeInBar) the stricter detector keeps the width its bar was measured at. */
    const val BARGE_IN_BEAM = 4

    /** Sensitivity 0 → 0.05 (triggers easily), 1 → 0.45 (strict); very short phrases get 0.4 of that. */
    fun defaultThreshold(sensitivity: Float, pieces: Int): Float {
        // Measured with the bundled models: phrases of several syllables are caught reliably up to 0.3, while very
        // short ones ("hey home" is three sound pieces) need a much lower bar, so they get one automatically.
        val base = 0.05f + 0.40f * sensitivity.coerceIn(0f, 1f)
        return if (pieces <= 3) base * 0.4f else base
    }

    /** How far the slider moves a calibrated bar: half of it at "Sensitive", one and a half at "Strict". */
    fun scale(sensitivity: Float): Float = 0.5f + sensitivity.coerceIn(0f, 1f)

    fun file(standard: String, sensitivity: Float, personal: PersonalWake?): String {
        // A profile measured at another beam would put its bars in the wrong place: the standard spelling alone until
        // it is taught again.
        val profile = personal?.takeIf { it.current }
        val scale = scale(sensitivity)
        fun line(tokens: String, t: Float) = "$tokens #${String.format(Locale.ROOT, "%.4f", t)} @wake\n"
        val default = defaultThreshold(sensitivity, standard.split(' ').size)
        // One person's takes may lower the standard spelling's bar, never raise it: the rest of the household
        // was not measured.
        val calibratedStandard = profile?.lines?.firstOrNull { it.tokens == standard }?.threshold
        val sb = StringBuilder(line(standard, calibratedStandard?.let { minOf((it * scale).coerceIn(0.02f, 0.9f), default) } ?: default))
        for (l in profile?.lines.orEmpty()) {
            val t = l.threshold ?: continue
            if (l.tokens == standard) continue
            sb.append(line(l.tokens, (t * scale).coerceIn(0.02f, 0.9f)))
        }
        return sb.toString()
    }
}

/** Plain words for the result screen, and whether a result is good enough to use. */
object WakeTraining {
    /** How many times the flow asks for the phrase. */
    const val TAKES = 6

    /**
     * How many times teaching from where you stand asks for it: no tap between takes makes each one cheap, and the
     * takes from a distance are also what a future model of the owner's own would be trained on (docs/WAKE-WORD.md).
     */
    const val TAKES_HANDS_FREE = 12

    /**
     * The starts a negative is scored at, in samples of silence before it: a fresh stream, and half a second and a second
     * into the spotter's 1.6 s reset cycle. At the wide beam the owner's "computer" sentences never fire on a fresh stream
     * but score up to 0.6 on the standard spelling 0.4-1.2 s into the cycle, where the always-on stream may well meet
     * them (docs/WAKE-WORD.md, "Tonight's 2 of 12"); a negative counts at its worst start.
     */
    val NEGATIVE_LEADS = listOf(0, SAMPLE_RATE / 2, SAMPLE_RATE)

    fun worthKeeping(caught: Int, takes: Int): Boolean = caught * 2 > takes

    /** i18n 0.3: left literal: shown after teaching, but PersonalWakeTest calls it as a plain JVM test. */
    fun summary(caught: Int, takes: Int, spellings: Int): String = when {
        !worthKeeping(caught, takes) -> "Caught only $caught of $takes, so nothing was changed. Try again from where you usually stand, a little louder, or a step closer."
        caught < takes - 1 -> "Caught $caught of $takes. It is tuned to your voice; teaching it again somewhere quieter may catch more."
        spellings > 0 -> "Caught $caught of $takes. It now also listens for the way you say it."
        else -> "Caught $caught of $takes. It is now tuned to your voice."
    }

    class Outcome(val profile: PersonalWake?, val caught: Int, val takes: Int, val message: String, val stages: Stages)

    /**
     * How many takes got through each stage of [analyse], counts only (never audio or what was heard), for the log: a low
     * "caught" then shows where the takes were lost. [overStandardBar]: takes the standard spelling fires on at the bar it
     * listens with; [negativesOverStandardBar]: the user's other clips and the carrier sentences it fires on there.
     */
    data class Stages(
        val takes: Int,
        val heardAsPhrase: Int,
        val spellingsTried: Int,
        val fired: Int,
        val overStandardBar: Int,
        val caught: Int,
        val spellingsKept: Int,
        val negatives: Int,
        val leftOut: Int,
        val negativesOverStandardBar: Int,
    ) {
        fun summary(): String =
            "$takes takes: $heardAsPhrase heard as the phrase, $fired fired, $overStandardBar over the standard bar, $caught caught; " +
                "spellings $spellingsTried tried, $spellingsKept kept; negatives $negatives ($leftOut left out as the phrase), " +
                "$negativesOverStandardBar over the standard bar"
    }

    /** The standard spelling's default bar at the middle of the slider, where the calibrated bars are measured. */
    fun standardBar(standard: String): Float = WakeKeywords.defaultThreshold(0.5f, standard.split(' ').size)

    /** True when the model hears [audio] as exactly the [standard] spelling (by greedy or by beam search). */
    fun heardAsPhrase(model: WakeModel, audio: FloatArray, standard: String): Boolean = model.heard(audio).any { normalise(it) == standard }

    private fun normalise(tokens: String) = tokens.trim().split(Regex("\\s+")).filter(String::isNotEmpty).joinToString(" ")

    /**
     * From the user's [takes] of [phrase] and their [others] (ordinary talk, the phrase's last word alone and in a
     * sentence) to a profile: hear each take, keep the spellings heard more than once, score every spelling on every
     * clip and choose the bars ([WakeCalibration]). The profile is null when too few takes were caught to trust it.
     * [progress] goes from 0 to 1.
     *
     * Mirrored in voice-lab/teach_check.py (`analyse`), which replays it on the owner's kept takes: change both together.
     */
    fun analyse(
        model: WakeModel,
        phrase: String,
        standard: String,
        takes: List<FloatArray>,
        allOthers: List<FloatArray>,
        now: Long,
        progress: (Float) -> Unit = {},
    ): Outcome {
        // A clip meant to be anything but the phrase that the model hears as exactly the phrase is the phrase said in
        // the wrong slot (kept recordings from before the flow asked again): as a negative it would push every bar above
        // the user's own takes. It is left out.
        val others = allOthers.filterNot { heardAsPhrase(model, it, standard) }
        val heard = takes.map { model.heard(it) }
        val lines = listOf(standard) + WakeVariants.choose(heard, standard)
        val clips = takes + others
        var done = 0
        // A take as the catch-up pass hears a phrase the always-on stream missed: a fresh stream, the take as cut (it
        // starts 0.3 s before the speech), clear of any blind slot. A negative at its worst start (NEGATIVE_LEADS).
        fun score(clip: FloatArray, line: String, leads: List<Int>) = WakeCalibration.highest { t -> leads.any { model.fires(clip, line, t, it) } }.also {
            done++
            progress(done.toFloat() / (lines.size * clips.size))
        }
        val pos = lines.map { l -> takes.map { score(it, l, listOf(0)) } }
        val neg = lines.map { l -> others.map { score(it, l, NEGATIVE_LEADS) } }
        val bar = standardBar(standard)
        val r = WakeCalibration.calibrate(pos, neg, standardBar = bar)
        val chosen = r.thresholds.entries.sortedBy { it.key }.map { (l, t) -> WakeLine(lines[l], t) }
        val profile = PersonalWake(phrase, standard, chosen, takes.size, r.caught, now, beam = WakeKeywords.BEAM)
        val keep = worthKeeping(r.caught, takes.size)
        val stages = Stages(
            takes = takes.size,
            heardAsPhrase = heard.count { h -> h.any { normalise(it) == standard } },
            spellingsTried = lines.size - 1,
            fired = takes.indices.count { p -> lines.indices.any { pos[it][p] > 0f } },
            overStandardBar = pos[0].count { it >= bar },
            caught = r.caught,
            spellingsKept = profile.spellings,
            negatives = others.size,
            leftOut = allOthers.size - others.size,
            negativesOverStandardBar = neg[0].count { it >= bar },
        )
        return Outcome(profile.takeIf { keep }, r.caught, takes.size, summary(r.caught, takes.size, profile.spellings), stages)
    }
}

/**
 * Where the personal wake phrase lives: `personal.json` and, only when the user chose to keep them, the recordings
 * (16-bit PCM at 16 kHz) under `recordings/`. The app puts this in Android's no-backup folder, so neither the
 * recordings nor the profile ever leave the tablet.
 */
class PersonalWakeStore(private val dir: File) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val file get() = File(dir, "personal.json")
    private val recordingsDir get() = File(dir, "recordings")

    fun load(): PersonalWake? = runCatching {
        if (file.isFile) json.decodeFromString(PersonalWake.serializer(), file.readText(Charsets.UTF_8)) else null
    }.getOrNull()

    fun save(profile: PersonalWake) {
        dir.mkdirs()
        DurableFiles.write(file, json.encodeToString(PersonalWake.serializer(), profile).toByteArray(Charsets.UTF_8), keepBackup = false)
    }

    /**
     * The profile for this phrase, as the detector starts. One made for another phrase (the wake phrase was
     * changed) is stale and is deleted, recordings and all: they are of the old phrase.
     */
    fun forPhrase(phrase: String, standardTokens: String): PersonalWake? {
        val p = load()
        if (p == null) {
            // Recordings from a teaching that made no profile, of another phrase: of no use now.
            if (recordingsPhrase().let { it != null && it != phrase }) deleteRecordings()
            return null
        }
        if (p.appliesTo(phrase, standardTokens)) return p
        reset()
        return null
    }

    /** Back to the standard wake phrase: the profile and any recordings are deleted. */
    fun reset() {
        file.delete()
        deleteRecordings()
    }

    val hasRecordings: Boolean get() = recordingsDir.listFiles { f -> f.extension == "pcm" }?.isNotEmpty() == true

    /**
     * Replaces the kept recordings with these takes of [wakePhrase] ([phrase]) and of ordinary talk ([other]). Kept also
     * when teaching made no profile, so they record which phrase they are of (`phrase.txt`).
     */
    fun keepRecordings(wakePhrase: String, phrase: List<FloatArray>, other: List<FloatArray>) {
        deleteRecordings()
        recordingsDir.mkdirs()
        phrase.forEachIndexed { i, a -> File(recordingsDir, "phrase-$i.pcm").writeBytes(pcm16(a)) }
        other.forEachIndexed { i, a -> File(recordingsDir, "other-$i.pcm").writeBytes(pcm16(a)) }
        File(recordingsDir, PHRASE_FILE).writeText(wakePhrase, Charsets.UTF_8)
    }

    /** Which wake phrase the kept recordings are of; those kept before they said so are the profile's. Null when none. */
    fun recordingsPhrase(): String? {
        if (!hasRecordings) return null
        return runCatching { File(recordingsDir, PHRASE_FILE).takeIf { it.isFile }?.readText(Charsets.UTF_8) }.getOrNull()
            ?: load()?.phrase
    }

    /** The kept recordings: (takes of the phrase, ordinary talk). */
    fun recordings(): Pair<List<FloatArray>, List<FloatArray>> {
        fun read(prefix: String) = recordingsDir.listFiles { f -> f.name.startsWith(prefix) && f.extension == "pcm" }.orEmpty()
            .sortedBy { it.name.removePrefix(prefix).removeSuffix(".pcm").toIntOrNull() ?: 0 }
            .map { floats(it.readBytes()) }
        return read("phrase-") to read("other-")
    }

    fun deleteRecordings() {
        recordingsDir.listFiles()?.forEach { it.delete() }
        recordingsDir.delete()
    }

    private companion object {
        const val PHRASE_FILE = "phrase.txt"
    }

    private fun pcm16(a: FloatArray): ByteArray {
        val b = ByteBuffer.allocate(a.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (v in a) b.putShort((v.coerceIn(-1f, 1f) * 32767f).toInt().toShort())
        return b.array()
    }

    private fun floats(bytes: ByteArray): FloatArray {
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        return FloatArray(bytes.size / 2) { b.getShort().toFloat() / 32768f }
    }
}
