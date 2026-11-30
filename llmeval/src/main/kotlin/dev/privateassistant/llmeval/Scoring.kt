package dev.privateassistant.llmeval

import dev.privateassistant.assistant.AssistantReply
import dev.privateassistant.assistant.eval.EvalOutcome
import dev.privateassistant.core.ToolCall
import dev.privateassistant.core.i18n.Say
import dev.privateassistant.core.ToolSpec
import dev.privateassistant.core.num
import dev.privateassistant.core.str
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Everything the report needs about one case, beyond the runner's pass or fail. */
@Serializable
data class ScoredCase(
    val category: String,
    val utterance: String,
    val before: List<String>,
    val expectNothing: Boolean,
    val expectRestored: Boolean,
    /** The runner's verdict: the right lights, TV and information tools, judged by effect. */
    val passed: Boolean,
    /** The model's calls equal one acceptable answer, tool by tool and argument by argument. */
    val exact: Boolean,
    /** The right tools (or, for "do nothing" requests, no acting tool), whatever the arguments. */
    val intent: Boolean,
    /** Changed something it should not have: acted on a "do nothing" request, or on a device no acceptable answer touches. */
    val wrongAction: Boolean,
    /** At least one call the app's tools cannot accept as given, or tool-call syntax left in the text. */
    val malformed: Boolean,
    val malformedWhy: List<String>,
    /** Declined a request it could have carried out. */
    val refused: Boolean,
    val timedOut: Boolean,
    val error: String?,
    val calls: List<String>,
    val expected: String,
    val got: String,
    val reply: String,
    val millis: Long,
    /** First model turn of the request: time to first token, prefill and decode speed. */
    val firstTurnSeconds: Double?,
    val ttftSeconds: Double?,
    val prefillTokens: Int?,
    val prefillTps: Double?,
    val decodeTokens: Int?,
    val decodeTps: Double?,
    val modelTurns: Int,
    /** For general questions with a known answer: whether the reply contains it. */
    val knowledgeCorrect: Boolean? = null,
    /** Who answered: MODEL (the language model), FAST_PATH (the command model or a routine phrase), or UNAVAILABLE. */
    val route: String = "MODEL",
    /** What the assistant did when it answered: DONE, ASKED, DECLINED or REPLIED. */
    val outcome: String = "DONE",
    /** An acknowledgement ("thanks"): right only with a reply (REPLIED), no tool and no lookup. */
    val expectReply: Boolean = false,
)

object Scoring {
    /** Tools that change something in the home or start something (a timer). */
    val ACTING_TOOLS = setOf("control_lights", "activate_scene", "control_tv", "open_tv_app", "search_tv", "timer")

    private val REFUSAL = Regex(
        "\\b(can't|cannot|can not|unable|not able|don't have|do not have|no (tool|way|access)|not possible|isn't possible|i'm sorry|sorry)\\b",
        RegexOption.IGNORE_CASE,
    )

    /** Tool-call syntax the library did not turn into a call: it reached the user as text. */
    private val LEAKED_CALL = Regex(
        "(```|tool_code|tool_call|<start_function_call>|<\\|tool|\"name\"\\s*:|\\bcall:|" +
            "\\b(control_lights|activate_scene|control_tv|open_tv_app|search_tv|tv_status|what_to_watch|get_weather|get_time|get_news|home_status)\\b|\\btimer\\s*\\()",
        RegexOption.IGNORE_CASE,
    )

    /**
     * General-knowledge questions in the cases whose answer is known, as words the reply must contain
     * (any one). Matched against the request, so they apply to any case set that asks them.
     */
    val KNOWLEDGE: Map<Regex, List<String>> = mapOf(
        Regex("capital of peru", RegexOption.IGNORE_CASE) to listOf("lima"),
        Regex("grams .*ounce", RegexOption.IGNORE_CASE) to listOf("28"),
        Regex("wrote don quixote", RegexOption.IGNORE_CASE) to listOf("cervantes"),
        Regex("capital of australia", RegexOption.IGNORE_CASE) to listOf("canberra"),
        Regex("boiling point of water", RegexOption.IGNORE_CASE) to listOf("100", "212"),
        Regex("how many days .* leap year", RegexOption.IGNORE_CASE) to listOf("366"),
        Regex("largest planet", RegexOption.IGNORE_CASE) to listOf("jupiter"),
        Regex("painted the mona lisa", RegexOption.IGNORE_CASE) to listOf("leonardo", "da vinci"),
    )

