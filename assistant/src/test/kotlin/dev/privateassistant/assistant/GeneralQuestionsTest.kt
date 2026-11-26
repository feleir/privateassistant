package dev.privateassistant.assistant

import dev.privateassistant.core.HttpFetcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * General questions by lookup (docs/MODEL-PLAN.md, "In the app"; the owner's decision of 26 November 2026): no
 * internet declines and sends nothing; internet with lookups off declines, says where to switch them on and sends
 * nothing; internet with lookups on searches English Wikipedia with the question text only and speaks the start of
 * the summary. Never an answer from a model's own knowledge.
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class GeneralQuestionsTest {
    private class FakeSearch(var article: Article? = Article("Lima", "Lima is the capital and largest city of Peru.")) : ArticleSearch {
        val asked = ArrayList<String>()
        var fail: Exception? = null
        var slowMillis = 0L
        override suspend fun find(question: String): Article? {
            asked += question
            if (slowMillis > 0) delay(slowMillis)
            fail?.let { throw it }
            return article
        }
    }

    private fun questions(online: Boolean, on: Boolean, search: ArticleSearch) =
        GeneralQuestions(online = { online }, lookupsOn = { on }, search = search)

    @Test
    fun theDecisionTable() {
        val search = FakeSearch()
        assertEquals(GeneralQuestions.Decision.NO_INTERNET, questions(online = false, on = false, search).decide())
        assertEquals(GeneralQuestions.Decision.NO_INTERNET, questions(online = false, on = true, search).decide())
        assertEquals(GeneralQuestions.Decision.SWITCHED_OFF, questions(online = true, on = false, search).decide())
        assertEquals(GeneralQuestions.Decision.LOOK_UP, questions(online = true, on = true, search).decide())
    }

    @Test
    fun withoutTheInternetItDeclinesAndSendsNothing() = runTest {
        for (on in listOf(false, true)) {
            val search = FakeSearch()
            val turn = questions(online = false, on = on, search).answer("what is the capital of Peru")
            assertEquals("I need the internet to look that up.", turn.text)
            assertTrue(search.asked.isEmpty())
            assertFalse(turn.outsideText)
        }
    }

    @Test
    fun withLookupsOffItDeclinesSaysWhereToSwitchThemOnAndSendsNothing() = runTest {
        val search = FakeSearch()
        val turn = questions(online = true, on = false, search).answer("what is the capital of Peru")
        assertEquals(GeneralQuestions.SWITCHED_OFF_REPLY, turn.text)
        assertTrue("Look things up online" in turn.text && "Tablet and privacy" in turn.text, turn.text)
        assertTrue(search.asked.isEmpty())
        assertFalse(turn.outsideText)
    }

    @Test
    fun withLookupsOnItSearchesWithTheQuestionTextOnlyAndSpeaksTheSummary() = runTest {
        val search = FakeSearch()
        val turn = questions(online = true, on = true, search).answer("  what is the capital of Peru?  ")
        assertEquals(listOf("what is the capital of Peru"), search.asked)
        assertEquals("Wikipedia says: Lima is the capital and largest city of Peru.", turn.text)
        assertTrue(turn.outsideText, "outside text is never given back to the model")
    }

    @Test
    fun noArticleSaysItCouldNotFindAnAnswer() = runTest {
        val turn = questions(online = true, on = true, FakeSearch(article = null)).answer("why is the sky blue")
        assertEquals(GeneralQuestions.NOT_FOUND_REPLY, turn.text)
        // An article that is only a list of meanings is no answer either.
        val list = FakeSearch(Article("Mercury", "Mercury may refer to:"))
        assertEquals(GeneralQuestions.NOT_FOUND_REPLY, questions(online = true, on = true, list).answer("mercury").text)
    }

    @Test
    fun aFailedLookupIsPolite() = runTest {
        val search = FakeSearch().apply { fail = IOException("HTTP 429 from en.wikipedia.org") }
        assertEquals(GeneralQuestions.FAILED_REPLY, questions(online = true, on = true, search).answer("who wrote Hamlet").text)
    }

    @Test
    fun aSlowLookupGivesUpAfterAboutThreeSeconds() = runTest {
        val search = FakeSearch().apply { slowMillis = 20_000 }
        val turn = questions(online = true, on = true, search).answer("who wrote Hamlet")
        assertEquals(GeneralQuestions.FAILED_REPLY, turn.text)
        assertTrue(currentTime in 2_500..3_500, "gave up at $currentTime ms")
    }

    @Test
    fun anEmptyQuestionSendsNothing() = runTest {
        val search = FakeSearch()
        assertEquals(GeneralQuestions.NOT_FOUND_REPLY, questions(online = true, on = true, search).answer(" ? ").text)
        assertTrue(search.asked.isEmpty())
    }

    @Test
    fun theWordingIsBehindAnInterfaceSoTheTalkerCanReplaceIt() = runTest {
        val talker = object : LookupAnswerer {
            override suspend fun answer(question: String, article: Article) = "Lima, says the talker."
        }
        val q = GeneralQuestions(online = { true }, lookupsOn = { true }, search = FakeSearch(), answerer = talker)
        assertEquals("Lima, says the talker.", q.answer("capital of Peru").text)
    }

    // ---- Wikipedia ------------------------------------------------------------

    private class FakeHttp(private val pages: Map<String, String>) : HttpFetcher {
        val urls = ArrayList<String>()
        override suspend fun get(url: String): String {
            urls += url
            return pages[url] ?: throw IOException("HTTP 404")
        }
    }

    private val searchUrl = "https://en.wikipedia.org/w/api.php?action=query&list=search&srsearch=what+is+the+capital+of+Peru&srlimit=1&format=json"

    @Test
    fun wikipediaIsAskedWithTheQuestionThenTheTopHitsSummary() = runTest {
        val http = FakeHttp(
            mapOf(
                searchUrl to """{"batchcomplete":"","query":{"searchinfo":{"totalhits":1},"search":[{"ns":0,"title":"Lima","pageid":1}]}}""",
                "https://en.wikipedia.org/api/rest_v1/page/summary/Lima" to """{"type":"standard","title":"Lima","extract":"Lima is the capital of Peru."}""",
            ),
        )
        val article = WikipediaSearch(http).find("what is the capital of Peru")
        assertEquals(Article("Lima", "Lima is the capital of Peru."), article)
        assertEquals(listOf(searchUrl, "https://en.wikipedia.org/api/rest_v1/page/summary/Lima"), http.urls)
        assertTrue(http.urls.all { it.startsWith("https://en.wikipedia.org/") })
    }

    @Test
    fun aTitleIsWrittenAsWikipediaExpectsInThePath() = runTest {
        val http = FakeHttp(
            mapOf(
                "https://en.wikipedia.org/w/api.php?action=query&list=search&srsearch=AC%2FDC+singer&srlimit=1&format=json" to
                    """{"query":{"search":[{"title":"AC/DC (band) members"}]}}""",
                "https://en.wikipedia.org/api/rest_v1/page/summary/AC%2FDC_(band)_members" to """{"type":"standard","extract":"Text."}""",
            ),
        )
        assertEquals("Text.", WikipediaSearch(http).find("AC/DC singer")?.extract)
    }

    @Test
    fun noHitOrADisambiguationPageIsNoArticle() = runTest {
        val none = FakeHttp(mapOf(searchUrl to """{"query":{"searchinfo":{"totalhits":0},"search":[]}}"""))
        assertNull(WikipediaSearch(none).find("what is the capital of Peru"))
        assertEquals(1, none.urls.size)
        val disambiguation = FakeHttp(
            mapOf(
                searchUrl to """{"query":{"search":[{"title":"Lima"}]}}""",
                "https://en.wikipedia.org/api/rest_v1/page/summary/Lima" to """{"type":"disambiguation","extract":"Lima may refer to:"}""",
            ),
        )
        assertNull(WikipediaSearch(disambiguation).find("what is the capital of Peru"))
    }

    @Test
    fun aBrokenAnswerFromWikipediaIsAFailureNotACrash() = runTest {
        val http = FakeHttp(mapOf(searchUrl to "<html>maintenance</html>"))
        val q = GeneralQuestions(online = { true }, lookupsOn = { true }, search = WikipediaSearch(http))
        assertEquals(GeneralQuestions.FAILED_REPLY, q.answer("what is the capital of Peru").text)
    }
}
