package dev.privateassistant.assistant

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The talker (Qwen3-0.6B, docs/TALKER.md) words the answer to a general question from the looked-up article's text
 * only. Its answer is spoken only when [LookupGuard] finds nothing in it that the question and the text did not say;
 * otherwise, and whenever [engine] is missing, late or fails, [fallback] reads the start of the summary as before.
 * When the model says the text does not answer the question, nothing is read out (an empty answer, which
 * [GeneralQuestions] turns into its "couldn't find an answer" sentence): Wikipedia's top hit is often an unrelated page
 * (a film for "al dente"), and reading that out would sound like an answer.
 * Nothing here is a list of words: the checks are the answer's shape and whether its numbers, names and words are in
 * the text.
 */
class ModelLookupAnswerer(
    private val engine: LlmEngine?,
    private val budgetMillis: Long = 3_000,
    private val fallback: LookupAnswerer = ExtractiveAnswerer,
) : LookupAnswerer {
    /** What one attempt produced: [text] is what is spoken ("" for nothing); [rejected] says why the model's text was not used. */
    data class Draft(val text: String, val fromModel: Boolean, val rejected: String?)

    override suspend fun answer(question: String, article: Article): String = draft(question, article).text

    suspend fun draft(question: String, article: Article): Draft {
        suspend fun fallBack(reason: String) = Draft(fallback.answer(question, article), false, reason)
        val e = engine?.takeIf { it.isAvailable } ?: return fallBack("no engine")
        val raw = try {
            withTimeoutOrNull(budgetMillis) {
                e.newSession(INSTRUCTIONS, emptyList()).use { it.send(request(question, article)).text }
            }
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            return fallBack("error: ${t.javaClass.simpleName}")
        } ?: return fallBack("timeout")
        val text = LookupGuard.clean(raw)
        if (LookupGuard.declines(text)) return Draft("", true, null)
        val problem = LookupGuard.check(text, question, article)
        return if (problem == null) Draft("$SOURCE $text", true, null) else fallBack(problem)
    }

    /** Reads the fixed instructions, so the first real answer fits the budget. */
    suspend fun warmUp() {
        val e = engine?.takeIf { it.isAvailable } ?: return
        runCatching { e.newSession(INSTRUCTIONS, emptyList()).use { it.send(request("What is a roux", WARM_UP)) } }
    }

    companion object {
        /**
         * Fixed, so an engine processes it once and reuses it. The prompt measured on the tablet (docs/MODEL-PLAN.md,
         * "The talker chosen, and the llama.cpp engine"); the fine-tune is trained on it.
         */
        /** What [INSTRUCTIONS] tell the model to say when the text does not answer: the one sentence taken as a decline. */
        const val DECLINE = "The article doesn't say."

        const val INSTRUCTIONS = "You are the voice assistant on a kitchen tablet. Answer the question in at most two short spoken sentences, " +
            "using only the text given. If the text does not answer the question, say \"$DECLINE\" No lists, no markdown."


        /** How every looked-up answer begins, so the listener knows where it is from. */
        const val SOURCE = "Wikipedia says:"

        /** The most of a summary the model reads: about 200 words, the start of the article. */
        const val MAX_TEXT_CHARS = 1_200

        fun request(question: String, article: Article): String = "Question: ${question.trim()}\nText: ${shorten(article.extract)}"

        /** The summary up to [MAX_TEXT_CHARS], cut after a sentence when there is one to cut after. */
        fun shorten(extract: String): String {
            val t = extract.replace(Regex("\\s+"), " ").trim()
            if (t.length <= MAX_TEXT_CHARS) return t
            val head = t.take(MAX_TEXT_CHARS)
            val end = Regex("[.!?](?=\\s)").findAll(head).lastOrNull()?.range?.last
            return if (end != null && end > MAX_TEXT_CHARS / 2) head.substring(0, end + 1) else head.substringBeforeLast(' ')
        }

        private val WARM_UP = Article("Roux", "Roux is a mixture of flour and fat cooked together and used to thicken sauces.")
    }
}

