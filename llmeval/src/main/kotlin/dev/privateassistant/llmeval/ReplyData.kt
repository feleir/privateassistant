package dev.privateassistant.llmeval

import dev.privateassistant.assistant.Assistant
import dev.privateassistant.assistant.Article
import dev.privateassistant.assistant.LookupGuard
import dev.privateassistant.assistant.ModelLookupAnswerer
import dev.privateassistant.assistant.ModelReplyWriter
import dev.privateassistant.assistant.ReplyGuard
import dev.privateassistant.assistant.ReplyInput
import dev.privateassistant.assistant.ReplyStep
import dev.privateassistant.assistant.eval.ReplyCases
import dev.privateassistant.core.Agenda
import dev.privateassistant.core.AlarmTool
import dev.privateassistant.core.ClockFormat
import dev.privateassistant.core.ClockStyle
import dev.privateassistant.core.Command
import dev.privateassistant.core.CommandException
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
import dev.privateassistant.core.Playback
import dev.privateassistant.core.ReminderTool
import dev.privateassistant.core.Routine
import dev.privateassistant.core.RoutineEngine
import dev.privateassistant.core.RunRoutineTool
import dev.privateassistant.core.SceneTool
import dev.privateassistant.core.StatusTool
import dev.privateassistant.core.TimeTool
import dev.privateassistant.core.TimerManager
import dev.privateassistant.core.TimerTool
import dev.privateassistant.core.ToolCall
import dev.privateassistant.core.ToolRegistry
import dev.privateassistant.core.ToolResult
import dev.privateassistant.core.TvAppTool
import dev.privateassistant.core.TvTool
import dev.privateassistant.core.WeatherDay
import dev.privateassistant.core.WeatherNow
import dev.privateassistant.core.WeatherProvider
import dev.privateassistant.core.WeatherReport
import dev.privateassistant.core.WeatherTool
import dev.privateassistant.core.jsonArgs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.random.Random

/**
 * Data for fine-tuning the talker (docs/TALKER.md) on replies: what [ModelReplyWriter] is handed, built like
 * [ReplyCases] (the real tools' results) but on [TrainingData]'s random homes, with its requests, plus failures,
 * questions back, lists, status and combinations of two or three requests. Targets are written elsewhere
 * (finetune/talker_targets.py) and kept only when [ReplyGuard] passes them ([checkReplies]).
 *
 * The evaluation's requests ([ReplyCases]) are held out: a generated request equal to one of them is dropped,
 * and [TrainingData] never uses the sample home's names.
 */
object ReplyData {
    @Serializable
    data class Step(val tool: String, val args: Map<String, String>, val ok: Boolean, val message: String)

    @Serializable
    data class Case(
        val id: String, val category: String, val request: String, val steps: List<Step>, val names: List<String>,
        /** The tools' own sentences ([ReplyInput.template]). */
        val template: String = "",
        /** What the model reads: [ModelReplyWriter.render]. */
        val prompt: String = "",
        val candidates: List<String> = emptyList(),
        /** For each candidate, as the app would speak it (cleaned and tidied), and the guard's problems. */
        val spoken: List<String> = emptyList(),
        val problems: List<List<String>> = emptyList(),
    ) {
        fun input() = ReplyInput(request, steps.map { s -> ReplyStep(ToolCall(s.tool, jsonArgs(*s.args.map { (k, v) -> k to (v.toLongOrNull() ?: v) }.toTypedArray())), s.ok, s.message) }, names = names)
    }

