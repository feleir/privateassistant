package dev.privateassistant.core.watch

import dev.privateassistant.core.HeaderHttp
import dev.privateassistant.core.HttpStatusException
import java.io.IOException

/**
 * Watchmode's answers for the tests, in `src/test/resources/watchmode/`: written by hand from the shapes and examples of
 * Watchmode's OpenAPI description (1.11.0, https://api.watchmode.com/openapi.json, read 30 November 2026), with made-up
 * ids and addresses. Not recorded from the live API: the tests never call it, and no key exists in the repository.
 */
object WatchmodeFixtures {
    fun read(name: String): String =
        WatchmodeFixtures::class.java.getResourceAsStream("/watchmode/$name")?.use { it.readBytes().toString(Charsets.UTF_8) }
            ?: error("missing fixture $name")

    /** A made-up key: the tests check it never reaches a URL or a log line. */
    const val KEY = "TESTKEY0000aaaa1111bbbb2222cccc3333dddd"
}

/**
 * Watchmode as the tests play it: answers each request from [answer] (by URL) and keeps every request made, with its
 * headers. A status other than 200 is thrown as [HttpStatusException], as AllowlistHttp does.
 */
class FakeWatchmode(private val answer: (String) -> Any) : HeaderHttp {
    data class Request(val url: String, val headers: Map<String, String>)

    val requests = ArrayList<Request>()

    override suspend fun get(url: String, headers: Map<String, String>): String {
        requests += Request(url, headers)
        return when (val a = answer(url)) {
            is Int -> throw HttpStatusException(a, "api.watchmode.com")
            is IOException -> throw a
            else -> a.toString()
        }
    }
}
