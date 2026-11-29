package dev.privateassistant.core

import dev.privateassistant.core.i18n.Say
import dev.privateassistant.core.i18n.Words
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.time.DayOfWeek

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
     * Changes the brightness of [target] (a room, light or group, "all"; null for the room this
     * tablet is in, or the whole home) from [fromPercent] to [toPercent] over [minutes].
     *
     * [fromPercent] null fades each light from its own level now, and a light that is off stays
     * off. A fade to 0 ends with the lights switched off. [except] leaves rooms, groups or lights
     * out of [target]: "all" except the bedroom.
     *
     * Files written before [except] and a null [fromPercent] existed always carry a number, so they load as before.
     */
    @Serializable
    @SerialName("fade")
    data class Fade(
        val target: String? = null,
        val fromPercent: Int? = null,
        val toPercent: Int,
        val minutes: Int,
        val except: List<String> = emptyList(),
    ) : RoutineStep

    /**
     * Android's own Do Not Disturb. [on]: alarms and timers only, until [untilHour]:[untilMinute]
     * the next time that clock time comes round (or earlier when a household alarm rings or a
     * routine turns it off). Not [on]: ends the Do Not Disturb a routine turned on; one set by
     * hand is left alone. Out-of-range times are clamped when the step runs.
     */
    @Serializable
    @SerialName("dnd")
    data class DoNotDisturb(val on: Boolean = true, val untilHour: Int = 7, val untilMinute: Int = 0) : RoutineStep {
        val hour: Int get() = untilHour.coerceIn(0, 23)
        val minute: Int get() = untilMinute.coerceIn(0, 59)
    }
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

    /** [target] null means the room this tablet is in, or the whole home; [except] leaves rooms or lights out of it. */
    fun lights(target: String?, on: Boolean, brightness: Int? = null, white: String? = null, except: List<String> = emptyList()) = RoutineStep.Tool(
        LightsTool.NAME,
        jsonArgs(
            "target" to target, "action" to if (on) "on" else "off", "brightness" to brightness?.takeIf { on }, "white" to white?.takeIf { on },
            "except" to except.takeIf { it.isNotEmpty() }?.let { list -> JsonArray(list.map(::JsonPrimitive)) },
        ),
    )

    fun scene(name: String) = RoutineStep.Tool(SceneTool.NAME, jsonArgs("scene" to name))
    fun tvOff() = RoutineStep.Tool(TvTool.NAME, jsonArgs("action" to "off"))
    fun doNotDisturb(untilHour: Int = 7, untilMinute: Int = 0) = RoutineStep.DoNotDisturb(on = true, untilHour = untilHour, untilMinute = untilMinute)
    fun doNotDisturbOff() = RoutineStep.DoNotDisturb(on = false)
}

/** The rooms or lights a lights step leaves out ("except"), empty for none. */
fun RoutineStep.Tool.except(): List<String> =
    (args["except"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank) }.orEmpty()

object BuiltInRoutines {
    const val GOODNIGHT = "goodnight"
    const val GOOD_MORNING = "good-morning"
    const val SUNSET = "sunset-lights"
    const val WAKE_UP = "wake-up-light"

    /**
     * The routines created on first start. Only Goodnight is on; the others are examples to switch on.
     * [kitchen] and [bedroom] are this home's rooms with those roles, if known; a null [bedroom]
     * (the home has none) makes Goodnight fade every light.
     */
    fun defaults(kitchen: String = "Kitchen", bedroom: String? = "Bedroom"): List<Routine> = listOf(
        goodnight(bedroom),
        goodMorning(kitchen),
        Routine(
            SUNSET, "Lights at sunset",
            steps = listOf(RoutineSteps.lights(null, on = true)),
            triggers = listOf(RoutineTrigger.Sun(SunEvent.SUNSET)),
            enabled = false, builtIn = SUNSET,
        ),
        Routine(
            WAKE_UP, "Wake-up light",
            steps = listOf(RoutineStep.Fade(bedroom ?: "Bedroom", fromPercent = 1, toPercent = 80, minutes = 15)),
            triggers = listOf(RoutineTrigger.AtTime(7, 0, RoutineTrigger.WEEKDAYS)),
            fadeEndsAtTrigger = true, enabled = false, builtIn = WAKE_UP,
        ),
    )

    /**
     * Do Not Disturb until 07:00, the bedroom on low and warm, every other light fading from where
     * it is to off over five minutes, and the TV off.
     */
    private fun goodnight(bedroom: String?) = Routine(
        GOODNIGHT, "Goodnight", phrases = listOf("goodnight", "good night"),
        steps = listOfNotNull(
            RoutineSteps.doNotDisturb(7, 0),
            bedroom?.let { RoutineSteps.lights(it, on = true, brightness = 20, white = "warm") },
            RoutineStep.Fade("all", fromPercent = null, toPercent = 0, minutes = 5, except = listOfNotNull(bedroom)),
            RoutineSteps.tvOff(),
        ),
        builtIn = GOODNIGHT,
    )

