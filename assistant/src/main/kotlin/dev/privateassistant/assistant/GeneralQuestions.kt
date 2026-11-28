package dev.privateassistant.assistant

import dev.privateassistant.core.HttpFetcher
import dev.privateassistant.core.HttpStatusException
import dev.privateassistant.core.i18n.Say
import dev.privateassistant.core.i18n.Words
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.IOException
import java.net.URLEncoder

/** What a `chat` answer from the command tier becomes ([CompactEngine]): the turn to speak for [question]. */
fun interface QuestionAnswerer {
    suspend fun answer(question: String): LlmTurn
}

/** An article found for a question: its title and its summary, as the source gave it. */
data class Article(val title: String, val extract: String)

/** Finds the article that best answers a question. Null when there is none; throws on a failed request. */
fun interface ArticleSearch {
    suspend fun find(question: String): Article?

    /** The articles worth reading for a question, best first ([WikipediaSearch]: up to three). Throws on a failed request. */
    suspend fun candidates(question: String): List<Article> = listOfNotNull(find(question))
}

/**
 * Words the spoken answer from a looked-up [Article]. [ExtractiveAnswerer] until the resident talker exists
 * (docs/MODEL-PLAN.md, "A resident talker beside FunctionGemma"), which will word it from the article's text only.
 */
fun interface LookupAnswerer {
    suspend fun answer(question: String, article: Article): String

    /**
     * The answer from [candidates], best first. By default the first alone; [ModelLookupAnswerer] reads the next when
     * the talker declines the first and the time allows. Empty when none answers.
     */
    suspend fun answer(question: String, candidates: List<Article>): String =
        candidates.firstOrNull()?.let { answer(question, it) }.orEmpty()
}

/** Speaks the start of the summary itself ([SpokenSummary]), saying where it is from. */
object ExtractiveAnswerer : LookupAnswerer {
    override suspend fun answer(question: String, article: Article): String =
        SpokenSummary.trim(article.extract)?.let { "${ModelLookupAnswerer.SOURCE} $it" }.orEmpty()
}

/**
 * General questions, as the owner decided (26 November 2026): looked up, never answered from a model's own knowledge.
 *
 * | Internet ([online]) | Lookups switched on ([lookupsOn]) | Answer | Sent |
 * |---|---|---|---|
 * | no | either | [NO_INTERNET_REPLY] | nothing |
 * | yes | no | [SWITCHED_OFF_REPLY], saying where to switch them on | nothing |
 * | yes | yes | [search] with the question text only, worded by [answerer]; [NOT_FOUND_REPLY] or [FAILED_REPLY] | the question |
 *
 * The search gets [budgetMillis] in all (one request to Wikipedia, two when the first finds nothing that fits). Its
 * candidates go to [answerer] best first, without those that are only a list of meanings. A looked-up answer is marked
 * as outside text ([LlmTurn.outsideText]): it is spoken, but never handed back to the model in a later request.
 */
