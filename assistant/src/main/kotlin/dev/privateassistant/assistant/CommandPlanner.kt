package dev.privateassistant.assistant

import dev.privateassistant.assistant.IntentTable.Special
import dev.privateassistant.assistant.IntentTable.TargetKind
import dev.privateassistant.core.ClockWords
import dev.privateassistant.core.Device
import dev.privateassistant.core.DeviceKind
import dev.privateassistant.core.EntityResolver
import dev.privateassistant.core.HomeConfig
import dev.privateassistant.core.LightsTool
import dev.privateassistant.core.SceneTool
import dev.privateassistant.core.ToolCall
import dev.privateassistant.core.TvAppTool
import dev.privateassistant.core.i18n.Replies
import dev.privateassistant.core.i18n.Say
import dev.privateassistant.core.int
import dev.privateassistant.core.str
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.math.abs

/**
 * Turns a [Reading] into what the assistant does, using only the [IntentTable], the home's real
 * device names (through [EntityResolver]) and the previous command. It never looks at the words
 * of the sentence beyond the slot values the model extracted.
 *
 * Whenever something does not fit (low confidence, an intent without a row, a slot the row does
 * not use, a value that does not convert, a follow-up after the TV or a scene) the answer is
 * [Plan.Model]: a slow answer is better than a wrong action.
 *
 * The model decides what a sentence means, including "do nothing" ([Plan.Decline]) and "too vague
 * to act on" ([Plan.Ask] from the row). The planner asks back on its own only about the home: a
 * light reference that fits several of the home's lights or none of them, or a follow-up with
 * nothing to follow. It never picks one of several candidates and never makes up an action; a
 * question keeps the model's call as [Plan.Ask.pending], which the answer ("the floor lamp")
 * completes.
 */
class CommandPlanner(private val table: IntentTable, private val config: HomeConfig = HomeConfig(), private val hasTool: (String) -> Boolean = { true }) {
    private val resolver = EntityResolver(config)

    sealed interface Plan {
        /** Make [call]; with [undoFirst], first put back what the previous command changed (a correction). */
        data class Call(val call: ToolCall, val undoFirst: Boolean = false) : Plan

        /** Put the lights back the way they were before the last command. */
        data object Undo : Plan

        /**
         * Say [question] and do nothing else (except [undoFirst], as for [Call]). [pending] is the
         * model's call still missing its target: a reply naming one completes it.
         */
        data class Ask(val question: String, val pending: ToolCall? = null, val undoFirst: Boolean = false) : Plan

        /** The sentence asks for nothing ("don't turn off the hall", "she turned it off"): say [reply], do nothing. */
        data class Decline(val reply: String) : Plan

        /** Hand the sentence to the language model; [why] shows only in test output (a failing assertion prints the plan) and is never logged. */
        data class Model(val why: String) : Plan
    }