    private fun goodMorning(kitchen: String) = Routine(
        GOOD_MORNING, "Good morning", phrases = listOf("good morning"),
        steps = listOf(RoutineSteps.lights(kitchen, on = true, brightness = 60, white = "neutral"), RoutineSteps.doNotDisturbOff()),
        enabled = false, builtIn = GOOD_MORNING,
    )

    /** Goodnight as version 1 of the routines file created it: all lights off and the TV off. */
    fun v1Goodnight() = Routine(
        GOODNIGHT, "Goodnight", phrases = listOf("goodnight", "good night"),
        steps = listOf(RoutineSteps.allLightsOff(), RoutineSteps.tvOff()), builtIn = GOODNIGHT,
    )

    /** Good morning as version 1 created it, for [kitchen]: before it ended Do Not Disturb. */
    fun v1GoodMorning(kitchen: String) = Routine(
        GOOD_MORNING, "Good morning", phrases = listOf("good morning"),
        steps = listOf(RoutineSteps.lights(kitchen, on = true, brightness = 60, white = "neutral")),
        enabled = false, builtIn = GOOD_MORNING,
    )

    /**
     * A routine from a version 1 file: the current Goodnight or Good morning when it is still exactly
     * as version 1 created it (switching it on or off does not count as a change, and is kept);
     * otherwise [r] unchanged, so the household's own edits are never overwritten. The new
     * Goodnight names the plain "Bedroom" until the lights are known and it is fitted to this home.
     */
    fun upgradeV1(r: Routine): Routine {
        val same = { old: Routine -> r.copy(enabled = old.enabled) == old }
        if (same(v1Goodnight())) return goodnight("Bedroom").copy(enabled = r.enabled)
        val kitchen = (r.steps.singleOrNull() as? RoutineStep.Tool)?.args?.str("target")
        if (kitchen != null && same(v1GoodMorning(kitchen))) return goodMorning(kitchen).copy(enabled = r.enabled)
        return r
    }

    /**
     * Picks this home's kitchen and bedroom by name, falling back to the plain words. With no
     * bedroom, Goodnight fades every light rather than switch on lights that are not there.
     */
    fun forRooms(rooms: List<String>): List<Routine> {
        fun pick(word: String) = rooms.firstOrNull { EntityResolver.normalize(it) == word } ?: rooms.firstOrNull { word in EntityResolver.normalize(it).split(' ') }
        return defaults(kitchen = pick("kitchen") ?: "Kitchen", bedroom = pick("bedroom"))
    }
}

/**
 * Finds a routine by its name or one of its phrases, in a list of routines given to it. [current] is the list used when
 * none is given: the built-ins, for the evaluation run on a desktop and the desktop tools (a test may [publish] its own).
 * The app never publishes here: it gives [RunRoutineTool] and the assistant its saved routines instead.
 */
object RoutineDirectory {
    private val _routines = MutableStateFlow(BuiltInRoutines.defaults())
    val routines: StateFlow<List<Routine>> = _routines.asStateFlow()
    val current: List<Routine> get() = _routines.value

    fun publish(routines: List<Routine>) {
        _routines.value = routines
    }

    /** The words of the language pack's `values.json` `names` table ([Words]). */
    private val names get() = Words.current.values.names

    /**
     * Finds a routine by its name or one of its phrases, forgiving small recognition errors. The name as said is taken
     * without a word before it and one after it ("the movie routine" is "movie": the pack's `routine_before` and
     * `routine_after`).
     */
    fun find(spoken: String, routines: List<Routine> = current): Routine? {
        var name = spoken.trim().lowercase()
        names.routineBefore.firstOrNull { name.startsWith("$it ") }?.let { name = name.removePrefix("$it ") }
        names.routineAfter.firstOrNull { name.endsWith(" $it") }?.let { name = name.removeSuffix(" $it") }
        val phrase = key(name)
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
        Text.fold(text).replace("'", "").replace("’", "").replace(Regex("[^\\p{L}0-9 ]"), " ").replace(Regex("\\s+"), " ").trim()

    /** The words of a routine's name, without the pack's `routine_filler`. */
    private fun words(text: String): Set<String> {
        val filler = names.routineFiller
        return Text.fold(text).split(Regex("[^\\p{L}0-9]+")).filter { it.isNotEmpty() && it !in filler }.toSet()
    }

    /** "Good night", "goodnight" and "good-night!" compare equal. */
    fun key(text: String): String = Text.fold(text).replace(Regex("[^\\p{L}0-9]"), "")
}

/**
 * Plain-language descriptions for the routine list and editor. The words are the replies catalogue's
 * (`routine_screen.*`, [Say.RoutineScreen]), since core cannot read Android's string resources; the day names are the
 * pack's locale's ([ClockFormat.weekday]), and a lights target is said as the lights tool says it ([Say.Lights]).
 */
object RoutineText {
    private val say = Say.RoutineScreen

