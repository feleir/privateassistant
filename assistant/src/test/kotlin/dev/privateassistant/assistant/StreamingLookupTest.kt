package dev.privateassistant.assistant

import dev.privateassistant.core.ToolCall
import dev.privateassistant.core.ToolResult
import dev.privateassistant.core.ToolSpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A looked-up answer streamed into speech (docs/TALKER.md, "Streaming into speech"): only whole sentences that pass
 * [LookupGuard] are said, the decline never is, and whatever goes wrong falls back as before.
 */
class StreamingLookupTest {
    private val lima = Article("Lima", "Lima is the capital and largest city of Peru, as well as a primate city.")
    private val roux = Article(
        "Roux",
        "Roux is a mixture of flour and fat cooked together and used to thicken sauces. Roux is typically made from equal parts of flour and fat by weight.",
    )
    private val chasseur = Article(
        "Chasseur (sauce)",
        "Sauce chasseur is a brown sauce used in French cuisine. It is typically made using demi-glace or espagnole sauce as a base, and includes " +
            "mushrooms and shallots or onions. It may also include tomatoes and a finishing of fines herbes.",
    )
    private val umami = Article("Umami", "Umami, or savoriness, is one of the five basic tastes. It is characteristic of broths and cooked meats.")
    private val source = ModelLookupAnswerer.SOURCE

    // ---- the sentence splitter ---------------------------------------------------------------------------------

    private fun SentenceStream.pushAll(vararg pieces: String): List<String> = pieces.flatMap { push(it) }

    @Test
    fun aSentenceIsHandedOutOnceTheNextWordShowsItHasEnded() {
        val s = SentenceStream()
        assertEquals(emptyList(), s.pushAll("Roux", " is", " a", " mixture", " of", " flour", " and", " fat", "."))
        // "fat." could still be "fat.5" or the end of the text: the space after it settles it.
        assertEquals(listOf("Roux is a mixture of flour and fat."), s.push(" It"))
        assertEquals(emptyList(), s.pushAll(" thickens", " sauces", "."))
        assertEquals(listOf("It thickens sauces."), s.finish())
        assertEquals(emptyList(), s.finish())
    }

    @Test
    fun theWholeTextAtOnceIsSplitToo() {
        val s = SentenceStream()
        assertEquals(listOf("Lima is the capital of Peru."), s.push("Lima is the capital of Peru. It is the largest city."))
        assertEquals(listOf("It is the largest city."), s.finish())
    }

    @Test
    fun sentencesSplitWhereTheGuardSplitsThem() {
        // The guard counts "a.m." as part of a sentence, so the splitter does too.
        val s = SentenceStream()
        val out = s.pushAll("It opens at 9", " a.m.", " on Mondays.", " It closes", " late!", " Really?", " Yes.") + s.finish()
        assertEquals(listOf("It opens at 9 a.m. on Mondays.", "It closes late!", "Really?", "Yes."), out)
        assertEquals(out.size, ReplyGuard.sentences(out.joinToString(" ")).size)
        // A decimal is no sentence end.
        assertEquals(listOf("Use 2.5 cups of flour."), SentenceStream().let { it.pushAll("Use 2", ".", "5 cups of flour.") + it.finish() })
    }

    @Test
    fun aLabelAndQuotesAroundTheAnswerAreDropped() {
        val s = SentenceStream()
        s.pushAll("Ans", "wer")
        // Still possibly the "Answer:" label: nothing of it counts as the answer yet.
        assertEquals("", s.text)
        assertEquals(listOf("Lima is the capital of Peru."), s.pushAll(":", " \"", "Lima", " is the capital of Peru.", " It is big", ".\""))
        assertEquals(listOf("It is big."), s.finish())
        assertEquals(listOf("Lima is the capital of Peru."), SentenceStream().let { it.pushAll("Answer: Lima is the capital of Peru.") + it.finish() })
    }