    /**
     * [last] is the most recent light or TV command still in the conversation, or null.
     * [pending] is the call of a question just asked ([Plan.Ask.pending]), or null. [talking] is true
     * while the language model answered recently: "it" may then mean something said there, so a
     * follow-up with nothing to follow goes to it instead of a question.
     */
    fun plan(reading: Reading?, devices: List<Device>, last: ToolCall?, pending: ToolCall? = null, talking: Boolean = false): Plan {
        reading ?: return Plan.Model("no reading")
        if (reading.confidence < table.threshold) return Plan.Model("confidence ${"%.2f".format(reading.confidence)}")
        val row = table.intents[reading.intent] ?: return Plan.Model("no row for ${reading.intent}")
        val lastLights = last?.takeIf { it.name == LightsTool.NAME }
        when (row.special) {
            Special.MODEL -> return Plan.Model(reading.intent)
            Special.UNDO -> return if (reading.slots.keys.any { it !in MARKERS }) Plan.Model("undo with slots") else Plan.Undo
            Special.NOTHING -> return Plan.Decline(row.reply?.let(::spoken) ?: DECLINE)
            Special.ASK -> return Plan.Ask(row.reply?.let(::spoken) ?: VAGUE)
            // "No, the other one": the last change was wrong, and which one was meant is unknown.
            Special.CORRECT_OTHER -> return when {
                pending != null -> Plan.Ask(WHICH, pending)
                lastLights != null -> Plan.Ask(WHICH, withoutTarget(lastLights), undoFirst = true)
                else -> Plan.Model("nothing to correct")
            }
            // "Not that much": half the last brightness change, taken back.
            Special.CORRECT_LESS -> {
                val step = lastLights?.args?.int("brightness_change")?.takeIf { abs(it) >= 2 } ?: return Plan.Model("no change to reduce")
                return Plan.Call(ToolCall(LightsTool.NAME, JsonObject(lastLights.args + ("brightness_change" to JsonPrimitive(-step / 2)))))
            }
            // These need the row's slots read first: handled below, after the checks every tool row has.
            Special.REPEAT_WITH_TARGET, Special.CORRECT_TARGET, null -> Unit
        }
        // The model marked words as naming the TV inside a lights request ("set the TV lights to 30 percent" read as
        // device "tv", target "lights"): its target is then not the whole name, so it must not become every light.
        if (row.target == TargetKind.LIGHTS && reading.slots.keys.any { it in MARKERS }) return Plan.Model("the TV marked in a lights request")
        val slots = reading.slots.filterKeys { it !in MARKERS }
        val used = row.slots.keys + if (row.target != null) setOf("target") else emptySet()
        slots.keys.firstOrNull { it !in used }?.let { return Plan.Model("unused slot $it") }
        if (row.needs != null && devices.none { it.kind == row.needs }) return Plan.Model("no ${row.needs}")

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

        if (row.special == Special.REPEAT_WITH_TARGET || row.special == Special.CORRECT_TARGET) {
            // "And the bedroom?" repeats the last lights call (or completes the question just asked)
            // with a new target; "I meant the bedroom" does the same after taking the last one back.
            val target = slots["target"] ?: return Plan.Model("no target")
            val base = pending ?: lastLights ?: return when {
                last != null || talking -> Plan.Model("nothing to repeat")
                row.special == Special.REPEAT_WITH_TARGET -> Plan.Ask(Say.Planner.whatWith(target.trim()))
                else -> Plan.Model("nothing to correct")
            }
            val call = ToolCall(LightsTool.NAME, JsonObject(withoutTarget(base).args + args))
            return when (val t = lightsTarget(target, devices, orScene = false, pending = call)) {
                is Target.Use -> Plan.Call(withTarget(call, t.target), undoFirst = row.special == Special.CORRECT_TARGET && pending == null)
                is Target.Instead -> t.plan
            }
        }

        val tool = row.tool ?: return Plan.Model("row without tool")
        if (row.target == TargetKind.LIGHTS) {
            val target = slots["target"]
            val call = ToolCall(tool, JsonObject(args))
            if (target != null) {
                when (val t = lightsTarget(target, devices, row.orScene, pending = call)) {
                    is Target.Use -> args["target"] = JsonPrimitive(t.target)
                    is Target.Instead -> return t.plan
                }
            } else {
                when {
                    lastLights != null -> args["target"] = JsonPrimitive(lastLights.args.str("target") ?: "all")
                    last != null && row.orLast[last.name] != null -> {
                        val alt = row.orLast.getValue(last.name)
                        return if (hasTool(alt.tool)) Plan.Call(ToolCall(alt.tool, alt.args)) else Plan.Model("no tool ${alt.tool}")
                    }
                    // After the TV or a scene, "turn it off" may mean either: the language model has the conversation.
                    last != null -> return Plan.Model("nothing to follow after ${last.name}")
                    !talking && hasTool(tool) && devices.any { it.isLight } -> return Plan.Ask(WHICH_LIGHTS, call)
                    else -> return Plan.Model("no target and nothing to follow")
                }
            }
        }
        if (!hasTool(tool)) return Plan.Model("no tool $tool")
        return Plan.Call(ToolCall(tool, JsonObject(args)))
    }

