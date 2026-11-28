package dev.privateassistant.app.voice.wake

import dev.privateassistant.app.voice.pipeline.SAMPLE_RATE
import dev.privateassistant.core.i18n.Say

/**
 * The steps of "Teach it your voice": the wake phrase [takes] times, then the phrase's last word on its own and in a
 * sentence (the part of a wake phrase most often heard in ordinary talk, in this user's own voice), then a little
 * ordinary talk, which may be skipped. The prompts are built from the phrase, so any phrase works.
 *
 * The prompts, the progress and the retry notices are the replies catalogue's (`teach.*`, [Say.Teach]): they are shown
 * on the teach screen, but this flow runs as a plain JVM test too (TeachFlowTest), where string resources can't reach.
 */
class TeachFlow(phrase: String, takes: Int = WakeTraining.TAKES) {
    enum class Kind { PHRASE, WORD, SENTENCE, TALK }

    /** [tap]: the big button that starts the take (TapTake), saying what to say once it is tapped. */
    class Step(val kind: Kind, val prompt: String, val tap: String, val skippable: Boolean = false)

    private val shown = phrase.trim().replaceFirstChar { it.uppercase() }
    private val last = phrase.trim().split(Regex("\\s+")).last().lowercase()
    private val lastShown = last.replaceFirstChar { it.uppercase() }

    /** The sentence with the last word in it ("The computer is over there."). */
    private val sentence = Say.Teach.sentence(last)

    val steps: List<Step> = List(takes) { Step(Kind.PHRASE, Say.Teach.sayPhrase(shown), Say.Teach.tapPhrase(shown)) } + listOf(
        Step(Kind.WORD, Say.Teach.sayWord(lastShown), Say.Teach.tapWord(lastShown)),
        Step(Kind.SENTENCE, Say.Teach.saySentence(sentence), Say.Teach.tapSentence(sentence)),
        Step(Kind.TALK, Say.Teach.sayAnything(), Say.Teach.tapAnything(), skippable = true),
    )

    /** How many takes of the phrase are asked for. */
    val takesWanted = takes
    private val recorded = ArrayList<FloatArray?>()

    val current: Step? get() = steps.getOrNull(recorded.size)
    val done: Boolean get() = recorded.size >= steps.size
    val canRedo: Boolean get() = recorded.isNotEmpty()

    /** Where the user is among the takes of the phrase ("3 of 6"), or after them. */
    val progress: String
        get() = if (recorded.size < takesWanted) Say.Teach.progress(recorded.size + 1, takesWanted) else Say.Teach.almostDone()

    /** Whether the current step wants anything but the phrase: a recording heard as the phrase is then asked for again. */
    val wantsOtherThanPhrase: Boolean get() = current?.let { it.kind != Kind.PHRASE } ?: false

    /**
     * Records the current step. Returns why it must be said again (nothing heard, a "take" of the phrase that is far
     * longer than the phrase, or the phrase itself where something else was asked for: [heardAsPhrase], from the wake
     * model), else null and the flow moves on. The last matters: a "Computer" clip that is really the phrase becomes a
     * negative that pushes every bar above the user's own takes (docs/WAKE-WORD.md).
     */
    fun record(audio: FloatArray?, heardAsPhrase: Boolean = false): String? {
        val step = current ?: return null
        if (audio == null) return Say.Teach.nothingHeard()
        if (step.kind == Kind.PHRASE && audio.size > MAX_PHRASE) return Say.Teach.tooLong(shown)
        if (step.kind != Kind.PHRASE && heardAsPhrase) {
            val again = when (step.kind) {
                Kind.WORD -> Say.Teach.againWord(lastShown)
                Kind.SENTENCE -> Say.Teach.againSentence(sentence)
                else -> Say.Teach.againAnything()
            }
            return Say.Teach.soundedLike(shown, again)
        }
        recorded += audio
        return null
    }

    fun skip() {
        if (current?.skippable == true) recorded += null
    }

    /** Hands-free (CuedTeachScript): a step asked for twice and still not kept is left out, whatever its kind. */
    fun giveUp() {
        if (current != null) recorded += null
    }

    /** Of the takes of the phrase asked for so far, how many were kept: the rest were given up. */
    val takesHeard: Int get() = takes().size

    fun redoLast() {
        if (recorded.isNotEmpty()) recorded.removeAt(recorded.size - 1)
    }

    fun takes(): List<FloatArray> = recorded.take(takesWanted).filterNotNull()

    fun others(): List<FloatArray> = recorded.drop(takesWanted).filterNotNull()

    private companion object {
        /** A wake phrase takes one or two seconds; a "take" much longer than that has other talk in it. */
        const val MAX_PHRASE = SAMPLE_RATE * 4
    }
}