    @Test
    fun aLineBreakIsASpaceAndABlankLineOrAFurtherTurnEndsTheAnswer() {
        val s = SentenceStream()
        assertEquals(listOf("Lima is the capital."), s.pushAll("Lima is the capital.", "\n", "It is big."))
        assertFalse(s.ended)
        assertEquals(listOf("It is big."), s.finish())

        val blank = SentenceStream()
        assertEquals(listOf("Lima is the capital."), blank.pushAll("Lima is the capital.", "\n"))
        blank.push("\nQuestion: what else")
        assertTrue(blank.ended)
        assertEquals(emptyList(), blank.finish())

        val turn = SentenceStream()
        turn.pushAll("Lima is the capital.\n", "Quest")
        assertFalse(turn.ended)
        // The start of a line that may be a further turn is not part of the answer yet.
        assertEquals("Lima is the capital.", turn.text.trim())
        turn.push("ion: and Chile?")
        assertTrue(turn.ended)
        assertEquals(emptyList(), turn.finish())
    }

    @Test
    fun anUnfinishedSentenceIsHandedOutOnlyAtTheEnd() {
        val s = SentenceStream()
        assertEquals(emptyList(), s.pushAll("Umami is one of", " the five basic tastes and"))
        assertEquals(listOf("Umami is one of the five basic tastes and"), s.finish())
    }

    @Test
    fun theTextSoFarHoldsBackAClosingQuote() {
        val s = SentenceStream()
        s.pushAll("\"The article", " doesn't say.\"")
        assertEquals("The article doesn't say.", s.text)
        assertTrue(LookupGuard.mayDecline(s.text))
    }

    // ---- the decline, recognised as early as it can be ---------------------------------------------------------

    @Test
    fun textMayStillBeTheDeclineOnlyWhileItFollowsTheDeclineExactly() {
        for (t in listOf("", "The", "The article doesn", "the ARTICLE doesn’t say", "The article doesn't say.", "The article doesn't say!", "The article doesn't say..")) {
            assertTrue(LookupGuard.mayDecline(t), t)
        }
        for (t in listOf("Umami", "Lima is", "The article says", "The article doesn't say. But", "The article doesn't say what")) {
            assertFalse(LookupGuard.mayDecline(t), t)
        }
        // Whatever may still decline also matches the full rule once it is finished.
        assertTrue(LookupGuard.declines("The article doesn't say!"))
    }

    // ---- the per-sentence guard --------------------------------------------------------------------------------

    @Test
    fun everySentenceSaidSoFarMustPassTheWholeGuardTogether() {
        val q = "What's the capital of Peru"
        assertNull(LookupGuard.checkSentences(listOf("Lima is the capital of Peru."), q, lima))
        assertNotNull(LookupGuard.checkSentences(listOf("Lima is the capital of Peru.", "It has 10 million people."), q, lima))
        // The decline is never an answer sentence, even where the text happens to contain its words.
        val talky = Article("Lima", "Lima is the capital of Peru. The article doesn't say more.")
        assertNotNull(LookupGuard.checkSentences(listOf("Lima is the capital of Peru.", "The article doesn't say."), q, talky))
        assertNotNull(LookupGuard.checkSentences(emptyList(), q, lima))
    }

    // ---- streaming a lookup answer -----------------------------------------------------------------------------

    @Test
    fun aGoodAnswerIsSaidSentenceBySentenceWhileItIsWritten() = runTest {
        val text = "Roux is a mixture of flour and fat cooked together. It is used to thicken sauces."
        val talker = StreamingTalker(text)
        val speech = RecordingSpeech { talker.emitted }
        val draft = withContext(speech) { ModelLookupAnswerer(talker).draft("What is a roux", roux) }
        assertEquals("$source $text", draft.text)
        assertTrue(draft.fromModel)
        assertEquals(listOf(source), speech.prepared)
        assertEquals(listOf(source, "Roux is a mixture of flour and fat cooked together.", "It is used to thicken sauces."), speech.said)
        // The source as soon as the answer could no longer be the decline, the first sentence long before the end.
        assertTrue(speech.saidAfter[0] <= 2, "source after ${speech.saidAfter[0]} pieces")
        assertTrue(speech.saidAfter[1] < talker.pieces.size, "first sentence after ${speech.saidAfter[1]} of ${talker.pieces.size} pieces")
        assertEquals(1, talker.streams)
    }

