package dev.privateassistant.assistant

import dev.privateassistant.core.ToolCall
import dev.privateassistant.core.ToolResult
import dev.privateassistant.core.i18n.Say
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonPrimitive

/** One tool call of a request and what its tool reported. */
data class ReplyStep(val call: ToolCall, val ok: Boolean, val message: String) {
    constructor(call: ToolCall, result: ToolResult) : this(call, result.ok, result.message)
}

/**
 * What a reply is written from: the user's [request], the [steps] the assistant took, and the [outcome].
 * [names] are the home's own names (lights, rooms, groups, scenes, TV apps, routines), so the guard can
 * tell when a reply names one the steps never touched, even in lower case.
 */
data class ReplyInput(
    val request: String,
    val steps: List<ReplyStep>,
    val outcome: AssistantReply.Outcome = AssistantReply.Outcome.DONE,
    val names: Collection<String> = emptyList(),
) {
    /**
     * Today's reply: the tools' own sentences, one after the other. With no steps (an acknowledgement, "thanks",
     * [AssistantReply.Outcome.REPLIED]) it is [ACKNOWLEDGEMENT_REPLY].
     */
    val template: String get() = if (steps.isEmpty()) ACKNOWLEDGEMENT_REPLY else Assistant.tidy(steps.joinToString(" ") { it.message })
}

/** Said back to an acknowledgement ("thanks", "cheers") when no reply writer words it. */
val ACKNOWLEDGEMENT_REPLY: String get() = Say.Assistant.welcome()

/**
 * Turns what the tools did into the spoken reply (docs/MODEL-PLAN.md, "Reply writer"). It only words
 * what the tools returned: it never adds a fact, and it never decides or changes an action.
 */
fun interface ReplyWriter {
    suspend fun write(input: ReplyInput): String
}

/** The tools' own sentences, as the app has always spoken them. */
object TemplateReplyWriter : ReplyWriter {
    override suspend fun write(input: ReplyInput): String = input.template
}

/**
 * A small language model rephrases the tools' sentences into one or two natural ones ("Kitchen off.
 * Timer set for 10 minutes." → "The kitchen's off and your 10-minute timer is running."). Its answer is
 * spoken only if [ReplyGuard] finds nothing in it that the input did not say, within [budgetMillis];
 * otherwise, and whenever [engine] is missing or fails, the tools' sentences are spoken as before.
 *
 * The model gets no tools and no home state: only the request and the results, rendered by [render]. An
 * acknowledgement ("thanks") has no results: the model gets the request alone and writes a short reply ("You're
 * welcome."), checked by the same guard (no name, number, state or question that the request does not have).
 */