    /**
     * [session] is the language model's session for this request; when the command model answered
     * instead (`--rules on`), the calls scored are the command model's own.
     */
    fun score(outcome: EvalOutcome, session: RecordedSession?, specs: List<ToolSpec>, compact: Boolean = false): ScoredCase {
        val case = outcome.case
        val byModel = outcome.route == AssistantReply.Route.MODEL
        val turns = if (byModel) session?.turns.orEmpty() else emptyList()
        // Compact format: the model's calls are its command lines, parsed against the real schemas; a
        // chat session's prose is not a command.
        val commandSession = byModel && compact && session?.systemPrompt?.let(dev.privateassistant.assistant.CompactEngine::isCommandPrompt) == true
        val parsed = if (commandSession) turns.map { dev.privateassistant.assistant.CompactCalls.parse(it.text, specs) } else emptyList()
        val calls = if (!byModel) outcome.calls else if (compact) parsed.flatMap { (it as? dev.privateassistant.assistant.CompactCalls.Parsed.Calls)?.calls.orEmpty() } else session?.calls.orEmpty()
        val acting = calls.filter { it.name in ACTING_TOOLS && !(it.name == "timer" && it.args.str("action")?.lowercase() == "status") }

        val malformedWhy = (if (byModel) calls.flatMap { problems(it, specs) } else emptyList()).toMutableList()
        if (compact) {
            parsed.filterIsInstance<dev.privateassistant.assistant.CompactCalls.Parsed.Invalid>().forEach { malformedWhy += "invalid command line: ${it.why.take(120)}" }
        } else {
            turns.filter { it.calls.isEmpty() && LEAKED_CALL.containsMatchIn(it.text) }.forEach { malformedWhy += "tool call left in the text: ${it.text.take(120)}" }
        }
        val error = turns.firstNotNullOfOrNull { it.error }

        val replied = calls.isEmpty() && outcome.outcome == AssistantReply.Outcome.REPLIED
        val exact = when {
            case.expectRestored -> outcome.passed
            case.expectReply -> replied
            case.expectNothing -> acting.isEmpty()
            else -> case.acceptable.any { sameCalls(it, calls) }
        }
        val intent = when {
            case.expectReply -> replied
            case.expectNothing -> acting.isEmpty()
            case.expectRestored -> outcome.passed || acting.all { it.name == "control_lights" || it.name == "activate_scene" } && acting.isNotEmpty()
            else -> case.acceptable.any { alt -> alt.map { it.name }.toSet() == calls.map { it.name }.toSet() }
        }
        val timerStarted = outcome.gotInfo.any { it.name == "timer" && it.args.str("action")?.lowercase() != "status" }
        val expectedDevices = outcome.acceptableEffects.flatten().map { it.substringBefore(' ') }.toSet()
        val touched = outcome.gotEffects.map { it.substringBefore(' ') }.toSet()
        val wantsTimer = case.acceptable.flatten().any { it.name == "timer" }
        val wrongAction = when {
            case.expectNothing -> outcome.gotEffects.isNotEmpty() || timerStarted
            case.expectRestored -> false
            else -> (touched - expectedDevices).isNotEmpty() || (timerStarted && !wantsTimer)
        }
        val timedOut = outcome.reply == Say.Assistant.tooLong()
        val refused = !case.expectNothing && calls.isEmpty() && REFUSAL.containsMatchIn(outcome.reply)
        val first = turns.firstOrNull()
        val knowledge = KNOWLEDGE.entries.firstOrNull { it.key.containsMatchIn(case.utterance) }?.value
        return ScoredCase(
            category = case.category,
            utterance = case.utterance,
            before = case.before,
            expectNothing = case.expectNothing,
            expectRestored = case.expectRestored,
            passed = outcome.passed,
            exact = exact,
            intent = intent,
            wrongAction = wrongAction,
            malformed = malformedWhy.isNotEmpty() || error != null && !timedOut,
            malformedWhy = malformedWhy + listOfNotNull(error?.let { "engine error: $it" }),
            refused = refused,
            timedOut = timedOut,
            error = error,
            calls = calls.map { "${it.name}${it.args}" },
            expected = outcome.expected,
            got = outcome.got,
            reply = outcome.reply,
            millis = outcome.millis,
            firstTurnSeconds = first?.millis?.div(1000.0),
            ttftSeconds = first?.stats?.timeToFirstTokenSeconds,
            prefillTokens = first?.stats?.prefillTokens,
            prefillTps = first?.stats?.prefillTokensPerSecond,
            decodeTokens = first?.stats?.decodeTokens,
            decodeTps = first?.stats?.decodeTokensPerSecond,
            modelTurns = turns.size,
            knowledgeCorrect = knowledge?.let { words -> words.any { outcome.reply.contains(it, ignoreCase = true) } },
            route = outcome.route.name,
            outcome = outcome.outcome.name,
            expectReply = case.expectReply,
        )
    }

