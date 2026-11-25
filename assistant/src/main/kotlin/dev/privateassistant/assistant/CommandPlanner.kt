package dev.privateassistant.assistant

import dev.privateassistant.core.ClockWords
import dev.privateassistant.core.Device
import dev.privateassistant.core.DeviceKind
import dev.privateassistant.core.EntityResolver
import dev.privateassistant.core.HomeConfig
import dev.privateassistant.core.LightsTool
import dev.privateassistant.core.SceneTool
import dev.privateassistant.core.ToolCall
import dev.privateassistant.core.TvAppTool
import dev.privateassistant.core.str
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Turns a [Reading] into what the assistant does, using only the [IntentTable], the home's real
 * device names (through [EntityResolver]) and the previous command. It never looks at the words
 * of the sentence beyond the slot values the model extracted.
 *
 * Whenever something does not fit (low confidence, an intent without a row, a slot the row does
 * not use, a value that does not convert, a name that is not in the home, a follow-up with
 * nothing to follow) the answer is [Plan.Model]: a slow answer is better than a wrong action.
 */
class CommandPlanner(private val table: IntentTable, private val config: HomeConfig = HomeConfig(), private val hasTool: (String) -> Boolean = { true }) {
    private val resolver = EntityResolver(config)

    sealed interface Plan {
        data class Call(val call: ToolCall) : Plan

        /** Put the lights back the way they were before the last command. */
        data object Undo : Plan

        /** Hand the sentence to the language model; [why] is for logs and evaluation. */
        data class Model(val why: String) : Plan
    }

    /** [last] is the most recent light or TV command still in the conversation, or null. */
    fun plan(reading: Reading?, devices: List<Device>, last: ToolCall?): Plan {
        reading ?: return Plan.Model("no reading")
        if (reading.confidence < table.threshold) return Plan.Model("confidence ${"%.2f".format(reading.confidence)}")
        val row = table.intents[reading.intent] ?: return Plan.Model("no row for ${reading.intent}")
        when (row.special) {
            "model" -> return Plan.Model(reading.intent)
            "undo" -> return if (reading.slots.keys.any { it !in MARKERS }) Plan.Model("undo with slots") else Plan.Undo
        }
        val slots = reading.slots.filterKeys { it !in MARKERS }
        val used = row.slots.keys + if (row.target != null) setOf("target") else emptySet()
        slots.keys.firstOrNull { it !in used }?.let { return Plan.Model("unused slot $it") }
        if (row.needs != null && devices.none { it.kind.name == row.needs }) return Plan.Model("no ${row.needs}")

        val args = LinkedHashMap<String, JsonElement>(row.args)
        for ((name, rule) in row.slots) {
            val value = slots[name]
            if (value == null) {
                if (rule.required) return Plan.Model("missing $name")
                rule.default?.let { d -> rule.arg?.let { args[it] = d } }
                continue
            }
            val converted = convert(rule.kind, value, reading, devices) ?: return Plan.Model("cannot use $name \"$value\"")
            if (rule.arg != null && converted != SKIP) args[rule.arg] = converted
        }

        if (row.special == "repeat_with_target") {
            if (last?.name != LightsTool.NAME) return Plan.Model("nothing to repeat")
            return Plan.Call(ToolCall(LightsTool.NAME, JsonObject(last.args + args)))
        }

        val tool = row.tool ?: return Plan.Model("row without tool")
        if (row.target == "lights") {
            val target = slots["target"]
            if (target != null) {
                if (lightTarget(target, devices) != null) {
                    args["target"] = JsonPrimitive(target)
                } else {
                    val scene = if (row.orScene) resolver.resolveScene(target, devices) else null
                    return if (scene != null && hasTool(SceneTool.NAME)) Plan.Call(ToolCall(SceneTool.NAME, JsonObject(mapOf("scene" to JsonPrimitive(scene.name)))))
                    else Plan.Model("no light called \"$target\"")
                }
            } else {
                when {
                    last?.name == LightsTool.NAME -> args["target"] = JsonPrimitive(last.args.str("target") ?: "all")
                    last != null && row.orLast[last.name] != null -> {
                        val alt = row.orLast.getValue(last.name)
                        return if (hasTool(alt.tool)) Plan.Call(ToolCall(alt.tool, alt.args)) else Plan.Model("no tool ${alt.tool}")
                    }
                    else -> return Plan.Model("no target and nothing to follow")
                }
            }
        }
        if (!hasTool(tool)) return Plan.Model("no tool $tool")
        return Plan.Call(ToolCall(tool, JsonObject(args)))
    }

