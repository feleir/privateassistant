package dev.privateassistant.assistant

import dev.privateassistant.core.ToolCall
import dev.privateassistant.core.ToolResult
import dev.privateassistant.core.ToolSpec
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Wikipedia gives three candidates, ranked on the tablet (docs/LOOKUP-SOURCES.md, "What was built"). The talker reads
 * one at a time, in its trained format. When it declines the first ("The article doesn't say.") and the 3 s budget
 * still has room for reading the next, it reads the next. A later candidate is spoken only as a checked talker answer:
 * never its summary read out unchecked, since a lower hit is more often an unrelated page. Reading the next is
 * [ModelLookupAnswerer]'s `readsNext`, off in the app (measured in docs/LOOKUP-SOURCES.md).
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class LookupCandidatesTest {
    private val q = "What's the capital of Peru"
    private val film = Article("Peru (film)", "Peru is a 2018 Indian film directed by an unnamed director.")
    private val lima = Article("Lima", "Lima is the capital and largest city of Peru, as well as a primate city.")
    private val viceroyalty = Article("Viceroyalty of Peru", "The Viceroyalty of Peru was a Spanish imperial provincial administrative district.")
    private val source = ModelLookupAnswerer.SOURCE
    private val decline = ModelLookupAnswerer.DECLINE

    /** One scripted reply per request, each written [millis] after it was asked; [hang] never answers. */
    private class Scripted(private val replies: List<Pair<String, Long>>, private val hangFrom: Int = Int.MAX_VALUE) : LlmEngine {
        val inputs = ArrayList<String>()
        override val isAvailable = true
        override suspend fun newSession(systemPrompt: String, tools: List<ToolSpec>, history: List<LlmExchange>): LlmSession = object : LlmSession {
            override suspend fun send(userText: String, preamble: String?): LlmTurn = LlmTurn(next(userText))
            override suspend fun stream(userText: String, preamble: String?, onText: (String) -> Unit): LlmTurn {
                val text = next(userText)
                pieces(text).forEach(onText)
                return LlmTurn(text)
            }
            override suspend fun sendToolResults(results: List<Pair<ToolCall, ToolResult>>) = error("not used")
            override fun close() {}
        }

        private suspend fun next(userText: String): String {
            val i = inputs.size
            inputs += userText
            if (i >= hangFrom) awaitCancellation()
            val (text, millis) = replies[i]
            delay(millis)
            return text
        }
    }

    private fun TestScope.answerer(talker: LlmEngine) = ModelLookupAnswerer(talker, budgetMillis = 3_000, clock = { currentTime }, readsNext = true)

    @Test
    fun aDeclineTriesTheNextCandidateWhileTheBudgetHasRoom() = runTest {
        val talker = Scripted(listOf(decline to 1_000L, "Lima is the capital of Peru." to 600L))
        val draft = answerer(talker).draft(q, listOf(film, lima, viceroyalty))
        assertEquals("$source Lima is the capital of Peru.", draft.text)
        assertEquals(2, draft.tried)
        // One text at a time, each in the exact trained format.
        assertEquals(listOf(ModelLookupAnswerer.request(q, film), ModelLookupAnswerer.request(q, lima)), talker.inputs)
        assertTrue(currentTime <= 3_000, "took $currentTime ms")
    }

    @Test
    fun theAppReadsOnlyTheFirstCandidate() = runTest {
        // Off by default: on the saved fixture it found no answer and only made the decline later (docs/LOOKUP-SOURCES.md).
        val talker = Scripted(listOf(decline to 1_000L, "Lima is the capital of Peru." to 600L))
        assertEquals("", ModelLookupAnswerer(talker, clock = { currentTime }).answer(q, listOf(film, lima)))
        assertEquals(1, talker.inputs.size)
    }

    @Test
    fun anAnswerFromTheFirstCandidateEndsIt() = runTest {
        val talker = Scripted(listOf("Lima is the capital of Peru." to 1_000L))
        assertEquals("$source Lima is the capital of Peru.", answerer(talker).answer(q, listOf(lima, film)))
        assertEquals(1, talker.inputs.size)
    }

    @Test
    fun withoutRoomForAnotherReadingTheDeclineStands() = runTest {
        // The decline took 2.5 s: reading Lima's text would not fit in the 0.5 s left.
        val talker = Scripted(listOf(decline to 2_500L, "Lima is the capital of Peru." to 100L))
        val draft = answerer(talker).draft(q, listOf(film, lima))
        assertEquals("", draft.text)
        assertEquals(1, talker.inputs.size)
        assertTrue(!answerer(talker).fits(q, lima, millisLeft = 500))
        assertTrue(answerer(talker).fits(q, lima, millisLeft = 3_000))
    }

    @Test
    fun aLongerTextNeedsMoreRoom() = runTest {
        val long = Article("Lima", lima.extract + " Lima is home to many people and many things.".repeat(10))
        val a = answerer(Scripted(emptyList()))
        assertTrue(a.estimateMillis(q, long) > a.estimateMillis(q, lima))
        // About 100 tokens of question and text, read at the tablet's slowest measured 90 tokens a second, plus a
        // first short sentence written: between one and two seconds.
        val typical = Article("Lima", "Lima is the capital and largest city of Peru. ".repeat(9).trim())
        assertTrue(a.estimateMillis(q, typical) in 1_000..2_000, "${a.estimateMillis(q, typical)}")
    }

    @Test
    fun aLaterCandidateIsNeverReadOutUnchecked() = runTest {
        // The talker invents on the second text: the second summary is not read out instead, as the first's would be.
        val invented = Scripted(listOf(decline to 800L, "Lima is home to 10 million people." to 500L))
        assertEquals("", answerer(invented).answer(q, listOf(film, lima)))
        // Late on the second: nothing, and within the one 3 s budget.
        val late = Scripted(listOf(decline to 800L), hangFrom = 1)
        val start = currentTime
        assertEquals("", answerer(late).answer(q, listOf(film, lima)))
        assertTrue(currentTime - start <= 3_000, "took ${currentTime - start} ms")
    }

    @Test
    fun theFirstCandidateKeepsItsFallback() = runTest {
        // Invented on the first: its summary is read, as before, and no other candidate is tried.
        val talker = Scripted(listOf("The capital of Peru is Cusco." to 500L, "Lima is the capital of Peru." to 500L))
        assertEquals(ExtractiveAnswerer.answer(q, lima), answerer(talker).answer(q, listOf(lima, viceroyalty)))
        assertEquals(1, talker.inputs.size)
        // No talker: the first candidate's summary.
        assertEquals(ExtractiveAnswerer.answer(q, lima), ModelLookupAnswerer(null).answer(q, listOf(lima, film)))
    }

    @Test
    fun aStreamedDeclineSaysNothingAndTheNextAnswerIsSaid() = runTest {
        val talker = Scripted(listOf(decline to 1_000L, "Lima is the capital of Peru." to 600L))
        val speech = RecordingSpeech()
        val draft = withContext(speech) { answerer(talker).draft(q, listOf(film, lima)) }
        assertEquals("$source Lima is the capital of Peru.", draft.text)
        assertEquals(listOf(source, "Lima is the capital of Peru."), speech.said)
    }

    @Test
    fun aStreamedLaterCandidateThatFailsSaysNothing() = runTest {
        val talker = Scripted(listOf(decline to 800L, "Lima is home to 10 million people." to 500L))
        val speech = RecordingSpeech()
        val draft = withContext(speech) { answerer(talker).draft(q, listOf(film, lima)) }
        assertEquals("", draft.text)
        assertEquals(emptyList(), speech.said)
    }

    @Test
    fun generalQuestionsHandsOverTheCandidatesInOrder() = runTest {
        val talker = Scripted(listOf(decline to 1_000L, "Lima is the capital of Peru." to 600L))
        val search = object : ArticleSearch {
            override suspend fun find(question: String) = error("not used")
            override suspend fun candidates(question: String) = listOf(film, Article("Peru", "Peru may refer to:"), lima)
        }
        val questions = GeneralQuestions(online = { true }, lookupsOn = { true }, search = search, answerer = answerer(talker))
        assertEquals("$source Lima is the capital of Peru.", questions.answer("What's the capital of Peru?").text)
        // The list of meanings answers nothing, so the talker never reads it.
        assertEquals(listOf(ModelLookupAnswerer.request(q, film), ModelLookupAnswerer.request(q, lima)), talker.inputs)
        // Without the talker, the first is read.
        val plain = GeneralQuestions(online = { true }, lookupsOn = { true }, search = search)
        assertEquals(ExtractiveAnswerer.answer(q, film), plain.answer("What's the capital of Peru?").text)
    }
}