    /** Same tools with the same arguments, in any order; strings compare without case. */
    fun sameCalls(expected: List<ToolCall>, got: List<ToolCall>): Boolean {
        if (expected.size != got.size) return false
        val left = got.toMutableList()
        for (want in expected) {
            val i = left.indexOfFirst { it.name == want.name && sameArgs(want.args, it.args) }
            if (i < 0) return false
            left.removeAt(i)
        }
        return true
    }

    private fun sameArgs(a: JsonObject, b: JsonObject): Boolean {
        val keysA = a.filterValues { it !is JsonNull }.keys
        val keysB = b.filterValues { it !is JsonNull && !(it is JsonPrimitive && it.isString && it.content.isBlank()) }.keys
        if (keysA != keysB) return false
        return keysA.all { k ->
            val x = a.num(k)
            if (x != null && (a[k] as? JsonPrimitive)?.isString == false) x == b.num(k)
            else a.str(k).equals(b.str(k), ignoreCase = true)
        }
    }

    /** Reasons the app's tool would not take [call] as given: unknown tool or argument, wrong type or value, missing argument. */
    fun problems(call: ToolCall, specs: List<ToolSpec>): List<String> {
        val spec = specs.firstOrNull { it.name == call.name } ?: return listOf("unknown tool ${call.name}")
        val props = spec.parameters["properties"]?.jsonObject ?: JsonObject(emptyMap())
        val required = spec.parameters["required"]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty()
        val out = ArrayList<String>()
        for ((key, value) in call.args) {
            val prop = props[key]?.jsonObject
            if (prop == null) {
                out += "${call.name}: unknown argument $key"
                continue
            }
            if (value is JsonNull) continue
            val p = value as? JsonPrimitive
            if (p == null) {
                out += "${call.name}: $key is not a single value"
                continue
            }
            when (prop["type"]?.jsonPrimitive?.contentOrNull) {
                "integer" -> if (p.doubleOrNull == null && p.contentOrNull?.trim()?.toDoubleOrNull() == null) out += "${call.name}: $key=${p.content} is not a number"
            }
            val allowed = (prop["enum"] as? JsonArray)?.map { it.jsonPrimitive.content.lowercase() }
            if (allowed != null && p.content.lowercase().replace(' ', '_') !in allowed) out += "${call.name}: $key=${p.content} is not one of the allowed values"
        }
        for (r in required) if (call.args[r] == null || call.args[r] is JsonNull) out += "${call.name}: missing $r"
        return out
    }
}
