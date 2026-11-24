package dev.privateassistant.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlin.math.abs
import kotlin.math.roundToInt

/** What running a routine did. [summary] is one short sentence to speak. */
data class RoutineRun(val routine: Routine, val results: List<Pair<RoutineStep, ToolResult>>, val summary: String) {
    val ok: Boolean get() = results.isNotEmpty() && results.all { it.second.ok }
    val anyOk: Boolean get() = results.any { it.second.ok }
}

/**
 * Runs routines: each step in order through the normal tools, so a routine does exactly what the
 * same spoken commands would. A failing step does not stop the others; it is named in the summary.
 *
 * A fade sets its first level straight away (so an unreachable light is reported) and then
 * continues in [scope]; the routine does not wait for it to finish.
 *
 * @param invoke runs one tool call, normally [ToolRegistry.invoke].
 * @param isOff tells whether every light of a fade target is now off; a fade stops when someone
 *   switches its lights off part way. Null when unknown.
 */
class RoutineEngine(
    private val scope: CoroutineScope,
    private val minFadeStepMillis: Long = 15_000,
    private val isOff: (target: String?) -> Boolean? = { null },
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
        for (step in routine.steps) {
            val result = try {
                when (step) {
                    is RoutineStep.Tool ->
                        // A routine never starts another routine: that could loop for ever.
                        if (step.tool == RunRoutineTool.NAME) ToolResult(false, "A routine can't start another routine.") else invoke(step.toCall())
                    is RoutineStep.Fade -> startFade(step)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ToolResult(false, "That didn't work: ${e.message ?: e.javaClass.simpleName}.")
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

    private suspend fun startFade(step: RoutineStep.Fade): ToolResult {
        val from = step.fromPercent.coerceIn(1, 100)
        val to = step.toPercent.coerceIn(0, 100)
        val first = invoke(levelCall(step.target, from))
        if (!first.ok) return first
        val key = EntityResolver.normalize(step.target.orEmpty())
        val plan = FadePlan.of(from, to, step.minutes, minFadeStepMillis)
        val job = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            _activeFades.update { it + 1 }
            try {
                for ((waitMillis, level) in plan) {
                    delay(waitMillis)
                    if (isOff(step.target) == true) break // switched off by hand: leave it off
                    val r = invoke(levelCall(step.target, level))
                    if (!r.ok) break
                }
            } finally {
                _activeFades.update { it - 1 }
                synchronized(fades) { if (fades[key] === coroutineContext[Job]) fades.remove(key) }
            }
        }
        synchronized(fades) {
            // A new fade of the same lights replaces the old one.
            fades.remove(key)?.cancel()
            fades[key] = job
        }
        job.start()
        val name = (step.target ?: "The lights").replaceFirstChar { it.uppercase() }
        return ToolResult(true, "$name fading ${if (to >= from) "up" else "down"} to $to percent over ${minutesText(step.minutes)}.")
    }

    private fun levelCall(target: String?, percent: Int) =
        ToolCall(LightsTool.NAME, jsonArgs("target" to target, "brightness" to percent))

    companion object {
        private const val SAY_EACH_UP_TO = 3

        fun minutesText(minutes: Int) = if (minutes == 1) "1 minute" else "$minutes minutes"

        /**
         * One sentence: what was done for up to three steps, otherwise "<name> done."; failures are
         * always named, so a step that did not work is never hidden.
         */
        fun summarize(routine: Routine, results: List<Pair<RoutineStep, ToolResult>>): String {
            if (results.isEmpty()) return "${routine.name} has no steps yet."
            // Steps for devices this home doesn't have are skipped silently.
            val relevant = results.filterNot { it.second.notApplicable }
            if (relevant.isEmpty()) return "${routine.name} done."
            return summarizeRelevant(routine, relevant)
        }

        private fun summarizeRelevant(routine: Routine, results: List<Pair<RoutineStep, ToolResult>>): String {
            val failed = results.filter { !it.second.ok }.map { it.second.message.trim() }.distinct()
            val worked = results.filter { it.second.ok }.map { it.second.message.trim() }
            return when {
                failed.isEmpty() && results.size <= SAY_EACH_UP_TO -> worked.joinToString(" ")
                failed.isEmpty() -> "${routine.name} done."
                worked.isEmpty() -> "${routine.name} didn't work. ${failed.joinToString(" ")}"
                else -> "${routine.name} done, except: ${failed.joinToString(" ")}"
            }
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

/** Lets the language model (and the rule-based parser) run a routine by name. */
class RunRoutineTool(private val engine: RoutineEngine, private val routines: () -> List<Routine> = RoutineDirectory::current) : Tool {
    override val spec: ToolSpec
        get() = ToolSpec(
            NAME,
            "Run one of the household's routines, a saved list of actions such as Goodnight." +
                routines().takeIf { it.isNotEmpty() }?.let { list -> " Routines: " + list.joinToString(", ") { it.name } + "." }.orEmpty(),
            schema { string("name", "Name of the routine.", required = true) },
        )

    override suspend fun invoke(args: JsonObject): ToolResult {
        val name = args.str("name") ?: return ToolResult(false, "Which routine?")
        val routine = RoutineDirectory.find(name, routines()) ?: return ToolResult(false, "I don't have a routine called $name.")
        val run = engine.run(routine)
        return ToolResult(run.anyOk || run.results.isEmpty(), run.summary)
    }

    companion object {
        const val NAME = "run_routine"
    }
}