class GeneralQuestions(
    private val online: () -> Boolean,
    private val lookupsOn: () -> Boolean,
    private val search: ArticleSearch,
    private val answerer: LookupAnswerer = ExtractiveAnswerer,
    private val budgetMillis: Long = 3_000,
    /**
     * Gets one line per lookup ([LookupTrace.line]): hits, the hit read, times and the outcome, never the question,
     * the answer or a title. AppGraph sends it to the device log (tag `Lookup`), as it does the `Request:` line.
     */
    private val log: (String) -> Unit = {},
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
) : QuestionAnswerer {
    enum class Decision { NO_INTERNET, SWITCHED_OFF, LOOK_UP }

    fun decide(): Decision = when {
        !online() -> Decision.NO_INTERNET
        !lookupsOn() -> Decision.SWITCHED_OFF
        else -> Decision.LOOK_UP
    }

    override suspend fun answer(question: String): LlmTurn {
        when (decide()) {
            Decision.NO_INTERNET -> return LlmTurn(NO_INTERNET_REPLY).also { log("Lookup: not sent (no internet)") }
            Decision.SWITCHED_OFF -> return LlmTurn(SWITCHED_OFF_REPLY).also { log("Lookup: not sent (switched off)") }
            Decision.LOOK_UP -> {}
        }
        val text = question.trim().trimEnd('?', '.', '!').trim()
        if (text.none { it.isLetterOrDigit() }) return LlmTurn(NOT_FOUND_REPLY).also { log("Lookup: not sent (no words to look up)") }
        val trace = LookupTrace()
        return withContext(trace) { lookUp(text, trace) }
    }

    private suspend fun lookUp(text: String, trace: LookupTrace): LlmTurn {
        val started = clock()
        var searchMillis: Long? = null
        fun done(outcome: String, chosen: Int? = null, of: Int? = null, firstFailed: String? = null) =
            log(trace.line(outcome, searchMillis, chosen, of, firstFailed))

        val found = try {
            withTimeoutOrNull(budgetMillis) { search.candidates(text) }.also { searchMillis = clock() - started }
                ?: return LlmTurn(FAILED_REPLY).also { done("timeout (search)") }
        } catch (e: CancellationException) {
            searchMillis = clock() - started
            // Stop, or the request's time limit: passed on. One thrown from below while the lookup is still wanted is
            // a failure like the others; passed on, it ended a spoken request with nothing said.
            if (!currentCoroutineContext().isActive) {
                done("cancelled")
                throw e
            }
            return LlmTurn(FAILED_REPLY).also { done("failed (${LookupTrace.failure(e)})") }
        } catch (e: Exception) {
            // Wikipedia busy (HTTP 429), unreachable, or an answer that is not what it should be: the same polite sentence.
            if (e is WikipediaSearch.Paused) return LlmTurn(FAILED_REPLY).also { done("429 pause") }
            searchMillis = clock() - started
            val rateLimited = e is HttpStatusException && e.status == 429
            val outcome = if (rateLimited) "failed (HTTP 429, lookups paused for ${WikipediaSearch.PAUSE_MILLIS / 1000} s)" else "failed"
            return LlmTurn(FAILED_REPLY).also { done(outcome, firstFailed = if (trace.firstHits == null) LookupTrace.failure(e) else null) }
        }
        // A page that is only a list of meanings ("Mercury may refer to:") answers nothing.
        val articles = found.filter { SpokenSummary.trim(it.extract) != null }
        if (articles.isEmpty()) return LlmTurn(NOT_FOUND_REPLY).also { done(if (found.isEmpty()) "not found (no hits)" else "not found (only lists of meanings)") }
        // Where the article read first was among Wikipedia's hits (the search's own order when it keeps none).
        val order = trace.hits.ifEmpty { found }
        val chosen = order.indexOf(articles.first()).takeIf { it >= 0 }?.let { it + 1 }
        if (trace.firstHits == null) trace.firstHits = found.size
        val spoken = try {
            answerer.answer(text, articles).trim()
        } catch (e: Exception) {
            // Passed on as before (the assistant says its failed sentence); logged first.
            val cancelled = e is CancellationException && !currentCoroutineContext().isActive
            done(if (cancelled) "cancelled" else "failed (${LookupTrace.failure(e)})", chosen, order.size)
            throw e
        }
        val talker = trace.talkerResult
        if (spoken.isEmpty()) {
            done(if (talker == LookupTrace.DECLINED) "declined, said not found" else "not found (${talker ?: "nothing to read"})", chosen, order.size)
            return LlmTurn(NOT_FOUND_REPLY)
        }
        done(
            when {
                talker == null -> "answered (summary)"
                talker.startsWith(LookupTrace.ANSWERED) -> talker
                else -> "$talker, summary read"
            },
            chosen, order.size,
        )
        return LlmTurn(spoken, outsideText = true)
    }

    companion object {
        val NO_INTERNET_REPLY: String get() = Say.Lookup.noInternet()
        val SWITCHED_OFF_REPLY: String get() = Say.Lookup.switchedOff()
        val NOT_FOUND_REPLY: String get() = Say.Lookup.notFound()
        val FAILED_REPLY: String get() = Say.Lookup.failed()
    }
}

/**
 * English Wikipedia, in one request (docs/LOOKUP-SOURCES.md, "What was built"): its search's top [HITS] hits with
 * their intros and whether each is a disambiguation page (`generator=search` with `prop=extracts|pageprops`), ranked
 * on the tablet by [LookupRanking]. When none [LookupRanking.fits], it searches once more with the question's function
 * words left out ([LookupRanking.keywords]: "sauté" for "what does sauté mean"), and both searches' hits are ranked
 * together.
 *
 * Only the question goes out; the User-Agent ([userAgent]) and timeouts belong to [http] (AppGraph).
 *
 * **HTTP 429** (Wikimedia asks this address to slow down): the lookup fails, and for [PAUSE_MILLIS] after it no
 * request is sent at all, so every lookup in that time fails at once the same way ([GeneralQuestions.FAILED_REPLY]).
 * Nothing is retried. A failed second search keeps what the first found; with nothing found, the lookup fails.
 */
