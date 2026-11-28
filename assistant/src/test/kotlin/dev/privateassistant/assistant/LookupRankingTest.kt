package dev.privateassistant.assistant

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Choosing among Wikipedia's top three on the tablet (docs/LOOKUP-SOURCES.md, "What was built"): by how much of the
 * question's content each title and intro hold. Retrieval ranking only; the cases are real responses saved in
 * src/test/resources/lookup.
 */
class LookupRankingTest {
    private fun hits(name: String) = WikipediaSearch.parse(File("src/test/resources/lookup/$name").readText())

    private fun best(question: String, name: String) = LookupRanking.rank(question, hits(name)).first().article.title

    @Test
    fun theQuestionsTermsLeaveOutFunctionWordsAndEndings() {
        assertEquals(listOf("boil", "egg"), LookupRanking.terms("How long do I boil an egg"))
        assertEquals(listOf("capital", "peru"), LookupRanking.terms("What's the capital of Peru"))
        // Accents and endings set aside, so "sauté" meets "Sautéing" and "baking" meets "baked".
        assertEquals(LookupRanking.terms("sauté"), LookupRanking.terms("Sautéing"))
        assertEquals(LookupRanking.terms("baking"), LookupRanking.terms("baked"))
        assertEquals(LookupRanking.terms("potatoes"), LookupRanking.terms("potato"))
        // Numbers are content.
        assertEquals(listOf("180", "degr", "celsiu", "fahrenheit"), LookupRanking.terms("What is 180 degrees Celsius in Fahrenheit"))
    }

    @Test
    fun theShorterSearchIsTheQuestionWithoutItsFunctionWords() {
        assertEquals("sauté", LookupRanking.keywords("What does sauté mean"))
        assertEquals("al dente", LookupRanking.keywords("What does al dente mean"))
        assertEquals("steak medium rare", LookupRanking.keywords("How do I know when steak is medium rare"))
        assertEquals("capital Peru", LookupRanking.keywords("What's the capital of Peru"))
    }

    @Test
    fun theTitleThatNamesOnlyWhatWasAskedWins() {
        // Wikipedia's top hit was the 2018 film; the novel is second.
        assertEquals("The Man Who Killed Don Quixote", hits("wrote-don-quixote.json").first().title)
        assertEquals("Don Quixote", best("who wrote don quixote", "wrote-don-quixote.json"))
        // Wikipedia's top hit was a game.
        assertEquals("Egg, Inc.", hits("buy-an-egg.json").first().title)
        assertEquals("Eggs as food", best("how can I buy an egg", "buy-an-egg.json"))
        assertEquals("Boiled egg", best("How long do I boil an egg", "boil-an-egg.json"))
    }

    @Test
    fun longerWordsWithTheSameStartAreTheSameTerm() {
        // "Australian" is "Australia": the territory's intro names Canberra, the country's first paragraph doesn't.
        assertEquals(listOf("Australian Capital Territory", "Canberra", "Australia"), hits("capital-of-australia.json").map { it.title })
        assertEquals("Australian Capital Territory", best("What's the capital of Australia", "capital-of-australia.json"))
    }

    @Test
    fun whenNothingFitsTheShorterSearchDoes() {
        val first = LookupRanking.rank("What does sauté mean", hits("saute-mean.json"))
        assertTrue(!LookupRanking.fits(first), "$first")
        val second = LookupRanking.rank("What does sauté mean", hits("saute-mean-keywords.json"))
        assertTrue(LookupRanking.fits(second))
        assertEquals("Sautéing", second.first().article.title)
    }

    @Test
    fun aCandidateWithNoneOfTheQuestionsTermsIsLeftOut() {
        val unrelated = Article("XTC", "XTC were an English rock band formed in Swindon in 1972.")
        assertEquals(0.0, LookupRanking.score("How long can I keep leftovers in the fridge", unrelated))
        assertEquals(emptyList(), LookupRanking.rank("How long can I keep leftovers in the fridge", listOf(unrelated)))
        // A question of function words only has no terms, so nothing scores.
        assertEquals(0.0, LookupRanking.score("what is it", Article("It", "It is a pronoun.")))
    }

    @Test
    fun equalScoresKeepWikipediasOrder() {
        val a = Article("Tablespoon", "A tablespoon is a large spoon.")
        val b = Article("Teaspoon", "A teaspoon is a small spoon.")
        val q = "How many teaspoons are in a tablespoon"
        assertEquals(LookupRanking.score(q, a), LookupRanking.score(q, b))
        assertEquals(listOf("Tablespoon", "Teaspoon"), LookupRanking.rank(q, listOf(a, b)).map { it.article.title })
        assertEquals(listOf("Teaspoon", "Tablespoon"), LookupRanking.rank(q, listOf(b, a)).map { it.article.title })
    }

    @Test
    fun theLanguageDataIsInOnePlace() {
        // Ranking takes its words from the language, so another language brings its own.
        val none = LookupLanguage(functionWords = emptySet(), endings = emptyList())
        assertEquals(listOf("how", "long", "do", "boil", "an", "egg"), LookupRanking.terms("How long do I boil an egg", none))
        assertTrue("what" in LookupLanguage.ENGLISH.functionWords)
    }
}
