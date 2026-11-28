package dev.privateassistant.assistant.eval

import dev.privateassistant.assistant.ReplyInput
import dev.privateassistant.assistant.ReplyStep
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
import dev.privateassistant.core.LightsTool
import dev.privateassistant.core.ListBook
import dev.privateassistant.core.ListTool
import dev.privateassistant.core.ReminderTool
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
import dev.privateassistant.core.WeatherReport
import dev.privateassistant.core.WeatherTool
import dev.privateassistant.core.i18n.Say
import dev.privateassistant.core.jsonArgs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.Serializable
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * The reply writer's evaluation set (docs/MODEL-PLAN.md, "Reply writer"): about 120 requests with the tool
 * calls the assistant would make for them, each run through the **real tools** on [SampleHome], so the
 * results are exactly the messages the app speaks today. Weather has no network here, so its sentences come
 * from [WeatherTool.speak] on fixed forecasts, and the weather service's failure is its own message.
 *
 * The clock is fixed (Wednesday 25 November 2026, 18:00 UTC), so alarms and reminders read the same every run. "What time
 * is it" answers in 12-hour ("It's 6:00 PM."), as the cases were written, whatever Settings → Your home → Units and clock says;
 * alarms and reminders use the default [ClockFormat] (24-hour off the tablet).
 */
object ReplyCases {
    @Serializable
    data class Case(val id: String, val category: String, val request: String, val steps: List<Step>) {
        fun input(names: Collection<String> = SampleHome.devices.map { it.name } + SampleHome.devices.mapNotNull { it.room }.distinct() + TV_APPS) =
            ReplyInput(request, steps.map { ReplyStep(ToolCall(it.tool, jsonArgs(*it.args.map { (k, v) -> k to (v.toLongOrNull() ?: v) }.toTypedArray())), it.ok, it.message) }, names = names)
    }

    @Serializable
    data class Step(val tool: String, val args: Map<String, String>, val ok: Boolean, val message: String)

    val TV_APPS = listOf("Netflix", "YouTube", "Disney+", "Prime Video", "BBC iPlayer")

    private val NOW: LocalDateTime = LocalDateTime.of(2026, 11, 25, 18, 0)
    private val NOW_MILLIS = NOW.toInstant(ZoneOffset.UTC).toEpochMilli()

    private class Spec(val category: String, val request: String, val setup: List<ToolCall>, val calls: List<ToolCall>, val world: (World) -> Unit)

    private class World(scope: CoroutineScope) {
        val lights = Driver("casambi", SampleHome.devices.filter { it.id.startsWith("casambi:") })
        val tv = Driver("androidtv", SampleHome.devices.filter { it.id.startsWith("androidtv:") })
        val home = Home(scope).also { it.addDriver(lights); it.addDriver(tv) }
        val timers = TimerManager(scope, clock = { NOW_MILLIS })
        val agenda = Agenda(scope, timers, clock = { NOW_MILLIS }, zone = { ZoneId.of("UTC") })
        val tools = ToolRegistry(
            listOf(
                LightsTool(home), SceneTool(home), TvTool(home), TvAppTool(home), StatusTool(home), TimerTool(timers, agenda),
                TimeTool({ ClockFormat(ClockStyle.H12) }) { NOW }, AlarmTool(agenda), ReminderTool(agenda), ListTool(ListBook()),
            ),
        )

        suspend fun settle() = withTimeout(5_000) {
            home.devices.first { visible -> visible.associate { it.id to it.state } == (lights.devices.value + tv.devices.value).associate { it.id to it.state } }
        }
    }

    /** Records commands and applies power and level, so a later status reads them; [failing] devices throw. */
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

