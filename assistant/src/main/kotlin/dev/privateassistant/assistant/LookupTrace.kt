package dev.privateassistant.assistant

import dev.privateassistant.core.HttpStatusException
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * What one lookup did, for one line in the device log ([line], docs/TESTING.md "Why nothing was said"): the searches'
 * hits, whether the second search ran, which hit was read, how long the search and the talker took, and how it ended.
 *
 * [GeneralQuestions.answer] puts one in the lookup's coroutine context, as the voice loop does [AnswerSpeech], and
 * [WikipediaSearch] and [ModelLookupAnswerer] fill in their parts. Like [AssistantReply.logLine], the line never
 * carries what was asked, the answer or an article's title: counts, positions, times, exception types and the kind of
 * the guard's refusal only. [hits] is kept only to find the position of the article read, and is never printed.
 */
class LookupTrace : AbstractCoroutineContextElement(Key) {
    /** Usable hits of the first search (no disambiguation pages, no empty intros); null when it failed or none ran. */
    @Volatile var firstHits: Int? = null

    /** Why the second search did not run, when it did not. */
    @Volatile var secondSkipped: String? = null

    @Volatile var secondHits: Int? = null

    /** The second search's failure, [failure]'s way; what the first found stands. */
    @Volatile var secondFailed: String? = null

    /** Both searches' hits in Wikipedia's order: the first's, then the second's new ones. Never logged. */
    @Volatile var hits: List<Article> = emptyList()

    /** What the talker made of it ([talker]); null when no talker was asked (the summary read as it is). */
    @Volatile var talkerResult: String? = null
    @Volatile var talkerMillis: Long? = null

    /** How many candidates the talker read. */
    @Volatile var tried: Int = 1

    /** Records [draft], the talker's outcome after [millis]. */
    fun talker(draft: ModelLookupAnswerer.Draft, millis: Long) {
        talkerMillis = millis
        tried = draft.tried
        val rejected = draft.rejected
        talkerResult = when {
            draft.declined -> DECLINED
            draft.fromModel && rejected == null -> ANSWERED + (draft.dropped?.let { " (stopped early: ${kind(it)})" } ?: "")
            rejected == "no engine" -> "no talker"
            rejected == "timeout" -> "timeout (talker)"
            rejected == "decline after the source" -> "declined after the source"
            rejected != null && rejected.startsWith("error:") -> "failed (talker ${rejected.removePrefix("error:").trim()})"
            rejected != null -> "guard-refused (${kind(rejected)})"
            else -> "nothing"
        }
    }

    /**
     * The line, given how the lookup ended ([outcome]), how long the search took ([searchMillis], null when nothing
     * was sent) and the position of the article read first ([chosen], 1-based in [hits] or of [of]).
     */
    fun line(outcome: String, searchMillis: Long?, chosen: Int? = null, of: Int? = null, firstFailed: String? = null): String {
        val parts = ArrayList<String>()
        when {
            searchMillis == null -> parts += "nothing sent"
            firstFailed != null -> parts += "first search failed ($firstFailed)"
            else -> {
                parts += "first search ${firstHits ?: 0} hits"
                parts += when {
                    secondFailed != null -> "second search failed ($secondFailed)"
                    secondHits != null -> "second search $secondHits hits"
                    else -> "second search not run" + (secondSkipped?.let { " ($it)" } ?: "")
                }
            }
        }
        if (chosen != null && of != null) parts += "chose hit $chosen of $of" + if (tried > 1) ", talker read $tried" else ""
        if (searchMillis != null) parts += "search $searchMillis ms"
        talkerMillis?.let { parts += "talker $it ms" }
        parts += outcome
        return "Lookup: " + parts.joinToString("; ")
    }

    companion object Key : CoroutineContext.Key<LookupTrace> {
        const val ANSWERED = "answered"
        const val DECLINED = "declined"

        /** A reason without anything quoted after it: "name not in the text: Cusco" is "name not in the text". */
        fun kind(reason: String): String = reason.substringBefore(':').trim()

        /** A failure for the log: its type, and the status of an HTTP answer other than 200. Never its message. */
        fun failure(e: Throwable): String = e.javaClass.simpleName + if (e is HttpStatusException) " ${e.status}" else ""
    }
}
