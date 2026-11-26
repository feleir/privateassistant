package dev.privateassistant.llmeval

import dev.privateassistant.core.ToolCall
import dev.privateassistant.core.ToolSpec
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/**
 * Alternative instructions and tool descriptions, compared against the app's own text ([PromptVariant.APP])
 * on the same model and cases. Tool and argument names never change, so the app's tools still accept the calls.
 *
 * Tuned on the built-in cases and the generated dev set only; the blind set is scored, never read for tuning.
 */
object Variants {
    /** Replaces the fixed first line of the app's instructions, keeping the lists of lights, rooms and scenes. */
    private fun header(text: String): (String) -> String = { prompt ->
        val lists = prompt.substringAfter('\n', "")
        text.trim() + "\n" + lists
    }

    /** Replaces descriptions: "tool" for a tool's own, "tool.arg" for an argument's. Unknown keys fail loudly. */
    private fun describe(changes: Map<String, String>): (List<ToolSpec>) -> List<ToolSpec> = { specs ->
        val known = specs.flatMap { s -> listOf(s.name) + (s.parameters["properties"]?.jsonObject?.keys.orEmpty().map { "${s.name}.$it" }) }.toSet()
        require(changes.keys.all { it in known }) { "Unknown tools or arguments: ${changes.keys - known}" }
        specs.map { spec ->
            val props = spec.parameters["properties"]?.jsonObject ?: JsonObject(emptyMap())
            val newProps = JsonObject(props.mapValues { (arg, schema) ->
                changes["${spec.name}.$arg"]?.let { JsonObject(schema.jsonObject + ("description" to JsonPrimitive(it))) } ?: schema
            })
            spec.copy(
                description = changes[spec.name] ?: spec.description,
                parameters = JsonObject(spec.parameters + ("properties" to newProps)),
            )
        }
    }

    /** First revision: from the failure patterns of Gemma 4 E2B on the built-in cases (see docs/LLM-EVAL.md). */
    val V1_PROMPT = """
        You are a home assistant running privately on a tablet. You are heard through a speaker: answer in one or two short plain sentences, no lists, no markdown. To change something in the home, call a tool; never claim to have done something without calling one, and if a tool fails, say so briefly. Act on what the user asks or describes ("it's too dark in here" means turn the lights on or up) without checking the state first. Call only the tools the request needs. Only lights, rooms, groups and scenes listed below exist: if a request names anything else, or says "it" or "them" when nothing was controlled before, call no tool and say so or ask which one. For general questions, chat or anything no tool covers, answer from your own knowledge without a tool, and say when you are unsure. A request starts with the current time and may include the last exchanges; "it" or "them" means what was controlled last.
    """.trimIndent()

    val V1_TOOLS = mapOf(
        "control_lights" to "Control lights: switch them on or off, set or change brightness, set a white tone or colour.",
        "control_lights.target" to "A light, group or room from the lists in the instructions, or \"all\" for every light.",
        "control_lights.action" to "\"on\" or \"off\" to switch; always give it when switching. \"toggle\" only if the user says toggle. Omit when only changing brightness or colour.",
        "control_lights.brightness" to "A brightness level in percent, 0-100: half is 50, full is 100.",
        "control_lights.brightness_change" to "Make dimmer or brighter by this many percent: negative to dim (e.g. -25), positive to brighten (e.g. 25).",
        "control_tv" to "Control the TV: power, playback, volume and remote-control navigation.",
        "control_tv.action" to "on/off for power; play, pause, stop, next, previous, rewind, fast_forward for playback; volume_up, volume_down, set_volume, mute or unmute for sound; back, home, up, down, left, right, select, menu for navigation.",
        "timer.seconds" to "Duration in seconds, for start, e.g. 90 for a minute and a half, 600 for ten minutes, 7200 for two hours.",
        "get_time" to "Get the current time or date. Only when the user asks for the time or date.",
        "get_time.what" to "\"date\" for the day or date, \"time\" for the time.",
        "home_status" to "Report whether lights or the TV are on. Only when the user asks about the state, never before acting.",
    )

