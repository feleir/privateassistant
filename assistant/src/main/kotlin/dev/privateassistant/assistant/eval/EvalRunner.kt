package dev.privateassistant.assistant.eval

import dev.privateassistant.assistant.Assistant
import dev.privateassistant.assistant.AssistantReply
import dev.privateassistant.assistant.LlmEngine
import dev.privateassistant.core.Agenda
import dev.privateassistant.core.AlarmTool
import dev.privateassistant.core.Command
import dev.privateassistant.core.Device
import dev.privateassistant.core.DeviceDriver
import dev.privateassistant.core.DriverStatus
import dev.privateassistant.core.Home
import dev.privateassistant.core.HomeConfig
import dev.privateassistant.core.HttpFetcher
import dev.privateassistant.core.LightsTool
import dev.privateassistant.core.ListBook
import dev.privateassistant.core.ListTool
import dev.privateassistant.core.NewsProvider
import dev.privateassistant.core.NewsTool
import dev.privateassistant.core.ReminderTool
import dev.privateassistant.core.SceneTool
import dev.privateassistant.core.StatusTool
import dev.privateassistant.core.TimeTool
import dev.privateassistant.core.TimerManager
import dev.privateassistant.core.TimerTool
import dev.privateassistant.core.Tool
import dev.privateassistant.core.ToolCall
import dev.privateassistant.core.ToolRegistry
import dev.privateassistant.core.ToolResult
import dev.privateassistant.core.TvAppTool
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
)

/**
 * Runs evaluation cases against a copy of the home.
 *
 * Nothing real is touched: devices are snapshots behind a driver that only
 * records commands, and weather, news and timers are stand-ins that record
 * their calls. Lights are judged by their effect (which devices received what),
 * so "kitchen", "the kitchen lights" and the Kitchen group count as the same
 * answer when they reach the same lights.
 */
class EvalRunner(private val devices: List<Device>, private val config: HomeConfig = HomeConfig(), private val llm: LlmEngine? = null) {

    suspend fun run(cases: List<EvalCase>, onProgress: (done: Int, total: Int) -> Unit = { _, _ -> }): EvalReport = coroutineScope {
        val scope = CoroutineScope(coroutineContext + Job(coroutineContext[Job]))
        try {
            val world = World(scope)
            var warmUpMillis: Long? = null
            if (llm?.isAvailable == true) {
                // Loading the model takes seconds and would otherwise be charged to the first case.
                val start = System.nanoTime()
                runCatching { llm.newSession("You are a test.", emptyList()).use { it.send("Say ok.") } }
                warmUpMillis = (System.nanoTime() - start) / 1_000_000
            }
            val outcomes = ArrayList<EvalOutcome>()
            for ((index, case) in cases.withIndex()) {
                outcomes += world.judge(case)
                onProgress(index + 1, cases.size)
            }
            EvalReport(outcomes, modelUsed = llm?.isAvailable == true, warmUpMillis = warmUpMillis)
        } finally {
            scope.cancel()
        }
    }

