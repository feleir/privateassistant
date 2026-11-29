package dev.privateassistant.assistant

import dev.privateassistant.core.HttpFetcher
import dev.privateassistant.core.HttpStatusException
import kotlinx.coroutines.test.runTest
import java.io.File
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * English Wikipedia in one request (docs/LOOKUP-SOURCES.md, "What was built"): the search's top three with their
 * intros and disambiguation flags, ranked on the tablet; a second, shorter search only when nothing fits; HTTP 429
 * fails politely and pauses lookups instead of retrying. The responses are real ones, saved in
 * src/test/resources/lookup.
 */
class WikipediaSearchTest {
    private fun saved(name: String) = File("src/test/resources/lookup/$name").readText()

    private class FakeHttp(private val pages: Map<String, () -> String>) : HttpFetcher {
        val urls = ArrayList<String>()
        override suspend fun get(url: String): String {
            urls += url
            return (pages[url] ?: throw HttpStatusException(404, "en.wikipedia.org"))()
        }
    }

    private fun http(vararg pages: Pair<String, String>) = FakeHttp(pages.associate { (q, body) -> WikipediaSearch.url(q) to { body } })

    @Test
    fun oneRequestAsksForTheTopThreeWithTheirIntrosAndDisambiguationFlags() {
        assertEquals(
            "https://en.wikipedia.org/w/api.php?action=query&format=json&formatversion=2&generator=search&gsrsearch=what%27s+the+capital+of+Peru" +
                "&gsrlimit=3&prop=extracts%7Cpageprops&exintro=1&explaintext=1&exlimit=3&ppprop=disambiguation&redirects=1",
            WikipediaSearch.url("what's the capital of Peru"),
        )
    }

    @Test
    fun aFittingFirstSearchIsTheOnlyRequest() = runTest {
        val http = http("What's the capital of Peru" to saved("capital-of-peru.json"))
        val found = WikipediaSearch(http).candidates("What's the capital of Peru")
        assertEquals(listOf(WikipediaSearch.url("What's the capital of Peru")), http.urls)
        assertTrue(http.urls.all { it.startsWith("https://en.wikipedia.org/") })
        assertEquals(setOf("Lima", "Peru", "Viceroyalty of Peru"), found.map { it.title }.toSet())
        assertEquals(found.first(), WikipediaSearch(http).find("What's the capital of Peru"))
    }

    @Test
    fun theIntroIsItsFirstParagraphWithoutPronunciations() {
        val pasta = WikipediaSearch.parse(saved("cook-pasta.json")).first { it.title == "Pasta" }
        assertTrue(pasta.extract.startsWith("Pasta is a type of food typically made from an unleavened dough"), pasta.extract)
        assertTrue('\n' !in pasta.extract)
        // What is spoken from it is what the REST summary gave (llmeval/tools/general-questions-wikipedia.json).
        assertEquals(
            "Pasta is a type of food typically made from an unleavened dough of wheat flour mixed with water or eggs, and formed into sheets or other shapes, then cooked by boiling or baking.",
            SpokenSummary.trim(pasta.extract),
        )
        val egg = WikipediaSearch.parse(saved("boil-an-egg.json")).first { it.title == "Boiled egg" }
        assertEquals(
            "Boiled eggs are a food typically made using chicken eggs. They are cooked with their shells unbroken, usually by immersion in boiling water. " +
                "Hard-boiled or hard-cooked eggs are cooked so that the egg white and egg yolk both solidify, while soft-boiled eggs may leave the yolk, " +
                "and sometimes the white, at least partially liquid. Boiled eggs are a popular breakfast food around the world.",
            egg.extract,
        )
        assertEquals("Sautéing or sauteing is a method of cooking", WikipediaSearch.introText(
            "Sautéing or sauteing (UK: , US: ; from French  sauté [sote] 'jumped, bounced', in reference to tossing while cooking) is a method of cooking\nMore.",
        ))
        assertEquals("The potato is a starchy tuberous vegetable.", WikipediaSearch.introText("The potato () is a starchy tuberous vegetable."))
        // Asides go too, as the REST summary dropped them: the talker was measured and trained on such text.
        assertEquals("The sweet potato is a plant.", WikipediaSearch.introText("The sweet potato (Ipomoea batatas [ˌɪpəˈmiːə]) is a plant."))
        val cup = WikipediaSearch.parse(saved("cook-pasta.json")).first { it.title == "Carbonara" }
        assertTrue('(' !in cup.extract && '[' !in cup.extract, cup.extract)
    }

    @Test
    fun hitsKeepWikipediasOrderAndDisambiguationPagesAreLeftOut() {
        // The saved response lists its pages 3, 2, 1; "index" is the search's order.
        assertEquals(listOf("Chasseur (sauce)", "Glossary of ballet", "Glossary of French words and expressions in English"),
            WikipediaSearch.parse(saved("saute-mean.json")).map { it.title })
        // "Blanch or blanching may refer to:" is flagged as a disambiguation page.
        assertEquals(listOf("Blanching (cooking)", "Cooking"), WikipediaSearch.parse(saved("blanch-cooking-keywords.json")).map { it.title })
        assertEquals(emptyList(), WikipediaSearch.parse("""{"batchcomplete":true}"""))
    }

