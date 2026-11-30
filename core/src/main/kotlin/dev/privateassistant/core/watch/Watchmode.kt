package dev.privateassistant.core.watch

import dev.privateassistant.core.HeaderHttp
import dev.privateassistant.core.HttpStatusException
import dev.privateassistant.core.TvSearch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import java.io.File
import java.io.IOException
import java.net.URLEncoder

/** A film or series found on Watchmode. [id] is Watchmode's own title id. */
data class WatchTitle(val id: Long, val name: String, val year: Int?, val kind: WatchKind)

/** What a title is, from Watchmode's `type`. */
enum class WatchKind {
    /** `movie`, `tv_movie`, `short_film`. */
    FILM,

    /** `tv_series`, `tv_miniseries`. */
    SERIES,

    /** `tv_special`, and anything new. */
    SPECIAL,
    ;

    companion object {
        fun of(type: String?): WatchKind = when (type) {
            "movie", "tv_movie", "short_film" -> FILM
            "tv_series", "tv_miniseries" -> SERIES
            else -> SPECIAL
        }
    }
}

/** How a title is offered on a service, from Watchmode's source `type`, in the order the screen lists them. */
enum class Offer(val key: String) {
    SUB("sub"),
    FREE("free"),

    /** With a TV channel's app and a TV provider's login. */
    TVE("tve"),
    RENT("rent"),
    BUY("buy"),
    ;

    companion object {
        fun of(key: String?): Offer? = entries.firstOrNull { it.key == key }
    }
}

/**
 * One row of `/v1/title/{id}/sources/`: a service offering the title in [region]. Only `web_url` is read for links:
 * on the free plan `android_url` and `android_tv_url` are a sentence ("… available for paid plans only."), not a link.
 * `price` is not read: Watchmode gives no currency with it.
 */
data class WatchSource(
    val sourceId: Int,
    val name: String,
    val offer: Offer,
    val region: String?,
    val webUrl: String?,
    val format: String?,
    val seasons: Int?,
    val episodes: Int?,
)

/** Why nothing was found: each has a fixed sentence (`Say.Watch`), never the server's own text. */
enum class WatchProblem {
    /** "Find what to watch online" is off. Nothing was sent. */
    OFF,

    /** No key is stored. Nothing was sent. */
    NO_KEY,

    /** A key is stored but cannot be decrypted (a restored or damaged file, or a reset keystore). Nothing was sent. */
    KEY_UNREADABLE,

    /** The tablet is not online. Nothing was sent. */
    OFFLINE,

    /** HTTP 401: Watchmode did not accept the key. */
    BAD_KEY,

    /** HTTP 429 (or 402): the key's monthly credits or its per-minute limit are used up. */
    QUOTA,

    /** HTTP 403: not allowed for this key, such as a country its plan does not include. */
    NOT_ALLOWED,

    /** Anything else: no answer, a timeout, another status, an answer that cannot be read. */
    UNREACHABLE,
}

/** An answer from [WatchmodeClient]: what was found, or why not. */
sealed interface WatchAnswer<out T> {
    data class Found<T>(val value: T) : WatchAnswer<T>

    data class Failed(val problem: WatchProblem) : WatchAnswer<Nothing>
}

/**
 * Watchmode's API (https://api.watchmode.com/docs, OpenAPI 1.11.0, read 30 November 2026), with the household's own
 * key: title search and where a title streams in one country (docs/TV.md, "What to watch"). Plain JVM, so a future
 * assistant tool can call it as the screen does.
 *
 * - **What is sent:** the words searched for, a title id and a country code, to [HOST] only, over [http] (the app's
 *   allowlisted HTTP). The key goes in the `X-API-Key` header, which Watchmode recommends, so it is in no URL.
 * - **What is logged ([log]):** the host and the HTTP status, or the exception's type. Never the key, a URL, the
 *   words or a title.
 * - **Credits:** each search and each sources request costs one of the free plan's 2,500 a month. Searches are kept
 *   [SEARCH_TTL_MILLIS] in memory and sources [SOURCES_TTL_MILLIS] on disk ([store]), well inside the free plan's
 *   30-day limit on cached data. After a 429 nothing is sent for [PAUSE_MILLIS].
 *
 * @param key the household's key, read for each request; null when none is stored.
 */