    @Test
    fun aLaterSentenceThatFailsIsNotSaidAndTheAnswerEndsBeforeIt() = runTest {
        val talker = StreamingTalker("Lima is the capital of Peru. It is home to 10 million people. It is on the coast of the Pacific.")
        val speech = RecordingSpeech()
        val draft = withContext(speech) { ModelLookupAnswerer(talker).draft("What's the capital of Peru", lima) }
        assertEquals(listOf(source, "Lima is the capital of Peru."), speech.said)
        assertEquals("$source Lima is the capital of Peru.", draft.text)
        assertTrue(draft.fromModel)
        assertNotNull(draft.dropped)
        assertTrue("number" in draft.dropped!!, draft.dropped)
        // Nothing after the cut can be used, so the talker is stopped instead of writing on.
        assertTrue(talker.cancelled)
    }

    @Test
    fun aDeclineIsNeverSaid() = runTest {
        val film = Article("Spy Hard", "Spy Hard is a 1996 American spy parody film starring Leslie Nielsen.")
        for (raw in listOf("The article doesn't say.", "Answer: \"The article doesn’t say.\"", "The article doesn't say.\n\nQuestion: what is al dente")) {
            val speech = RecordingSpeech()
            val draft = withContext(speech) { ModelLookupAnswerer(StreamingTalker(raw)).draft("What does al dente mean", film) }
            assertEquals("", draft.text, raw)
            assertEquals(emptyList(), speech.said, raw)
        }
    }

    @Test
    fun aDeclineAfterAGoodSentenceEndsTheAnswerThere() = runTest {
        // The decline would pass the word checks against this text, but it is never said as part of an answer.
        val talky = Article("Lima", "Lima is the capital of Peru. The article doesn't say more.")
        val speech = RecordingSpeech()
        val draft = withContext(speech) { ModelLookupAnswerer(StreamingTalker("Lima is the capital of Peru. The article doesn't say.")).draft("What's the capital of Peru", talky) }
        assertEquals(listOf(source, "Lima is the capital of Peru."), speech.said)
        assertEquals("$source Lima is the capital of Peru.", draft.text)
    }

    @Test
    fun whenNoSentencePassesTheSummaryIsSaidAfterTheSource() = runTest {
        val raw = "Sauté refers to a cooking technique where food is sautéed in a pan over low heat, often used to cook ingredients until they are tender or softened."
        val speech = RecordingSpeech()
        val draft = withContext(speech) { ModelLookupAnswerer(StreamingTalker(raw)).draft("What does sauté mean", chasseur) }
        val fallback = ExtractiveAnswerer.answer("What does sauté mean", chasseur)
        assertEquals(fallback, draft.text)
        assertFalse(draft.fromModel)
        assertNotNull(draft.rejected)
        assertEquals(source, speech.said.first())
        assertEquals(fallback, speech.said.joinToString(" "))
    }

    @Test
    fun withNothingSaidYetTheOutcomeIsTheSameAsWithoutStreaming() = runTest {
        val q = "What is umami"
        val cases = listOf(
            "Umami is one of the five basic tastes, characterized by its savoriness found in broths and cooked meats.",
            "The article doesn't say.",
            "The article doesn't say. Umami is a taste.",
            "Umami was discovered in 1908 by a Japanese chemist.",
            "**Umami** is one of the five basic tastes.",
            "Umami is one of the five basic tastes and it is characteristic of",
            "Answer: \"Umami is one of the five basic tastes.\"",
        )
        for (raw in cases) {
            val plain = ModelLookupAnswerer(StreamingTalker(raw)).draft(q, umami)
            val speech = RecordingSpeech()
            val streamed = withContext(speech) { ModelLookupAnswerer(StreamingTalker(raw)).draft(q, umami) }
            assertEquals(plain.text, streamed.text, raw)
            assertEquals(plain.fromModel, streamed.fromModel, raw)
            // What was said is exactly the answer, or nothing for the decline.
            assertEquals(plain.text, speech.said.joinToString(" "), raw)
        }
    }

