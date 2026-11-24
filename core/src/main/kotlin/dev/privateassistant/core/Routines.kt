package dev.privateassistant.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/**
 * A named list of actions the household runs by voice, on a schedule or from a wall switch.
 *
 * Steps are ordinary tool calls (the same ones voice and touch use), so a routine reuses all
 * of the device logic, plus [RoutineStep.Fade] for a gradual brightness change.
 *
 * [enabled] controls the automatic triggers and the spoken [phrases]. Asking for a routine by
 * name ("run the good morning routine") or pressing "Run now" works even when it is off.
 */
@Serializable
data class Routine(
    val id: String,
    val name: String,
    val phrases: List<String> = emptyList(),
    val steps: List<RoutineStep> = emptyList(),
    /** Empty means voice only. */
    val triggers: List<RoutineTrigger> = emptyList(),
    val enabled: Boolean = true,
    /**
     * With a time or sun trigger: start early by the longest fade, so the fade *ends* at the
     * trigger time (a wake-up light that is at full brightness at 07:00).
     */
    val fadeEndsAtTrigger: Boolean = false,
    /** Key of the built-in routine this started as, or null for one the household added. */
    val builtIn: String? = null,
) {
    /** Minutes the scheduled start is moved earlier, see [fadeEndsAtTrigger]. */
    val leadMinutes: Int
        get() = if (!fadeEndsAtTrigger) 0 else steps.filterIsInstance<RoutineStep.Fade>().maxOfOrNull { it.minutes } ?: 0
}

@Serializable
sealed interface RoutineStep {
    /** Any registered tool, e.g. `control_lights {target: "all", action: "off"}`. */
    @Serializable
    @SerialName("tool")
    data class Tool(val tool: String, val args: JsonObject = JsonObject(emptyMap())) : RoutineStep {
        fun toCall() = ToolCall(tool, args)
    }

    /**
     * Changes the brightness of [target] (a room, light or group; null for the room this
     * tablet is in, or the whole home) from [fromPercent] to [toPercent] over [minutes].
     */
    @Serializable
    @SerialName("fade")
    data class Fade(val target: String? = null, val fromPercent: Int, val toPercent: Int, val minutes: Int) : RoutineStep
}

@Serializable
enum class SunEvent { SUNRISE, SUNSET }

@Serializable
sealed interface RoutineTrigger {
    /** [days] are ISO day numbers, 1 = Monday … 7 = Sunday. */
    @Serializable
    @SerialName("time")
    data class AtTime(val hour: Int, val minute: Int, val days: Set<Int> = EVERY_DAY) : RoutineTrigger

    /** [offsetMinutes] is negative for "before", positive for "after". */
    @Serializable
    @SerialName("sun")
    data class Sun(val event: SunEvent, val offsetMinutes: Int = 0, val days: Set<Int> = EVERY_DAY) : RoutineTrigger

    /**
     * A Casambi wall-switch button. [action] is one of the switch actions ("release" for a short
     * press, "hold" for a long press, …); [unitName] is only for showing.
     */
    @Serializable
    @SerialName("switch")
    data class WallSwitch(val unitId: Int, val unitName: String, val button: Int, val action: String = SHORT_PRESS) : RoutineTrigger {
        fun matches(unitId: Int, button: Int, action: String) = unitId == this.unitId && button == this.button && action == this.action
    }

    companion object {
        val EVERY_DAY: Set<Int> = (1..7).toSet()
        val WEEKDAYS: Set<Int> = (1..5).toSet()
        val WEEKENDS: Set<Int> = setOf(6, 7)

        /** The button came up after a short press. Matches the wall-switch action names of the Casambi driver. */
        const val SHORT_PRESS = "release"
        const val LONG_PRESS = "hold"
    }
}

/** The steps the routine editor offers, as tool calls. Kept here so the editor and the built-ins agree. */
object RoutineSteps {
    fun allLightsOff() = RoutineStep.Tool(LightsTool.NAME, jsonArgs("target" to "all", "action" to "off"))

    /** [target] null means the room this tablet is in, or the whole home. */
    fun lights(target: String?, on: Boolean, brightness: Int? = null, white: String? = null) = RoutineStep.Tool(
        LightsTool.NAME,
        jsonArgs("target" to target, "action" to if (on) "on" else "off", "brightness" to brightness?.takeIf { on }, "white" to white?.takeIf { on }),
    )