class ModelReplyWriter(
    private val engine: LlmEngine?,
    private val budgetMillis: Long = 2_000,
    private val prompting: Prompting = Prompting.SYSTEM,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
) : ReplyWriter {
    /**
     * Where the instructions go. [SYSTEM]: the engine's system instruction, processed once and reused.
     * [INLINE]: at the top of every request, for a model that answers the instruction itself when it is a
     * separate turn ("Okay, I understand…"); it costs reading them every time.
     * [PLAIN]: one short request with no examples ([plain]), for a model that copies the examples' format.
     */
    enum class Prompting { SYSTEM, INLINE, PLAIN }

    private fun system() = if (prompting == Prompting.SYSTEM) SYSTEM_PROMPT else ""
    private fun request(input: ReplyInput) = when (prompting) {
        Prompting.SYSTEM -> render(input)
        Prompting.INLINE -> SYSTEM_PROMPT + "\n\n" + render(input)
        Prompting.PLAIN -> plain(input)
    }

    /** What one attempt produced, for evaluation: [text] is what would be spoken. */
    data class Draft(
        val text: String,
        /** The model's text was spoken. */
        val fromModel: Boolean,
        /** What the model wrote, before the guard; null when it was not asked or did not answer in time. */
        val raw: String?,
        /** Why the model's text was not used: the guard's reason, "timeout", "no engine" or an error. */
        val rejected: String?,
        val millis: Long,
    )

    override suspend fun write(input: ReplyInput): String = draft(input).text

    suspend fun draft(input: ReplyInput): Draft {
        val start = clock()
        val fallback = input.template
        fun done(raw: String?, rejected: String?) = Draft(fallback, false, raw, rejected, clock() - start)
        // No steps: an acknowledgement, worded from the request alone ("Request: thanks", no results).
        val e = engine?.takeIf { it.isAvailable } ?: return done(null, "no engine")
        val raw = try {
            withTimeoutOrNull(budgetMillis) {
                e.newSession(system(), emptyList()).use { it.send(request(input)).text }
            }
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            return done(null, "error: ${t.javaClass.simpleName}")
        } ?: return done(null, "timeout")
        val text = Assistant.tidy(clean(raw))
        val problem = ReplyGuard.check(text, input)
        return if (problem == null) Draft(text, true, raw, null, clock() - start) else done(raw, problem)
    }

    /** Loads the model and reads the fixed instructions, so the first real reply fits the budget. */
    suspend fun warmUp() {
        val e = engine?.takeIf { it.isAvailable } ?: return
        runCatching { e.newSession(system(), emptyList()).use { it.send(request(WARM_UP)) } }
    }

    companion object {
        /** Fixed, so an engine processes it once and reuses it (no clock, no names). */
        val SYSTEM_PROMPT: String = """
            You are the voice of a home assistant. Tell the user what happened in one or two short, natural spoken sentences, as the assistant ("I've...", "The kitchen is off").
            Use only the facts in the results: keep every name, number and time exactly as given, and add nothing. If something failed, say so kindly. No lists, no markdown.

            Example:
            Request: kitchen off and a timer for ten minutes
            Results:
            done: Kitchen off.
            done: Timer set for 10 minutes.
            Reply: The kitchen is off, and your timer is set for 10 minutes.

            Example:
            Request: turn on the TV and the floor lamp
            Results:
            failed: The TV isn't reachable.
            done: Floor Lamp on.
            Reply: The Floor Lamp is on, but I couldn't reach the TV.
        """.trimIndent()

        /** The request and results as the model reads them, in the shape of [SYSTEM_PROMPT]'s examples. */
        /** [Prompting.PLAIN]: the instruction, what the user said and the report on one line, no examples. */
        fun plain(input: ReplyInput): String = buildString {
            append("A home assistant has just done what the user asked. Rewrite its report as one or two short, friendly sentences to say aloud, ")
            append("speaking as the assistant. Keep every name, number and time exactly as written and add nothing. ")
            append("If something failed, say so kindly. Answer with the sentences only.\n\n")
            append("The user said: \"").append(input.request.trim()).append("\"\n")
            append("Report: ").append(input.steps.joinToString(" ") { (if (it.ok) "" else "(Failed) ") + it.message.trim() })
        }

        fun render(input: ReplyInput): String = buildString {
            append("Request: ").append(input.request.trim()).append('\n')
            append("Results:\n")
            for (s in input.steps) append(if (s.ok) "done: " else "failed: ").append(s.message.trim()).append('\n')
            append("Reply:")
        }

        /** A model may repeat the "Reply:" label, quote its answer or start a second example; only the reply is kept. */
        fun clean(raw: String): String {
            var t = raw.trim()
            // A model that first repeats the results and then answers: the answer is what follows "Reply:".
            if (Regex("(?m)^\\s*Reply:").containsMatchIn(t)) t = t.substring(Regex("(?m)^\\s*Reply:").findAll(t).last().range.last + 1)
            t = t.trim().removePrefix("Reply:").trim()
            // Anything after a new example or a blank line is not part of the reply.
            t = t.split(Regex("\\n\\s*\\n|\\n(?=Request:|Results:|Example)")).first().trim()
            // A small model may copy the results' labels, one per line ("done: Kitchen off."): the sentences
            // are kept, on one line. A bulleted or numbered list stays as it is, for the guard to refuse.
            t = t.replace(Regex("(?im)^\\s*(done|failed):\\s*"), "").replace(Regex("(?i)(?<=[.!?]\\s)(done|failed):\\s*"), "").replace(Regex("(?i)\\(failed\\)\\s*"), "")
            if (t.lines().none { Regex("^\\s*([-•*]|\\d+[.)])\\s").containsMatchIn(it) }) t = t.lines().joinToString(" ") { it.trim() }.trim()
            if (t.length >= 2 && t.first() == '"' && t.last() == '"') t = t.substring(1, t.length - 1).trim()
            return t
        }

        private val WARM_UP = ReplyInput("lights on", listOf(ReplyStep(ToolCall("control_lights"), true, "Lights on.")))
    }
}

