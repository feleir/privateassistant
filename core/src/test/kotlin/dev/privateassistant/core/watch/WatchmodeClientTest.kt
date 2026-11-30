package dev.privateassistant.core.watch

import kotlinx.coroutines.test.runTest
import java.io.File
import java.net.SocketTimeoutException
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * [WatchmodeClient] against a fake Watchmode ([FakeWatchmode]) answering with the documented shapes: what is sent (the
 * words, a title id and a country; the key in a header, never in a URL), what is read, the caches that save the free
 * plan's credits, the fixed problems for each failure, and log lines that hold neither the key nor what was searched.
 */
class WatchmodeClientTest {
    private var now = 1_000_000_000_000L
    private val logs = ArrayList<String>()
    private val dir: File = Files.createTempDirectory("watchmode-sources").toFile()

    private fun watchmode(answer: (String) -> Any = ::documented) = FakeWatchmode(answer)

    private fun documented(url: String): Any = when {
        "/autocomplete-search/" in url -> WatchmodeFixtures.read("autocomplete-the-bear.json")
        "/title/9000001/sources/" in url -> WatchmodeFixtures.read("sources-the-bear-ch.json")
        else -> 404
    }

    private fun client(http: FakeWatchmode, key: String? = WatchmodeFixtures.KEY, store: SourcesStore? = SourcesStore(dir)) =
        WatchmodeClient(http, key = { key }, store = store, clock = { now }, log = { logs += it })

    @Test
    fun aSearchSendsOnlyTheWordsAndReadsTheTitles() = runTest {
        val http = watchmode()
        val answer = client(http).search("  The   Bear ")
        assertEquals(
            WatchAnswer.Found(
                listOf(
                    WatchTitle(9000001, "The Bear", 2022, WatchKind.SERIES),
                    WatchTitle(9000002, "Bear Witness", 2015, WatchKind.FILM),
                    // People are left out; a special and a miniseries are titles.
                    WatchTitle(9000003, "The Bear: Behind the Kitchen", 2024, WatchKind.SPECIAL),
                    WatchTitle(9000004, "Bear Country", null, WatchKind.SERIES),
                ),
            ),
            answer,
        )
        val request = http.requests.single()
        assertEquals("https://api.watchmode.com/v1/autocomplete-search/?search_value=The+Bear&search_type=2", request.url)
        assertEquals(WatchmodeFixtures.KEY, request.headers["X-API-Key"])
        assertFalse(WatchmodeFixtures.KEY in request.url, "the key is never in the URL")
    }

    @Test
    fun searchesAreKeptTenMinutes() = runTest {
        val http = watchmode()
        val watch = client(http)
        watch.search("The Bear")
        now += 9 * 60_000
        watch.search("the bear")
        assertEquals(1, http.requests.size, "the same words within 10 minutes: no second request")
        now += 2 * 60_000
        watch.search("the bear")
        assertEquals(2, http.requests.size)
    }

    @Test
    fun noWordsSendNothing() = runTest {
        val http = watchmode()
        assertEquals(WatchAnswer.Found(emptyList()), client(http).search(" \n "))
        assertTrue(http.requests.isEmpty())
    }

    @Test
    fun sourcesAreAskedForOneCountryAndKeptADayOnDisk() = runTest {
        val http = watchmode()
        val first = client(http).sources(9000001, "ch")
        assertTrue(first is WatchAnswer.Found && first.value.size == 7)
        assertEquals("https://api.watchmode.com/v1/title/9000001/sources/?regions=CH", http.requests.single().url)
        assertEquals(1, dir.listFiles()!!.size)

        // A new client (the app restarted) reads the day-old answer from disk.
        now += 23 * 60 * 60_000L
        assertEquals(first, client(http).sources(9000001, "CH"))
        assertEquals(1, http.requests.size)

        // After 24 hours it asks again.
        now += 2 * 60 * 60_000L
        client(http).sources(9000001, "CH")
        assertEquals(2, http.requests.size)
    }

    @Test
    fun nothingOlderThanTheTimeToKeepSurvives() {
        val store = SourcesStore(dir)
        store.write("1-CH", "[]", now)
        store.write("2-CH", "[]", now)
        // Left over from a month ago (an app that was not opened since).
        File(dir, "2-CH.json").setLastModified(now - 40L * 24 * 60 * 60_000)
        store.purge(now)
        assertEquals(listOf("1-CH.json"), dir.listFiles()!!.map { it.name })
        store.purge(now + WatchmodeClient.SOURCES_TTL_MILLIS)
        assertTrue(dir.listFiles()!!.isEmpty(), "a day later nothing is left, far inside the free plan's 30 days")
    }

