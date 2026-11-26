package dev.privateassistant.assistant

import dev.privateassistant.core.ToolCall
import dev.privateassistant.core.ToolResult
import dev.privateassistant.core.ToolSpec
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The talker words a looked-up answer from the article's text only (docs/TALKER.md). The cases are Qwen3-0.6B's own
 * untrained answers on the tablet (docs/MODEL-PLAN.md, "The talker chosen"), on the Wikipedia fixture's summaries.
 */
class LookupAnswersTest {
    private val umami = Article("Umami", "Umami, or savoriness, is one of the five basic tastes. It is characteristic of broths and cooked meats.")
    private val roux = Article(
        "Roux",
        "Roux is a mixture of flour and fat cooked together and used to thicken sauces. Roux is typically made from equal parts of flour and fat by weight.",
    )
    private val brazil = Article(
        "Languages of Brazil",
        "Portuguese is the official and national language of Brazil, being widely spoken by nearly all of its population. Brazil is the most populous " +
            "Portuguese-speaking country in the world, with its lands comprising the majority of Portugal's former colonial holdings in the Americas.",
    )
    private val continent = Article(
        "Continent",
        "A continent is any of several large terrestrial geographical regions. Due to these varying definitions, the number of continents varies, up to " +
            "seven or as few as four. Most English-speaking countries recognize seven continents.",
    )
    private val chasseur = Article(
        "Chasseur (sauce)",
        "Sauce chasseur is a brown sauce used in French cuisine. It is typically made using demi-glace or espagnole sauce as a base, and includes " +
            "mushrooms and shallots or onions. It may also include tomatoes and a finishing of fines herbes.",
    )
    private val cooking = Article(
        "Cooking",
        "Cooking, also known as cookery, is the art, science and craft of using heat to make food more palatable, digestible, nutritious, or safe. " +
            "Cooking techniques and ingredients vary widely, from grilling food over an open fire, to using electric stoves, to baking in various types " +
            "of ovens, to boiling and blanching in water, reflecting local conditions, techniques and traditions.",
    )
    private val lima = Article("Lima", "Lima is the capital and largest city of Peru, as well as a primate city.")

    @Test
    fun answersTakenFromTheTextPass() {
        assertNull(LookupGuard.check("Umami is one of the five basic tastes, characterized by its savoriness found in broths and cooked meats.", "What is umami?", umami))
        assertNull(LookupGuard.check("A roux is a mixture of flour and fat cooked together to thicken sauces.", "What is a roux?", roux))
        assertNull(LookupGuard.check("Portuguese is the official language of Brazil.", "What language do they speak in Brazil?", brazil))
        assertNull(
            LookupGuard.check(
                "There are up to seven or as few as four continents, with most English-speaking countries recognizing seven.",
                "How many continents are there?", continent,
            ),
        )
    }

    @Test
    fun answersFromTheModelsOwnKnowledgeAreRefused() {
        // Neither sautéing nor "low heat" is in a summary about a sauce.
        assertNotNull(
            LookupGuard.check(
                "Sauté refers to a cooking technique where food is sautéed in a pan over low heat, often used to cook ingredients until they are tender or softened.",
                "What does sauté mean?", chasseur,
            ),
        )
        // Blanching is named in the text, but not what it is for.
        assertNotNull(
            LookupGuard.check(
                "Blanching in cooking refers to cooking a food in boiling water to remove some of the color and some of the nutrients, making it more palatable and safe.",
                "What does blanch mean in cooking?", cooking,
            ),
        )
        assertNotNull(LookupGuard.check("Lima is the capital of Peru, home to 10 million people.", "What's the capital of Peru?", lima))
        assertNotNull(LookupGuard.check("The capital of Peru is Cusco.", "What's the capital of Peru?", lima))
    }

    @Test
    fun theShapeOfASpokenAnswerIsChecked() {
        assertNotNull(LookupGuard.check("", "What is umami?", umami))
        assertNotNull(LookupGuard.check("Umami is:\n- a taste\n- savoriness", "What is umami?", umami))
        assertNotNull(LookupGuard.check("**Umami** is one of the five basic tastes.", "What is umami?", umami))
        // Cut off at the token limit.
        assertNotNull(LookupGuard.check("Umami is one of the five basic tastes and it is characteristic of", "What is umami?", umami))
        assertNotNull(LookupGuard.check("Umami is a taste. It is savoriness. It is in broths. It is in cooked meats.", "What is umami?", umami))
    }

    @Test
    fun onlyTheDeclineTheInstructionsAskForIsADecline() {
        for (d in listOf("The article doesn't say.", "The article doesn’t say", "the article doesn't say.")) assertTrue(LookupGuard.declines(d), d)
        // Other wordings are not guessed at: they are checked as answers, and talk about "the article" is not in the text.
        val other = "The article doesn't mention the difference between baking soda and baking powder."
        assertTrue(!LookupGuard.declines(other))
        assertNotNull(LookupGuard.check(other, "What's the difference between baking soda and baking powder?", Article("Baking", "Baking is a method of preparing food that uses dry heat.")))
        assertTrue(!LookupGuard.declines("Umami is one of the five basic tastes."))
        assertTrue(ModelLookupAnswerer.DECLINE in ModelLookupAnswerer.INSTRUCTIONS)
    }