/**
 * Checks a written reply against what it was written from. It is validation in the sense of "The rule"
 * (docs/MODEL-PLAN.md): it never edits the reply, it only says whether it may be spoken. Anything it is
 * unsure about counts as a problem, because the fallback (the tools' own sentences) is always correct.
 *
 * A reply passes when:
 * - it is one or two sentences of at most [MAX_WORDS] words, on one line, without markdown;
 * - every number in it (in digits or words, times included) occurs in the input;
 * - every capitalised word occurs in the input, unless it starts a sentence and is a common word;
 * - every home name and every word for a kind of thing (light, TV, timer, alarm, today, tomorrow…) in it
 *   occurs in the input;
 * - it says something failed if and only if something did (or the input says no or not itself);
 * - it asks a question only when a result asks one;
 * - it mentions every step: at least one of each result's own words or numbers.
 *
 * The input is the request, the calls (tool names and argument values) and the results' messages.
 */
object ReplyGuard {
    const val MAX_WORDS = 30
    const val MAX_SENTENCES = 2

    /** Null when the reply may be spoken, else the first problem found. */
    fun check(reply: String, input: ReplyInput, maxWords: Int = MAX_WORDS, maxSentences: Int = MAX_SENTENCES): String? =
        problems(reply, input, maxWords, maxSentences).firstOrNull()

