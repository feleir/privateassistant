package dev.privateassistant.assistant

import dev.privateassistant.core.HttpFetcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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
}

/**
 * Words the spoken answer from a looked-up [Article]. [ExtractiveAnswerer] until the resident talker exists
 * (docs/MODEL-PLAN.md, "A resident talker beside FunctionGemma"), which will word it from the article's text only.
 */
fun interface LookupAnswerer {
    suspend fun answer(question: String, article: Article): String
}

/** Speaks the start of the summary itself ([SpokenSummary]), saying where it is from. */
object ExtractiveAnswerer : LookupAnswerer {
    override suspend fun answer(question: String, article: Article): String =
        SpokenSummary.trim(article.extract)?.let { "Wikipedia says: $it" }.orEmpty()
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
 * The search gets [budgetMillis] in all (both of Wikipedia's requests). A looked-up answer is marked as outside text
 * ([LlmTurn.outsideText]): it is spoken, but never handed back to the model in a later request.
 */
class GeneralQuestions(
    private val online: () -> Boolean,
    private val lookupsOn: () -> Boolean,
    private val search: ArticleSearch,
    private val answerer: LookupAnswerer = ExtractiveAnswerer,
    private val budgetMillis: Long = 3_000,
) : QuestionAnswerer {
    enum class Decision { NO_INTERNET, SWITCHED_OFF, LOOK_UP }

    fun decide(): Decision = when {
        !online() -> Decision.NO_INTERNET
        !lookupsOn() -> Decision.SWITCHED_OFF
        else -> Decision.LOOK_UP
    }

    override suspend fun answer(question: String): LlmTurn {
        when (decide()) {
            Decision.NO_INTERNET -> return LlmTurn(NO_INTERNET_REPLY)
            Decision.SWITCHED_OFF -> return LlmTurn(SWITCHED_OFF_REPLY)
            Decision.LOOK_UP -> {}
        }
        val text = question.trim().trimEnd('?', '.', '!').trim()
        if (text.none { it.isLetterOrDigit() }) return LlmTurn(NOT_FOUND_REPLY)
        val found = try {
            withTimeoutOrNull(budgetMillis) { Found(search.find(text)) } ?: return LlmTurn(FAILED_REPLY)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Wikipedia busy or unreachable, or an answer that is not what it should be: the same polite sentence.
            return LlmTurn(FAILED_REPLY)
        }
        // A page that is only a list of meanings ("Mercury may refer to:") answers nothing.
        val article = found.article?.takeIf { SpokenSummary.trim(it.extract) != null } ?: return LlmTurn(NOT_FOUND_REPLY)
        val spoken = answerer.answer(text, article).trim()
        if (spoken.isEmpty()) return LlmTurn(NOT_FOUND_REPLY)
        return LlmTurn(spoken, outsideText = true)
    }

    private class Found(val article: Article?)

    companion object {
        const val NO_INTERNET_REPLY = "I need the internet to look that up."
        const val SWITCHED_OFF_REPLY =
            "I can look that up on Wikipedia if you switch on Look things up online, in Settings under Tablet and privacy, then Privacy."
        const val NOT_FOUND_REPLY = "Sorry, I couldn't find an answer to that."
        const val FAILED_REPLY = "Sorry, I couldn't reach Wikipedia just now. Please try again in a moment."
    }
}

/**
 * English Wikipedia: the top hit of its search for the question text, then that page's summary. Only the question
 * goes out; the User-Agent and timeouts belong to [http] (AppGraph).
 */
class WikipediaSearch(private val http: HttpFetcher) : ArticleSearch {
    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun find(question: String): Article? {
        val query = URLEncoder.encode(question, "UTF-8")
        val hits = json.parseToJsonElement(http.get("$API?action=query&list=search&srsearch=$query&srlimit=1&format=json")).jsonObject
        val title = hits["query"]?.jsonObject?.get("search")?.jsonArray?.firstOrNull()?.jsonObject
            ?.get("title")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: return null
        val summary = json.parseToJsonElement(http.get("$SUMMARY/${titlePath(title)}")).jsonObject
        if (summary["type"]?.jsonPrimitive?.contentOrNull == "disambiguation") return null
        val extract = summary["extract"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: return null
        return Article(title, extract)
    }

    companion object {
        const val HOST = "en.wikipedia.org"
        private const val API = "https://$HOST/w/api.php"
        private const val SUMMARY = "https://$HOST/api/rest_v1/page/summary"

        /** A title as Wikipedia writes it in a path: underscores for spaces, "/" escaped, the usual punctuation left as it is. */
        fun titlePath(title: String): String {
            var path = URLEncoder.encode(title.replace(' ', '_'), "UTF-8")
            for ((escaped, plain) in KEEP) path = path.replace(escaped, plain)
            return path
        }

        private val KEEP = listOf("%3B" to ";", "%40" to "@", "%24" to "$", "%21" to "!", "%28" to "(", "%29" to ")", "%2C" to ",", "%7E" to "~", "%3A" to ":")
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
    private val ABBREVIATIONS = setOf("mr", "mrs", "ms", "dr", "st", "mt", "jr", "sr", "vs", "etc", "no", "approx", "ca", "c", "inc", "ltd", "co", "fig")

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
        if (Regex("""\bmay (also )?refer to\b""", RegexOption.IGNORE_CASE).containsMatchIn(text)) return null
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
                if (bare.lowercase() in ABBREVIATIONS) continue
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
