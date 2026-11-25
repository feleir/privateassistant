package dev.privateassistant.assistant

import dev.privateassistant.core.ToolCall
import dev.privateassistant.core.ToolSpec
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * A compact command format for a language model: one line per command, `tool key=value …`, derived
 * mechanically from the tools' own schemas ([ToolSpec]), instead of native tool declarations.
 * Measured on the tablet it cut Gemma 4 E2B from 4.3 s to 1.6 s per command, its cold start from
 * 30-45 s to about 7 s and its memory by about 1 GB (docs/MODEL-PLAN.md), because the instructions
 * shrink from ~2,300 tokens to a few hundred and the answer to a handful of tokens.
 *
 * Code only parses and checks the model's line against the schema (docs/MODEL-PLAN.md, "The rule"):
 * anything outside it is [Parsed.Invalid], never mapped to something close.
 */
object CompactCalls {
    sealed interface Parsed {
        data class Calls(val calls: List<ToolCall>) : Parsed
        /** The request needs no action (negation, reported speech, "I'll do it myself"). */
        data object Nothing : Parsed
        /** The model wants to ask the user; [question] is its wording or the candidates. */
        data class Ask(val question: String) : Parsed
        /** A question or conversation: answer in words, not with a command. */
        data object Chat : Parsed
        data class Invalid(val why: String) : Parsed
    }

    /** Instructions for the model: the format, then each tool's line, then the home's names. */
    fun instructions(specs: List<ToolSpec>, homeNames: String): String = buildString {
        append("You turn one spoken request to a home assistant into commands. Answer with command lines only, one per line, nothing else.\n")
        append("Format: tool key=value key=\"two words\". Give only the commands the request needs, and only the arguments the user said or the tool requires; leave out the rest.\n")
        append("Use only these tools, arguments and values:\n")
        for (spec in specs) append(line(spec)).append('\n')
        append("If nothing should be done (the user says not to, is talking to someone else, or describes without asking), answer: none\n")
        // Ported from the native prompt's measured sentence (Assistant.systemPrompt).
        append(EXIST_RULE).append('\n')
        append("If it is a question or conversation that no tool answers, answer: chat\n")
        append("The last exchanges may come before the request; \"it\" or \"them\" means what was controlled last.\n")
        append(EXAMPLES)
        append(homeNames.trim()).append('\n')
    }

    /**
     * One tool as `name key=a|b key=<number> key=<text>`, then its description and a note per
     * argument, in plain words. The descriptions carry what the tools mean (routine names, the default
     * list, "there is no dim action"); measured, cutting them to one sentence cost 17 points.
     */
    fun line(spec: ToolSpec): String = buildString {
        append(spec.name)
        val props = properties(spec)
        for ((key, prop) in props) {
            append(' ').append(key).append('=')
            val enum = (prop["enum"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            when {
                enum != null -> append(enum.joinToString("|"))
                prop.type() == "integer" -> append("<number>")
                else -> append("<text>")
            }
        }
        append("\n  ").append(spec.description.trim())
        val required = required(spec)
        for ((key, prop) in props) {
            val note = prop["description"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (note.isNotEmpty()) append("\n  ").append(key).append(if (key in required) " (required): " else ": ").append(note)
        }
    }

    fun parse(text: String, specs: List<ToolSpec>): Parsed {
        val lines = text.split('\n', ';').map { it.trim().trim('`').trim() }.filter { it.isNotEmpty() }
        if (lines.isEmpty()) return Parsed.Invalid("empty answer")
        val first = lines.first()
        when {
            first.equals("none", ignoreCase = true) -> return Parsed.Nothing
            first.equals("chat", ignoreCase = true) -> return Parsed.Chat
            first.startsWith("ask(", ignoreCase = true) -> return Parsed.Ask(first.substringAfter('(').substringBeforeLast(')').trim())
        }
        val byName = specs.associateBy { it.name }
        val calls = ArrayList<ToolCall>()
        for (line in lines) {
            val name = line.substringBefore(' ')
            val spec = byName[name] ?: return Parsed.Invalid("unknown tool: $name")
            calls += call(spec, line.substringAfter(' ', "")) ?: return Parsed.Invalid("arguments outside the schema: $line")
        }
        return Parsed.Calls(calls)
    }

    /**
     * The native prompt's rule for names that do not exist and for "it" with nothing before, in the
     * compact format's terms: no command, and the model says so or asks which one.
     */
    const val EXIST_RULE: String =
        "Only the lights, rooms, groups and scenes listed below exist: if a request names anything else, or says \"it\" or \"them\" " +
            "when nothing was controlled before, or it is unclear which one is meant, give no command; answer: ask(say so or ask which one)"

    /**
     * The format by example, with names that are not this home's and phrasings that are not in the
     * evaluation sets: they teach the shape of a line, never which device a request means.
     */
    private val EXAMPLES = """
        Examples (other homes, for the format only):
        dim the study -> control_lights target=Study brightness_change=-25
        porch at half -> control_lights target=Porch brightness=50
        brighter in the den -> control_lights target=Den brightness_change=25
        put soap on the list -> lists action=add list=shopping items=soap
        wake me at 6 -> alarm action=set time=6
        is the porch light on -> home_status target=Porch
        don't touch the porch light -> none
        light up the sauna (that home has none) -> ask(There is no sauna. Which light do you mean?)
        who wrote Hamlet -> chat

    """.trimIndent()

    private val KEY = Regex("""(?<![\S])([a-z_]+)=""")

    /** Parses `key=value …`; leading words before the first key fill the tool's first required text argument. */
    private fun call(spec: ToolSpec, rest: String): ToolCall? {
        val props = properties(spec)
        val values = LinkedHashMap<String, String>()
        val keys = KEY.findAll(rest).toList()
        val lead = (if (keys.isEmpty()) rest else rest.substring(0, keys.first().range.first)).trim()
        if (lead.isNotEmpty()) {
            val positional = required(spec).firstOrNull { props[it]?.type() == "string" } ?: return null
            values[positional] = unquote(lead)
        }
        for ((i, m) in keys.withIndex()) {
            val end = keys.getOrNull(i + 1)?.range?.first ?: rest.length
            values[m.groupValues[1]] = unquote(rest.substring(m.range.last + 1, end).trim())
        }
        val args = LinkedHashMap<String, JsonElement>()
        for ((key, raw) in values) {
            val prop = props[key] ?: return null
            val enum = (prop["enum"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            args[key] = when {
                enum != null -> JsonPrimitive(enum.firstOrNull { it.equals(raw, ignoreCase = true) } ?: return null)
                // Value normalisation only ("40 percent" is 40), as the command model's values are.
                prop.type() == "integer" -> JsonPrimitive(raw.toLongOrNull()?.toInt() ?: SlotValues.percent(raw) ?: return null)
                else -> JsonPrimitive(raw)
            }
        }
        if (required(spec).any { it !in args }) return null
        return ToolCall(spec.name, JsonObject(args))
    }

    private fun unquote(s: String) = s.trim().removeSurrounding("\"").removeSurrounding("'").trim()

    private fun properties(spec: ToolSpec): Map<String, JsonObject> =
        (spec.parameters["properties"] as? JsonObject)?.mapValues { it.value.jsonObject }.orEmpty()

    private fun required(spec: ToolSpec): List<String> =
        (spec.parameters["required"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()

    private fun JsonObject.type(): String? = this["type"]?.jsonPrimitive?.contentOrNull
}
