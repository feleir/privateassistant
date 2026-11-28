package dev.privateassistant.assistant

import dev.privateassistant.core.RunRoutineTool
import dev.privateassistant.core.ToolCall
import dev.privateassistant.core.ToolSpec
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * The other direction of [CompactCalls.parse], and the short prompt of a model fine-tuned on the compact
 * format (docs/MODEL-PLAN.md, "Candidate models with a short prompt").
 *
 * [write] turns tool calls into the exact lines a fine-tuned model is taught to answer with: one call per
 * line, `tool key=value …`, arguments in the schema's order, values quoted when they hold a space. Its
 * contract is the round trip: `CompactCalls.parse(write(calls))` gives back `calls`. A call the parser could
 * not read back (an argument outside the schema, a value with a quote, `;` or ` key=` inside) has no line.
 */
object CompactFormat {
    const val NOTHING = "none"
    const val CHAT = "chat"

    /**
     * An acknowledgement ("thanks", "cheers", "great, thanks"): a short spoken reply, no tool and no lookup (the owner's
     * decision, 27 November 2026; data v4). The words come from the reply writer, else [ACKNOWLEDGEMENT_REPLY].
     */
    const val REPLY = "reply"

    fun ask(question: String): String = "ask(" + question.replace('\n', ' ').trim() + ")"

    /** The lines for [calls], or null when one of them cannot be written so that it parses back the same. */
    fun write(calls: List<ToolCall>, specs: List<ToolSpec>): String? {
        if (calls.isEmpty()) return null
        val lines = calls.map { line(it, specs) ?: return null }
        return lines.joinToString("\n")
    }

    /** One call as a line, or null when [CompactCalls.parse] would not read it back as the same call. */
    fun line(call: ToolCall, specs: List<ToolSpec>): String? {
        val spec = specs.firstOrNull { it.name == call.name } ?: return null
        val props = (spec.parameters["properties"] as? JsonObject)?.mapValues { it.value.jsonObject }.orEmpty()
        val args = call.args.filterValues { it !is JsonNull }
        if (args.keys.any { it !in props }) return null
        val parts = ArrayList<String>()
        parts += spec.name
        for ((key, prop) in props) {
            val value = args[key] as? JsonPrimitive ?: if (key in args) return null else continue
            val text = value.contentOrNull?.trim() ?: return null
            if (text.isEmpty()) return null
            val enum = (prop["enum"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            when {
                enum != null -> parts += "$key=" + (enum.firstOrNull { it.equals(text, ignoreCase = true) } ?: return null)
                prop["type"]?.jsonPrimitive?.contentOrNull == "integer" -> parts += "$key=" + (text.toDoubleOrNull()?.takeIf { it % 1.0 == 0.0 }?.toLong() ?: return null)
                else -> {
                    if ('"' in text || ';' in text || '\n' in text || '`' in text || KEY_INSIDE.containsMatchIn(text)) return null
                    parts += "$key=" + if (' ' in text || text.startsWith('\'')) "\"$text\"" else text
                }
            }
        }
        return parts.joinToString(" ")
    }

    // TODO(0.6b): the short prompt (SHORT_PROMPT_START, shortPrompt's first line, the name labels) moves to
    //  lang/<tag>/prompts.properties with the other prompts, after the running talker training round.

    /** How [shortPrompt] begins, so a recorded session can be told apart from a chat one. */
    const val SHORT_PROMPT_START = "Home commands:"

    /**
     * About 150 tokens for a fine-tuned model: one line naming the four kinds of answer, then the home's own
     * names, taken from the app's instructions ([Assistant.systemPrompt]) and the routines tool. No tool
     * declarations and no examples: the fine-tune teaches the tools and the format.
     */
    fun shortPrompt(systemPrompt: String, specs: List<ToolSpec>): String = buildString {
        append(SHORT_PROMPT_START).append(" answer with command lines (tool key=value), or none, ask(question) or chat.\n")
        for (line in systemPrompt.lines()) if (NAME_LINES.any { line.startsWith(it) }) append(line.trim()).append('\n')
        routines(specs).takeIf { it.isNotEmpty() }?.let { append("Routines: ").append(it.joinToString(", ")).append('\n') }
    }

    /** The household's routine names, as the routines tool lists them in its description (owner's data, not parsing a request). */
    fun routines(specs: List<ToolSpec>): List<String> {
        val description = specs.firstOrNull { it.name == RunRoutineTool.NAME }?.description ?: return emptyList()
        if ("Routines: " !in description) return emptyList()
        return description.substringAfter("Routines: ").trim().removeSuffix(".").split(", ").map { it.trim() }.filter { it.isNotEmpty() }
    }

    private val NAME_LINES = listOf("Lights:", "Light groups:", "Rooms:", "Scenes:", "There is", "TV apps:")

    /** A value holding ` word=` would be split there by the parser. */
    private val KEY_INSIDE = Regex("""(?<![\S])[a-z_]+=""")
}
