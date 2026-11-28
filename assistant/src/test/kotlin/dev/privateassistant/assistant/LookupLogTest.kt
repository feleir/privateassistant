package dev.privateassistant.assistant

import dev.privateassistant.core.HttpFetcher
import dev.privateassistant.core.HttpStatusException
import dev.privateassistant.core.ToolCall
import dev.privateassistant.core.ToolResult
import dev.privateassistant.core.ToolSpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * One line in the device log for every lookup (docs/TESTING.md, "Why nothing was said"): the searches' hits, whether
 * the second search ran, the hit read, the search's and the talker's time, and how it ended. Like the `Request:` line
 * it never carries the question, the answer or an article's title.
 */
class LookupLogTest {
    private fun saved(name: String) = File("src/test/resources/lookup/$name").readText()

    private class FakeHttp(private val pages: Map<String, () -> String>) : HttpFetcher {
        val urls = ArrayList<String>()
        override suspend fun get(url: String): String {
            urls += url
            return (pages[url] ?: throw HttpStatusException(404, "en.wikipedia.org"))()
        }
    }

    private class Talker(private val reply: String, private val hang: Boolean = false) : LlmEngine {
        override val isAvailable = true
        override suspend fun newSession(systemPrompt: String, tools: List<ToolSpec>, history: List<LlmExchange>): LlmSession = object : LlmSession {
            override suspend fun send(userText: String, preamble: String?): LlmTurn {
                if (hang) awaitCancellation()
                return LlmTurn(reply)
            }
            override suspend fun sendToolResults(results: List<Pair<ToolCall, ToolResult>>) = error("not used")
            override fun close() {}
        }
    }

    private val lines = ArrayList<String>()

    private fun questions(http: HttpFetcher, answerer: LookupAnswerer = ExtractiveAnswerer, clock: () -> Long = { 0L }) = GeneralQuestions(
        online = { true }, lookupsOn = { true }, search = WikipediaSearch(http, clock = clock), answerer = answerer, log = { lines += it },
    )

    /** Nothing said, asked or found is in the line: no word of the question, the answer or a title. */
    private fun assertPrivate(line: String, vararg words: String) {
        for (w in words) assertFalse(w.lowercase() in line.lowercase(), "\"$w\" in the log line: $line")
    }

    @Test
    fun aLookupLogsItsHitsTimesAndOutcomeInOneLine() = runTest {
        val http = FakeHttp(mapOf(WikipediaSearch.url("What's the capital of Peru") to { saved("capital-of-peru.json") }))
        val turn = questions(http).answer("What's the capital of Peru?")
        assertTrue(turn.text.startsWith("Wikipedia says:"))
        val line = lines.single()
        assertTrue(line.startsWith("Lookup: first search 3 hits; second search not run (first fits); chose hit "), line)
        assertTrue(Regex("chose hit [123] of 3; search \\d+ ms; answered \\(summary\\)$").containsMatchIn(line), line)
        assertPrivate(line, "capital", "Peru", "Lima", "Viceroyalty")
    }

    @Test
    fun theSecondSearchIsLoggedWithItsHits() = runTest {
        val http = FakeHttp(
            mapOf(
                WikipediaSearch.url("What does sauté mean") to { saved("saute-mean.json") },
                WikipediaSearch.url("sauté") to { saved("saute-mean-keywords.json") },
            ),
        )
        questions(http).answer("What does sauté mean")
        val line = lines.single()
        assertTrue(Regex("^Lookup: first search \\d+ hits; second search \\d+ hits; chose hit \\d+ of \\d+; search \\d+ ms; answered").containsMatchIn(line), line)
        assertPrivate(line, "sauté", "saut", "mean")
    }

