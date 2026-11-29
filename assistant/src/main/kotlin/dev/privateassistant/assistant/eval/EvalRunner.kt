package dev.privateassistant.assistant.eval

import dev.privateassistant.assistant.Assistant
import dev.privateassistant.assistant.AssistantReply
import dev.privateassistant.assistant.LlmEngine
import dev.privateassistant.assistant.LlmStats
import dev.privateassistant.core.Agenda
import dev.privateassistant.core.AlarmTool
import dev.privateassistant.assistant.ModelUnderstanding
import dev.privateassistant.assistant.Understanding
import dev.privateassistant.core.Capability
import dev.privateassistant.core.Command
import dev.privateassistant.core.Device
import dev.privateassistant.core.DeviceDriver
import dev.privateassistant.core.DeviceKind
import dev.privateassistant.core.DriverStatus
import dev.privateassistant.core.Home
import dev.privateassistant.core.HomeConfig
import dev.privateassistant.core.HttpFetcher
import dev.privateassistant.core.KitchenTools
import dev.privateassistant.core.LightsTool
import dev.privateassistant.core.ListBook
import dev.privateassistant.core.ListTool
import dev.privateassistant.core.NewsProvider
import dev.privateassistant.core.NewsTool
import dev.privateassistant.core.ReminderTool
import dev.privateassistant.core.RoutineEngine
import dev.privateassistant.core.RunRoutineTool
import dev.privateassistant.core.SceneTool
import dev.privateassistant.core.SearchTvTool
import dev.privateassistant.core.StatusTool
import dev.privateassistant.core.TimeTool
import dev.privateassistant.core.TimerManager
import dev.privateassistant.core.TimerTool
import dev.privateassistant.core.Tool
import dev.privateassistant.core.ToolCall
import dev.privateassistant.core.ToolRegistry
import dev.privateassistant.core.ToolResult
import dev.privateassistant.core.TvAppTool
import dev.privateassistant.core.TvKey
import dev.privateassistant.core.TvStatusTool
import dev.privateassistant.core.TvTool
import dev.privateassistant.core.WeatherProvider
import dev.privateassistant.core.WeatherTool
import dev.privateassistant.core.num
import dev.privateassistant.core.str
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlin.coroutines.coroutineContext
import kotlin.math.abs
import kotlin.math.roundToInt

data class EvalOutcome(
    val case: EvalCase,
    val route: AssistantReply.Route,
    val passed: Boolean,
    val millis: Long,
    /** What the assistant did, in the same compact form as [expected]. */
    val got: String,
    val expected: String,
    val reply: String,
    /** The engine's own measurements of the last model turn, when it reports them. */
    val stats: LlmStats? = null,
    /** What reached the devices, as "deviceId signature", for scoring beyond pass/fail. */
    val gotEffects: Set<String> = emptySet(),
    /** Information tools the assistant used (weather, time, timers, …). */
    val gotInfo: List<ToolCall> = emptyList(),
    /** The device effects of each acceptable answer, in the same form as [gotEffects]. */
    val acceptableEffects: List<Set<String>> = emptyList(),
    /** The tool calls the assistant made for this case (not for the sentences said before it). */
    val calls: List<ToolCall> = emptyList(),
    /** Whether the command model acted, asked back or declined. */
    val outcome: AssistantReply.Outcome = AssistantReply.Outcome.DONE,
) {
    /** Answered by the command model with a question or a deliberate "nothing", changing nothing. */
    val heldBack: Boolean get() = route == AssistantReply.Route.FAST_PATH && outcome != AssistantReply.Outcome.DONE && gotEffects.isEmpty() && gotInfo.isEmpty()

    /** The command model changed something, or answered, and it was not what the case wanted. */
    val wrongAction: Boolean get() = route == AssistantReply.Route.FAST_PATH && !passed && !heldBack
}