    fun scene(name: String) = RoutineStep.Tool(SceneTool.NAME, jsonArgs("scene" to name))
    fun tvOff() = RoutineStep.Tool(TvTool.NAME, jsonArgs("action" to "off"))
}

object BuiltInRoutines {
    const val GOODNIGHT = "goodnight"
    const val GOOD_MORNING = "good-morning"
    const val SUNSET = "sunset-lights"
    const val WAKE_UP = "wake-up-light"

    /**
     * The routines created on first start. Only Goodnight is on; the others are examples to switch on.
     * [kitchen] and [bedroom] are this home's rooms with those roles, if known.
     */
    fun defaults(kitchen: String = "Kitchen", bedroom: String = "Bedroom"): List<Routine> = listOf(
        Routine(
            GOODNIGHT, "Goodnight", phrases = listOf("goodnight", "good night"),
            steps = listOf(RoutineSteps.allLightsOff(), RoutineSteps.tvOff()), builtIn = GOODNIGHT,
        ),
        Routine(
            GOOD_MORNING, "Good morning", phrases = listOf("good morning"),
            steps = listOf(RoutineSteps.lights(kitchen, on = true, brightness = 60, white = "neutral")),
            enabled = false, builtIn = GOOD_MORNING,
        ),
        Routine(
            SUNSET, "Lights at sunset",
            steps = listOf(RoutineSteps.lights(null, on = true)),
            triggers = listOf(RoutineTrigger.Sun(SunEvent.SUNSET)),
            enabled = false, builtIn = SUNSET,
        ),
        Routine(
            WAKE_UP, "Wake-up light",
            steps = listOf(RoutineStep.Fade(bedroom, fromPercent = 1, toPercent = 80, minutes = 15)),
            triggers = listOf(RoutineTrigger.AtTime(7, 0, RoutineTrigger.WEEKDAYS)),
            fadeEndsAtTrigger = true, enabled = false, builtIn = WAKE_UP,
        ),
    )

    /** Picks this home's kitchen and bedroom by name, falling back to the plain words. */
    fun forRooms(rooms: List<String>): List<Routine> {
        fun pick(word: String) = rooms.firstOrNull { EntityResolver.normalize(it) == word } ?: rooms.firstOrNull { word in EntityResolver.normalize(it).split(' ') }
        return defaults(kitchen = pick("kitchen") ?: "Kitchen", bedroom = pick("bedroom") ?: "Bedroom")
    }
}

/**
 * The routines the assistant knows, for the rule-based parser. The app publishes the saved
 * routines here; until then (and in the evaluation run on a desktop) it holds the built-ins.
 */
object RoutineDirectory {
    private val _routines = MutableStateFlow(BuiltInRoutines.defaults())
    val routines: StateFlow<List<Routine>> = _routines.asStateFlow()
    val current: List<Routine> get() = _routines.value

    fun publish(routines: List<Routine>) {
        _routines.value = routines
    }

    /** Finds a routine by its name or one of its phrases, forgiving small recognition errors. */
    fun find(spoken: String, routines: List<Routine> = current): Routine? {
        val phrase = key(spoken.trim().lowercase().removePrefix("the ").removeSuffix(" routine"))
        if (phrase.isEmpty()) return null
        fun names(r: Routine) = (listOf(r.name) + r.phrases).map(::key)
        val said = words(spoken)
        return routines.firstOrNull { r -> phrase in names(r) }
            ?: routines.firstOrNull { r -> names(r).any { it.length >= 5 && EntityResolver.similar(it, phrase) } }
            // "the morning routine" for "Good morning", "the wake up routine" for "Wake-up light",
            // "sunset lights" for "Lights at sunset": the name said without some of its words.
            ?: routines.filter { r -> phrase.length >= 5 && said.isNotEmpty() && (listOf(r.name) + r.phrases).any { words(it).containsAll(said) } }.singleOrNull()
    }

    /**
     * Lookup in the household's own data, not command parsing: when [utterance], lowercased and
     * without punctuation, is exactly one of an enabled routine's phrases, the call that runs it.
     */
    fun callForPhrase(utterance: String, routines: List<Routine> = current): ToolCall? {
        val said = phraseForm(utterance)
        if (said.isEmpty()) return null
        val routine = routines.firstOrNull { r -> r.enabled && r.phrases.any { phraseForm(it) == said } } ?: return null
        return ToolCall(RunRoutineTool.NAME, jsonArgs("name" to routine.name))
    }