    /** Every problem found, in the order [check] looks for them; for evaluation. */
    fun problems(reply: String, input: ReplyInput, maxWords: Int = MAX_WORDS, maxSentences: Int = MAX_SENTENCES): List<String> {
        val out = ArrayList<String>()
        val text = reply.trim()
        if (text.isEmpty()) return listOf("empty")
        if ('\n' in text || Regex("[*#`|]|^\\s*[-•]\\s|^\\s*\\d+[.)]\\s").containsMatchIn(text)) out += "list or markdown"

        val words = words(text)
        if (words.size > maxWords) out += "too long: ${words.size} words"
        val sentences = sentences(text)
        if (sentences.size > maxSentences) out += "too many sentences: ${sentences.size}"

        val source = sourceText(input)
        val sourceWords = words(source).map(::norm).toSet()
        val sourceNumbers = numbers(source)

        val invented = numbers(text) - sourceNumbers
        if (invented.isNotEmpty()) out += "number not in the input: ${invented.sorted().joinToString()}"

        for (sentence in sentences) {
            val ws = words(sentence)
            for ((i, w) in ws.withIndex()) {
                if (!w.first().isUpperCase()) continue
                val n = norm(w)
                if (n in sourceWords) continue
                if (i == 0 && n in COMMON) continue
                if (n == "i" || n.startsWith("i'")) continue
                out += "name not in the input: $w"
            }
        }

        val sourceLower = " " + words(source).joinToString(" ") { norm(it) } + " "
        val replyLower = " " + words.joinToString(" ") { norm(it) } + " "
        for (name in input.names) {
            val n = " " + words(name).joinToString(" ") { norm(it) } + " "
            if (n.isBlank()) continue
            if (n in replyLower && n !in sourceLower) out += "home name not in the input: ${name.trim()}"
        }
        for (w in words.map(::norm)) {
            val kind = KIND_WORDS[w] ?: continue
            if (kind.none { k -> sourceWords.any { it == k || it.startsWith(k) } }) out += "not in the input: $w"
        }

        // "On" and "off" as a state are facts about what happened, so only the results can give them, not the
        // request: "turn off the lights" that failed must not become "the lights are off". "On" as a state
        // (not "on the list", "on Friday") counts only where a result says "off" and none says "on".
        val replyNorm = words.map(::norm)
        val resultWords = input.steps.flatMap { words(it.message) }.map(::norm).toSet()
        if ("off" in replyNorm && "off" !in resultWords) out += "not in the input: off"
        val onAsState = replyNorm.withIndex().any { (i, w) -> w == "on" && replyNorm.getOrNull(i + 1).let { it == null || it !in ON_FOLLOWERS } }
        if (onAsState && "on" !in resultWords && ("off" in resultWords || input.steps.none { it.ok })) out += "not in the input: on"

        val failed = input.steps.any { !it.ok }
        val sourceNegative = input.steps.any { NEGATIVE.containsMatchIn(it.message) }
        val replyNegative = NEGATIVE.containsMatchIn(text)
        // A failure is said with a "not", "sorry" or the like, or in the failed result's own words when those have no
        // negative ("That time has already passed today."): a "You don't have an alarm at 8:00." needs its "not".
        val failureRepeated = input.steps.filter { !it.ok }.all { step ->
            !NEGATIVE.containsMatchIn(step.message) && keyTokens(step.message).let { keys -> keys.size >= 2 && keys.all { k -> replyNorm.any { same(it, k) } } }
        }
        if (failed && !replyNegative && '?' !in text && !failureRepeated) out += "a failure is not mentioned"
        if (!failed && !sourceNegative && replyNegative) out += "says something failed when nothing did"
        if ('?' in text && input.steps.none { '?' in it.message }) out += "asks a question no result asked"
        // A result that asks back ("What time should the alarm be?") is the point of the reply: it must still be asked.
        if ('?' !in text && input.steps.any { '?' in it.message }) out += "drops the question a result asks"
        // The question's own word: "Which one should I cancel?" must not become "Should I cancel them?".
        for (step in input.steps) {
            val asked = sentences(step.message).filter { it.endsWith("?") }.mapNotNull { q -> words(q).firstOrNull()?.lowercase()?.takeIf { it in WH } }
            for (w in asked) if (w !in replyNorm) out += "changes the question: ${step.message.trim()}"
        }
        // A lookup's numbers are its content: "You have 3 alarms: 6:30 tomorrow, 8:00 on Saturday…" must keep its times.
        // Digits only (a count in words may go), and not the ":00" of a whole hour.
        val dropped = input.steps.flatMap { step -> Regex("\\d+").findAll(step.message.replace(":00", "")).map { it.value.trimStart('0').ifEmpty { "0" }.toLong() }.toList() }.toSet() - numbers(text)
        if (dropped.isNotEmpty()) out += "drops a number: ${dropped.sorted().joinToString()}"
        // Quoted words are a name or the user's own words: they must be in the input (Gemma 3 1B: a light "named "sno."").
        for (q in Regex("[\"“]([^\"”]+)[\"”]").findAll(text)) {
            val quoted = words(q.groupValues[1]).joinToString(" ") { norm(it) }
            if (quoted.isNotEmpty() && " $quoted " !in sourceLower) out += "quotes something not in the input: ${q.groupValues[1].trim()}"
        }

        for (step in input.steps) {
            val keys = keyTokens(step.message)
            if (keys.isEmpty()) continue
            val mentioned = keys.any { k -> words.any { w -> same(norm(w), k) } } ||
                numbers(step.message).let { it.isNotEmpty() && it.any { n -> n in numbers(text) } }
            if (!mentioned) out += "a result is not mentioned: ${step.message.trim()}"
        }
        // A short confirmation ("Upstairs off.", "Floor Lamp on.") must keep both its names and its state, so that
        // "Upstairs off. Downstairs on." cannot become "Upstairs and downstairs are on."
        run {
            for (step in input.steps) {
                val ws = words(step.message)
                if (ws.size > 4) continue
                val required = ws.filter { it.first().isUpperCase() || norm(it) == "on" || norm(it) == "off" }.map(::norm).filter { it !in COMMON || it == "on" || it == "off" }
                val missing = required.filterNot { k -> replyNorm.any { same(it, k) } }
                if (missing.isNotEmpty()) out += "a result is not kept whole: ${step.message.trim()}"
            }
            // Two short confirmations with opposite states: each name must be in a sentence part with its own state.
            val parts = text.split(Regex("[.!?;,]|\\band\\b|\\bbut\\b")).map { p -> words(p).map(::norm) }
            for (step in input.steps) {
                val ws = words(step.message).map(::norm)
                if (ws.size > 4) continue
                val state = ws.lastOrNull()?.takeIf { it == "on" || it == "off" } ?: continue
                val name = ws.dropLast(1).firstOrNull() ?: continue
                val other = if (state == "on") "off" else "on"
                if (parts.any { p -> p.any { same(it, name) } && other in p && state !in p }) out += "a state is swapped: ${step.message.trim()}"
            }
        }
        return out.distinct()
    }

    // ---- pieces, public for tests ------------------------------------------------

    /** Words as written: letters, digits and apostrophes (a time like 7:30 gives "7" and "30"). */
    fun words(text: String): List<String> =
        Regex("[\\p{L}\\p{N}][\\p{L}\\p{N}'’]*").findAll(text).map { it.value.trimEnd('\'', '’') }.toList()