    @Test
    fun aLateTalkerFallsBackOrKeepsWhatWasAlreadySaid() = runTest {
        val q = "What's the capital of Peru"
        val silent = RecordingSpeech()
        val nothing = withContext(silent) { ModelLookupAnswerer(StreamingTalker("", hangAfter = 0), budgetMillis = 3_000).draft(q, lima) }
        assertEquals(ExtractiveAnswerer.answer(q, lima), nothing.text)
        assertEquals("timeout", nothing.rejected)
        assertEquals(nothing.text, silent.said.joinToString(" "))

        val speech = RecordingSpeech()
        val talker = StreamingTalker("Lima is the capital of Peru. It is", hangAfter = 8)
        val some = withContext(speech) { ModelLookupAnswerer(talker, budgetMillis = 3_000).draft(q, lima) }
        assertEquals("$source Lima is the capital of Peru.", some.text)
        assertTrue(some.fromModel)
        assertEquals("timeout", some.dropped)
        assertEquals(listOf(source, "Lima is the capital of Peru."), speech.said)
        assertTrue(talker.cancelled)
    }

    @Test
    fun aBrokenTalkerFallsBackOrKeepsWhatWasAlreadySaid() = runTest {
        val q = "What's the capital of Peru"
        val before = RecordingSpeech()
        val failed = withContext(before) { ModelLookupAnswerer(StreamingTalker("Lima is", failAfter = 0)).draft(q, lima) }
        assertEquals(ExtractiveAnswerer.answer(q, lima), failed.text)
        assertTrue(failed.rejected!!.startsWith("error"))

        val after = RecordingSpeech()
        val kept = withContext(after) { ModelLookupAnswerer(StreamingTalker("Lima is the capital of Peru. It is big.", failAfter = 8)).draft(q, lima) }
        assertEquals("$source Lima is the capital of Peru.", kept.text)
        assertEquals(listOf(source, "Lima is the capital of Peru."), after.said)
    }

    @Test
    fun theTalkerIsStoppedWhenItGoesOnPastTheAnswer() = runTest {
        val talker = StreamingTalker("Lima is the capital of Peru.\n\nQuestion: What is the capital of Chile?\nText: Santiago is the capital of Chile.")
        val speech = RecordingSpeech()
        val draft = withContext(speech) { ModelLookupAnswerer(talker).draft("What's the capital of Peru", lima) }
        assertEquals("$source Lima is the capital of Peru.", draft.text)
        assertTrue(talker.cancelled)
        assertTrue(talker.emitted < talker.pieces.size)
    }

    @Test
    fun cancellingTheRequestStopsTheTalkerAndNothingMoreIsSaid() = runTest {
        val talker = StreamingTalker("Lima is the capital of Peru. It is the largest city of Peru.", perPieceMillis = 50)
        val speech = RecordingSpeech()
        val job = launch { withContext(speech) { ModelLookupAnswerer(talker).draft("What's the capital of Peru", lima) } }
        advanceTimeBy(10 * 50L + 1)
        job.cancel()
        job.join()
        assertTrue(talker.cancelled)
        val saidThen = speech.said.toList()
        advanceTimeBy(10_000)
        assertEquals(saidThen, speech.said)
        assertFalse("It is the largest city of Peru." in speech.said)
    }

    @Test
    fun withoutSpeechTheAnswerIsWrittenWholeAsBefore() = runTest {
        val talker = StreamingTalker("Lima is the capital of Peru.")
        val draft = ModelLookupAnswerer(talker).draft("What's the capital of Peru", lima)
        assertEquals("$source Lima is the capital of Peru.", draft.text)
        assertEquals(0, talker.streams)
        assertEquals(1, talker.sends)
    }

    @Test
    fun anEngineThatCannotStreamGivesItsTextAtOnce() = runTest {
        // LlmSession.stream's default: the whole answer in one piece, split and checked the same way.
        val whole = object : LlmEngine {
            override val isAvailable = true
            override suspend fun newSession(systemPrompt: String, tools: List<ToolSpec>, history: List<LlmExchange>): LlmSession = object : LlmSession {
                override suspend fun send(userText: String, preamble: String?) = LlmTurn("Lima is the capital of Peru. It is the largest city of Peru.")
                override suspend fun sendToolResults(results: List<Pair<ToolCall, ToolResult>>) = error("not used")
                override fun close() {}
            }
        }
        val speech = RecordingSpeech()
        val draft = withContext(speech) { ModelLookupAnswerer(whole).draft("What's the capital of Peru", lima) }
        assertEquals("$source Lima is the capital of Peru. It is the largest city of Peru.", draft.text)
        assertEquals(listOf(source, "Lima is the capital of Peru.", "It is the largest city of Peru."), speech.said)
    }