    @Test
    fun cleanKeepsOnlyTheAnswer() {
        assertEquals("Lima is the capital of Peru.", LookupGuard.clean("Answer: \"Lima is the capital of Peru.\""))
        assertEquals("Lima is the capital of Peru.", LookupGuard.clean("  Lima is the capital of Peru.\n\nQuestion: next"))
    }

    private class Talker(var reply: String = "", val hang: Boolean = false, override val isAvailable: Boolean = true) : LlmEngine {
        val prompts = ArrayList<String>()
        val inputs = ArrayList<String>()
        override suspend fun newSession(systemPrompt: String, tools: List<ToolSpec>, history: List<LlmExchange>): LlmSession {
            prompts += systemPrompt
            return object : LlmSession {
                override suspend fun send(userText: String, preamble: String?): LlmTurn {
                    inputs += userText
                    if (hang) awaitCancellation()
                    return LlmTurn(reply)
                }
                override suspend fun sendToolResults(results: List<Pair<ToolCall, ToolResult>>) = error("not used")
                override fun close() {}
            }
        }
    }

    @Test
    fun aGoodAnswerIsSpokenWithItsSource() = runTest {
        val talker = Talker("Portuguese is the official language of Brazil.")
        val spoken = ModelLookupAnswerer(talker).answer("What language do they speak in Brazil", brazil)
        assertEquals("Wikipedia says: Portuguese is the official language of Brazil.", spoken)
        // The fixed instructions, so the engine reads them once; the question and the text in the request.
        assertEquals(listOf(ModelLookupAnswerer.INSTRUCTIONS), talker.prompts)
        assertTrue(talker.inputs.single().startsWith("Question: What language do they speak in Brazil\nText: Portuguese is the official"))
    }

    @Test
    fun whenTheTextDoesNotAnswerNothingIsReadOut() = runTest {
        // An unrelated article (Wikipedia's top hit for "al dente" was a film) is not read out as if it were an answer.
        val film = Article("Spy Hard", "Spy Hard is a 1996 American spy parody film starring Leslie Nielsen.")
        assertEquals("", ModelLookupAnswerer(Talker("The article doesn't say.")).answer("What does al dente mean", film))
    }

    @Test
    fun anAnswerThatTalksAboutTheArticleFallsBackToTheSummary() = runTest {
        val talker = Talker("The article mentions that Portuguese is the official language of Brazil.")
        assertEquals(ExtractiveAnswerer.answer("What language do they speak in Brazil", brazil), ModelLookupAnswerer(talker).answer("What language do they speak in Brazil", brazil))
    }

    @Test
    fun anAnswerThatFailsTheCheckOrIsLateFallsBackToTheSummary() = runTest {
        val invented = Talker("The capital of Peru is Cusco.")
        assertEquals(ExtractiveAnswerer.answer("What's the capital of Peru", lima), ModelLookupAnswerer(invented).answer("What's the capital of Peru", lima))
        val late = ModelLookupAnswerer(Talker(hang = true), budgetMillis = 3_000)
        assertEquals(ExtractiveAnswerer.answer("What's the capital of Peru", lima), late.answer("What's the capital of Peru", lima))
        val missing = ModelLookupAnswerer(Talker("Lima.", isAvailable = false))
        assertEquals(ExtractiveAnswerer.answer("What's the capital of Peru", lima), missing.answer("What's the capital of Peru", lima))
        val broken = object : LlmEngine {
            override val isAvailable = true
            override suspend fun newSession(systemPrompt: String, tools: List<ToolSpec>, history: List<LlmExchange>): LlmSession = error("boom")
        }
        assertEquals(ExtractiveAnswerer.answer("What's the capital of Peru", lima), ModelLookupAnswerer(broken).answer("What's the capital of Peru", lima))
        assertEquals(ExtractiveAnswerer.answer("What's the capital of Peru", lima), ModelLookupAnswerer(null).answer("What's the capital of Peru", lima))
    }

    @Test
    fun aLongSummaryIsShortenedBeforeTheModelReadsIt() = runTest {
        val talker = Talker("Roux is a mixture of flour and fat.")
        val long = Article("Roux", roux.extract + " " + "Roux is used as a thickening agent for gravy, sauces, soups, and stews. ".repeat(30))
        ModelLookupAnswerer(talker).answer("What is a roux", long)
        assertTrue(talker.inputs.single().length <= ModelLookupAnswerer.MAX_TEXT_CHARS + 200, "${talker.inputs.single().length}")
    }
}