    private sealed interface Target {
        data class Use(val target: String) : Target
        data class Instead(val plan: Plan) : Target
    }

    /**
     * The lights the model's target words name in this home. A name that fits several lights, or
     * none, becomes a question with [pending] waiting for the answer; a scene's name said like a
     * light ([orScene]) activates the scene, unless a light's own name is closer; the TV goes to the
     * language model, unless a light, group or room of the home has exactly that name (a light group
     * "TV"): the model said lights, so the lights of that name are meant.
     */
    private fun lightsTarget(target: String, devices: List<Device>, orScene: Boolean, pending: ToolCall): Target {
        if (namesTvNotLight(target, devices)) return Target.Instead(Plan.Model("the TV is not a light"))
        val ref = resolver.lookupLights(target, devices)
        // Names are compared exactly before closely: a light, group or room called this beats a scene,
        // and a scene called this ("beedrom") beats a room whose name is only close to it ("Bedroom").
        val exactScene = if (orScene && !resolver.namesLightExactly(target, devices)) resolver.sceneNamedExactly(target, devices) else null
        if (exactScene == null && ref is EntityResolver.Reference.One) return Target.Use(ref.target)
        val scene = exactScene ?: if (orScene) resolver.resolveScene(target, devices) else null
        if (scene != null) {
            return Target.Instead(
                if (hasTool(SceneTool.NAME)) Plan.Call(ToolCall(SceneTool.NAME, JsonObject(mapOf("scene" to JsonPrimitive(scene.name)))))
                else Plan.Model("no tool ${SceneTool.NAME}"),
            )
        }
        if (!hasTool(pending.name) || devices.none { it.isLight }) return Target.Instead(Plan.Model("no light called \"$target\""))
        val question = when (ref) {
            is EntityResolver.Reference.Several -> whichOf(ref.names)
            else -> Say.Planner.unknownLight(target.trim())
        }
        return Target.Instead(Plan.Ask(question, withoutTarget(pending)))
    }

    private fun withoutTarget(call: ToolCall) = ToolCall(call.name, JsonObject(call.args - "target"))

    private fun withTarget(call: ToolCall, target: String) = ToolCall(call.name, JsonObject(call.args + ("target" to JsonPrimitive(target))))

    /** [target] is the TV's name ("the tv", "telly") and no light, group or room of this home is called that. */
    private fun namesTvNotLight(target: String, devices: List<Device>) =
        resolver.isTvPhrase(target) && !resolver.namesLightExactly(target, devices)

    private fun lightTarget(text: String, devices: List<Device>): String? {
        if (namesTvNotLight(text, devices)) return null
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

        val DECLINE: String get() = Say.Planner.decline()
        val VAGUE: String get() = Say.Planner.vague()
        val WHICH: String get() = Say.Planner.which()
        val WHICH_LIGHTS: String get() = Say.Planner.whichLights()

        /**
         * A row's `reply` ([IntentTable.Row.reply]) as said: it names a reply in the catalogue (`planner.decline`). A
         * table from before the catalogue held the sentence itself, which is said as it is.
         */
        fun spoken(reply: String): String = Replies.current.formatOrNull(reply) ?: reply

        /** "Which one do you mean: Floor Lamp or Bedside Lamp?", naming at most four. */
        fun whichOf(names: List<String>): String {
            val shown = names.take(if (names.size > 4) 3 else 4)
            val list = ClockWords.joinOr(shown)
            return if (names.size > 4) Say.Planner.whichOfExample(list) else Say.Planner.whichOf(list)
        }

        /** Device kinds a row may name in "needs". */
        val KINDS = DeviceKind.entries.map { it.name }
    }
}