    private inner class World(scope: CoroutineScope) {
        val driverIds = devices.map { it.id.substringBefore(':') }.distinct()
        val drivers = driverIds.map { id -> RecordingDriver(id, devices.filter { it.id.startsWith("$id:") }) }
        val home = Home(scope, config).also { h -> drivers.forEach(h::addDriver) }
        val infoCalls = ArrayList<ToolCall>()
        val tools: ToolRegistry
        val assistant: Assistant

        init {
            val noHttp = HttpFetcher { "" }
            fun stub(real: Tool, message: String) = object : Tool {
                override val spec = real.spec
                override suspend fun invoke(args: JsonObject): ToolResult {
                    infoCalls += ToolCall(spec.name, args)
                    return ToolResult(true, message)
                }
            }
            tools = ToolRegistry(
                listOf(
                    LightsTool(home), SceneTool(home), TvTool(home), TvAppTool(home),
                    stub(StatusTool(home), "The kitchen lights are on."),
                    stub(TimerTool(TimerManager(scope)), "Timer set."),
                    stub(TimeTool(), "It's 7:05 PM."),
                    stub(WeatherTool(home, WeatherProvider(noHttp)), "It's 12 degrees and cloudy."),
                    stub(NewsTool(home, NewsProvider(noHttp)), "Here are the headlines."),
                    // Alarms, reminders and lists: judged by the call and its arguments, like the information tools.
                    stub(AlarmTool(Agenda(scope, TimerManager(scope))), "Alarm set."),
                    stub(ReminderTool(Agenda(scope, TimerManager(scope))), "Reminder set."),
                    stub(ListTool(ListBook()), "Done."),
                ),
            )
            assistant = Assistant(home, tools, llm)
        }

        fun reset() {
            drivers.forEach { it.log.clear() }
            infoCalls.clear()
        }

        fun effects(): Set<String> = drivers.flatMap { d -> d.log.map { (id, command) -> "$id ${signature(command)}" } }.toSet()

        suspend fun judge(case: EvalCase): EvalOutcome {
            withTimeoutOrNull(5000) { home.devices.first { it.size == devices.size } }

            // What each acceptable answer would do, found by running it through the same tools.
            val acceptable = case.acceptable.map { calls ->
                reset()
                calls.filter { it.name !in INFO_TOOLS }.forEach { tools.invoke(it) }
                Expected(effects(), calls.filter { it.name in INFO_TOOLS })
            }

            reset()
            val start = System.nanoTime()
            val reply = assistant.handle(case.utterance)
            val millis = (System.nanoTime() - start) / 1_000_000
            val gotEffects = effects()
            val gotInfo = infoCalls.toList()

            val passed = if (case.expectNothing) {
                gotEffects.isEmpty() && gotInfo.none { it.name in SCHEDULING_TOOLS }
            } else {
                acceptable.any { it.effects == gotEffects && infoMatches(it.info, gotInfo) }
            }
            return EvalOutcome(
                case, reply.route, passed, millis,
                got = describe(gotEffects, gotInfo),
                expected = if (case.expectNothing) "nothing" else acceptable.joinToString("  OR  ") { describe(it.effects, it.info) },
                reply = reply.text,
            )
        }
    }

    private class Expected(val effects: Set<String>, val info: List<ToolCall>)

    private class RecordingDriver(override val id: String, snapshot: List<Device>) : DeviceDriver {
        override val devices = MutableStateFlow(snapshot)
        override val status = MutableStateFlow(DriverStatus.CONNECTED)
        val log = ArrayList<Pair<String, Command>>()
        override suspend fun execute(deviceId: String, command: Command) {
            log += deviceId to command
        }
    }

    companion object {
        private val SCHEDULING_TOOLS = setOf(TimerTool.NAME, AlarmTool.NAME, ReminderTool.NAME, ListTool.NAME)
        private val INFO_TOOLS = setOf("home_status", "get_time", "get_weather", "get_news") + SCHEDULING_TOOLS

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
        }

        /** Same information tools were used, and every argument the case cares about has the expected value. */
        private fun infoMatches(expected: List<ToolCall>, got: List<ToolCall>): Boolean {
            if (expected.map { it.name }.toSet() != got.map { it.name }.toSet()) return false
            return expected.all { want ->
                got.any { have ->
                    have.name == want.name && want.args.keys.all { key ->
                        val a = want.args.num(key)
                        if (a != null) a == have.args.num(key) else want.args.str(key).equals(have.args.str(key), ignoreCase = true)
                    }
                }
            }
        }

        private fun describe(effects: Set<String>, info: List<ToolCall>): String {
            val parts = effects.sorted().map { it.substringAfter(':') } + info.map { "${it.name}${it.args}" }
            return parts.joinToString(", ").ifEmpty { "nothing" }
        }
    }
}