/**
 * Checks an answer worded from a looked-up text, in the manner of [ReplyGuard]: it never edits the answer, it only says
 * whether it may be spoken. The fallback (the summary's own first sentence) is always true to the source, so anything
 * unsure counts as a problem.
 *
 * An answer passes when:
 * - it is one or two whole sentences (ending in . ! or ?), at most [SpokenSummary.MAX_WORDS] words, on one line,
 *   without markdown;
 * - every number in it (digits or words) is in the question or the text;
 * - every capitalised word after a sentence's start is in the question, the title or the text;
 * - at most [MAX_NEW_SHARE] of its content words (or one, whichever is more) are not in the question or the text,
 *   comparing the first five letters ("characterized" is "characteristic"), so a model that answers from its own
 *   knowledge ("over low heat until tender") is refused.
 */
object LookupGuard {
    const val MAX_SENTENCES = 2
    const val MAX_NEW_SHARE = 0.15

    /** Null when the answer may be spoken, else the first problem found. */
    fun check(answer: String, question: String, article: Article): String? {
        val text = answer.trim()
        if (text.isEmpty()) return "empty"
        if ('\n' in text || Regex("[*#`|]|^\\s*[-•]\\s|^\\s*\\d+[.)]\\s").containsMatchIn(text)) return "list or markdown"
        if (text.last() !in ".!?") return "cut off"
        val words = ReplyGuard.words(text)
        if (words.size > SpokenSummary.MAX_WORDS) return "too long: ${words.size} words"
        val sentences = ReplyGuard.sentences(text)
        if (sentences.size > MAX_SENTENCES) return "too many sentences: ${sentences.size}"

        val source = "$question ${article.title} ${article.extract}"
        val sourceWords = ReplyGuard.words(source).map { it.lowercase() }
        val sourceSet = sourceWords.toSet()

        val invented = ReplyGuard.numbers(text) - ReplyGuard.numbers(source)
        if (invented.isNotEmpty()) return "number not in the text: ${invented.sorted().joinToString()}"

        for (sentence in sentences) {
            for ((i, w) in ReplyGuard.words(sentence).withIndex()) {
                if (i == 0 || !w.first().isUpperCase() || w == "I") continue
                if (w.lowercase() !in sourceSet) return "name not in the text: $w"
            }
        }

        val content = words.map { it.lowercase() }.filter { it.length >= 4 }
        val new = content.filter { w -> sourceWords.none { same(w, it) } }
        if (new.size > maxOf(1, (content.size * MAX_NEW_SHARE).toInt())) return "not in the text: ${new.distinct().joinToString()}"
        return null
    }

    /**
     * The model gave the decline its instructions ask for ([ModelLookupAnswerer.DECLINE]), ignoring case, the kind of
     * apostrophe and the final stop. Any other wording is checked as an answer like the rest.
     */
    fun declines(answer: String): Boolean = norm(answer) == norm(ModelLookupAnswerer.DECLINE)

    private fun norm(s: String) = s.trim().trimEnd('.', '!').replace('’', '\'').lowercase()

    /** Only the answer: no label or quotes, and not a further turn the model went on to write. */
    fun clean(raw: String): String {
        var t = raw.trim()
        t = t.split(Regex("\\n\\s*\\n|\\n(?=Question:|Text:)")).first().trim()
        t = t.removePrefix("Answer:").trim()
        if (t.length >= 2 && t.first() == '"' && t.last() == '"') t = t.substring(1, t.length - 1).trim()
        t = t.lines().joinToString(" ") { it.trim() }.trim()
        return t
    }

    private fun same(a: String, b: String): Boolean {
        if (b.length < 4) return a == b
        val n = minOf(5, a.length, b.length)
        return a.take(n) == b.take(n)
    }
}