    fun sentences(text: String): List<String> =
        text.replace(Regex("(?i)\\b([ap])\\.m\\."), "$1m").split(Regex("(?<=[.!?])\\s+")).map { it.trim() }.filter { it.isNotEmpty() }

    /**
     * Every number the text states, as values: digits ("10", "7:30" → 7 and 30, "50%"), number words
     * ("ten", "twenty-five" → 25) and the words that stand for one ("noon" → 12, "midnight" → 0).
     */
    fun numbers(text: String): Set<Long> {
        val out = HashSet<Long>()
        Regex("\\d+").findAll(text).forEach { m -> m.value.trimStart('0').ifEmpty { "0" }.toLongOrNull()?.let(out::add) }
        var pending: Long? = null
        for (w in words(text.replace('-', ' ')).map { it.lowercase() }) {
            val units = UNITS[w]
            val tens = TENS[w]
            when {
                tens != null -> { pending?.let(out::add); pending = tens }
                units != null && pending != null && pending % 10 == 0L && pending >= 20 && units in 1..9 -> { out += pending + units; pending = null }
                units != null -> { pending?.let(out::add); pending = null; out += units }
                w == "hundred" && pending != null -> { out += pending * 100; pending = null }
                else -> { pending?.let(out::add); pending = null }
            }
            when (w) {
                "noon", "midday" -> out += 12
                "midnight" -> out += 0
            }
        }
        pending?.let(out::add)
        return out
    }

    private fun sourceText(input: ReplyInput): String = buildString {
        append(input.request).append(" . ")
        for (s in input.steps) {
            append(s.call.name.replace('_', ' ')).append(" . ")
            for ((_, v) in s.call.args) if (v is JsonPrimitive) append(v.content).append(" . ")
            append(s.message).append(" . ")
        }
    }

    /** Lower case, without a possessive. */
    private fun norm(w: String): String = w.lowercase().replace('’', '\'').removeSuffix("'s")

    private fun same(a: String, b: String): Boolean = a == b || (a.length >= 4 && b.length >= 4 && (a.startsWith(b.take(4)) && b.startsWith(a.take(4))))

    /** A result's own words: what a reply has to keep at least one of to have mentioned it. */
    private fun keyTokens(message: String): Set<String> =
        words(message).map(::norm).filter { it !in STOP && it.toLongOrNull() == null && it.length > 1 }.toSet()

    private val UNITS = mapOf(
        "zero" to 0L, "one" to 1L, "two" to 2L, "three" to 3L, "four" to 4L, "five" to 5L, "six" to 6L, "seven" to 7L, "eight" to 8L,
        "nine" to 9L, "ten" to 10L, "eleven" to 11L, "twelve" to 12L, "thirteen" to 13L, "fourteen" to 14L, "fifteen" to 15L,
        "sixteen" to 16L, "seventeen" to 17L, "eighteen" to 18L, "nineteen" to 19L, "once" to 1L, "twice" to 2L, "single" to 1L,
        "both" to 2L, "dozen" to 12L,
    )
    private val TENS = mapOf("twenty" to 20L, "thirty" to 30L, "forty" to 40L, "fifty" to 50L, "sixty" to 60L, "seventy" to 70L, "eighty" to 80L, "ninety" to 90L)

    /** "Failed", "not", "no" and the like, in the reply or the results. */
    private val NEGATIVE = Regex("(?i)\\b(not|no|none|nothing|never|sorry|unable|failed|fail|cannot|couldn't|can't|isn't|aren't|wasn't|didn't|don't|doesn't|won't|haven't|hasn't|unfortunately|problem|error)\\b|n't\\b")

