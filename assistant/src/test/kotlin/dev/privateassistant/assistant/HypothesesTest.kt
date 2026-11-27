package dev.privateassistant.assistant

import dev.privateassistant.assistant.Hypotheses.Kind
import dev.privateassistant.assistant.Hypotheses.Read
import dev.privateassistant.assistant.Hypotheses.Reason
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * The rules for picking one of the recogniser's alternatives ([Hypotheses]), with readings given by the test.
 * The top hypothesis stands unless the command model could not place it and an alternative is a confident
 * command the recogniser also found plausible; a clear non-command is never swapped for a command.
 */
class HypothesesTest {
    private fun h(text: String, confidence: Float? = null) = Hypothesis(text, confidence)
    private fun act(c: Float = 0.99f) = Read(Kind.ACT, c)
    private fun model(c: Float = 0.99f) = Read(Kind.MODEL, c)

    @Test
    fun oneHypothesisIsTakenAsItIs() {
        val choice = Hypotheses.choose(listOf(h("Blake")), listOf(model()), addressed = true)
        assertEquals(0, choice.index)
        assertEquals(Reason.ONLY_ONE, choice.reason)
    }

    @Test
    fun aMisheardCommandIsReplacedByTheAlternativeThatIsOne() {
        // "play" heard as "Blake": the command model sends "Blake" to the language model, "play" is a confident command.
        val choice = Hypotheses.choose(listOf(h("Blake"), h("play"), h("plate")), listOf(model(), act(0.996f), model()), addressed = true)
        assertEquals(1, choice.index)
        assertEquals(Reason.ALTERNATIVE, choice.reason)
    }

    @Test
    fun aTopThatIsACommandAlwaysStands() {
        // Even when a later alternative is a command too: the recogniser preferred the first.
        val hyps = listOf(h("turn off the kitchen"), h("turn on the kitchen"))
        assertEquals(Reason.TOP_UNDERSTOOD, Hypotheses.topStands(hyps, act(0.97f), addressed = true))
        assertEquals(0, Hypotheses.choose(hyps, listOf(act(0.97f), act(0.999f)), addressed = true).index)
    }

    @Test
    fun aClearNonCommandIsNeverSwappedForACommand() {
        // Talk overheard ("she turned off the lights"): the command model says it asks for nothing.
        val hyps = listOf(h("she turned off the lights"), h("turn off the lights"))
        val reads = listOf(Read(Kind.DECLINE, 0.99f), act())
        assertEquals(Reason.TOP_UNDERSTOOD, Hypotheses.topStands(hyps, reads[0], addressed = true))
        assertEquals(0, Hypotheses.choose(hyps, reads, addressed = true).index)
    }

    @Test
    fun aQuestionBackFromTheTopStands() {
        // "Turn on the lamp" with two lamps asks which; an alternative is not a guess at the answer.
        val hyps = listOf(h("turn on the lamp"), h("turn on the lamps"))
        assertEquals(0, Hypotheses.choose(hyps, listOf(Read(Kind.ASK, 0.99f), act()), addressed = true).index)
    }

    @Test
    fun aTopTheRecogniserIsSureOfStands() {
        val hyps = listOf(h("Blake", 0.93f), h("play", 0.6f))
        assertEquals(Reason.TOP_CLEAR, Hypotheses.topStands(hyps, model(), addressed = true))
        assertEquals(0, Hypotheses.choose(hyps, listOf(model(), act()), addressed = true).index)
    }

    @Test
    fun anAlternativeTheRecogniserFoundFarLessLikelyIsNotTaken() {
        val hyps = listOf(h("Blake", 0.8f), h("play", 0.3f))
        val choice = Hypotheses.choose(hyps, listOf(model(), act()), addressed = true)
        assertEquals(0, choice.index)
        assertEquals(Reason.NO_BETTER, choice.reason)
        // About as likely to the recogniser: taken.
        assertEquals(1, Hypotheses.choose(listOf(h("Blake", 0.5f), h("play", 0.45f)), listOf(model(), act()), addressed = true).index)
    }

    @Test
    fun anAlternativeMustBeAConfidentCommand() {
        val hyps = listOf(h("Blake"), h("play"))
        // Above the table's threshold, so the planner would act, but not sure enough to overrule the recogniser's first choice.
        assertEquals(0, Hypotheses.choose(hyps, listOf(model(), act(0.9f)), addressed = true).index)
        assertEquals(0, Hypotheses.choose(hyps, listOf(model(), Read(Kind.ASK, 0.99f)), addressed = true).index)
        assertEquals(0, Hypotheses.choose(hyps, listOf(model(), model()), addressed = true).index)
    }

    @Test
    fun inAFollowUpWindowAnAlternativeNeedsTheRecognisersOwnScores() {
        // Without the wake phrase the words may not be meant for the tablet: no swap on rank alone.
        val unscored = listOf(h("Blake"), h("play"))
        assertEquals(0, Hypotheses.choose(unscored, listOf(model(), act()), addressed = false).index)
        // With scores that make the alternative about as likely, it is taken there too.
        val scored = listOf(h("a TV", 0.4f), h("pause the TV", 0.38f))
        assertEquals(1, Hypotheses.choose(scored, listOf(model(0.67f), act()), addressed = false).index)
        // A score for the top only does not count as scores.
        assertEquals(0, Hypotheses.choose(listOf(h("a TV", 0.4f), h("pause the TV")), listOf(model(0.67f), act()), addressed = false).index)
    }

    @Test
    fun withoutScoresOnlyTheFirstFewAlternativesCount() {
        val hyps = listOf(h("Blake"), h("Blake."), h("Black"), h("play"), h("Lake"))
        assertEquals(0, Hypotheses.choose(hyps, listOf(model(), model(), model(), act(), model()), addressed = true).index)
        val near = listOf(h("Blake"), h("Blake."), h("play"))
        assertEquals(2, Hypotheses.choose(near, listOf(model(), model(), act()), addressed = true).index)
    }

    @Test
    fun theMostLikelyCommandAmongAlternativesWinsAndEarlierWinsTies() {
        val scored = listOf(h("Blake", 0.5f), h("play", 0.4f), h("pray", 0.45f))
        assertEquals(2, Hypotheses.choose(scored, listOf(model(), act(0.99f), act(0.99f)), addressed = true).index)
        val tied = listOf(h("Blake"), h("play"), h("play."))
        assertEquals(1, Hypotheses.choose(tied, listOf(model(), act(), act()), addressed = true).index)
    }

    @Test
    fun aBlankTopIsNotTheCallersToChooseFrom() {
        // The wake phrase alone is handled before choosing; an empty alternative is never chosen.
        val hyps = listOf(h("Blake"), h(""), h("play"))
        assertEquals(2, Hypotheses.choose(hyps, listOf(model(), act(), act()), addressed = true).index)
    }

    @Test
    fun theTopStandsWithoutReadingTheOthersWhenItIsUnderstood() {
        assertNull(Hypotheses.topStands(listOf(h("Blake"), h("play")), model(), addressed = true))
        assertEquals(Reason.ONLY_ONE, Hypotheses.topStands(listOf(h("Blake")), model(), addressed = true))
        // Nothing an alternative could win: in a window with no scores, the others are not read either.
        assertEquals(Reason.NO_BETTER, Hypotheses.topStands(listOf(h("Blake"), h("play")), model(), addressed = false))
    }
}
