package dev.privateassistant.assistant

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * Speech that an answer can be handed to while it is still being written (docs/TALKER.md, "Streaming into speech").
 *
 * The voice loop puts one in the coroutine context of a request it will speak; nothing else does, so typed requests,
 * evaluations and tests without one get the answer whole, as before. Whoever words an answer may [say] its parts in
 * order, each one only once it is known to be true, and [prepare] a part it is likely to say. The request still
 * returns the whole answer as before: the voice loop then says whatever of it has not been said (all of it, when
 * nothing was). Both calls return at once and may be made from any thread.
 */
abstract class AnswerSpeech : AbstractCoroutineContextElement(Key) {
    /** [text] may be said soon: its audio can be made ahead, without playing it. */
    abstract fun prepare(text: String)

    /** Says [text] after everything said before it. */
    abstract fun say(text: String)

    companion object Key : CoroutineContext.Key<AnswerSpeech>
}

/**
 * The talker's answer, as it is written, in whole sentences: [push] each piece of text and get back the sentences it
 * completed. The answer is read as [LookupGuard.clean] reads a whole one: without an "Answer:" label or quotes around
 * it, a line break as a space, and over at a blank line or a line that starts a further turn ([ended]). Sentences end
 * where [ReplyGuard.sentences] splits them: at . ! or ? followed by a space, but not inside "a.m." or "p.m.".
 *
 * A sentence is complete only once the next character shows it (a stop may be a decimal point); [finish] hands out
 * what is left, finished or not.
 */
class SentenceStream {
    private val raw = StringBuilder()
    private var handed = 0
    private var finished = false

    /** True once the answer is over (a blank line, or a further "Question:"): what follows is not part of it. */
    var ended = false
        private set

    /**
     * The answer so far, read as above, without anything that could still turn out not to be part of it: a possible
     * "Answer:" label, a possible closing quote, and a last line that may start a further turn.
     */
    val text: String get() = view(final = finished).text

    fun push(piece: String): List<String> {
        if (finished || ended) return emptyList()
        raw.append(piece)
        return take(view(final = false), final = false)
    }

    /** The rest: sentences not yet handed out, the last one possibly unfinished. Nothing after the first call. */
    fun finish(): List<String> {
        if (finished) return emptyList()
        val v = view(final = true)
        finished = true
        return take(v, final = true)
    }

    private class View(val text: String, val ended: Boolean)

    private fun view(final: Boolean): View {
        var t = raw.toString()
        val end = END.find(t)
        if (end != null) {
            t = t.substring(0, end.range.first)
        } else if (!final) {
            // A line that may still become a blank line or a further turn is held back; its line break ends a sentence.
            val nl = t.lastIndexOf('\n')
            if (nl >= 0) {
                val tail = t.substring(nl + 1)
                if (tail.isBlank() || FURTHER.any { it.startsWith(tail) }) t = t.substring(0, nl) + " "
            }
        }
        val settled = final || end != null
        t = t.trimStart()
        if (!settled && LABEL.startsWith(t)) return View("", false)
        t = t.removePrefix(LABEL).trimStart()
        val quoted = t.startsWith('"')
        if (quoted) t = t.substring(1).trimStart()
        t = t.replace(SPACE, " ")
        if (settled) {
            t = t.trim()
            if (quoted && t.endsWith('"')) t = t.dropLast(1).trimEnd()
        } else if (quoted && t.endsWith('"')) {
            t = t.dropLast(1)
        }
        return View(t, end != null)
    }

    private fun take(v: View, final: Boolean): List<String> {
        if (v.ended) ended = true
        val all = split(v.text, complete = final || v.ended)
        if (all.size <= handed) return emptyList()
        val out = all.subList(handed, all.size).toList()
        handed = all.size
        return out
    }

    companion object {
        private const val LABEL = "Answer:"
        private val FURTHER = listOf("Question:", "Text:")
        private val END = Regex("\\n\\s*\\n|\\n(?=Question:|Text:)")
        private val SPACE = Regex("\\s+")
        private val AM_PM = Regex("(?i)\\b[ap]\\.m\\.$")

        /** [text] in sentences, split as above and otherwise unchanged. */
        fun sentences(text: String): List<String> = split(text.replace(SPACE, " ").trim(), complete = true)

        private fun split(t: String, complete: Boolean): List<String> {
            val out = ArrayList<String>()
            var start = 0
            for (i in t.indices) {
                if (t[i] != '.' && t[i] != '!' && t[i] != '?') continue
                if (i + 1 >= t.length || !t[i + 1].isWhitespace()) continue
                if (AM_PM.containsMatchIn(t.substring(maxOf(0, i - 4), i + 1))) continue
                t.substring(start, i + 1).trim().takeIf { it.isNotEmpty() }?.let { out += it }
                start = i + 1
            }
            if (complete) t.substring(start).trim().takeIf { it.isNotEmpty() }?.let { out += it }
            return out
        }
    }
}