/**
 * Runs evaluation cases against a copy of the home.
 *
 * Nothing real is touched: devices are snapshots behind a driver that only
 * records commands (and imitates their effect on the snapshot, so "undo" can be
 * judged), and weather, news and timers are stand-ins that record their calls.
 * Lights are judged by their effect (which devices received what), so
 * "kitchen", "the kitchen lights" and the Kitchen group count as the same
 * answer when they reach the same lights.
 *
 * @param skipUnderstanding sends every case to the language model, bypassing the command model, so
 *   the language model is scored on all cases rather than only on what the command model leaves to it.
 * @param understanding the command model; by default the one in the repository's nlu/assets.
 * @param modelTimeoutMillis the assistant's limit on one model answer.
 */
class EvalRunner(
    homeDevices: List<Device>,
    private val config: HomeConfig = HomeConfig(),
    private val llm: LlmEngine? = null,
    private val skipUnderstanding: Boolean = false,
    private val understanding: Understanding? = ModelUnderstanding.shared(),
    /** How long the assistant waits for the model; the app's own limit by default. */
    private val modelTimeoutMillis: Long = 45_000,
    /** Apply the app's [dev.privateassistant.assistant.ActionVeto], as the app does by default. */
    private val veto: Boolean = true,
    /** Speak the tools' confirmations after successful actions instead of a second model turn, as the app does. */
    private val skipReplyAfterActions: Boolean = true,
    /**
     * The FunctionGemma training data of the file being scored, as the app reads it from `ModelSpec.commandData`: the
     * language model is given only the tools that data teaches ([ToolRegistry.specsFor]; 6 for fg-v6, which never sees
     * `search_tv` or `tv_status`, 7 for data v7). The default gives every tool.
     */
    private val commandData: Int = Int.MAX_VALUE,
) {
    /**
     * The home as judged: a TV that does not say whether it is muted reports that it is not, as the owner's TV does, so
     * that mute and unmute (one toggling key, TvTool) can be told apart by their effect.
     */
    private val devices: List<Device> = homeDevices.map { d ->
        if (d.kind == DeviceKind.TV && d.state.muted == null) d.copy(state = d.state.copy(muted = false)) else d
    }

    suspend fun run(cases: List<EvalCase>, onProgress: (done: Int, total: Int) -> Unit = { _, _ -> }): EvalReport = coroutineScope {
        val scope = CoroutineScope(coroutineContext + Job(coroutineContext[Job]))
        try {
            val world = World(scope)
            var warmUpMillis: Long? = null
            if (llm?.isAvailable == true) {
                // Loading the model and processing the instructions takes seconds and would
                // otherwise be charged to the first case.
                world.settle()
                val start = System.nanoTime()
                runCatching { world.assistant.warmUp() }
                warmUpMillis = (System.nanoTime() - start) / 1_000_000
            }
            val outcomes = ArrayList<EvalOutcome>()
            for ((index, case) in cases.withIndex()) {
                outcomes += world.judge(case)
                onProgress(index + 1, cases.size)
            }
            EvalReport(outcomes, modelUsed = llm?.isAvailable == true, warmUpMillis = warmUpMillis, rulesSkipped = skipUnderstanding)
        } finally {
            scope.cancel()
        }
    }

    private inner class World(scope: CoroutineScope) {
        val driverIds = devices.map { it.id.substringBefore(':') }.distinct()
        val drivers = driverIds.map { id -> RecordingDriver(id, devices.filter { it.id.startsWith("$id:") }) }
        val home = Home(scope, config).also { h -> drivers.forEach(h::addDriver) }
        val infoCalls = ArrayList<ToolCall>()
        private val agendaJudge = AgendaJudge(scope)
        val tools: ToolRegistry
        val assistant: Assistant
        // Routines run through the same recorded tools; their fades are stopped between cases.
        private var registry: ToolRegistry? = null
        val routines = RoutineEngine(scope) { call -> registry?.invoke(call) ?: ToolResult(false, "Not ready.") }

        init {
            val noHttp = HttpFetcher { "" }
            fun stub(real: Tool, message: String) = object : Tool {
                override val spec = real.spec
                override suspend fun invoke(args: JsonObject): ToolResult {
                    infoCalls += ToolCall(spec.name, args)
                    return ToolResult(true, message)
                }
            }
            // The real tool's answer, recorded like the information tools: for the kitchen tools, which answer from
            // fixed tables and touch nothing.
            fun recorded(real: Tool) = object : Tool {
                override val spec = real.spec
                override suspend fun invoke(args: JsonObject): ToolResult {
                    infoCalls += ToolCall(spec.name, args)
                    return real.invoke(args)
                }
            }
            tools = ToolRegistry(
                listOf(
                    LightsTool(home), SceneTool(home), TvTool(home), TvAppTool(home),
                    // Data v7's TV search, judged by what reaches the TV. The stand-in TV never reports a new current app,
                    // so the tool's wait for an app to come to the front always runs out; a short wait gives the same
                    // commands as its 8 s (an app already in front is seen at once).
                    SearchTvTool(home, appWaitMillis = SEARCH_APP_WAIT_MILLIS),
                    stub(StatusTool(home), "The kitchen lights are on."),
                    // A lookup like home_status: recorded, and the real tool's sentence (it sends nothing to the TV).
                    recorded(TvStatusTool(home)),
                    stub(TimerTool(TimerManager(scope)), "Timer set."),
                    stub(TimeTool(), "It's 7:05 PM."),
                    stub(WeatherTool(home, WeatherProvider(noHttp)), "It's 12 degrees and cloudy."),
                    stub(NewsTool(home, NewsProvider(noHttp)), "Here are the headlines."),
                    RunRoutineTool(routines),
                    // Alarms, reminders and lists: recorded like the information tools, judged by what the call would do (AgendaJudge).
                    stub(AlarmTool(Agenda(scope, TimerManager(scope))), "Alarm set."),
                    stub(ReminderTool(Agenda(scope, TimerManager(scope))), "Reminder set."),
                    stub(ListTool(ListBook()), "Done."),
                    // As the app adds them (AppGraph), with the default Units (metric); judged by their answer.
                ) + kitchen.map(::recorded),
            )
            registry = tools
            assistant = Assistant(home, tools, llm, modelTimeoutMillis = modelTimeoutMillis, useUnderstanding = !skipUnderstanding, understanding = understanding, vetoUnnamedTargets = { veto }, skipReplyAfterActions = skipReplyAfterActions, commandData = { commandData })
        }

        suspend fun effect(call: ToolCall): String =
            if (call.name in KITCHEN_TOOLS) kitchen.first { it.spec.name == call.name }.invoke(call.args).message else agendaJudge.effect(call)

        fun clearLogs() {
            routines.cancelFades()
            drivers.forEach { it.log.clear() }
            infoCalls.clear()
        }

        /** Puts every device back to its snapshot state. */
        suspend fun restoreAll() {
            drivers.forEach { it.restore() }
            settle()
        }

        /** Waits until the home shows what the drivers report, so tools read current state. */
        suspend fun settle() {
            withTimeoutOrNull(5000) {
                home.devices.first { list ->
                    list.associate { it.id to it.state } == drivers.flatMap { it.devices.value }.associate { it.id to it.state }
                }
            }
        }

        fun effects(): Set<String> = drivers.flatMap { d -> d.log.map { (id, command) -> "$id ${signature(command)}" } }.toSet()

        /** True when every light whose state the snapshot knew is back to that state. */
        fun restored(): Boolean {
            val now = drivers.flatMap { it.devices.value }.associateBy { it.id }
            return devices.filter { it.kind == DeviceKind.LIGHT && it.state.on != null }.all { was ->
                val c = now[was.id]?.state ?: return@all false
                when (was.state.on) {
                    false -> c.on == false
                    else -> c.on == true &&
                        (was.state.level == null || abs((c.level ?: 0f) - was.state.level!!) < 0.05f) &&
                        (was.state.colorTempK == null || c.colorTempK == was.state.colorTempK)
                }
            }
        }

        suspend fun judge(case: EvalCase): EvalOutcome {
            settle()
            restoreAll()

            // Each case starts a new conversation; follow-ups get theirs from [EvalCase.before].
            assistant.forgetContext()
            for (earlier in case.before) {
                assistant.handle(earlier)
                settle()
            }
            val ready = drivers.map { it.devices.value }

            // What each acceptable answer would do from here, found by running it through the same tools.
            val acceptable = case.acceptable.map { calls ->
                clearLogs()
                calls.filter { it.name !in INFO_TOOLS }.forEach { tools.invoke(it) }
                Expected(effects(), calls.filter { it.name in INFO_TOOLS }, calls.filter { it.name in TV_TOOLS }).also {
                    drivers.zip(ready).forEach { (d, state) -> d.devices.value = state }
                    settle()
                }
            }
            clearLogs()
            val start = System.nanoTime()
            val reply = assistant.handle(case.utterance)
            val millis = (System.nanoTime() - start) / 1_000_000
            settle()
            val gotEffects = effects()
            val gotInfo = infoCalls.toList()

            val madeCalls = reply.actions.map { (call, _) -> call }
            val passed = when {
                case.expectRestored -> restored()
                // An acknowledgement: nothing done and nothing looked up, a reply said.
                case.expectReply -> gotEffects.isEmpty() && gotInfo.isEmpty() && madeCalls.isEmpty() && reply.outcome == AssistantReply.Outcome.REPLIED
                case.expectNothing -> gotEffects.isEmpty() && gotInfo.none { it.name in SCHEDULING_TOOLS }
                else -> acceptable.any { it.effects == gotEffects && infoMatches(it.info, gotInfo) && (it.effects.isNotEmpty() || sameActions(it.acting, madeCalls)) }
            }
            return EvalOutcome(
                case, reply.route, passed, millis,
                got = describe(gotEffects, gotInfo) + if (case.expectRestored && !passed) " (lights not back as they were)" else "",
                expected = when {
                    case.expectRestored -> "every light back as it was"
                    case.expectNothing -> "nothing"
                    else -> acceptable.joinToString("  OR  ") { describe(it.effects, it.info) }
                },
                reply = reply.text,
                stats = if (reply.route == AssistantReply.Route.MODEL) runCatching { llm?.lastStats }.getOrNull() else null,
                gotEffects = gotEffects,
                gotInfo = gotInfo,
                acceptableEffects = acceptable.map { it.effects },
                calls = reply.actions.map { (call, _) -> call },
                outcome = reply.outcome,
            )
        }
    }

    /**
     * Same information tools were used, and every argument the case cares about has the expected
     * value. Alarm, reminder and list calls are compared by what they do instead ([AgendaJudge]).
     */
    private suspend fun World.infoMatches(expected: List<ToolCall>, got: List<ToolCall>): Boolean {
        if (expected.map { it.name }.toSet() != got.map { it.name }.toSet()) return false
        return expected.all { want ->
            got.any { have ->
                have.name == want.name && if (want.name in AGENDA_TOOLS || want.name in KITCHEN_TOOLS) {
                    effect(want) == effect(have)
                } else {
                    want.args.keys.all { key ->
                        val a = want.args.num(key)
                        if (a != null) a == have.args.num(key) else want.args.str(key).equals(have.args.str(key), ignoreCase = true)
                    }
                }
            }
        }
    }

    /**
     * An expected answer that changes nothing from here (the TV is already on, or not muted) cannot be told apart by its
     * effect from doing nothing, or from the opposite action the tool also refuses: then the TV calls must be the same,
     * tool by tool, with the same arguments (text without case). Lights are left to their effect: their tool always
     * sends a command, and a light that cannot do what was asked ("warm white" on a dimmer) changes nothing either way.
     */
    private fun sameActions(expected: List<ToolCall>, got: List<ToolCall>): Boolean {
        val acting = got.filter { it.name in TV_TOOLS }
        if (expected.isEmpty()) return acting.isEmpty()
        return expected.size == acting.size && expected.all { want ->
            acting.any { have ->
                have.name == want.name && want.args.keys.all { key ->
                    val a = want.args.num(key)
                    if (a != null) a == have.args.num(key) else want.args.str(key).equals(have.args.str(key), ignoreCase = true)
                }
            }
        }
    }

    private class Expected(val effects: Set<String>, val info: List<ToolCall>, val acting: List<ToolCall>)

    /** Records commands and imitates their effect on the light and TV snapshot. */
    private class RecordingDriver(override val id: String, private val snapshot: List<Device>) : DeviceDriver {
        override val devices = MutableStateFlow(snapshot)
        override val status = MutableStateFlow(DriverStatus.CONNECTED)
        val log = ArrayList<Pair<String, Command>>()

        fun restore() {
            devices.value = snapshot
        }

        override suspend fun execute(deviceId: String, command: Command) {
            log += deviceId to command
            val target = devices.value.firstOrNull { it.id == deviceId } ?: return
            val ids = setOf(deviceId) + target.memberIds
            devices.value = devices.value.map { if (it.id in ids) apply(it, command) else it }
        }

        private fun apply(d: Device, command: Command): Device {
            val s = d.state
            val level = s.level ?: 0f
            val next = when (command) {
                is Command.SetPower -> s.copy(on = command.on, level = if (command.on && level <= 0f && d.can(Capability.DIM)) 1f else s.level)
                Command.Toggle -> s.copy(on = s.on != true)
                is Command.SetLevel -> s.copy(level = command.level, on = command.level > 0f)
                is Command.AdjustLevel -> (level + command.delta).coerceIn(0f, 1f).let { s.copy(level = it, on = it > 0f) }
                is Command.SetColorTemp -> s.copy(colorTempK = command.kelvin, rgb = null)
                is Command.SetColor -> s.copy(rgb = command.rgb)
                is Command.SetVolume -> s.copy(volume = command.level)
                // The mute key flips the sound of a TV that reports it, as the owner's does (TvTool reads the flag).
                is Command.PressKey -> if (command.key == TvKey.MUTE && s.muted != null) s.copy(muted = !s.muted!!) else s
                else -> s
            }
            return d.copy(state = next)
        }
    }

    companion object {
        private val SCHEDULING_TOOLS = setOf(TimerTool.NAME, AlarmTool.NAME, ReminderTool.NAME, ListTool.NAME)
        private val AGENDA_TOOLS = setOf(AlarmTool.NAME, ReminderTool.NAME, ListTool.NAME)
        private val KITCHEN_TOOLS = setOf("convert_units", "cooking_time", "food_safety")
        private val TV_TOOLS = setOf(TvTool.NAME, TvAppTool.NAME, SearchTvTool.NAME)
        private val INFO_TOOLS = setOf("home_status", TvStatusTool.NAME, "get_time", "get_weather", "get_news") + SCHEDULING_TOOLS + KITCHEN_TOOLS

        /** [SearchTvTool]'s wait for an app to come to the front, in the evaluation (the app's is [SearchTvTool.APP_WAIT_MILLIS]). */
        private const val SEARCH_APP_WAIT_MILLIS = 50L

        /** The kitchen tools with the default Units (metric), deterministic and offline. */
        private val kitchen: List<Tool> = KitchenTools.all()

        /**
         * A command reduced to what the user would notice. Brightness is rounded to
         * tens and white tones to four bands, so 2700 K and 2800 K are both "warm".
         */
        fun signature(command: Command): String = when (command) {
            is Command.SetPower -> if (command.on) "on" else "off"
            Command.Toggle -> "toggle"
            is Command.SetLevel -> if (command.level <= 0f) "off" else "level:${(command.level * 10).roundToInt() * 10}"
            is Command.AdjustLevel -> if (command.delta < 0) "dimmer" else "brighter"
            is Command.SetColorTemp -> "white:" + when {
                command.kelvin <= 3200 -> "warm"
                command.kelvin <= 4400 -> "neutral"
                command.kelvin <= 5700 -> "cool"
                else -> "daylight"
            }
            is Command.SetColor -> "color:%06x".format(command.rgb)
            Command.Activate -> "activate"
            is Command.PressKey -> "key:${command.key}"
            is Command.LaunchApp -> "app:${command.app.lowercase().filter { it.isLetterOrDigit() }}"
            is Command.SetVolume -> "volume:${(command.level * 10).roundToInt() * 10}"
            is Command.AdjustVolume -> if (command.steps < 0) "volume_down" else "volume_up"
            is Command.TypeText -> "text"
            is Command.SearchTv -> "search"
        }

        private fun describe(effects: Set<String>, info: List<ToolCall>): String {
            val parts = effects.sorted().map { it.substringAfter(':') } + info.map { "${it.name}${it.args}" }
            return parts.joinToString(", ").ifEmpty { "nothing" }
        }
    }
}