    private fun lightTarget(text: String, devices: List<Device>): String? {
        if (resolver.isTvPhrase(text)) return null
        return text.takeIf { resolver.resolveLights(it, devices) != null }
    }

    /** One converter per table "as" name. Null means the value cannot be used. */
    private fun convert(kind: String, value: String, reading: Reading, devices: List<Device>): JsonElement? = when (kind) {
        "text" -> JsonPrimitive(value)
        "ignore" -> SKIP
        "percent" -> SlotValues.percent(value)?.let(::JsonPrimitive)
        "step" -> SlotValues.step(value)?.let(::JsonPrimitive)
        "negative_step" -> SlotValues.step(value)?.let { JsonPrimitive(-it) }
        "count" -> SlotValues.count(value)?.let(::JsonPrimitive)
        "seconds" -> SlotValues.seconds(value)?.let(::JsonPrimitive)
        "white_tone" -> SlotValues.whiteTone(value)?.let(::JsonPrimitive)
        "color" -> SlotValues.color(value)?.let(::JsonPrimitive)
        "day" -> SlotValues.day(value)?.let(::JsonPrimitive)
        "clock_time" -> SlotValues.clockTime(value)?.let(::JsonPrimitive)
        // Passed on as said, because the alarm and reminder tools read time words themselves;
        // checked here so that a value they would not understand goes to the language model.
        "clock_said" -> JsonPrimitive(value).takeIf { ClockWords.parseTime(value) != null }
        "day_said" -> JsonPrimitive(value).takeIf { SlotValues.isSpokenDay(value) }
        "repeat_said" -> JsonPrimitive(value).takeIf { ClockWords.parseDays(value) != null }
        "duration_said" -> JsonPrimitive(value).takeIf { ClockWords.parseDurationSeconds(value) != null }
        "minutes" -> SlotValues.minutes(value)?.let(::JsonPrimitive)
        "list_name" -> SlotValues.listName(value)?.let(::JsonPrimitive)
        "scene" -> resolver.resolveScene(value, devices)?.let { JsonPrimitive(it.name) }
        "light_target" -> lightTarget(value, devices)?.let(::JsonPrimitive)
        "status_target" -> JsonPrimitive(value).takeIf { resolver.isTvPhrase(value) || lightTarget(value, devices) != null }
        "tv_app" -> tvApp(value, reading)?.let(::JsonPrimitive)
        else -> null
    }

    /**
     * An app the household's TV has or the catalog knows ([TvAppTool.knownApp]), or any app when the
     * sentence also named the TV ("open plex on the tv"). The tool then finds the app or says it can't.
     */
    private fun tvApp(value: String, reading: Reading): String? {
        val name = EntityResolver.normalize(value.replace("+", " plus"), emptySet())
        if (name.isEmpty()) return null
        return name.takeIf { TvAppTool.knownApp(it, config) || "device" in reading.slots }
    }

    companion object {
        /** Slots that only mark words (the TV being named) and never fill an argument. */
        private val MARKERS = setOf("device")
        private val SKIP = JsonPrimitive("\u0000skip")

        /** Device kinds a row may name in "needs". */
        val KINDS = DeviceKind.entries.map { it.name }
    }
}
