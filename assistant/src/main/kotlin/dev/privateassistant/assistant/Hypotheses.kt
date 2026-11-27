package dev.privateassistant.assistant

/** One way the recogniser heard an utterance. [confidence] is the recogniser's own, 0-1, or null when it gives none. */
data class Hypothesis(val text: String, val confidence: Float? = null)

/**
 * Which of a recogniser's alternatives ("n-best") the assistant acts on (docs/SPEECH.md, "Alternatives").
 *
 * The recogniser's first hypothesis stands unless the command model could not place it ([Kind.MODEL]: it would go to
 * the language model) and an alternative is a command the assistant would carry out at once ([Kind.ACT]), with a
 * confident reading, and the recogniser found it about as likely. So "Blake" gives way to "play", while:
 * - a top the command model reads as a command, a question back or a refusal stands, whatever the alternatives are
 *   ("she turned off the lights", talk overheard, is never swapped for "turn off the lights");
 * - a top the recogniser itself is sure of ([RECOGNISER_SURE]) stands;
 * - an alternative the recogniser found much less likely ([RECOGNISER_RATIO]) is not taken;
 * - without the wake phrase (a follow-up window) the words may not be meant for the tablet, so an alternative is
 *   taken only when the recogniser scored it, never on its rank alone.
 *
 * What a sentence means is left to the models: [Read] comes from the command model and the planner, and nothing here
 * looks at the words.
 */
object Hypotheses {
    /** At most this many are read: the recogniser is asked for this many. */
    const val MAX = 5

    /** The command model's confidence an alternative needs: above the table's threshold, to overrule the recogniser's first choice. */
    const val ALTERNATIVE_MIN = 0.95f

    /** A top the recogniser scored at least this high stands. */
    const val RECOGNISER_SURE = 0.9f

    /** An alternative needs at least this share of the top's recogniser score. */
    const val RECOGNISER_RATIO = 0.5f

    /** Without recogniser scores, only alternatives this close to the top (the first three hypotheses) count. */
    const val UNSCORED_RANKS = 3

    enum class Kind {
        /** The assistant would act on it without the language model: a confident command it can carry out, or an owner's routine phrase. */
        ACT,

        /** It would ask back ("which one do you mean?", "what would you like me to do?"). */
        ASK,

        /** The command model says it asks for nothing (talk not meant for the tablet, "don't…"). */
        DECLINE,

        /** The command model could not place it: it would go to the language model. */
        MODEL,
    }

    /** What the command model and the planner make of one hypothesis; [confidence] is the command model's. */
    data class Read(val kind: Kind, val confidence: Float)

    enum class Reason { ONLY_ONE, TOP_UNDERSTOOD, TOP_CLEAR, NO_BETTER, ALTERNATIVE }

    data class Choice(val index: Int, val reason: Reason)

    /**
     * The reason the top stands before any alternative is read, or null when the alternatives must be read. Saves
     * the readings of the others in the common case, a top that is understood.
     */
    fun topStands(hypotheses: List<Hypothesis>, top: Read, addressed: Boolean): Reason? {
        if (hypotheses.size <= 1) return Reason.ONLY_ONE
        if (top.kind != Kind.MODEL) return Reason.TOP_UNDERSTOOD
        val c0 = hypotheses[0].confidence
        if (c0 != null && c0 >= RECOGNISER_SURE) return Reason.TOP_CLEAR
        if (!addressed && (c0 == null || hypotheses.drop(1).none { it.confidence != null })) return Reason.NO_BETTER
        return null
    }

    /** [reads] has one entry per hypothesis, in the same order. */
    fun choose(hypotheses: List<Hypothesis>, reads: List<Read>, addressed: Boolean): Choice {
        require(reads.size >= hypotheses.size) { "one reading per hypothesis" }
        topStands(hypotheses, reads[0], addressed)?.let { return Choice(0, it) }
        val c0 = hypotheses[0].confidence
        var best = -1
        var bestScore = 0f
        for (i in 1 until minOf(hypotheses.size, MAX)) {
            val h = hypotheses[i]
            val read = reads[i]
            if (h.text.isBlank() || read.kind != Kind.ACT || read.confidence < ALTERNATIVE_MIN) continue
            val ci = h.confidence
            val scored = c0 != null && ci != null
            when {
                scored -> if (ci!! < RECOGNISER_RATIO * c0!!) continue
                !addressed -> continue
                i >= UNSCORED_RANKS -> continue
            }
            // The recogniser's score where it gave one, else rank order: the earlier alternative wins a tie.
            val score = (if (scored) ci!! else 1f) * read.confidence
            if (score > bestScore) {
                best = i
                bestScore = score
            }
        }
        return if (best < 0) Choice(0, Reason.NO_BETTER) else Choice(best, Reason.ALTERNATIVE)
    }
}
