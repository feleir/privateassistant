package dev.privateassistant.core

import dev.privateassistant.core.i18n.Say
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.math.abs
import kotlin.math.roundToInt

/** What running a routine did. [summary] is one short sentence to speak. */
data class RoutineRun(val routine: Routine, val results: List<Pair<RoutineStep, ToolResult>>, val summary: String) {
    val ok: Boolean get() = results.isNotEmpty() && results.all { (_, result) -> result.ok }
    val anyOk: Boolean get() = results.any { (_, result) -> result.ok }
}

/** A light and its brightness now, in percent; null when it is off or its state is not known. */
data class LightLevel(val id: String, val percent: Int?)

/** The lights a fade target stands for, each with its level now. Null when the target matches nothing. */
fun interface LightLevels {
    fun of(target: String?, except: List<String>): List<LightLevel>?
}

/** [LightLevels] from what the lights last reported to [home], resolved the way [LightsTool] resolves them. */
class HomeLightLevels(private val home: Home) : LightLevels {
    override fun of(target: String?, except: List<String>): List<LightLevel>? =
        EntityResolver(home.config.value).resolveLights(target, home.devices.value, except)?.devices?.map { LightLevel(it.id, percentOf(it)) }

    companion object {
        fun percentOf(d: Device): Int? = when {
            d.state.on == false -> null
            d.state.level != null -> (d.state.level * 100).roundToInt().takeIf { it > 0 }?.coerceAtMost(100)
            d.state.on == true -> 100
            else -> null
        }
    }
}

/**
 * Runs routines: each step in order through the normal tools, so a routine does exactly what the
 * same spoken commands would. A failing step does not stop the others; it is named in the summary.
 *
 * A fade from a set level sets that level straight away (so an unreachable light is reported) and
 * then continues in [scope]; the routine does not wait for it to finish. A fade from the current
 * level sends nothing at first, so nothing jumps: each light that is on goes from its own level,
 * and lights that are off are never touched.
 *
 * @param invoke runs one tool call, normally [ToolRegistry.invoke].
 * @param isOff tells whether every light of a fade target is now off; a fade stops when someone
 *   switches its lights off part way. Null when unknown. Used only without [lightLevels].
 * @param lightLevels the lights of a target and their levels now; needed for fades from the current level.
 * @param doNotDisturb carries out Do Not Disturb steps; without it they are skipped.
 */
