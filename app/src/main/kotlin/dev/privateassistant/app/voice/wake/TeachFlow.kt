package dev.privateassistant.app.voice.wake

import dev.privateassistant.app.voice.pipeline.SAMPLE_RATE

/**
 * The steps of "Teach it your voice": the wake phrase [takes] times, then the phrase's last word on its own and in a
 * sentence (the part of a wake phrase most often heard in ordinary talk, in this user's own voice), then a little
 * ordinary talk, which may be skipped. The prompts are built from the phrase, so any phrase works.
 */
class TeachFlow(phrase: String, takes: Int = WakeTraining.TAKES) {
    enum class Kind { PHRASE, WORD, SENTENCE, TALK }

    /** [tap]: the big button that starts the take (TapTake), saying what to say once it is tapped. */
    class Step(val kind: Kind, val prompt: String, val tap: String, val skippable: Boolean = false)

    // i18n 0.3: left literal: the prompts, the step count and the retry notices are shown on the teach screen, but
    // TeachFlowTest runs this flow as a plain JVM test. The sentences are also what the teacher records (0.6).

    private val shown = phrase.trim().replaceFirstChar { it.uppercase() }
    private val last = phrase.trim().split(Regex("\\s+")).last().lowercase()
    private val lastShown = last.replaceFirstChar { it.uppercase() }

    val steps: List<Step> = List(takes) { Step(Kind.PHRASE, "Say “$shown”", "Tap, then say “$shown”") } + listOf(
        Step(Kind.WORD, "Now say just “$lastShown”", "Tap, then say “$lastShown”"),
        Step(Kind.SENTENCE, "Now say “The $last is over there.”", "Tap, then say “The $last is over there.”"),
        Step(Kind.TALK, "Now say anything, the way you talk in the kitchen", "Tap, then say anything", skippable = true),
    )

    private val takesWanted = takes
    private val recorded = ArrayList<FloatArray?>()

    val current: Step? get() = steps.getOrNull(recorded.size)
    val done: Boolean get() = recorded.size >= steps.size
    val canRedo: Boolean get() = recorded.isNotEmpty()

    /** Where the user is among the takes of the phrase ("3 of 6"), or after them. */
    val progress: String
        get() = if (recorded.size < takesWanted) "${recorded.size + 1} of $takesWanted" else "Almost done"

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
        if (audio == null) return "I didn't hear anything. Say it again."
        if (step.kind == Kind.PHRASE && audio.size > MAX_PHRASE) return "That was longer than “$shown”. Say just the phrase."
        if (step.kind != Kind.PHRASE && heardAsPhrase) {
            val again = when (step.kind) {
                Kind.WORD -> "Say just “$lastShown”."
                Kind.SENTENCE -> "Say “The $last is over there.”"
                else -> "Say something else, the way you talk in the kitchen."
            }
            return "That sounded like “$shown”. $again"
        }
        recorded += audio
        return null
    }

    fun skip() {
        if (current?.skippable == true) recorded += null
    }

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