    @Test
    fun forgettingDeletesWhatWasKept() = runTest {
        val http = watchmode()
        val watch = client(http)
        watch.sources(9000001, "CH")
        watch.search("the bear")
        watch.forget()
        assertTrue(dir.listFiles()!!.isEmpty())
        watch.search("the bear")
        assertEquals(3, http.requests.size, "the search is asked again")
    }

    @Test
    fun aTitleWatchmodeDoesNotKnowHasNoSources() = runTest {
        assertEquals(WatchAnswer.Found(emptyList()), client(watchmode()).sources(42, "CH"))
    }

    @Test
    fun withoutAKeyNothingIsSent() = runTest {
        val http = watchmode()
        assertEquals(WatchAnswer.Failed(WatchProblem.NO_KEY), client(http, key = null).search("the bear"))
        assertEquals(WatchAnswer.Failed(WatchProblem.NO_KEY), client(http, key = " ").sources(9000001, "CH"))
        assertTrue(http.requests.isEmpty())
    }

    @Test
    fun aCountryThatIsNotTwoLettersIsNotSent() = runTest {
        val http = watchmode()
        assertEquals(WatchAnswer.Failed(WatchProblem.NOT_ALLOWED), client(http).sources(9000001, "CH,ES"))
        assertTrue(http.requests.isEmpty())
    }

    @Test
    fun eachFailureIsItsFixedProblem() = runTest {
        for ((answer, problem) in listOf(
            401 to WatchProblem.BAD_KEY,
            402 to WatchProblem.QUOTA,
            429 to WatchProblem.QUOTA,
            403 to WatchProblem.NOT_ALLOWED,
            500 to WatchProblem.UNREACHABLE,
            SocketTimeoutException("timeout") to WatchProblem.UNREACHABLE,
            "<html>Bad gateway</html>" to WatchProblem.UNREACHABLE,
            "{\"unexpected\": true}" to WatchProblem.UNREACHABLE,
        )) {
            assertEquals(WatchAnswer.Failed(problem), client(watchmode { answer }, store = null).search("the bear"), "$answer")
        }
    }

    @Test
    fun afterTooManyRequestsItWaitsAMinute() = runTest {
        val http = watchmode { 429 }
        val watch = client(http)
        assertEquals(WatchAnswer.Failed(WatchProblem.QUOTA), watch.search("the bear"))
        now += 30_000
        assertEquals(WatchAnswer.Failed(WatchProblem.QUOTA), watch.search("a film"))
        assertEquals(1, http.requests.size, "nothing sent while paused")
        now += 31_000
        watch.search("a film")
        assertEquals(2, http.requests.size)
    }

    @Test
    fun theLogHasTheHostAndStatusOnly() = runTest {
        val watch = client(watchmode { url -> if ("search" in url) documented(url) else 429 })
        watch.search("The Bear")
        watch.sources(9000001, "CH")
        client(watchmode { SocketTimeoutException("connect timed out to api.watchmode.com/v1/autocomplete-search/?search_value=Secret+Words") }).search("Secret Words")
        assertEquals(listOf("api.watchmode.com: HTTP 200", "api.watchmode.com: HTTP 429", "api.watchmode.com: failed (SocketTimeoutException)"), logs)
        for (line in logs) {
            for (never in listOf(WatchmodeFixtures.KEY, "Bear", "Secret", "search_value", "https://", "9000001")) {
                assertFalse(never in line, "\"$line\" holds $never")
            }
        }
    }

    @Test
    fun theFreePlansPlaceholderLinksAreNeverRead() {
        val sources = WatchmodeClient.parseSources(WatchmodeFixtures.read("sources-the-bear-ch.json"))
        assertTrue(sources.all { it.webUrl == null || it.webUrl!!.startsWith("https://") })
        val disney = sources.first()
        assertEquals(WatchSource(372, "Disney+", Offer.SUB, "CH", "https://www.disneyplus.com/browse/entity-00000000-0000-4000-8000-000000000001", "4K", 3, 28), disney)
    }
}