    private val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }

    private const val VETOED = "I'm not sure which lights or scene you mean. Please say the name."

    private class World(devices: List<Device>, config: HomeConfig, routines: List<String>, val now: LocalDateTime, private val random: Random) : AutoCloseable {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val drivers = devices.groupBy { it.id.substringBefore(':') }.map { (id, list) -> Driver(id, list) }
        val home = Home(scope, config).also { h -> drivers.forEach(h::addDriver) }
        private val millis = now.toInstant(ZoneOffset.UTC).toEpochMilli()
        val timers = TimerManager(scope, clock = { millis })
        val agenda = Agenda(scope, timers, clock = { millis }, zone = { ZoneId.of("UTC") })
        private var registry: ToolRegistry? = null
        private val routineEngine = RoutineEngine(scope) { call -> registry?.invoke(call) ?: ToolResult(false, "Not ready.") }
        val tools = ToolRegistry(
            listOf(
                LightsTool(home), SceneTool(home), TvTool(home), TvAppTool(home), StatusTool(home), TimerTool(timers),
                // 12-hour, as the data was made before the Clock setting (core/ClockFormat.kt).
                TimeTool({ ClockFormat(ClockStyle.H12) }) { now }, WeatherTool(home, WeatherProvider(HttpFetcher { "" })),
                RunRoutineTool(routineEngine) { routines.map { Routine(id = it.lowercase().replace(' ', '-'), name = it) } },
                AlarmTool(agenda), ReminderTool(agenda), ListTool(ListBook()),
            ) + KitchenTools.all(),
        ).also { registry = it }

        init {
            runBlocking { withTimeout(5000) { home.devices.first { it.size == devices.size } } }
        }

        suspend fun settle() = withTimeout(5_000) {
            home.devices.first { visible -> visible.associate { it.id to it.state } == drivers.flatMap { it.devices.value }.associate { it.id to it.state } }
        }

        fun weather(call: ToolCall): ToolResult {
            if (random.nextInt(6) == 0) return ToolResult(false, "I can't reach the weather service.")
            val location = call.args["location"]?.toString()?.trim('"')
            val date = now.toLocalDate()
            val code = listOf(0, 1, 2, 3, 45, 51, 61, 63, 71, 80, 95).random(random)
            val t = random.nextInt(-5, 33).toDouble()
            val min = t - random.nextInt(1, 7)
            val max = t + random.nextInt(1, 6)
            val rain = if (random.nextBoolean()) random.nextInt(0, 100) else null
            val report = WeatherReport(
                location ?: "home", "celsius", WeatherNow(t, t - 1, code, random.nextInt(0, 40).toDouble()),
                listOf(WeatherDay(date, min, max, code, rain), WeatherDay(date.plusDays(1), min + random.nextInt(-3, 4), max + random.nextInt(-3, 4), listOf(0, 1, 2, 3, 61, 80).random(random), if (random.nextBoolean()) random.nextInt(0, 100) else null)),
            )
            return ToolResult(true, WeatherTool.speak(report, tomorrow = call.args["day"]?.toString()?.contains("tomorrow") == true))
        }

        suspend fun run(call: ToolCall): ToolResult = when (call.name) {
            WeatherTool.NAME -> weather(call)
            else -> tools.invoke(call)
        }.also { settle() }

        override fun close() = scope.cancel()
    }

    /** Applies power and level like [ReplyCases]' driver, so later status calls read them; [failing] devices throw. */
    private class Driver(override val id: String, initial: List<Device>) : DeviceDriver {
        override val devices = MutableStateFlow(initial)
        override val status = MutableStateFlow(DriverStatus.CONNECTED)
        val failing = HashMap<String, String>()

        override suspend fun execute(deviceId: String, command: Command) {
            failing[deviceId]?.let { throw CommandException(it) }
            devices.value = devices.value.map { d ->
                if (d.id != deviceId) d else when (command) {
                    is Command.SetPower -> d.copy(state = d.state.copy(on = command.on))
                    is Command.SetLevel -> d.copy(state = d.state.copy(on = command.level > 0f, level = command.level))
                    else -> d
                }
            }
        }
    }

    private fun c(tool: String, vararg args: Pair<String, Any>) = ToolCall(tool, jsonArgs(*args))

    private val chores = listOf(
        "call the plumber", "book the car service", "pay the gas bill", "water the plants", "feed the cat", "walk the dog", "renew the passport",
        "take the bins out", "pick up the dry cleaning", "phone grandma", "buy a birthday card", "return the library books", "defrost the freezer",
        "clean the oven", "change the bed sheets", "order more coffee", "check the tyre pressure", "post the parcel", "email the school",
        "move the car", "charge the drill", "fix the shed door", "collect the prescription", "send the invoice", "book a haircut",
    )
    private val groceries = listOf(
        "milk", "eggs", "bread", "butter", "cheese", "apples", "bananas", "pears", "rice", "pasta", "tomatoes", "onions", "garlic", "yoghurt",
        "coffee", "tea", "flour", "sugar", "olive oil", "carrots", "potatoes", "lemons", "oranges", "chicken", "salmon", "spinach", "peppers",
        "mushrooms", "oat milk", "cereal", "honey", "jam", "crisps", "biscuits", "washing up liquid", "toilet roll", "bin bags", "ketchup",
    )
    private val days = listOf("today", "tomorrow", "monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday")

    private fun time(random: Random): String = "%d:%02d".format(random.nextInt(5, 23), listOf(0, 0, 15, 30, 45, 10, 20, 40, 50).random(random))

    /** Alarms, reminders, list items and a timer already there, so lists, cancels and status say something. */
    private suspend fun setUp(w: World, random: Random) {
        repeat(if (random.nextInt(3) == 0) 0 else random.nextInt(0, 4)) {
            w.tools.invoke(c(AlarmTool.NAME, "action" to "set", "time" to time(random), "day" to days.drop(1).random(random)))
        }
        repeat(if (random.nextInt(3) == 0) 0 else random.nextInt(0, 3)) {
            val args = mutableListOf<Pair<String, Any>>("action" to "add", "text" to chores.random(random))
            if (random.nextBoolean()) args += "time" to time(random) else args += "in" to "${random.nextInt(1, 6)} hours"
            if (random.nextBoolean()) args += "day" to "tomorrow"
            w.tools.invoke(c(ReminderTool.NAME, *args.toTypedArray()))
        }
        for (list in listOf("shopping", "todo")) {
            if (random.nextInt(3) == 0) continue
            val items = (if (list == "shopping") groceries else chores).shuffled(random).take(random.nextInt(1, 7))
            w.tools.invoke(c(ListTool.NAME, "action" to "add", "list" to list, "items" to items.joinToString(", ")))
        }
        if (random.nextInt(3) == 0) w.tools.invoke(c(TimerTool.NAME, "action" to "start", "seconds" to listOf(60, 180, 300, 540, 600, 900, 1200, 1800, 3600).random(random)))
    }

    /** Requests whose result asks back, as the tools word them when an argument is missing. */
    private fun asks(random: Random, scenes: Boolean): List<Pair<String, ToolCall>> = listOf(
        listOf("set a timer", "start a timer", "timer please", "can you set a timer") to c(TimerTool.NAME, "action" to "start"),
        listOf("set an alarm", "wake me up", "alarm please", "I need an alarm") to c(AlarmTool.NAME, "action" to "set"),
        listOf("cancel my alarm", "delete the alarm", "turn off my alarm", "get rid of my alarm") to c(AlarmTool.NAME, "action" to "cancel"),
        listOf("cancel my reminder", "delete a reminder", "remove my reminder") to c(ReminderTool.NAME, "action" to "cancel"),
        listOf("add something to the shopping list", "put something on the list", "add to my shopping") to c(ListTool.NAME, "action" to "add", "list" to "shopping"),
        listOf("add to my to-do list", "put something on my to do list") to c(ListTool.NAME, "action" to "add", "list" to "todo"),
        listOf("take something off the shopping list", "remove an item from the shopping list") to c(ListTool.NAME, "action" to "remove", "list" to "shopping"),
        listOf("remind me", "set a reminder", "I need a reminder") to c(ReminderTool.NAME, "action" to "add"),
        listOf("remind me to ${chores.random(random)}", "don't let me forget to ${chores.random(random)}") to c(ReminderTool.NAME, "action" to "add", "text" to chores.random(random)),
        listOf("put a scene on", "scene please", "turn on a scene") to c(SceneTool.NAME),
        listOf("open an app", "launch something on the tv", "open the app on the telly") to c(TvAppTool.NAME),
        listOf("change the volume", "tv volume", "set the volume") to c(TvTool.NAME, "action" to "set_volume"),
        listOf("convert that", "how many is that in grams") to c("convert_units"),
        listOf("how long do I cook it", "cooking time please") to c("cooking_time"),
    ).filter { scenes || it.second.name != SceneTool.NAME }.map { (says, call) -> says.random(random) to call }

    private val joiners = listOf(" and ", ", ", " and ", " then ", ", and ", " and also ")

    /**
     * Writes [count] reply cases to [out] (one JSON object per line), from [seed]. Returns counts per category.
     */
    fun generate(count: Int, seed: Int, out: File): Map<String, Int> {
        val random = Random(seed)
        val gen = TrainingData(random)
        val heldOut = ReplyCases.build().map { TrainingData.normalise(it.request) }.toSet()
        val counts = HashMap<String, Int>()
        var dropped = 0
        val seen = HashSet<String>()
        out.parentFile?.mkdirs()
        out.bufferedWriter().use { writer ->
            var written = 0
            while (written < count) {
                val (devices0, config) = gen.home()
                val routines = gen.homeRoutines
                val apps = gen.homeApps
                // TV states the status tool can describe: playing, paused, muted, unreachable.
                val devices = devices0.map { d ->
                    if (d.kind != DeviceKind.TV) d else when (random.nextInt(6)) {
                        0 -> d.copy(state = d.state.copy(on = null))
                        1 -> d.copy(state = d.state.copy(on = true, playback = Playback.PLAYING, mediaApp = d.state.currentApp, mediaTitle = listOf(null, "The Crown", "Bluey", "the news", "Planet Earth").random(random)))
                        2 -> d.copy(state = d.state.copy(on = true, playback = Playback.PAUSED, mediaApp = d.state.currentApp, muted = random.nextBoolean()))
                        else -> d
                    }
                }
                val names = (devices.map { it.name } + devices.mapNotNull { it.room } + apps).distinct()
                val examples = gen.examples(devices, config, routines, apps).filter { ex -> ex.calls.isNotEmpty() && ex.history.isEmpty() && ex.calls.none { it.name == "get_news" } }
                if (examples.isEmpty()) continue
                val scenes = devices.any { it.kind == DeviceKind.SCENE }
                val pool = ArrayList<Pair<String, List<ToolCall>>>()
                examples.shuffled(random).take(18).forEach { pool += it.say to it.calls }
                asks(random, scenes).shuffled(random).take(3).forEach { (say, call) -> pool += say to listOf(call) }
                // Two or three requests said together.
                repeat(8) {
                    val parts = examples.shuffled(random).take(if (random.nextInt(4) == 0) 3 else 2).filter { it.calls.size <= 2 }
                    if (parts.size < 2) return@repeat
                    val askPart = if (random.nextInt(6) == 0) asks(random, scenes).random(random) else null
                    val says = parts.map { it.say } + listOfNotNull(askPart?.first)
                    val calls = parts.flatMap { it.calls } + listOfNotNull(askPart?.second)
                    if (calls.size > 3) return@repeat
                    pool += says.drop(1).fold(says.first()) { acc, s -> acc + joiners.random(random) + s } to calls
                }
                val now = LocalDateTime.of(2026, random.nextInt(1, 13), random.nextInt(1, 29), random.nextInt(6, 23), random.nextInt(0, 60))
                World(devices, config, routines, now, random).use { w ->
                    runBlocking {
                        setUp(w, random)
                        // Failing lights and an unreachable TV, as the drivers report them.
                        val lights = devices.filter { it.kind == DeviceKind.LIGHT }
                        if (random.nextInt(4) == 0) lights.shuffled(random).take(random.nextInt(1, 3)).forEach { d ->
                            w.drivers.first { it.id == d.id.substringBefore(':') }.failing[d.id] = listOf("The ${d.name} light isn't responding.", "${d.name} isn't responding.", "The ${d.name} light is offline.").random(random)
                        }
                        if (random.nextInt(5) == 0) devices.filter { it.kind == DeviceKind.TV }.forEach { d ->
                            w.drivers.first { it.id == d.id.substringBefore(':') }.failing[d.id] = "The TV isn't reachable."
                        }
                        w.settle()
                    }
                    for ((say, calls) in pool.shuffled(random)) {
                        if (written >= count) break
                        val key = TrainingData.normalise(say)
                        if (key in heldOut) { dropped++; continue }
                        if (!seen.add(key + "|" + calls.joinToString { it.name + it.args })) continue
                        val steps = runBlocking {
                            calls.map { call ->
                                val r = if (call.name == LightsTool.NAME && random.nextInt(40) == 0) ToolResult(false, VETOED) else w.run(call)
                                Step(call.name, call.args.mapValues { (_, v) -> v.toString().trim('"') }, r.ok, r.message)
                            }
                        }
                        val category = when {
                            steps.any { !it.ok && '?' in it.message } -> "ask"
                            steps.all { !it.ok } -> "failure"
                            steps.any { !it.ok } -> "partial"
                            steps.all { lookup(it) } -> "lookup"
                            steps.size > 1 -> "combined"
                            else -> "single"
                        }
                        val case = Case("r%05d".format(written + 1), category, say, steps, names)
                        val input = case.input()
                        writer.write(json.encodeToString(case.copy(template = input.template, prompt = ModelReplyWriter.render(input))))
                        writer.newLine()
                        counts.merge(category, 1, Int::plus)
                        written++
                    }
                }
            }
        }
        counts["(dropped: an evaluation request)"] = dropped
        return counts
    }

    /** A result that reports something rather than doing it: status, time, weather, kitchen answers, lists read out. */
    private fun lookup(s: Step) = s.tool in setOf(StatusTool.NAME, TimeTool.NAME, WeatherTool.NAME, "convert_units", "cooking_time", "food_safety") ||
        s.args["action"] in setOf("list", "read", "status")

    /**
     * Scores written replies: reads [Case]s with [Case.candidates] and writes them back with each candidate as the
     * app would speak it ([ModelReplyWriter.clean], [Assistant.tidy]) and every problem [ReplyGuard] finds in it.
     */
    fun checkReplies(input: File, out: File) {
        var n = 0
        var pass = 0
        var all = 0
        out.bufferedWriter().use { w ->
            input.forEachLine { line ->
                if (line.isBlank()) return@forEachLine
                val case = json.decodeFromString<Case>(line)
                val inp = case.input()
                val spoken = case.candidates.map { Assistant.tidy(ModelReplyWriter.clean(it)) }
                val problems = spoken.map { ReplyGuard.problems(it, inp) }
                all += spoken.size
                pass += problems.count { it.isEmpty() }
                n++
                w.write(json.encodeToString(case.copy(template = inp.template, prompt = ModelReplyWriter.render(inp), spoken = spoken, problems = problems)))
                w.newLine()
            }
        }
        System.err.println("checked $n cases, $all candidates, $pass pass the guard")
    }

    @Serializable
    data class Lookup(
        val id: String, val question: String, val title: String, val extract: String,
        val candidates: List<String> = emptyList(),
        /** The text the model reads ([ModelLookupAnswerer.request]). */
        val prompt: String = "",
        /** Per candidate: "decline", "pass", or the guard's problem. */
        val verdicts: List<String> = emptyList(),
        val cleaned: List<String> = emptyList(),
        val meta: Map<String, String> = emptyMap(),
    )

    /**
     * Scores looked-up answers as [ModelLookupAnswerer] does: [LookupGuard.clean], then a decline or [LookupGuard.check]
     * against the text the model reads (the summary cut by [ModelLookupAnswerer.shorten], stricter than the app,
     * which checks against the whole summary).
     */
    fun checkLookups(input: File, out: File) {
        var n = 0
        out.bufferedWriter().use { w ->
            input.forEachLine { line ->
                if (line.isBlank()) return@forEachLine
                val l = json.decodeFromString<Lookup>(line)
                val article = Article(l.title, ModelLookupAnswerer.shorten(l.extract))
                val cleaned = l.candidates.map { LookupGuard.clean(it) }
                val verdicts = cleaned.map { t -> if (LookupGuard.declines(t)) "decline" else LookupGuard.check(t, l.question, article) ?: "pass" }
                w.write(json.encodeToString(l.copy(prompt = ModelLookupAnswerer.request(l.question, article), cleaned = cleaned, verdicts = verdicts)))
                w.newLine()
                n++
            }
        }
        System.err.println("checked $n lookups")
    }
}