    /** Second revision: the light arguments, after V1 still invented actions such as "dim" and confused "brighter" with full. */
    val V2_PROMPT = V1_PROMPT.replace(
        "Act on what the user asks or describes (\"it's too dark in here\" means turn the lights on or up) without checking the state first.",
        "Act on what the user asks or describes without checking the state first: too dark means on or brighter, too bright means dimmer (not off), leaving a room means off.",
    )

    val V2_TOOLS = V1_TOOLS + mapOf(
        "control_lights.action" to "Only \"on\" or \"off\" (or \"toggle\" if the user says toggle); give it whenever the lights are switched. Leave it out to dim, brighten or set a level or colour: there is no \"dim\" or \"set\" action.",
        "control_lights.brightness" to "Set a level in percent, 0-100, when the user names one: \"40 percent\", \"half\" (50), \"full\" (100).",
        "control_lights.brightness_change" to "Dim or brighten from the current level, in percent: \"dim\", \"dimmer\", \"darker\" or \"lower\" is about -25, \"brighter\" or \"brighten\" about 25, \"a little\" about 10.",
    )

    /**
     * Third revision: V2 still answered "I do not have a tool to tell jokes" and refused general
     * knowledge, and switched lights on for "and the garage?". Says first that chat and knowledge need
     * no tool, and that a request naming something not in the lists changes nothing.
     */
    val V3_PROMPT = """
        You are a home assistant running privately on a tablet. You are heard through a speaker: answer in one or two short plain sentences, no lists, no markdown. You answer general questions, tell jokes and chat from your own knowledge, with no tool, and say when you are unsure. To change something in the home, call a tool; never claim to have done something without calling one, and if a tool fails, say so briefly. Act on what the user asks or describes without checking the state first: too dark means on or brighter, too bright means dimmer (not off), leaving a room means off. Only the lights, rooms, groups and scenes listed below exist. If a request names anything else, call no tool and say it isn't set up; if it says "it", "that" or "them" when nothing was controlled before, call no tool and ask what is meant. A request starts with the current time and may include the last exchanges; "it" or "them" means what was controlled last.
    """.trimIndent()

    /**
     * What a forgiving light tool would accept: an invented action such as "dim" or "brighten" read as a
     * brightness change, and any other unknown action dropped. Measures the effect of making the tool lenient.
     */
    fun lenient(call: ToolCall): ToolCall {
        if (call.name != "control_lights") return call
        val action = (call.args["action"] as? JsonPrimitive)?.content?.lowercase() ?: return call
        val rest = call.args - "action"
        val hasLevel = "brightness" in rest || "brightness_change" in rest
        return when (action) {
            "on", "off", "toggle" -> call
            "dim", "dimmer", "darker", "lower", "down" ->
                call.copy(args = JsonObject(if (hasLevel) rest else rest + ("brightness_change" to JsonPrimitive(-25))))
            "brighten", "brighter", "up", "raise" ->
                call.copy(args = JsonObject(if (hasLevel) rest else rest + ("brightness_change" to JsonPrimitive(25))))
            else -> call.copy(args = JsonObject(rest))
        }
    }

    /** V2 with V3's sentence that chat and general knowledge need no tool. */
    val V4_PROMPT = V2_PROMPT.replace(
        "no lists, no markdown. ",
        "no lists, no markdown. You answer general questions, tell jokes and chat from your own knowledge, with no tool. ",
    )

    private val FILLER = setOf("the", "a", "an", "light", "lights", "lamp", "lamps", "in", "of", "and", "my", "on", "off", "room", "scene", "mode")
    private val ALL = setOf("all", "every", "everything", "everywhere", "whole", "house", "home")

    private fun words(s: String) = s.lowercase().split(Regex("[^a-z0-9']+")).filter { it.length >= 3 && it !in FILLER }