class WatchmodeClient(
    private val http: HeaderHttp,
    private val key: () -> String?,
    private val store: SourcesStore? = null,
    private val clock: () -> Long = System::currentTimeMillis,
    private val log: (String) -> Unit = {},
) {
    private val lock = Mutex()
    private val searches = LinkedHashMap<String, Pair<Long, List<WatchTitle>>>()
    private val sourcesSeen = LinkedHashMap<String, Pair<Long, List<WatchSource>>>()
    @Volatile private var pausedUntil = 0L

    /** Films and series called [query], most relevant first, at most [MAX_RESULTS]. Only the words are sent. */
    suspend fun search(query: String): WatchAnswer<List<WatchTitle>> {
        val words = TvSearch.clean(query) ?: return WatchAnswer.Found(emptyList())
        val cacheKey = words.lowercase()
        lock.withLock { fresh(searches, cacheKey, SEARCH_TTL_MILLIS) }?.let { return WatchAnswer.Found(it) }
        return when (val reply = request(searchUrl(words))) {
            is Reply.Problem -> WatchAnswer.Failed(reply.problem)
            Reply.Missing -> WatchAnswer.Found(emptyList())
            is Reply.Body -> {
                val titles = runCatching { parseSearch(reply.text) }.getOrElse { return unreadable() }
                lock.withLock { keep(searches, cacheKey, titles) }
                WatchAnswer.Found(titles)
            }
        }
    }

    /** Where title [titleId] streams in [country] (two letters, as in [WatchLinks.countries]). */
    suspend fun sources(titleId: Long, country: String): WatchAnswer<List<WatchSource>> {
        val region = country.uppercase().takeIf { COUNTRY.matches(it) } ?: return WatchAnswer.Failed(WatchProblem.NOT_ALLOWED)
        val cacheKey = "$titleId-$region"
        lock.withLock { fresh(sourcesSeen, cacheKey, SOURCES_TTL_MILLIS) }?.let { return WatchAnswer.Found(it) }
        store?.read(cacheKey, clock())?.let { body ->
            runCatching { parseSources(body) }.getOrNull()?.let { sources ->
                lock.withLock { keep(sourcesSeen, cacheKey, sources) }
                return WatchAnswer.Found(sources)
            }
        }
        return when (val reply = request(sourcesUrl(titleId, region))) {
            is Reply.Problem -> WatchAnswer.Failed(reply.problem)
            // "Title not found.": nothing streams it, as far as Watchmode knows.
            Reply.Missing -> WatchAnswer.Found(emptyList())
            is Reply.Body -> {
                val sources = runCatching { parseSources(reply.text) }.getOrElse { return unreadable() }
                lock.withLock { keep(sourcesSeen, cacheKey, sources) }
                store?.write(cacheKey, reply.text, clock())
                WatchAnswer.Found(sources)
            }
        }
    }

    /** Forgets everything kept, in memory and on disk: the key was removed or the switch turned off. */
    suspend fun forget() {
        lock.withLock {
            searches.clear()
            sourcesSeen.clear()
        }
        store?.clear()
    }

    private fun unreadable(): WatchAnswer.Failed {
        log("$HOST: an answer that could not be read")
        return WatchAnswer.Failed(WatchProblem.UNREACHABLE)
    }

    /** One request's outcome: the body, 404, or why not. */
    private sealed interface Reply {
        data class Body(val text: String) : Reply

        data object Missing : Reply

        data class Problem(val problem: WatchProblem) : Reply
    }

    private suspend fun request(url: String): Reply {
        val apiKey = key()?.takeIf { it.isNotBlank() } ?: return Reply.Problem(WatchProblem.NO_KEY)
        if (clock() < pausedUntil) return Reply.Problem(WatchProblem.QUOTA)
        return try {
            val body = http.get(url, mapOf(KEY_HEADER to apiKey, "Accept" to "application/json"))
            log("$HOST: HTTP 200")
            Reply.Body(body)
        } catch (e: CancellationException) {
            throw e
        } catch (e: HttpStatusException) {
            log("$HOST: HTTP ${e.status}")
            when (e.status) {
                401 -> Reply.Problem(WatchProblem.BAD_KEY)
                402, 429 -> {
                    pausedUntil = clock() + PAUSE_MILLIS
                    Reply.Problem(WatchProblem.QUOTA)
                }
                403 -> Reply.Problem(WatchProblem.NOT_ALLOWED)
                404 -> Reply.Missing
                else -> Reply.Problem(WatchProblem.UNREACHABLE)
            }
        } catch (e: IOException) {
            // The type only: a message can name the host's address or quote the request.
            log("$HOST: failed (${e.javaClass.simpleName})")
            Reply.Problem(WatchProblem.UNREACHABLE)
        }
    }

    private fun <T> fresh(cache: LinkedHashMap<String, Pair<Long, T>>, key: String, ttl: Long): T? {
        val (at, value) = cache[key] ?: return null
        if (clock() - at in 0 until ttl) return value
        cache.remove(key)
        return null
    }

    private fun <T> keep(cache: LinkedHashMap<String, Pair<Long, T>>, key: String, value: T) {
        cache.remove(key)
        cache[key] = clock() to value
        while (cache.size > MEMORY_ENTRIES) cache.remove(cache.keys.first())
    }

    companion object {
        const val HOST = "api.watchmode.com"
        const val BASE = "https://$HOST/v1"

        /** Watchmode's recommended way to send the key; the `apiKey` query parameter is legacy and would put it in URLs. */
        const val KEY_HEADER = "X-API-Key"

        const val SEARCH_TTL_MILLIS = 10 * 60_000L
        const val SOURCES_TTL_MILLIS = 24 * 60 * 60_000L

        /** After a 429 nothing is sent for this long: a per-minute limit has passed by then. */
        const val PAUSE_MILLIS = 60_000L

        /** Titles shown for one search. */
        const val MAX_RESULTS = 12

        /** Searches and sources kept in memory. */
        private const val MEMORY_ENTRIES = 40

        private val COUNTRY = Regex("[A-Z]{2}")

        private val json = Json { ignoreUnknownKeys = true }

        /**
         * `/v1/autocomplete-search/` with `search_type=2` (titles only): ranked by relevance, and forgiving of a partial
         * name. One credit, like `/v1/search/`. Only the words are in it.
         */
        fun searchUrl(words: String): String =
            "$BASE/autocomplete-search/?search_value=${URLEncoder.encode(words, Charsets.UTF_8)}&search_type=2"

        fun sourcesUrl(titleId: Long, country: String): String = "$BASE/title/$titleId/sources/?regions=$country"

        /** The titles in an autocomplete answer (`results`), people left out; `image_url` is never read. */
        fun parseSearch(body: String): List<WatchTitle> {
            val results = (json.parseToJsonElement(body) as JsonObject)["results"] as? JsonArray ?: throw IOException("no results")
            return results.mapNotNull { it as? JsonObject }
                .filter { (it.str("result_type") ?: "title") == "title" }
                .mapNotNull { o ->
                    val id = o.long("id") ?: return@mapNotNull null
                    val name = o.str("name")?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                    WatchTitle(id, name, o.int("year")?.takeIf { it in 1870..2200 }, WatchKind.of(o.str("type")))
                }
                .distinctBy { it.id }
                .take(MAX_RESULTS)
        }

        /** The rows of a sources answer; rows of an unknown type or without a service are left out. */
        fun parseSources(body: String): List<WatchSource> {
            val rows = json.parseToJsonElement(body) as? JsonArray ?: throw IOException("not a list")
            return rows.mapNotNull { it as? JsonObject }.mapNotNull { o ->
                val id = o.int("source_id") ?: return@mapNotNull null
                val name = o.str("name")?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                val offer = Offer.of(o.str("type")) ?: return@mapNotNull null
                WatchSource(
                    sourceId = id, name = name, offer = offer, region = o.str("region")?.uppercase(),
                    // Only an address is a link; the free plan's sentences in the other link fields are never read.
                    webUrl = o.str("web_url")?.trim()?.takeIf { it.startsWith("https://") || it.startsWith("http://") },
                    format = o.str("format"), seasons = o.int("seasons"), episodes = o.int("episodes"),
                )
            }
        }

        // JsonNull is a JsonPrimitive that is neither a string nor a number: it reads as null below.
        private fun JsonObject.prim(name: String): JsonPrimitive? = get(name) as? JsonPrimitive
        private fun JsonObject.str(name: String): String? = prim(name)?.takeIf { it.isString }?.contentOrNull
        private fun JsonObject.int(name: String): Int? = prim(name)?.intOrNull ?: prim(name)?.doubleOrNull?.toInt()
        private fun JsonObject.long(name: String): Long? = prim(name)?.longOrNull
    }
}