class WikipediaSearch(
    private val http: HttpFetcher,
    private val language: LookupLanguage = LookupLanguage.current,
    private val clock: () -> Long = System::currentTimeMillis,
) : ArticleSearch {
    @Volatile private var pausedUntil = Long.MIN_VALUE

    /** Nothing was sent: Wikimedia answered 429 less than [PAUSE_MILLIS] ago. */
    class Paused : IOException("Wikipedia asked this address to slow down")

    override suspend fun find(question: String): Article? = candidates(question).firstOrNull()

    override suspend fun candidates(question: String): List<Article> {
        // Counts for the lookup's log line ([LookupTrace]), when there is one.
        val trace = currentCoroutineContext()[LookupTrace]
        val hits = fetch(question)
        trace?.firstHits = hits.size
        trace?.hits = hits
        val first = LookupRanking.rank(question, hits, language)
        if (LookupRanking.fits(first)) {
            trace?.secondSkipped = "first fits"
            return first.map { it.article }
        }
        val shorter = LookupRanking.keywords(question, language)
        if (shorter.isBlank() || shorter.equals(question.trim(), ignoreCase = true)) {
            trace?.secondSkipped = "no shorter query"
            return first.map { it.article }
        }
        val second = try {
            fetch(shorter)
        } catch (e: IOException) {
            trace?.secondFailed = LookupTrace.failure(e)
            // Busy or unreachable the second time: what the first search found still stands, if anything.
            if (first.isEmpty()) throw e
            return first.map { it.article }
        }
        trace?.secondHits = second.size
        val known = first.map { it.article.title }.toSet()
        val added = second.filter { it.title !in known }
        trace?.hits = hits + added
        return LookupRanking.rank(question, first.map { it.article } + added, language).map { it.article }
    }

    private suspend fun fetch(query: String): List<Article> {
        if (clock() < pausedUntil) throw Paused()
        val body = try {
            http.get(url(query))
        } catch (e: HttpStatusException) {
            if (e.status == 429) pausedUntil = clock() + PAUSE_MILLIS
            throw e
        }
        return parse(body)
    }

    companion object {
        const val HOST = "en.wikipedia.org"
        private const val API = "https://$HOST/w/api.php"

        /** Hits asked for in one request. */
        const val HITS = 3

        /** How long nothing is sent after Wikimedia answers 429; its limits are counted per minute. */
        const val PAUSE_MILLIS = 60_000L

        /**
         * Contact details for the User-Agent, which Wikimedia's policy asks of every client
         * (https://foundation.wikimedia.org/wiki/Policy:Wikimedia_Foundation_User-Agent_Policy). With them the limit
         * goes from 10 requests a minute to 200 (docs/LOOKUP-SOURCES.md). The owner has not decided yet, so none is
         * sent. Set it to the project's URL or address (never a person's) and every lookup carries it.
         */
        val CONTACT: String? = null

        /** The User-Agent for lookups: the app, its version and, once there is one, [CONTACT]. */
        fun userAgent(version: String): String = "PrivateAssistant/$version (Android home assistant${CONTACT?.let { "; $it" }.orEmpty()})"

        private val json = Json { ignoreUnknownKeys = true }

        /** The one request: the top [HITS] hits for [query], each with its plain-text intro and its disambiguation flag. */
        fun url(query: String): String =
            "$API?action=query&format=json&formatversion=2&generator=search&gsrsearch=${URLEncoder.encode(query, "UTF-8")}" +
                "&gsrlimit=$HITS&prop=extracts%7Cpageprops&exintro=1&explaintext=1&exlimit=$HITS&ppprop=disambiguation&redirects=1"

        /** The hits of a response in Wikipedia's order, without disambiguation pages or empty intros. Throws on an error. */
        fun parse(body: String): List<Article> {
            val root = json.parseToJsonElement(body).jsonObject
            if ("error" in root) throw IOException("Wikipedia: ${root["error"]}")
            val pages = root["query"]?.jsonObject?.get("pages")?.jsonArray ?: return emptyList()
            return pages.map { it.jsonObject }
                .sortedBy { it["index"]?.jsonPrimitive?.intOrNull ?: Int.MAX_VALUE }
                .filter { it["pageprops"]?.jsonObject?.containsKey("disambiguation") != true }
                .mapNotNull { page ->
                    val title = page["title"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                    val intro = introText(page["extract"]?.jsonPrimitive?.contentOrNull.orEmpty())
                    if (intro.isBlank()) null else Article(title, intro)
                }
        }

        /**
         * An intro as the talker reads it, as the REST summary gave it: the first paragraph, without brackets
         * (pronunciations, other names, asides: "Pasta (UK: , US: ; Italian: [ˈpasta]) is…" is "Pasta is…"), as
         * [SpokenSummary] drops them for the voice. The talker was measured and trained on text of this kind.
         */
        fun introText(extract: String): String {
            var t = extract.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty()
            while (true) {
                val next = BRACKETS.replace(t, "")
                if (next == t) break
                t = next
            }
            return t.replace(Regex("\\s+"), " ").replace(Regex("\\s+([,.;:!?])"), "$1").trim()
        }

        private val BRACKETS = Regex("""\s*[(\[][^()\[\]]*[)\]]""")
    }
}

/**
 * A summary trimmed for the voice: no brackets (pronunciation guides, other names, references), the first sentence,
 * and the second only when the two are short together. A first sentence longer than [MAX_WORDS] is cut at its last
 * pause within the limit, or else at a word.
 */
object SpokenSummary {
    /** The longest answer spoken, in words (about 15 seconds). */
    const val MAX_WORDS = 40

    /** Two sentences are spoken only when together they are at most this long. */
    const val PAIR_WORDS = 25

    /** Words a cut at a pause must keep at least; a pause earlier than this is no place to stop. */
    private const val MIN_CUT_WORDS = 8

    private val BRACKETS = Regex("""\s*[(\[][^()\[\]]*[)\]]""")

    /** The language pack's words (`lookup.json` `summary`, through [Words]): abbreviations, and a list of meanings. */
    private val summaryWords get() = Words.current.lookup.summary

    /** The words to speak, or null when the summary answers nothing (empty, or a list of meanings). */
    fun trim(extract: String): String? {
        var text = extract.replace('\n', ' ')
        while (true) {
            val next = BRACKETS.replace(text, "")
            if (next == text) break
            text = next
        }
        text = text.replace(Regex("\\s+"), " ").replace(Regex("\\s+([,.;:!?])"), "$1").replace(Regex(",\\s*,"), ",").trim()
        if (text.none { it.isLetter() }) return null
        if (Regex("\\b(?:${Words.alternatives(summaryWords.meanings)})\\b", RegexOption.IGNORE_CASE).containsMatchIn(text)) return null
        val sentences = sentences(text)
        val first = sentences.first()
        val firstWords = words(first)
        if (firstWords.size > MAX_WORDS) return cut(firstWords)
        val second = sentences.getOrNull(1)
        return if (second != null && firstWords.size + words(second).size <= PAIR_WORDS) "$first $second" else first
    }

    private fun words(s: String) = s.split(' ').filter { it.isNotEmpty() }

    /** Splits at ". ", "! " and "? " before a capital or a digit, except after an abbreviation or an initial. */
    private fun sentences(text: String): List<String> {
        val abbreviations = summaryWords.abbreviations
        val out = ArrayList<String>()
        var start = 0
        for (i in text.indices) {
            val c = text[i]
            if (c != '.' && c != '!' && c != '?') continue
            if (i + 2 > text.length - 1 || text[i + 1] != ' ') continue
            val next = text[i + 2]
            if (!(next.isUpperCase() || next.isDigit() || next == '"' || next == '“')) continue
            if (c == '.') {
                val word = text.substring(text.lastIndexOf(' ', i - 1) + 1, i)
                val bare = word.trimStart('(', '"', '“')
                if (bare.length == 1 && bare[0].isUpperCase()) continue // an initial: "J. K. Rowling"
                if ('.' in bare) continue // "U.S." or "e.g."
                if (bare.lowercase() in abbreviations) continue
            }
            out += text.substring(start, i + 1).trim()
            start = i + 2
        }
        text.substring(start).trim().takeIf { it.isNotEmpty() }?.let { out += it }
        return out.map { s -> if (s.last() in ".!?") s else "$s." }
    }

    private fun cut(words: List<String>): String {
        val kept = words.take(MAX_WORDS)
        val pause = kept.indexOfLast { it.endsWith(',') || it.endsWith(';') || it.endsWith(':') }
        val upTo = if (pause + 1 >= MIN_CUT_WORDS) kept.take(pause + 1) else kept
        return upTo.joinToString(" ").trimEnd(',', ';', ':') + "."
    }
}