class RoutineEngine(
    private val scope: CoroutineScope,
    private val minFadeStepMillis: Long = 15_000,
    private val isOff: (target: String?) -> Boolean? = { null },
    private val lightLevels: LightLevels? = null,
    private val doNotDisturb: DoNotDisturbControl? = null,
    private val invoke: suspend (ToolCall) -> ToolResult,
) {
    private val fades = HashMap<String, Job>()
    private val _activeFades = MutableStateFlow(0)

    /** Number of fades in progress; the app keeps the CPU awake while this is above zero. */
    val activeFades: StateFlow<Int> = _activeFades.asStateFlow()

    private val _lastRun = MutableStateFlow<RoutineRun?>(null)
    val lastRun: StateFlow<RoutineRun?> = _lastRun.asStateFlow()

    suspend fun run(routine: Routine): RoutineRun {
        val results = ArrayList<Pair<RoutineStep, ToolResult>>()
        routine.steps.forEachIndexed { index, step ->
            val result = try {
                when (step) {
                    is RoutineStep.Tool ->
                        // A routine never starts another routine: that could loop for ever.
                        if (step.tool == RunRoutineTool.NAME) ToolResult(false, Say.Routine.noNesting()) else invoke(step.toCall())
                    is RoutineStep.Fade -> startFade(step, lightTargets(routine.steps.take(index)))
                    is RoutineStep.DoNotDisturb -> doNotDisturb?.let { if (step.on) it.turnOn(step.hour, step.minute) else it.turnOff() }
                        ?: ToolResult(false, Say.Routine.noDnd(), notApplicable = true)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ToolResult(false, Say.Tool.failed(e.message ?: e.javaClass.simpleName))
            }
            results += step to result
        }
        return RoutineRun(routine, results, summarize(routine, results)).also { _lastRun.value = it }
    }

    /** Stops every fade in progress, e.g. before the household changes the lights by hand. */
    fun cancelFades() = synchronized(fades) {
        fades.values.forEach { it.cancel() }
        fades.clear()
    }

    private fun lightTargets(steps: List<RoutineStep>): List<String> = steps.mapNotNull { s ->
        when (s) {
            is RoutineStep.Fade -> s.target
            is RoutineStep.Tool -> s.args.str("target").takeIf { s.tool == LightsTool.NAME }
            is RoutineStep.DoNotDisturb -> null
        }
    }

    private suspend fun startFade(step: RoutineStep.Fade, earlierTargets: List<String>): ToolResult {
        val to = step.toPercent.coerceIn(0, 100)
        val name = fadeName(step, earlierTargets)
        val from = step.fromPercent ?: return startFadeFromNow(step, to, name)
        return startFixedFade(step, from.coerceIn(1, 100), to, name)
    }

    /** The old kind: the whole target set to [from] at once, then stepped together. */
    private suspend fun startFixedFade(step: RoutineStep.Fade, from: Int, to: Int, name: String): ToolResult {
        val first = invoke(levelCall(step.target, from, step.except))
        if (!first.ok) return first
        val plan = FadePlan.of(from, to, step.minutes, minFadeStepMillis)
        launchFade(step) {
            plan.forEachIndexed { i, (waitMillis, level) ->
                delay(waitMillis)
                if (targetIsOff(step) == true) return@launchFade // switched off by hand: leave it off
                val last = i == plan.lastIndex
                val call = if (last && to == 0) offCall(step.target, step.except) else levelCall(step.target, if (to == 0) level.coerceAtLeast(1) else level, step.except)
                if (!invoke(call).ok) return@launchFade
            }
        }
        return ToolResult(true, describe(name, if (to >= from) "up" else "down", to, step.minutes))
    }

    /**
     * Each light that is on goes from its own level to [to]; one switched off by hand part way is
     * dropped, so nothing is ever switched back on. A fade to 0 ends with the lights off.
     */
    private fun startFadeFromNow(step: RoutineStep.Fade, to: Int, name: String): ToolResult {
        val source = lightLevels ?: return ToolResult(false, Say.Routine.noLevels())
        val levels = source.of(step.target, step.except)
            ?: return ToolResult(false, step.target?.let { Say.Lights.notFound(it) } ?: Say.Lights.notFoundThat())
        val lit = levels.mapNotNull { l -> l.percent?.takeIf { it > 0 }?.let { l.id to it } }.toMap()
        if (lit.isEmpty()) return ToolResult(true, if (to == 0) Say.Routine.alreadyOff(name) else Say.Routine.stayOff(name))
        val span = lit.values.maxOf { abs(to - it) }
        if (span == 0) return ToolResult(true, Say.Routine.alreadyAt(name, to))
        val total = step.minutes.coerceAtLeast(0) * 60_000L
        val steps = if (total == 0L) 1 else minOf(span.toLong(), (total / minFadeStepMillis.coerceAtLeast(1)).coerceAtLeast(1)).toInt()
        val wait = total / steps
        launchFade(step) {
            val active = LinkedHashMap(lit)
            val sent = HashMap<String, Int>()
            // Lights that took no level (on/off only, or not answering): only the final "off" is tried.
            val noLevel = HashSet<String>()
            for (k in 1..steps) {
                delay(wait)
                val now = source.of(step.target, step.except)?.associate { it.id to it.percent } ?: return@launchFade
                active.keys.retainAll { id -> now[id] != null }
                if (active.isEmpty()) return@launchFade
                val last = k == steps
                for ((id, start) in active.entries.toList()) {
                    val off = last && to == 0
                    if (!off && id in noLevel) continue
                    val level = (start + (to - start) * k.toDouble() / steps).roundToInt()
                    if (!last && sent[id] == level) continue
                    val call = if (off) offCall(id, emptyList()) else levelCall(id, if (to == 0) level.coerceAtLeast(1) else level, emptyList())
                    if (invoke(call).ok) sent[id] = level else noLevel += id
                }
            }
        }
        val direction = when {
            lit.values.all { it > to } -> "down"
            lit.values.all { it < to } -> "up"
            else -> null
        }
        return ToolResult(true, describe(name, direction, to, step.minutes))
    }

    private fun describe(name: String, direction: String?, to: Int, minutes: Int): String = when {
        to == 0 -> Say.Routine.fadeOff(name, minutesText(minutes))
        direction == "up" -> Say.Routine.fadeUp(name, to, minutesText(minutes))
        direction == "down" -> Say.Routine.fadeDown(name, to, minutesText(minutes))
        else -> Say.Routine.fadeTo(name, to, minutesText(minutes))
    }

    private fun targetIsOff(step: RoutineStep.Fade): Boolean? =
        lightLevels?.of(step.target, step.except)?.takeIf { it.isNotEmpty() }?.all { it.percent == null } ?: isOff(step.target)

    /** Runs [body] as the fade of [step]'s lights; a new fade of the same lights replaces the old one. */
    private fun launchFade(step: RoutineStep.Fade, body: suspend () -> Unit) {
        val key = EntityResolver.normalize(step.target.orEmpty()) + step.except.map { "-" + EntityResolver.normalize(it) }.sorted().joinToString("")
        val job = scope.launch(start = CoroutineStart.LAZY) {
            _activeFades.update { it + 1 }
            try {
                body()
            } finally {
                _activeFades.update { it - 1 }
                synchronized(fades) { if (fades[key] === coroutineContext[Job]) fades.remove(key) }
            }
        }
        synchronized(fades) {
            fades.remove(key)?.cancel()
            fades[key] = job
        }
        job.start()
    }

    private fun exceptArg(except: List<String>) = except.takeIf { it.isNotEmpty() }?.let { list -> JsonArray(list.map(::JsonPrimitive)) }

    private fun levelCall(target: String?, percent: Int, except: List<String>) =
        ToolCall(LightsTool.NAME, jsonArgs("target" to target, "brightness" to percent, "except" to exceptArg(except)))

    private fun offCall(target: String?, except: List<String>) =
        ToolCall(LightsTool.NAME, jsonArgs("target" to target, "action" to "off", "except" to exceptArg(except)))

    companion object {
        private const val SAY_EACH_UP_TO = 4

        fun minutesText(minutes: Int): String = Say.Duration.minutes(minutes)

        /**
         * "Bedroom", "All lights", "All lights except Bedroom", or "Other lights" when everything
         * left out was named by an earlier step of the routine (Goodnight: the bedroom on, the rest off).
         */
        fun fadeName(step: RoutineStep.Fade, earlierTargets: List<String> = emptyList()): String {
            val target = step.target
            val base = when (target) {
                null -> Say.Routine.theLights()
                "all" -> Say.Routine.allLights()
                else -> target.replaceFirstChar { it.uppercase() }
            }
            if (step.except.isEmpty()) return base
            val earlier = earlierTargets.map { EntityResolver.normalize(it) }.toSet()
            if (target == "all" && step.except.all { EntityResolver.normalize(it) in earlier }) return Say.Routine.otherLights()
            return Say.Routine.except(base, ClockWords.joinAnd(step.except))
        }

        /**
         * One sentence: for one step its own sentence, for up to four "<name>: this, that, …",
         * otherwise "<name> done."; failures are always named, so a step that did not work is never hidden.
         */
        fun summarize(routine: Routine, results: List<Pair<RoutineStep, ToolResult>>): String {
            if (results.isEmpty()) return Say.Routine.noSteps(routine.name)
            // Steps for devices this home doesn't have are skipped silently.
            val relevant = results.filterNot { (_, result) -> result.notApplicable }
            if (relevant.isEmpty()) return Say.Routine.done(routine.name)
            return summarizeRelevant(routine, relevant)
        }

        private fun summarizeRelevant(routine: Routine, results: List<Pair<RoutineStep, ToolResult>>): String {
            val failed = results.filter { (_, result) -> !result.ok }.map { (_, result) -> result.message.trim() }.distinct()
            val worked = results.filter { (_, result) -> result.ok }.map { (_, result) -> result.message.trim() }
            return when {
                failed.isEmpty() && results.size == 1 -> worked.single()
                failed.isEmpty() && results.size <= SAY_EACH_UP_TO -> Say.Routine.steps(routine.name, worked.joinToString(", ") { clause(it) })
                failed.isEmpty() -> Say.Routine.done(routine.name)
                worked.isEmpty() -> Say.Routine.didntWork(routine.name, failed.joinToString(" "))
                else -> Say.Routine.doneExcept(routine.name, failed.joinToString(" "))
            }
        }

        /**
         * A tool's sentence as part of a list: without its full stop, and with a plain first word in
         * lower case ("Bedroom at 20 percent" → "bedroom at 20 percent"). Names stay as they are:
         * "TV off", "Do Not Disturb off", "Living Room off".
         */
        fun clause(sentence: String): String {
            val s = sentence.trim().trimEnd('.', '!')
            val words = s.split(' ')
            val first = words.first()
            val plain = first.length > 1 && first[0].isUpperCase() && first.drop(1).all { it.isLowerCase() || it == '\'' || it == '-' }
            val nextIsName = words.getOrNull(1)?.firstOrNull()?.isUpperCase() == true
            return if (plain && !nextIsName) s.replaceFirstChar { it.lowercase() } else s
        }
    }
}

/** The waits and levels of a fade. Pure, so the arithmetic can be tested. */
object FadePlan {
    /**
     * Steps of whole percent from [from] to [to] spread over [minutes], no closer together than
     * [minStepMillis] (each step is a Bluetooth message to every light in the room).
     * Returns (wait before this step, level) pairs, not including the starting level.
     */
    fun of(from: Int, to: Int, minutes: Int, minStepMillis: Long): List<Pair<Long, Int>> {
        val total = minutes.coerceAtLeast(0) * 60_000L
        val span = abs(to - from)
        if (span == 0 || total == 0L) return if (span == 0) emptyList() else listOf(0L to to)
        val steps = minOf(span.toLong(), (total / minStepMillis.coerceAtLeast(1)).coerceAtLeast(1)).toInt()
        val wait = total / steps
        return (1..steps).map { i -> wait to (from + (to - from) * i.toDouble() / steps).roundToInt() }
    }
}

/**
 * Runs one of [routines] by name, for the command model (its `run_routine` intent), the language model and the owner's
 * routine phrases ([RoutineDirectory.callForPhrase]). [routines] is read for every call and for every [spec], whose
 * description names them (the short prompt's routine line comes from it): the app passes its saved routines, so a
 * change reaches the next prompt; the default, the built-ins, is for the evaluation run and the desktop tools.
 */
class RunRoutineTool(private val engine: RoutineEngine, private val routines: () -> List<Routine> = RoutineDirectory::current) : Tool {
    override val spec: ToolSpec
        get() = ToolSpec(
            NAME,
            "Run one of the household's routines, a saved list of actions such as Goodnight." + describe(routines().map { it.name }),
            schema { string("name", "Name of the routine.", required = true) },
        )

    override suspend fun invoke(args: JsonObject): ToolResult {
        val name = args.str("name") ?: return ToolResult(false, Say.Routine.which())
        val routine = RoutineDirectory.find(name, routines()) ?: return ToolResult(false, Say.Routine.notFound(name))
        val run = engine.run(routine)
        return ToolResult(run.anyOk || run.results.isEmpty(), run.summary)
    }

    companion object {
        const val NAME = "run_routine"

        /**
         * The label before the household's routine names, in this tool's description and in the short prompt's routine
         * line ([describe], [namesIn]; `CompactFormat.Labels.ROUTINES` is this). The same in every language: FunctionGemma
         * was trained on it, so a changed label needs a new fine-tune.
         */
        const val ROUTINES_LABEL = "Routines:"

        /**
         * The end of this tool's description that names [names]: " Routines: Goodnight, Good morning.", or "" for none.
         * A `,` or `\` inside a name is written `\,` or `\\`, so that [namesIn] gives the same names back; a name without
         * either is written as it is.
         */
        fun describe(names: List<String>): String =
            if (names.isEmpty()) "" else " $ROUTINES_LABEL " + names.joinToString(", ") { escape(it) } + "."

        /**
         * The routine names [describe] wrote into [description] (owner's data, not parsing a request): the text after
         * "Routines: ", without its final ".", split at each `,` that is not escaped, trimmed, empty ones dropped.
         */
        fun namesIn(description: String): List<String> {
            if ("$ROUTINES_LABEL " !in description) return emptyList()
            val list = description.substringAfter("$ROUTINES_LABEL ").trim().removeSuffix(".")
            val names = ArrayList<String>()
            val name = StringBuilder()
            var i = 0
            while (i < list.length) {
                val c = list[i]
                when {
                    c == '\\' && i + 1 < list.length -> { name.append(list[i + 1]); i++ }
                    c == ',' -> { names += name.toString(); name.clear() }
                    else -> name.append(c)
                }
                i++
            }
            names += name.toString()
            return names.map { it.trim() }.filter { it.isNotEmpty() }
        }

        private fun escape(name: String): String = name.replace("\\", "\\\\").replace(",", "\\,")
    }
}