    fun days(days: Set<Int>): String = when (days) {
        RoutineTrigger.EVERY_DAY -> say.everyDay()
        RoutineTrigger.WEEKDAYS -> say.weekdays()
        RoutineTrigger.WEEKENDS -> say.weekends()
        emptySet<Int>() -> say.never()
        else -> days.sorted().joinToString(" ") { dayName(it) }
    }

    /** "07:00", or "7:00 AM" in 12-hour ([ClockFormat.clock]). */
    fun clock(hour: Int, minute: Int) = ClockFormat.current.clock(hour, minute)

    fun minutesBefore(hour: Int, minute: Int, lead: Int): String {
        val total = ((hour * 60 + minute - lead) % 1440 + 1440) % 1440
        return clock(total / 60, total % 60)
    }

    fun offset(event: SunEvent, offsetMinutes: Int): String {
        val word = if (event == SunEvent.SUNRISE) say.sunrise() else say.sunset()
        return when {
            offsetMinutes == 0 -> say.atSun(word)
            offsetMinutes < 0 -> say.beforeSun(-offsetMinutes, word)
            else -> say.afterSun(offsetMinutes, word)
        }
    }

    fun trigger(t: RoutineTrigger, routine: Routine? = null): String = when (t) {
        is RoutineTrigger.AtTime -> {
            val lead = routine?.leadMinutes ?: 0
            val at = say.atTime(days(t.days), clock(t.hour, t.minute))
            if (lead > 0) say.startsEarly(at, minutesBefore(t.hour, t.minute, lead)) else at
        }
        is RoutineTrigger.Sun -> {
            val base = offset(t.event, t.offsetMinutes)
            if (t.days == RoutineTrigger.EVERY_DAY) base else say.sunOnDays(days(t.days), base.replaceFirstChar { it.lowercase() })
        }
        is RoutineTrigger.WallSwitch -> say.wallSwitch(t.unitName, t.button, pressName(t.action))
    }

    fun triggers(routine: Routine): String =
        if (routine.triggers.isEmpty()) say.voiceOnly() else routine.triggers.joinToString(" · ") { trigger(it, routine) }

    fun pressName(action: String) = when (action) {
        RoutineTrigger.SHORT_PRESS -> say.shortPress()
        RoutineTrigger.LONG_PRESS -> say.hold()
        "press" -> say.press()
        "release_after_hold" -> say.letGo()
        else -> say.anyInput()
    }

    fun target(target: String?) = target ?: say.thisRoom()

    /** "all lights except Bedroom", "Kitchen", "this room". */
    fun target(target: String?, except: List<String>): String {
        val base = if (target == "all") Say.Lights.labelAll() else target(target)
        return if (except.isEmpty()) base else Say.Lights.labelExcept(base, ClockWords.joinAnd(except))
    }

    fun step(step: RoutineStep): String = when (step) {
        is RoutineStep.Fade -> {
            val from = step.fromPercent?.let { say.percent(it) } ?: say.currentLevel()
            val to = if (step.toPercent <= 0) say.off() else say.percent(step.toPercent)
            say.fade(target(step.target, step.except), from, to, step.minutes)
        }
        is RoutineStep.DoNotDisturb -> if (step.on) say.dndUntil(clock(step.hour, step.minute)) else say.dndOff()
        is RoutineStep.Tool -> when (step.tool) {
            LightsTool.NAME -> {
                val target = step.args.str("target")
                val what = target(target, step.except()).replaceFirstChar { it.uppercase() }
                val action = step.args.str("action")
                val parts = listOfNotNull(
                    if (action == "off") say.off() else say.on(),
                    step.args.int("brightness")?.let { say.percent(it) },
                    step.args.str("white"),
                )
                say.lights(what, parts.joinToString(", "))
            }
            SceneTool.NAME -> say.scene(step.args.str("scene") ?: "?")
            TvTool.NAME -> say.tv(step.args.str("action")?.replace('_', ' ') ?: "").trim()
            else -> step.tool.replace('_', ' ').replaceFirstChar { it.uppercase() }
        }
    }

    /** The day's short name in the pack's locale ("Mon"); [day] is ISO, 1 = Monday. */
    fun dayName(day: Int): String = ClockFormat.current.weekday(DayOfWeek.of(day), short = true)
}
