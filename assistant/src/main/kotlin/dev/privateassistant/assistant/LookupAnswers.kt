package dev.privateassistant.assistant

import dev.privateassistant.core.i18n.Prompts
import dev.privateassistant.core.i18n.Say
import dev.privateassistant.core.i18n.Words
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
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
 *
 * In a request the voice loop will speak ([AnswerSpeech] in the coroutine context), the answer is said sentence by
 * sentence while the talker writes it ([streamed]; docs/TALKER.md, "Streaming into speech"). Without one it is written
 * whole, as before.
 */
class ModelLookupAnswerer(
    private val engine: LlmEngine?,
    private val budgetMillis: Long = 3_000,
    private val fallback: LookupAnswerer = ExtractiveAnswerer,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    private val readsNext: Boolean = false,
) : LookupAnswerer {
    /**
     * What one attempt produced: [text] is what is spoken ("" for nothing); [rejected] says why the model's text was not
     * used. [dropped] says why a streamed answer ended before the talker's last sentence: what was said up to there is
     * the answer. [tried] is how many candidates the talker read, the last of them the one answered from.
     */
    data class Draft(val text: String, val fromModel: Boolean, val rejected: String?, val dropped: String? = null, val tried: Int = 1) {
        /** The talker said the text does not answer ([DECLINE]). */
        val declined: Boolean get() = text.isEmpty() && fromModel && rejected == null
    }

    override suspend fun answer(question: String, article: Article): String = draft(question, article).text

    override suspend fun answer(question: String, candidates: List<Article>): String {
        val started = clock()
        val outcome = draft(question, candidates)
        // For the lookup's log line ([LookupTrace]): the talker's time and outcome, never its text.
        currentCoroutineContext()[LookupTrace]?.talker(outcome, clock() - started)
        return outcome.text
    }

    /**
     * The first candidate, as [draft] reads it. With [readsNext], when the talker declines it, the next is read too
     * while the one [budgetMillis] still has room for reading it ([fits]), and so on. A later candidate is spoken only
     * as a checked talker answer: a lower hit is more often an unrelated page, so it has no fallback, and a late, failed
     * or refused answer from it ends the search with nothing said.
     *
     * [readsNext] is off in the app. On the saved fixture it read a second text in 16 of 126 replays, found no answer,
     * and made "couldn't find an answer" about a second later; lower hits more often hold a related but wrong
     * sentence that [LookupGuard] passes ("The Indian Ocean is the largest ocean."; docs/LOOKUP-SOURCES.md).
     */
    suspend fun draft(question: String, candidates: List<Article>): Draft {
        val first = candidates.firstOrNull() ?: return Draft("", false, "no article")
        val start = clock()
        var outcome = draft(question, first)
        for ((i, next) in candidates.withIndex().drop(1)) {
            if (!readsNext || !outcome.declined) break
            val left = budgetMillis - (clock() - start)
            if (!fits(question, next, left)) break
            outcome = attempt(question, next, left, fallback = NOTHING).copy(tried = i + 1)
        }
        return outcome
    }

    suspend fun draft(question: String, article: Article): Draft = attempt(question, article, budgetMillis, fallback)

    private suspend fun attempt(question: String, article: Article, budget: Long, fallback: LookupAnswerer): Draft {
        suspend fun fallBack(reason: String) = Draft(fallback.answer(question, article), false, reason)
        val e = engine?.takeIf { it.isAvailable } ?: return fallBack("no engine")
        currentCoroutineContext()[AnswerSpeech]?.let { return streamed(e, question, article, it, budget, fallback) }
        val raw = try {
            withTimeoutOrNull(budget) {
                e.newSession(INSTRUCTIONS, emptyList()).use { it.send(request(question, article)).text }
            }
        } catch (c: CancellationException) {
            // Thrown from below while the answer is still wanted: a failed talker, so the summary is read.
            if (!currentCoroutineContext().isActive) throw c
            return fallBack("error: ${c.javaClass.simpleName}")
        } catch (t: Throwable) {
            return fallBack("error: ${t.javaClass.simpleName}")
        } ?: return fallBack("timeout")
        return judge(raw, question, article, fallback)
    }

    /**
     * About how long the talker takes on the tablet to read [article] and write a short first sentence from it: the
     * request ([CHARS_PER_TOKEN] characters a token) and its chat template ([TEMPLATE_TOKENS]) read at
     * [READ_TOKENS_PER_SECOND], plus [FIRST_SENTENCE_MILLIS].
     */
    fun estimateMillis(question: String, article: Article): Long =
        ((request(question, article).length / CHARS_PER_TOKEN + TEMPLATE_TOKENS) / READ_TOKENS_PER_SECOND * 1000).toLong() + FIRST_SENTENCE_MILLIS

    /** Whether reading [article] fits in [millisLeft] ([estimateMillis]). */
    fun fits(question: String, article: Article, millisLeft: Long): Boolean = estimateMillis(question, article) <= millisLeft

    /** The whole of the talker's text, judged: the decline, a checked answer, or the fallback. */
    private suspend fun judge(raw: String, question: String, article: Article, fallback: LookupAnswerer): Draft {
        val text = LookupGuard.clean(raw)
        if (LookupGuard.declines(text)) return Draft("", true, null)
        val problem = LookupGuard.check(text, question, article)
        return if (problem == null) Draft("$SOURCE $text", true, null) else Draft(fallback.answer(question, article), false, problem)
    }

    /**
     * The answer said into [speech] while the talker writes it (docs/TALKER.md, "Streaming into speech"):
     * - [SOURCE] is made ahead at once, and said as soon as the talker's text can no longer be the decline
     *   ([LookupGuard.mayDecline]): every other outcome, the fallback included, begins with it;
     * - each whole sentence is said once all the sentences said so far, with it, pass [LookupGuard.checkSentences]
     *   (the whole guard, as if the answer ended there). A first sentence that fails waits for the next, since the two
     *   may pass together, as a whole answer would;
     * - once a sentence has been said, the first one that fails (or a decline, the budget running out, an error) ends
     *   the answer: what was said is the answer, and the talker is stopped;
     * - while no sentence has been said, the outcome is exactly the unstreamed one ([judge]) and its rest is said: the
     *   checked answer or the summary. The decline says nothing.
     */
    private suspend fun streamed(e: LlmEngine, question: String, article: Article, speech: AnswerSpeech, budget: Long, fallback: LookupAnswerer): Draft {
        val fallbackText = fallback.answer(question, article)
        val early = fallbackText.startsWith(SOURCE)
        speech.prepare(SOURCE)
        val lines = SentenceStream()
        val raw = StringBuilder()
        val written = ArrayList<String>()
        val said = ArrayList<String>()
        var sourceSaid = false
        var dropped: String? = null
        var failure: Throwable? = null

        fun saySource() {
            if (sourceSaid) return
            sourceSaid = true
            speech.say(SOURCE)
        }

        // False once the answer is settled and nothing more the talker writes can be said.
        fun take(sentences: List<String>): Boolean {
            for (s in sentences) {
                written += s
                if (said.isNotEmpty()) {
                    val problem = LookupGuard.checkSentences(said + s, question, article)
                    if (problem != null) {
                        dropped = problem
                        return false
                    }
                    said += s
                    speech.say(s)
                } else if (LookupGuard.checkSentences(written, question, article) == null) {
                    saySource()
                    written.forEach(speech::say)
                    said += written
                } else if (written.size > LookupGuard.MAX_SENTENCES) {
                    // Too many sentences for any answer: the whole would fail too, so it falls back now.
                    return false
                }
            }
            return true
        }

        val done = withTimeoutOrNull(budget) {
            coroutineScope {
                val pieces = Channel<String>(Channel.UNLIMITED)
                val writing = launch {
                    try {
                        e.newSession(INSTRUCTIONS, emptyList()).use { session ->
                            session.stream(request(question, article)) { pieces.trySend(it) }
                        }
                    } catch (c: CancellationException) {
                        // Stopped here (the answer settled, the budget spent, the request cancelled), or thrown from
                        // below while the answer is still wanted: then a failed talker, like any other error.
                        if (!isActive) throw c
                        failure = c
                    } catch (t: Throwable) {
                        failure = t
                    } finally {
                        pieces.close()
                    }
                }
                var open = true
                for (p in pieces) {
                    raw.append(p)
                    open = take(lines.push(p))
                    if (open && early && !sourceSaid && !LookupGuard.mayDecline(lines.text)) saySource()
                    if (!open || lines.ended) break
                }
                // Nothing more is wanted: the answer is settled or over, or the talker has stopped by itself.
                writing.cancel()
                if (open && failure == null) take(lines.finish())
            }
        }
        val failed = failure
        if (said.isNotEmpty()) {
            val why = dropped ?: if (done == null) "timeout" else failed?.let { "error: ${it.javaClass.simpleName}" }
            return Draft("$SOURCE ${said.joinToString(" ")}", true, null, dropped = why)
        }
        var outcome = when {
            done == null -> Draft(fallbackText, false, "timeout")
            failed != null -> Draft(fallbackText, false, "error: ${failed.javaClass.simpleName}")
            else -> judge(raw.toString(), question, article, fallback)
        }
        // Not reached while mayDecline holds for whatever judge declines; said or not, the source never goes unanswered.
        if (outcome.text.isEmpty() && sourceSaid) outcome = Draft(fallbackText, false, "decline after the source")
        var rest = outcome.text
        if (rest.startsWith(SOURCE)) {
            saySource()
            rest = rest.removePrefix(SOURCE)
        }
        SentenceStream.sentences(rest).forEach(speech::say)
        return outcome
    }

    /** Reads the fixed instructions, so the first real answer fits the budget. */
    suspend fun warmUp() {
        val e = engine?.takeIf { it.isAvailable } ?: return
        runCatching { e.newSession(INSTRUCTIONS, emptyList()).use { it.send(request("What is a roux", WARM_UP)) } }
    }

    companion object {
        /**
         * What [INSTRUCTIONS] tell the model to say when the text does not answer: the one sentence taken as a decline
         * ([LookupGuard.declines]). It is the catalogue's `lookup.decline`, so the prompt and the guard say the same.
         */
        val DECLINE: String get() = Say.Lookup.decline()

        /**
         * Fixed, so an engine processes it once and reuses it. The prompt measured on the tablet (docs/MODEL-PLAN.md,
         * "The talker chosen, and the llama.cpp engine"); the fine-tune is trained on it. It is the language pack's
         * `lookup.system`, with [DECLINE] in it: one sentence, in one place, for the prompt and the guard.
         */
        val INSTRUCTIONS: String get() = Prompts.current.lookupSystem(DECLINE)

        /**
         * The labels of a request ([request]). The same in every language and not in the language pack (docs/I18N-PLAN.md
         * §2.5, "Done (phase 0.6b)"): the talker learned them as structure, [LookupGuard.clean] reads them back, and the
         * training scripts (`finetune/talker_*.py`) write them.
         */
        const val QUESTION = "Question:"
        const val TEXT = "Text:"


        /** How every looked-up answer begins, so the listener knows where it is from. */
        val SOURCE: String get() = Say.Lookup.source()

        /** The talker's slowest measured reading speed on the tablet, in tokens a second (docs/TALKER.md: 89–106). */
        const val READ_TOKENS_PER_SECOND = 90.0

        /** Characters of a lookup request per Qwen3 token: 4.5 on the 145 saved candidates (docs/LOOKUP-SOURCES.md). */
        const val CHARS_PER_TOKEN = 4.5

        /** The chat template around a request: the user turn, the assistant turn and its empty think block. */
        const val TEMPLATE_TOKENS = 14

        /** Writing a short first sentence: about 10 tokens at the tablet's 20.7 a second (docs/TALKER.md). */
        const val FIRST_SENTENCE_MILLIS = 500L

        /** A later candidate's fallback: nothing, never its summary read out. */
        private val NOTHING = LookupAnswerer { _, _ -> "" }

        /** The most of a summary the model reads: about 200 words, the start of the article. */
        const val MAX_TEXT_CHARS = 1_200

        fun request(question: String, article: Article): String = "$QUESTION ${question.trim()}\n$TEXT ${shorten(article.extract)}"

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
        val table = guard
        val answerWords = ReplyGuard.words(text)
        if (answerWords.size > SpokenSummary.MAX_WORDS) return "too long: ${answerWords.size} words"
        val sentences = ReplyGuard.sentences(text)
        if (sentences.size > MAX_SENTENCES) return "too many sentences: ${sentences.size}"

        val source = "$question ${article.title} ${article.extract}"
        val sourceWords = ReplyGuard.words(source).map { it.lowercase() }
        val sourceSet = sourceWords.toSet()

        val invented = ReplyGuard.numbers(text) - ReplyGuard.numbers(source)
        if (invented.isNotEmpty()) return "number not in the text: ${invented.sorted().joinToString()}"

        for (sentence in sentences) {
            for ((i, w) in ReplyGuard.words(sentence).withIndex()) {
                if (i == 0 || !w.first().isUpperCase() || w in table.capitalised) continue
                if (w.lowercase() !in sourceSet) return "name not in the text: $w"
            }
        }

        val content = answerWords.map { it.lowercase() }.filter { it.length >= table.minLetters }
        val new = content.filter { w -> sourceWords.none { same(w, it) } }
        if (new.size > maxOf(1, (content.size * MAX_NEW_SHARE).toInt())) return "not in the text: ${new.distinct().joinToString()}"
        return null
    }

    /**
     * The model gave the decline its instructions ask for ([ModelLookupAnswerer.DECLINE]), ignoring case, the kind of
     * apostrophe and the final stop. Any other wording is checked as an answer like the rest.
     */
    fun declines(answer: String): Boolean = norm(answer) == norm(ModelLookupAnswerer.DECLINE)

    /**
     * [partial], the start of an answer still being written, may yet turn out to be the decline ([declines]): it is the
     * start of the decline, or the decline with only stops or a closing quote after it. Exact, like [declines].
     */
    fun mayDecline(partial: String): Boolean {
        val p = partial.trim().replace('’', '\'').lowercase()
        val d = norm(ModelLookupAnswerer.DECLINE)
        return d.startsWith(p) || (p.startsWith(d) && p.substring(d.length).all { it == '.' || it == '!' || it == '"' })
    }

    /**
     * Whether [sentences], the start of an answer, may be said: together they pass [check] as if the answer ended
     * there, and none of them is the decline. Null when they may, else the first problem found.
     */
    fun checkSentences(sentences: List<String>, question: String, article: Article): String? {
        if (sentences.any(::declines)) return "the decline is not an answer"
        return check(sentences.joinToString(" "), question, article)
    }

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

    /** The language pack's words for this guard (`guards.json` `lookup`, through [Words]). */
    private val guard get() = Words.current.guards.lookup

    private fun same(a: String, b: String): Boolean {
        val table = guard
        if (b.length < table.minLetters) return a == b
        val n = minOf(table.samePrefix, a.length, b.length)
        return a.take(n) == b.take(n)
    }
}