    @Test
    fun theTalkersTimeAndResultAreLogged() = runTest {
        val peru = mapOf(WikipediaSearch.url("What's the capital of Peru") to { saved("capital-of-peru.json") })
        var now = 0L
        val clock = { now }
        // Answered in the talker's own words.
        val talker = object : LlmEngine {
            override val isAvailable = true
            override suspend fun newSession(systemPrompt: String, tools: List<ToolSpec>, history: List<LlmExchange>): LlmSession = object : LlmSession {
                override suspend fun send(userText: String, preamble: String?): LlmTurn {
                    now += 640
                    return LlmTurn("Lima is the capital of Peru.")
                }
                override suspend fun sendToolResults(results: List<Pair<ToolCall, ToolResult>>) = error("not used")
                override fun close() {}
            }
        }
        questions(FakeHttp(peru), ModelLookupAnswerer(talker, clock = clock)).answer("What's the capital of Peru")
        assertTrue(lines.last().endsWith("; talker 640 ms; answered"), lines.last())

        // The talker said the text does not answer: the not-found sentence.
        val declined = questions(FakeHttp(peru), ModelLookupAnswerer(Talker("The article doesn't say."))).answer("What's the capital of Peru")
        assertEquals(GeneralQuestions.NOT_FOUND_REPLY, declined.text)
        assertTrue(lines.last().endsWith("ms; declined, said not found"), lines.last())

        // A name the text does not have: the summary is read instead, and the name stays out of the log.
        questions(FakeHttp(peru), ModelLookupAnswerer(Talker("The capital of Peru is Zanzibar."))).answer("What's the capital of Peru")
        assertTrue(lines.last().endsWith("ms; guard-refused (name not in the text), summary read"), lines.last())
        assertPrivate(lines.last(), "Zanzibar")

        // Late: the summary.
        questions(FakeHttp(peru), ModelLookupAnswerer(Talker("", hang = true), budgetMillis = 50)).answer("What's the capital of Peru")
        assertTrue(lines.last().endsWith("ms; timeout (talker), summary read"), lines.last())
        lines.forEach { assertPrivate(it, "capital", "Peru", "Lima") }
    }

    @Test
    fun aRateLimitAndThePauseAfterItAreLogged() = runTest {
        val http = FakeHttp(mapOf(WikipediaSearch.url("who wrote Hamlet") to { throw HttpStatusException(429, "en.wikipedia.org") }))
        val q = questions(http)
        assertEquals(GeneralQuestions.FAILED_REPLY, q.answer("who wrote Hamlet?").text)
        assertEquals(GeneralQuestions.FAILED_REPLY, q.answer("who wrote Hamlet?").text)
        assertTrue(lines[0].startsWith("Lookup: first search failed (HttpStatusException 429); search "), lines[0])
        assertTrue(lines[0].endsWith("ms; failed (HTTP 429, lookups paused for 60 s)"), lines[0])
        assertEquals("Lookup: nothing sent; 429 pause", lines[1])
        lines.forEach { assertPrivate(it, "Hamlet", "wrote") }
    }

    @Test
    fun nothingFoundAndNothingSentAreLoggedToo() = runTest {
        val none = FakeHttp(mapOf(WikipediaSearch.url("xyzzy plugh") to { """{"batchcomplete":true}""" }))
        assertEquals(GeneralQuestions.NOT_FOUND_REPLY, questions(none).answer("xyzzy plugh").text)
        assertTrue(lines.last().startsWith("Lookup: first search 0 hits; second search not run (no shorter query); search "), lines.last())
        assertTrue(lines.last().endsWith("ms; not found (no hits)"), lines.last())

        val offline = GeneralQuestions(online = { false }, lookupsOn = { true }, search = WikipediaSearch(none), log = { lines += it })
        offline.answer("xyzzy plugh")
        assertEquals("Lookup: not sent (no internet)", lines.last())
        val off = GeneralQuestions(online = { true }, lookupsOn = { false }, search = WikipediaSearch(none), log = { lines += it })
        off.answer("xyzzy plugh")
        assertEquals("Lookup: not sent (switched off)", lines.last())
    }

    /**
     * A cancellation that nobody asked for (a call below threw one by itself, while the request is still wanted) is a
     * failed lookup with its polite sentence, not a request that silently stops: that left the voice loop with nothing
     * to say and nothing in the log.
     */
    @Test
    fun aStrayCancellationIsAFailedLookupNotSilence() = runTest {
        val stray = HttpFetcher { throw CancellationException("not ours") }
        val turn = questions(stray).answer("What does al dente mean")
        assertEquals(GeneralQuestions.FAILED_REPLY, turn.text)
        assertTrue(lines.single().endsWith("ms; failed (CancellationException)"), lines.single())
    }
}