    @Test
    fun whenNothingFitsItSearchesAgainWithoutTheFunctionWords() = runTest {
        val http = http("What does sauté mean" to saved("saute-mean.json"), "sauté" to saved("saute-mean-keywords.json"))
        val found = WikipediaSearch(http).candidates("What does sauté mean")
        assertEquals(listOf(WikipediaSearch.url("What does sauté mean"), WikipediaSearch.url("sauté")), http.urls)
        assertEquals("Sautéing", found.first().title)
        assertTrue(found.first().extract.startsWith("Sautéing or sauteing is a method of cooking"), found.first().extract)
        // Both searches' hits are ranked together; nothing appears twice.
        assertEquals(found.map { it.title }.distinct(), found.map { it.title })
    }

    @Test
    fun noHitsIsNoArticle() = runTest {
        val http = http("xyzzy plugh" to """{"batchcomplete":true}""")
        assertNull(WikipediaSearch(http).find("xyzzy plugh"))
        // Nothing to make shorter: one request.
        assertEquals(1, http.urls.size)
    }

    @Test
    fun aRateLimitFailsAtOnceAndPausesLookupsWithoutRetrying() = runTest {
        var now = 0L
        var limited = true
        val http = FakeHttp(
            mapOf(WikipediaSearch.url("What's the capital of Peru") to { if (limited) throw HttpStatusException(429, "en.wikipedia.org") else saved("capital-of-peru.json") }),
        )
        val search = WikipediaSearch(http, clock = { now })
        assertFailsWith<HttpStatusException> { search.candidates("What's the capital of Peru") }
        assertEquals(1, http.urls.size, "no retry, and no second search")
        // Within the pause nothing is sent at all.
        now += WikipediaSearch.PAUSE_MILLIS - 1
        assertFailsWith<WikipediaSearch.Paused> { search.candidates("What's the capital of Peru") }
        assertEquals(1, http.urls.size)
        // After it, lookups go out again.
        now += 1
        limited = false
        assertEquals("Lima", search.candidates("What's the capital of Peru").map { it.title }.first { it == "Lima" })
        assertEquals(2, http.urls.size)
    }

    @Test
    fun aRateLimitOnTheSecondSearchKeepsWhatTheFirstFound() = runTest {
        val broccoli = """{"query":{"pages":[{"index":1,"title":"Duck Detective: The Secret Salami",""" +
            """"extract":"Duck Detective is a 2024 game developed by Happy Broccoli Games."}]}}"""
        val http = FakeHttp(
            mapOf(
                WikipediaSearch.url("How long do I steam broccoli") to { broccoli },
                WikipediaSearch.url("steam broccoli") to { throw HttpStatusException(429, "en.wikipedia.org") },
            ),
        )
        val search = WikipediaSearch(http)
        assertEquals(listOf("Duck Detective: The Secret Salami"), search.candidates("How long do I steam broccoli").map { it.title })
        assertEquals(2, http.urls.size)
        // And the pause holds for the next lookup.
        assertFailsWith<WikipediaSearch.Paused> { search.candidates("How long do I steam broccoli") }
        assertEquals(2, http.urls.size)
    }

    @Test
    fun withNothingFoundARateLimitOnTheSecondSearchFails() = runTest {
        val http = FakeHttp(
            mapOf(
                WikipediaSearch.url("What does sauté mean") to { saved("saute-mean.json") },
                WikipediaSearch.url("sauté") to { throw HttpStatusException(429, "en.wikipedia.org") },
            ),
        )
        assertFailsWith<HttpStatusException> { WikipediaSearch(http).candidates("What does sauté mean") }
        assertEquals(2, http.urls.size)
    }

    @Test
    fun aRateLimitIsThePoliteFailedReply() = runTest {
        val http = FakeHttp(mapOf(WikipediaSearch.url("who wrote Hamlet") to { throw HttpStatusException(429, "en.wikipedia.org") }))
        val q = GeneralQuestions(online = { true }, lookupsOn = { true }, search = WikipediaSearch(http))
        assertEquals(GeneralQuestions.FAILED_REPLY, q.answer("who wrote Hamlet?").text)
        assertEquals(GeneralQuestions.FAILED_REPLY, q.answer("who wrote Hamlet?").text)
        assertEquals(1, http.urls.size)
    }

    @Test
    fun aBrokenAnswerFromWikipediaIsAFailureNotACrash() = runTest {
        for (body in listOf("<html>maintenance</html>", """{"error":{"code":"maxlag","info":"Waiting"}}""")) {
            val http = http("what is the capital of Peru" to body)
            val q = GeneralQuestions(online = { true }, lookupsOn = { true }, search = WikipediaSearch(http))
            assertEquals(GeneralQuestions.FAILED_REPLY, q.answer("what is the capital of Peru").text, body)
        }
        val unreachable = FakeHttp(mapOf(WikipediaSearch.url("who wrote Hamlet") to { throw IOException("unreachable") }))
        assertEquals(GeneralQuestions.FAILED_REPLY, GeneralQuestions({ true }, { true }, WikipediaSearch(unreachable)).answer("who wrote Hamlet").text)
    }

    @Test
    fun theUserAgentNamesTheAppAndTheProjectsRepositoryAsItsContact() {
        assertEquals("https://github.com/feleir/privateassistant", WikipediaSearch.CONTACT)
        assertEquals("PrivateAssistant/1.2 (Android home assistant; https://github.com/feleir/privateassistant)", WikipediaSearch.userAgent("1.2"))
    }
}