    /** Lowercase, punctuation removed (apostrophes dropped, so "we're" is "were"), single spaces. */
    fun phraseForm(text: String): String =
        text.lowercase().replace("'", "").replace("’", "").replace(Regex("[^a-z0-9 ]"), " ").replace(Regex("\\s+"), " ").trim()

    private fun words(text: String): Set<String> =
        text.lowercase().split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() && it !in setOf("the", "my", "our", "routine") }.toSet()

    /** "Good night", "goodnight" and "good-night!" compare equal. */
    fun key(text: String): String = text.lowercase().replace(Regex("[^a-z0-9]"), "")
}

/** Plain-language descriptions for the routine list and editor. */
object RoutineText {
    private val DAY_NAMES = mapOf(1 to "Mon", 2 to "Tue", 3 to "Wed", 4 to "Thu", 5 to "Fri", 6 to "Sat", 7 to "Sun")

    fun days(days: Set<Int>): String = when (days) {
        RoutineTrigger.EVERY_DAY -> "Every day"
        RoutineTrigger.WEEKDAYS -> "Weekdays"
        RoutineTrigger.WEEKENDS -> "Weekends"
        emptySet<Int>() -> "Never"
        else -> days.sorted().joinToString(" ") { DAY_NAMES.getValue(it) }
    }

    fun clock(hour: Int, minute: Int) = "%02d:%02d".format(hour, minute)

    fun minutesBefore(hour: Int, minute: Int, lead: Int): String {
        val total = ((hour * 60 + minute - lead) % 1440 + 1440) % 1440
        return clock(total / 60, total % 60)
    }

    fun offset(event: SunEvent, offsetMinutes: Int): String {
        val word = if (event == SunEvent.SUNRISE) "sunrise" else "sunset"
        return when {
            offsetMinutes == 0 -> "At $word"
            offsetMinutes < 0 -> "${-offsetMinutes} min before $word"
            else -> "$offsetMinutes min after $word"
        }
    }

    fun trigger(t: RoutineTrigger, routine: Routine? = null): String = when (t) {
        is RoutineTrigger.AtTime -> {
            val lead = routine?.leadMinutes ?: 0
            val at = "${days(t.days)} at ${clock(t.hour, t.minute)}"
            if (lead > 0) "$at (starts ${minutesBefore(t.hour, t.minute, lead)})" else at
        }
        is RoutineTrigger.Sun -> {
            val base = offset(t.event, t.offsetMinutes)
            if (t.days == RoutineTrigger.EVERY_DAY) base else "${days(t.days)}, ${base.replaceFirstChar { it.lowercase() }}"
        }
        is RoutineTrigger.WallSwitch -> "${t.unitName}, button ${t.button}, ${pressName(t.action)}"
    }

    fun triggers(routine: Routine): String =
        if (routine.triggers.isEmpty()) "Voice only" else routine.triggers.joinToString(" · ") { trigger(it, routine) }

    fun pressName(action: String) = when (action) {
        RoutineTrigger.SHORT_PRESS -> "short press"
        RoutineTrigger.LONG_PRESS -> "hold"
        "press" -> "press"
        "release_after_hold" -> "let go after holding"
        else -> "any input"
    }

    fun target(target: String?) = target ?: "this room"

    fun step(step: RoutineStep): String = when (step) {
        is RoutineStep.Fade -> "Fade ${target(step.target)} from ${step.fromPercent}% to ${step.toPercent}% over ${step.minutes} min"
        is RoutineStep.Tool -> when (step.tool) {
            LightsTool.NAME -> {
                val target = step.args.str("target")
                val what = if (target == "all") "All lights" else target(target).replaceFirstChar { it.uppercase() }
                val action = step.args.str("action")
                val parts = listOfNotNull(
                    if (action == "off") "off" else "on",
                    step.args.int("brightness")?.let { "$it%" },
                    step.args.str("white"),
                )
                "$what ${parts.joinToString(", ")}"
            }
            SceneTool.NAME -> "Scene: ${step.args.str("scene") ?: "?"}"
            TvTool.NAME -> "TV ${step.args.str("action")?.replace('_', ' ') ?: ""}".trim()
            else -> step.tool.replace('_', ' ').replaceFirstChar { it.uppercase() }
        }
    }

    fun dayName(day: Int): String = DAY_NAMES.getValue(day)
}