    /**
     * Words that state a fact of their own: a kind of device or list, a day or a time of day. A reply may use
     * one only if the input has it, or (the values) one of the words it stands for.
     */
    private val KIND_WORDS: Map<String, List<String>> = buildMap {
        fun put(vararg ws: String, means: List<String> = ws.toList()) = ws.forEach { put(it, means) }
        put("light", "lights", "lamp", "lamps", means = listOf("light", "lamp"))
        put("tv", "television", means = listOf("tv", "television"))
        put("timer", "timers", means = listOf("timer"))
        put("alarm", "alarms", means = listOf("alarm"))
        put("reminder", "reminders", "remind", means = listOf("remind"))
        put("scene", "scenes", means = listOf("scene"))
        put("routine", "routines", means = listOf("routine"))
        put("shopping", means = listOf("shopping"))
        put("todo", means = listOf("todo", "to"))
        put("weather", "forecast", means = listOf("weather", "forecast"))
        put("rain", "raining", "rainy", means = listOf("rain", "drizzle", "shower"))
        put("snow", "snowing", means = listOf("snow"))
        put("sunny", "sun", means = listOf("sun", "clear"))
        put("cloudy", "clouds", means = listOf("cloud", "overcast"))
        put("degrees", means = listOf("degree"))
        put("volume", means = listOf("volume"))
        put("news", "headlines", means = listOf("news", "headline"))
        put("today", means = listOf("today"))
        put("tomorrow", means = listOf("tomorrow"))
        put("tonight", means = listOf("tonight"))
        put("yesterday", means = listOf("yesterday"))
        put("morning", means = listOf("morning"))
        put("afternoon", means = listOf("afternoon"))
        put("evening", means = listOf("evening"))
        put("weekend", "weekends", means = listOf("weekend"))
        put("weekday", "weekdays", means = listOf("weekday"))
        put("daily", "everyday", means = listOf("daily", "every"))
        put("am", means = listOf("am"))
        put("pm", means = listOf("pm"))
        put("half", means = listOf("half"))
        put("quarter", means = listOf("quarter"))
        put("percent", "per", means = listOf("percent", "%"))
        put("hour", "hours", means = listOf("hour"))
        put("minute", "minutes", means = listOf("minute"))
        put("second", "seconds", means = listOf("second"))
        put("warm", "cool", "daylight", "neutral", means = listOf("warm", "cool", "daylight", "neutral", "white"))
        listOf("red", "orange", "yellow", "green", "blue", "purple", "pink", "white", "violet", "cyan", "magenta").forEach { put(it, listOf(it)) }
        listOf("monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday").forEach { put(it, listOf(it)) }
    }

    private val WH = setOf("which", "what", "when", "where", "who", "how")

    /** Words after which "on" is a preposition, not a state. */
    private val ON_FOLLOWERS = setOf(
        "the", "your", "a", "an", "my", "it", "its", "this", "that", "top", "time", "monday", "tuesday", "wednesday", "thursday",
        "friday", "saturday", "sunday", "weekdays", "weekends", "tv", "netflix", "youtube",
    )

    /** Common words that may start a sentence with a capital letter without being a name. */
    private val COMMON = setOf(
        "the", "a", "an", "it", "it's", "its", "you", "you're", "you've", "your", "yours", "we", "we've", "they", "there", "there's",
        "that", "that's", "this", "these", "those", "here", "here's", "now", "and", "but", "also", "so", "ok", "okay", "sure", "done",
        "all", "both", "sorry", "unfortunately", "alright", "right", "great", "got", "just", "no", "yes", "nothing", "everything",
        // Short replies to an acknowledgement ("Glad to help.", "Any time.", "Happy to help!").
        "glad", "happy", "any", "anytime", "welcome", "pleasure", "thanks", "thank", "cheers", "of",
        "turned", "turning", "switched", "set", "setting", "opening", "opened", "started", "starting", "cancelled", "added", "removed",
        "on", "off", "at", "in", "for", "to", "with", "is", "are", "was", "were", "has", "have", "had", "will", "can", "couldn't",
        "can't", "isn't", "aren't", "don't", "didn't", "my", "our", "let", "let's", "please", "what", "which", "when", "how", "would",
        "should", "shall", "do", "does", "one", "today", "tomorrow", "tonight", "currently", "right", "as", "if", "then", "after",
        "before", "unable", "looks", "seems", "none", "every", "each", "nobody", "noted", "dimmed", "brightened", "stopped",
        "snoozed", "cleared", "playing", "paused", "muted", "volume", "timer", "alarm", "reminder", "lights", "light",
    )

    /** Words too common to show that a reply mentioned a result. */
    private val STOP = setOf(
        "the", "a", "an", "is", "are", "was", "be", "to", "of", "in", "on", "at", "for", "and", "or", "it", "its", "it's", "your",
        "you", "i", "i've", "i'll", "i'm", "that", "this", "there", "there's", "with", "set", "ok", "okay", "already", "now", "so",
        "can", "can't", "couldn't", "don't", "have", "has", "no", "not", "any", "what", "which", "should", "me", "my", "up", "down",
        "all", "one", "off", "here", "are", "will", "from", "by", "as", "do", "does", "how", "when", "about", "into", "than",
    )
}