    @Test
    fun noEngineMeansTheSummaryAsBefore() = runTest {
        val speech = RecordingSpeech()
        val draft = withContext(speech) { ModelLookupAnswerer(null).draft("What's the capital of Peru", lima) }
        assertEquals(ExtractiveAnswerer.answer("What's the capital of Peru", lima), draft.text)
        // Not said here: the voice loop speaks a reply nobody streamed as it always has.
        assertEquals(emptyList(), speech.said)
    }

    @Test
    fun generalQuestionsPassTheStreamedAnswerOnUnchanged() = runTest {
        val talker = StreamingTalker("Lima is the capital of Peru.")
        val questions = GeneralQuestions(online = { true }, lookupsOn = { true }, search = { lima }, answerer = ModelLookupAnswerer(talker))
        val speech = RecordingSpeech()
        val turn = withContext(speech) { questions.answer("What's the capital of Peru?") }
        assertEquals("$source Lima is the capital of Peru.", turn.text)
        assertTrue(turn.outsideText)
        assertEquals(turn.text, speech.said.joinToString(" "))
    }
}

/** Says nothing; records what an answerer prepared and said, and how far the talker had got at each part. */
internal class RecordingSpeech(private val progress: () -> Int = { -1 }) : AnswerSpeech() {
    val prepared = ArrayList<String>()
    val said = ArrayList<String>()
    val saidAfter = ArrayList<Int>()
    override fun prepare(text: String) {
        prepared += text
    }

    override fun say(text: String) {
        said += text
        saidAfter += progress()
    }
}

/** Qwen-sized pieces of a text: words with their leading space, long words in parts. */
internal fun pieces(text: String): List<String> =
    Regex("\\s*\\S+").findAll(text).flatMap { m -> m.value.chunked(6) }.toList()

/**
 * A talker that writes [text] piece by piece: the first after [firstMillis], then one every [perPieceMillis]. It hangs
 * after [hangAfter] pieces or throws after [failAfter], and records being cancelled.
 */
internal class StreamingTalker(
    text: String,
    private val firstMillis: Long = 0,
    private val perPieceMillis: Long = 1,
    private val hangAfter: Int? = null,
    private val failAfter: Int? = null,
) : LlmEngine {
    val pieces = pieces(text)
    @Volatile var emitted = 0
    @Volatile var cancelled = false
    var streams = 0
    var sends = 0
    override val isAvailable = true

    override suspend fun newSession(systemPrompt: String, tools: List<ToolSpec>, history: List<LlmExchange>): LlmSession = object : LlmSession {
        override suspend fun send(userText: String, preamble: String?): LlmTurn {
            sends++
            val out = StringBuilder()
            write { out.append(it) }
            return LlmTurn(out.toString().trim())
        }

        override suspend fun stream(userText: String, preamble: String?, onText: (String) -> Unit): LlmTurn {
            streams++
            val out = StringBuilder()
            write {
                out.append(it)
                onText(it)
            }
            return LlmTurn(out.toString().trim())
        }

        override suspend fun sendToolResults(results: List<Pair<ToolCall, ToolResult>>) = error("not used")
        override fun close() {}
    }

    private suspend fun write(onPiece: (String) -> Unit) {
        try {
            delay(firstMillis)
            for ((i, p) in pieces.withIndex()) {
                if (i == hangAfter) awaitCancellation()
                if (i == failAfter) throw IllegalStateException("native failure")
                if (i > 0) delay(perPieceMillis)
                onPiece(p)
                emitted++
            }
            if (hangAfter != null && hangAfter >= pieces.size) awaitCancellation()
        } catch (c: CancellationException) {
            cancelled = true
            throw c
        }
    }
}