        fun set(name: String, on: Boolean?, level: Float? = null, app: String? = null) {
            devices.value = devices.value.map { d ->
                if (d.name != name) d else d.copy(state = d.state.copy(on = on, level = level ?: d.state.level, currentApp = app ?: d.state.currentApp))
            }
        }
    }

    // ---- the cases ------------------------------------------------------------------

    private fun c(tool: String, vararg args: Pair<String, Any>) = ToolCall(tool, jsonArgs(*args))
    private fun lights(target: String, vararg args: Pair<String, Any>) = c(LightsTool.NAME, "target" to target, *args)
    private fun tv(action: String, vararg args: Pair<String, Any>) = c(TvTool.NAME, "action" to action, *args)
    private fun timer(seconds: Int) = c(TimerTool.NAME, "action" to "start", "seconds" to seconds)
    private fun alarm(time: String, vararg args: Pair<String, Any>) = c(AlarmTool.NAME, "action" to "set", "time" to time, *args)
    private fun remind(text: String, vararg args: Pair<String, Any>) = c(ReminderTool.NAME, "action" to "add", "text" to text, *args)
    private fun list(action: String, vararg args: Pair<String, Any>) = c(ListTool.NAME, "action" to action, *args)
    private fun scene(name: String) = c(SceneTool.NAME, "scene" to name)
    private fun status(target: String? = null) = if (target == null) c(StatusTool.NAME) else c(StatusTool.NAME, "target" to target)

    private val TV_DOWN: (World) -> Unit = { it.tv.failing["androidtv:main"] = Say.Driver.tvUnreachable() }
    private val TV_OFF: (World) -> Unit = { it.tv.set("TV", on = false) }
    private val HALL_DOWN: (World) -> Unit = { it.lights.failing["casambi:unit:8"] = "The Hallway light isn't responding." }

    private fun specs(): List<Spec> = buildList {
        fun add(category: String, request: String, vararg calls: ToolCall, setup: List<ToolCall> = emptyList(), world: (World) -> Unit = {}) =
            add(Spec(category, request, setup, calls.toList(), world))

        // Single successes: the tool's sentence should mostly stay, lightly smoothed at most.
        add("single", "turn off the kitchen", lights("kitchen", "action" to "off"))
        add("single", "floor lamp on please", lights("floor lamp", "action" to "on"))
        add("single", "set the living room to 40 percent", lights("living room", "brightness" to 40))
        add("single", "make the bedroom warm white", lights("bedroom", "white" to "warm"))
        add("single", "sofa spots to daylight", lights("sofa spots", "white" to "daylight"))
        add("single", "turn the bedside lamp blue", lights("bedside lamp", "color" to "blue"))
        add("single", "dim the dining room a bit", lights("dining room", "brightness_change" to -20))
        add("single", "brighter in the kitchen", lights("kitchen", "brightness_change" to 20))
        add("single", "all the lights off", lights("all", "action" to "off"))
        add("single", "upstairs lights on", lights("upstairs", "action" to "on"))
        add("single", "movie night", scene("Movie Night"))
        add("single", "dinner scene please", scene("Dinner"))
        add("single", "pause the tv", tv("pause"))
        add("single", "turn the volume up", tv("volume_up"))
        add("single", "tv volume to 20", tv("set_volume", "amount" to 20))
        add("single", "switch the tv off", tv("off"))
        add("single", "open youtube", c(TvAppTool.NAME, "app" to "YouTube"))
        add("single", "timer for ten minutes", timer(600))
        add("single", "set a timer for an hour and a half", timer(5400))
        add("single", "wake me up at 6:30 tomorrow", alarm("6:30", "day" to "tomorrow"))
        add("single", "alarm for 7 on friday", alarm("7:00", "day" to "friday"))
        add("single", "remind me in 20 minutes to check the oven", remind("check the oven", "in" to "20 minutes"))
        add("single", "remind me at 9 tomorrow to call mum", remind("call mum", "time" to "9:00", "day" to "tomorrow"))
        add("single", "add milk and eggs to the shopping list", list("add", "list" to "shopping", "items" to "milk and eggs"))
        add("single", "put fix the gate on my to-do list", list("add", "list" to "todo", "items" to "fix the gate"))
        add("single", "take bread off the shopping list", list("remove", "list" to "shopping", "items" to "bread"), setup = listOf(list("add", "list" to "shopping", "items" to "bread")))
        add("single", "cancel my timer", c(TimerTool.NAME, "action" to "cancel"), setup = listOf(timer(300)))
        add("single", "cancel the 7 o'clock alarm", c(AlarmTool.NAME, "action" to "cancel", "time" to "7:00"), setup = listOf(alarm("7:00")))
        add("single", "clear the shopping list", list("clear", "list" to "shopping"), setup = listOf(list("add", "list" to "shopping", "items" to "apples, pears")))
        add("single", "turn on the tv", tv("on"), world = TV_OFF)

        // Two or three results together.
        add("combined", "kitchen off and a timer for ten minutes", lights("kitchen", "action" to "off"), timer(600))
        add("combined", "turn on the floor lamp and the sofa spots", lights("floor lamp", "action" to "on"), lights("sofa spots", "action" to "on"))
        add("combined", "living room to 30 percent and pause the tv", lights("living room", "brightness" to 30), tv("pause"))
        add("combined", "movie night and open netflix", scene("Movie Night"), c(TvAppTool.NAME, "app" to "Netflix"))
        add("combined", "bedroom warm and set an alarm for 6:45", lights("bedroom", "white" to "warm"), alarm("6:45"))
        add("combined", "add butter to the shopping list and remind me at 5 to buy it", list("add", "list" to "shopping", "items" to "butter"), remind("buy butter", "time" to "17:00"))
        add("combined", "everything off downstairs and turn the tv off", lights("downstairs", "action" to "off"), tv("off"))
        add("combined", "hallway on, kitchen off", lights("hallway", "action" to "on"), lights("kitchen", "action" to "off"))
        add("combined", "set timers for 5 and 12 minutes", timer(300), timer(720))
        add("combined", "dim the kitchen and turn the volume down", lights("kitchen", "brightness_change" to -20), tv("volume_down"))
        add("combined", "relax scene, and a reminder in an hour to stretch", scene("Relax"), remind("stretch", "in" to "1 hour"))
        add("combined", "add tea to the shopping list and call the bank to my to-do", list("add", "list" to "shopping", "items" to "tea"), list("add", "list" to "todo", "items" to "call the bank"))
        add("combined", "bedside lamp red and wardrobe off", lights("bedside lamp", "color" to "red"), lights("wardrobe", "action" to "off"))
        add("combined", "turn the tv on and open disney", tv("on"), c(TvAppTool.NAME, "app" to "Disney+"), world = TV_OFF)
        add("combined", "kitchen to 100 percent, dining room to 50", lights("kitchen", "brightness" to 100), lights("dining room", "brightness" to 50))
        add("combined", "lights off, tv off and an alarm for 7", lights("all", "action" to "off"), tv("off"), alarm("7:00"))
        add("combined", "floor lamp cool white and 60 percent", lights("floor lamp", "white" to "cool"), lights("floor lamp", "brightness" to 60))
        add("combined", "remind me at 8 tomorrow to take the bins out and set an alarm for 7:30", remind("take the bins out", "time" to "8:00", "day" to "tomorrow"), alarm("7:30", "day" to "tomorrow"))
        add("combined", "timer for 3 minutes and kitchen on", timer(180), lights("kitchen", "action" to "on"))
        add("combined", "add milk, cheese and apples to the list and dinner scene", list("add", "list" to "shopping", "items" to "milk, cheese and apples"), scene("Dinner"))
        add("combined", "upstairs off and downstairs on", lights("upstairs", "action" to "off"), lights("downstairs", "action" to "on"))
        add("combined", "mute the tv and dim the living room to 10", tv("mute"), lights("living room", "brightness" to 10))
        add("combined", "set an alarm for 6 and a timer for 25 minutes", alarm("6:00"), timer(1500))
        add("combined", "add eggs to the shopping list, I already have milk", list("add", "list" to "shopping", "items" to "eggs and milk"), setup = listOf(list("add", "list" to "shopping", "items" to "milk")))
        add("combined", "hallway off, sofa spots on and tv volume 15", lights("hallway", "action" to "off"), lights("sofa spots", "action" to "on"), tv("set_volume", "amount" to 15))

        // Failures.
        add("failure", "turn on the garage light", lights("garage", "action" to "on"))
        add("failure", "pause the tv", tv("pause"), world = TV_DOWN)
        add("failure", "turn on the tv", tv("on"), world = { TV_OFF(it); TV_DOWN(it) })
        add("failure", "party scene", scene("Party"))
        add("failure", "open photos on the tv", c(TvAppTool.NAME, "app" to "Photos"))
        add("failure", "hallway on", lights("hallway", "action" to "on"), world = HALL_DOWN)
        add("failure", "take bananas off the shopping list", list("remove", "list" to "shopping", "items" to "bananas"))
        add("failure", "remind me in two months to renew the car insurance", remind("renew the car insurance", "in" to "60 days"))
        add("failure", "set an alarm for 5 today", alarm("5:00", "day" to "today"))
        add("failure", "cancel the alarm at 8", c(AlarmTool.NAME, "action" to "cancel", "time" to "8:00"), setup = listOf(alarm("7:00")))
        add("failure", "cancel my reminder about the dentist", c(ReminderTool.NAME, "action" to "cancel", "about" to "dentist"), setup = listOf(remind("call mum", "time" to "20:00")))
        add("failure", "snooze", c(AlarmTool.NAME, "action" to "snooze"))
        add("failure", "turn off the lights", lights("those", "action" to "off"))
        add("failure", "what's the weather", c(WeatherTool.NAME), world = {})
        add("failure", "volume up", tv("volume_up"), world = TV_DOWN)
        add("failure", "lights on in the kitchen", ToolCall(LightsTool.NAME, jsonArgs("target" to "kitchen", "action" to "on")) /* vetoed: see VETOED */)

        // Partly failed.
        add("partial", "turn on the tv and the floor lamp", tv("on"), lights("floor lamp", "action" to "on"), world = { TV_OFF(it); TV_DOWN(it) })
        add("partial", "kitchen off and the garage off", lights("kitchen", "action" to "off"), lights("garage", "action" to "off"))
        add("partial", "movie night and open zattoo", scene("Movie Night"), c(TvAppTool.NAME, "app" to "Zattoo"))
        add("partial", "hallway and kitchen on", lights("hallway", "action" to "on"), lights("kitchen", "action" to "on"), world = HALL_DOWN)
        add("partial", "pause the tv and set a timer for 4 minutes", tv("pause"), timer(240), world = TV_DOWN)
        add("partial", "take milk and bananas off the shopping list", list("remove", "list" to "shopping", "items" to "milk and bananas"), setup = listOf(list("add", "list" to "shopping", "items" to "milk")))
        add("partial", "party scene and dim the living room", scene("Party"), lights("living room", "brightness_change" to -20))
        add("partial", "alarm at 5 today and a timer for 10 minutes", alarm("5:00", "day" to "today"), timer(600))
        add("partial", "bedroom off, attic off", lights("bedroom", "action" to "off"), lights("attic", "action" to "off"))
        add("partial", "turn the tv off and the lights off", tv("off"), lights("all", "action" to "off"), world = TV_DOWN)
        add("partial", "add rice to the shopping list and open photos", list("add", "list" to "shopping", "items" to "rice"), c(TvAppTool.NAME, "app" to "Photos"))
        add("partial", "remind me to call the vet in 3 hours and cancel my dentist reminder", remind("call the vet", "in" to "3 hours"), c(ReminderTool.NAME, "action" to "cancel", "about" to "dentist"))
        add("partial", "living room 50 percent and the hallway on", lights("living room", "brightness" to 50), lights("hallway", "action" to "on"), world = HALL_DOWN)
        add("partial", "open netflix and dim the kitchen", c(TvAppTool.NAME, "app" to "Netflix"), lights("kitchen", "brightness_change" to -20), world = TV_DOWN)
        add("partial", "cancel my timer and set an alarm for 6:15", c(TimerTool.NAME, "action" to "cancel"), alarm("6:15"))

        // Lookups and status.
        add("lookup", "are any lights on?", status())
        add("lookup", "is the kitchen on?", status("kitchen"))
        add("lookup", "is the bedroom light on", status("bedroom"))
        add("lookup", "what's on in the house", status(), world = { it.lights.set("Floor Lamp", true, 0.35f); it.lights.set("Hallway", true, 1f) })
        add("lookup", "is everything off?", status(), world = { w -> SampleHome.devices.filter { it.kind == DeviceKind.LIGHT }.forEach { w.lights.set(it.name, false) }; TV_OFF(w) })
        add("lookup", "is the tv on", status("tv"))
        add("lookup", "is the tv on", status("tv"), world = { it.tv.set("TV", null) })
        add("lookup", "what lights are on", status(), world = { w -> SampleHome.devices.filter { it.kind == DeviceKind.LIGHT }.forEach { w.lights.set(it.name, true, 0.6f) } })
        add("lookup", "what alarms do I have", c(AlarmTool.NAME, "action" to "list"), setup = listOf(alarm("6:30", "day" to "tomorrow"), alarm("8:00", "day" to "saturday"), alarm("7:15", "day" to "monday")))
        add("lookup", "do I have an alarm set", c(AlarmTool.NAME, "action" to "list"), setup = listOf(alarm("7:00")))
        add("lookup", "any alarms?", c(AlarmTool.NAME, "action" to "list"))
        add("lookup", "what are my reminders", c(ReminderTool.NAME, "action" to "list"), setup = listOf(remind("call mum", "time" to "20:00"), remind("water the plants", "time" to "9:00", "day" to "tomorrow")))
        add("lookup", "any reminders", c(ReminderTool.NAME, "action" to "list"))
        add("lookup", "what's on the shopping list", list("read", "list" to "shopping"), setup = listOf(list("add", "list" to "shopping", "items" to "milk, eggs and bread")))
        add("lookup", "read my to-do list", list("read", "list" to "todo"), setup = listOf(list("add", "list" to "todo", "items" to "call the plumber and renew the passport")))
        add("lookup", "what's on the shopping list", list("read", "list" to "shopping"))
        add("lookup", "read the shopping list", list("read", "list" to "shopping"), setup = listOf(list("add", "list" to "shopping", "items" to "milk, eggs, bread, butter, cheese, apples, pears, rice, pasta, tomatoes, onions, garlic")))
        add("lookup", "how long is left on the timer", c(TimerTool.NAME, "action" to "status"), setup = listOf(timer(540)))
        add("lookup", "any timers running", c(TimerTool.NAME, "action" to "status"))
        add("lookup", "what time is it", c(TimeTool.NAME, "what" to "time"))
        add("lookup", "what's the date today", c(TimeTool.NAME, "what" to "date"))
        add("lookup", "what's the weather like", c(WeatherTool.NAME))
        add("lookup", "weather tomorrow", c(WeatherTool.NAME, "day" to "tomorrow"))
        add("lookup", "do I need an umbrella today", c(WeatherTool.NAME))
        add("lookup", "what's the weather in Lisbon", c(WeatherTool.NAME, "location" to "Lisbon"))
        add("lookup", "is the kitchen on and what time is it", status("kitchen"), c(TimeTool.NAME, "what" to "time"))
        add("lookup", "what's the weather and is anything on", c(WeatherTool.NAME), status())

        // Results that ask back.
        add("ask", "set a timer", c(TimerTool.NAME, "action" to "start"))
        add("ask", "set an alarm", c(AlarmTool.NAME, "action" to "set"))
        add("ask", "cancel my alarm", c(AlarmTool.NAME, "action" to "cancel"), setup = listOf(alarm("6:30"), alarm("9:00", "day" to "saturday")))
        add("ask", "cancel my reminder", c(ReminderTool.NAME, "action" to "cancel"), setup = listOf(remind("call mum", "time" to "20:00"), remind("feed the cat", "time" to "21:00")))
        add("ask", "add to the shopping list", list("add", "list" to "shopping"))
        add("ask", "remind me", c(ReminderTool.NAME, "action" to "add"))
        add("ask", "activate the scene", c(SceneTool.NAME))
        add("ask", "open an app on the tv", c(TvAppTool.NAME))
        add("ask", "tv volume", tv("set_volume"))
        add("ask", "kitchen off and set a timer", lights("kitchen", "action" to "off"), c(TimerTool.NAME, "action" to "start"))
        add("ask", "remind me to call the dentist", remind("call the dentist"))
        add("ask", "take something off the to-do list", list("remove", "list" to "todo"))
    }

    /** The veto's message replaces the tool's result for a call it blocked (Assistant.runModel). */
    private val VETOED: String get() = Say.Assistant.whichTarget()

    private val WEATHER_TODAY = WeatherReport(
        "home", "celsius", WeatherNow(7.4, 5.0, 3, 12.0),
        listOf(WeatherDay(LocalDate.of(2026, 11, 25), 3.6, 9.2, 61, 70), WeatherDay(LocalDate.of(2026, 11, 26), 2.0, 8.0, 2, 10)),
    )
    private val WEATHER_LISBON = WEATHER_TODAY.copy(place = "Lisbon", now = WeatherNow(16.0, 16.0, 1, 8.0), days = listOf(WeatherDay(LocalDate.of(2026, 11, 25), 12.0, 18.0, 1, 0)))

    private fun weather(call: ToolCall, failing: Boolean): ToolResult = when {
        failing -> ToolResult(false, Say.Weather.unreachable())
        call.args["location"] != null -> ToolResult(true, WeatherTool.speak(WEATHER_LISBON, tomorrow = false))
        else -> ToolResult(true, WeatherTool.speak(WEATHER_TODAY, tomorrow = (call.args["day"]?.toString()?.contains("tomorrow") == true)))
    }

    /** Builds every case by running its calls on a fresh sample home. */
    fun build(): List<Case> = specs().mapIndexed { i, spec ->
        runBlocking {
            val scope = CoroutineScope(coroutineContext + SupervisorJob())
            try {
                val w = World(scope)
                w.settle()
                spec.world(w)
                w.settle()
                for (call in spec.setup) w.tools.invoke(call)
                w.settle()
                val steps = spec.calls.map { call ->
                    val result = when {
                        call.name == WeatherTool.NAME -> weather(call, failing = spec.category == "failure")
                        // The timer tool reads the wall clock for what is left, not the fixed one: its sentence for 9 minutes.
                        call.name == TimerTool.NAME && call.args["action"]?.toString() == "\"status\"" && spec.setup.isNotEmpty() ->
                            ToolResult(true, "${TimerManager.speakDuration(540)} left.")
                        spec.category == "failure" && spec.request == "lights on in the kitchen" -> ToolResult(false, VETOED)
                        else -> w.tools.invoke(call)
                    }
                    w.settle()
                    Step(call.name, call.args.mapValues { (_, v) -> v.toString().trim('"') }, result.ok, result.message)
                }
                Case("%03d".format(i + 1), spec.category, spec.request, steps)
            } finally {
                scope.cancel()
            }
        }
    }
}