    /**
     * A stricter assistant: a light or scene call is carried out only if its target was said, in this
     * request or the earlier one it follows up. "all" needs a word like all, every or house; a name
     * needs one of its words (or a word sharing its first four letters, so "hall" grounds "Hallway").
     * Catches "set it to 20 percent" with nothing before it becoming every light, and a missing room
     * becoming a different one.
     */
    fun grounded(call: ToolCall, said: String): ToolCall? {
        val key = when (call.name) {
            "control_lights" -> "target"
            "activate_scene" -> "scene"
            else -> return call
        }
        val target = (call.args[key] as? JsonPrimitive)?.content?.lowercase()?.trim() ?: return call
        val spoken = said.lowercase().split(Regex("[^a-z0-9']+"))
        val heard = words(said).toSet()
        if (target in setOf("", "here", "this", "this room")) return call
        if (target.split(' ').any { it in ALL }) return call.takeIf { spoken.any { it in ALL } }
        val wanted = words(target)
        if (wanted.isEmpty()) return call
        fun close(a: String, b: String) = a == b || (a.length >= 4 && b.length >= 4 && a.take(4) == b.take(4))
        return call.takeIf { wanted.any { w -> heard.any { close(w, it) } } }
    }

    /** The app's text before this evaluation (commit c934546), to reproduce the "before" numbers. */
    val ORIGINAL_PROMPT = "You are a home assistant running privately on a tablet. " +
        "You are heard through a speaker: answer in one or two short plain sentences, no lists, no markdown. " +
        "Use the tools to control the home; never claim to have done something without calling a tool. " +
        "If a tool fails, say so briefly. For general questions answer from your own knowledge and say when you are unsure. " +
        "A request may start with the current time and the last exchanges; \"it\" or \"them\" means what was controlled last."

    val ORIGINAL_TOOLS = mapOf(
        "control_lights" to "Control lights. Use for turning lights on or off, dimming, and changing colour or white tone.",
        "control_lights.target" to "Name of a light, group or room, or \"all\" for every light.",
        "control_lights.action" to "What to do. Omit when only setting brightness or colour.",
        "control_lights.brightness" to "Absolute brightness in percent, 0-100.",
        "control_lights.brightness_change" to "Relative brightness change in percent, e.g. -20 to dim or 20 to brighten.",
        "control_tv" to "Control the TV: power, playback, volume and navigation.",
        "control_tv.action" to "The action to perform.",
        "timer.seconds" to "Duration in seconds, for start.",
        "get_time" to "Get the current time or date.",
        "get_time.what" to "What to report.",
        "home_status" to "Report the current state of lights and the TV.",
    )

    val all: List<PromptVariant> = listOf(
        PromptVariant.APP,
        PromptVariant("original", "The app's instructions and tool descriptions before this evaluation (the \"app\" runs of the first round).", header(ORIGINAL_PROMPT), describe(ORIGINAL_TOOLS)),
        PromptVariant("v1", "Revised instructions and tool descriptions (V1_PROMPT, V1_TOOLS).", header(V1_PROMPT), describe(V1_TOOLS)),
        PromptVariant("v1-prompt", "V1 instructions only, the app's tool descriptions.", header(V1_PROMPT)),
        PromptVariant("v1-tools", "V1 tool descriptions only, the app's instructions.", tools = describe(V1_TOOLS)),
        PromptVariant("v2", "V1 plus clearer light arguments (V2_PROMPT, V2_TOOLS).", header(V2_PROMPT), describe(V2_TOOLS)),
        PromptVariant("v3", "V3 instructions with the V2 tool descriptions.", header(V3_PROMPT), describe(V2_TOOLS)),
        PromptVariant("v2-lenient", "V2, with a light tool that forgives invented actions.", header(V2_PROMPT), describe(V2_TOOLS), rewrite = { c, _ -> lenient(c) }),
        PromptVariant("v4", "V2 plus the V3 sentence on chat and knowledge (V4_PROMPT, V2_TOOLS).", header(V4_PROMPT), describe(V2_TOOLS)),
        PromptVariant("v4-lenient", "V4 with the forgiving light tool.", header(V4_PROMPT), describe(V2_TOOLS), rewrite = { c, _ -> lenient(c) }),
        PromptVariant(
            "v4-guarded", "V4 with the forgiving light tool, and lights or scenes the user did not name are not acted on.",
            header(V4_PROMPT), describe(V2_TOOLS), rewrite = { c, said -> grounded(lenient(c), said) },
        ),
    )

    fun byName(name: String): PromptVariant = all.firstOrNull { it.name == name }
        ?: error("No prompt variant \"$name\"; known: ${all.joinToString { it.name }}")
}