/**
 * Title sources kept on disk for [WatchmodeClient.SOURCES_TTL_MILLIS], one file per title and country in the app's
 * no-backup folder: never in a backup, and deleted when the key is removed or the switch turned off. Anything older
 * than the time to keep is deleted whenever the folder is touched, so nothing comes near the free plan's 30 days.
 */
class SourcesStore(private val dir: File, private val ttlMillis: Long = WatchmodeClient.SOURCES_TTL_MILLIS) {
    @Synchronized
    fun read(key: String, now: Long): String? {
        purge(now)
        val file = fileFor(key)
        if (!file.isFile) return null
        return runCatching { file.readText(Charsets.UTF_8) }.getOrNull()
    }

    @Synchronized
    fun write(key: String, body: String, now: Long) {
        purge(now)
        runCatching {
            dir.mkdirs()
            val file = fileFor(key)
            val tmp = File(dir, file.name + ".tmp")
            tmp.writeText(body, Charsets.UTF_8)
            if (!tmp.renameTo(file)) {
                file.delete()
                tmp.renameTo(file)
            }
            file.setLastModified(now)
        }
    }

    /** Deletes every kept answer older than the time to keep, or dated in the future (a clock that jumped). */
    @Synchronized
    fun purge(now: Long) {
        dir.listFiles()?.forEach { f -> if (now - f.lastModified() !in 0 until ttlMillis) f.delete() }
    }

    @Synchronized
    fun clear() {
        dir.listFiles()?.forEach { it.delete() }
    }

    private fun fileFor(key: String) = File(dir, key.replace(Regex("[^A-Za-z0-9-]"), "_") + ".json")
}
