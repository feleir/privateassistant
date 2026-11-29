package dev.privateassistant.assistant

import dev.privateassistant.core.Agenda
import dev.privateassistant.core.AlarmTool
import dev.privateassistant.core.Home
import dev.privateassistant.core.HomeConfig
import dev.privateassistant.core.HttpFetcher
import dev.privateassistant.core.LightsTool
import dev.privateassistant.core.ListBook
import dev.privateassistant.core.ListTool
import dev.privateassistant.core.NewsProvider
import dev.privateassistant.core.NewsTool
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
import dev.privateassistant.core.ToolResult
import dev.privateassistant.core.ToolSpec
import dev.privateassistant.core.TvAppTool
import dev.privateassistant.core.TvTool
import dev.privateassistant.core.WeatherProvider
import dev.privateassistant.core.WeatherTool
import dev.privateassistant.core.jsonArgs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.runTest
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CompactFormatTest {
    private fun specs(scope: CoroutineScope): List<ToolSpec> {
        val home = Home(scope, HomeConfig())
        val agenda = Agenda(scope, TimerManager(scope))
        val noHttp = HttpFetcher { "" }
        return listOf(
            LightsTool(home).spec, SceneTool(home).spec, TvTool(home).spec, TvAppTool(home).spec, StatusTool(home).spec,
            TimerTool(TimerManager(scope)).spec, TimeTool().spec, WeatherTool(home, WeatherProvider(noHttp)).spec,
            NewsTool(home, NewsProvider(noHttp)).spec, RunRoutineTool(RoutineEngine(scope) { ToolResult(true, "") }).spec,
            AlarmTool(agenda).spec, ReminderTool(agenda).spec, ListTool(ListBook()).spec,
        )
    }

    private fun roundTrip(calls: List<ToolCall>, specs: List<ToolSpec>) {
        val text = CompactFormat.write(calls, specs)
        assertTrue(text != null, "no line for $calls")
        assertEquals(CompactCalls.Parsed.Calls(calls), CompactCalls.parse(text, specs), text)
    }

    @Test
    fun writtenLinesParseBackToTheSameCalls() = runTest {
        val s = specs(backgroundScope)
        roundTrip(listOf(ToolCall("control_lights", jsonArgs("target" to "Living Room", "action" to "off"))), s)
        roundTrip(listOf(ToolCall("control_lights", jsonArgs("target" to "Hob Spots", "brightness_change" to -25))), s)
        roundTrip(listOf(ToolCall("control_lights", jsonArgs("target" to "all", "white" to "warm", "brightness" to 40))), s)
        roundTrip(listOf(ToolCall("activate_scene", jsonArgs("scene" to "Movie Time"))), s)
        roundTrip(listOf(ToolCall("control_tv", jsonArgs("action" to "volume_up", "amount" to 5))), s)
        roundTrip(listOf(ToolCall("open_tv_app", jsonArgs("app" to "Disney Plus"))), s)
        roundTrip(listOf(ToolCall("home_status", jsonArgs())), s)
        roundTrip(listOf(ToolCall("get_weather", jsonArgs("day" to "tomorrow", "location" to "New York"))), s)
        roundTrip(listOf(ToolCall("alarm", jsonArgs("action" to "set", "time" to "half past six", "repeat" to "weekdays"))), s)
        roundTrip(listOf(ToolCall("reminder", jsonArgs("action" to "add", "text" to "call mum", "in" to "20 minutes"))), s)
        roundTrip(listOf(ToolCall("lists", jsonArgs("action" to "add", "list" to "todo", "items" to "fix the gate and paint the shed"))), s)
        roundTrip(listOf(ToolCall("run_routine", jsonArgs("name" to "Goodnight"))), s)
        // Several calls, one per line.
        roundTrip(listOf(
            ToolCall("control_lights", jsonArgs("target" to "Kitchen", "action" to "off")),
            ToolCall("timer", jsonArgs("action" to "start", "seconds" to 600, "label" to "pasta")),
        ), s)
    }

    @Test
    fun argumentsAreWrittenInTheSchemasOrderWithCanonicalEnums() = runTest {
        val s = specs(backgroundScope)
        val line = CompactFormat.line(ToolCall("control_lights", jsonArgs("brightness" to 30, "target" to "Desk Lamp", "action" to "ON")), s)
        assertEquals("control_lights target=\"Desk Lamp\" action=on brightness=30", line)
    }

    @Test
    fun callsThatWouldNotParseBackHaveNoLine() = runTest {
        val s = specs(backgroundScope)
        assertNull(CompactFormat.line(ToolCall("dim_lights", jsonArgs("target" to "Hall")), s))
        assertNull(CompactFormat.line(ToolCall("control_lights", jsonArgs("target" to "Hall", "glow" to "yes")), s))
        assertNull(CompactFormat.line(ToolCall("control_lights", jsonArgs("target" to "Hall", "action" to "dim")), s))
        assertNull(CompactFormat.line(ToolCall("reminder", jsonArgs("action" to "add", "text" to "say \"hi\" to Ann")), s))
        assertNull(CompactFormat.line(ToolCall("reminder", jsonArgs("action" to "add", "text" to "buy milk; eggs")), s))
        assertNull(CompactFormat.line(ToolCall("reminder", jsonArgs("action" to "add", "text" to "set x=1 on it")), s))
        assertNull(CompactFormat.write(emptyList(), s))
    }

    @Test
    fun randomCallsRoundTrip() = runTest {
        val s = specs(backgroundScope)
        val random = Random(3)
        val words = listOf("Kitchen", "Bay Window Lamp", "Emma's Room", "call the plumber", "6:30 am", "tomorrow", "eggs and bread", "Ground Floor")
        repeat(500) {
            val spec = s.random(random)
            val props = CompactCallsSchema.properties(spec)
            val args = props.entries.filter { (k, _) -> k in CompactCallsSchema.required(spec) || random.nextBoolean() }.associate { (k, p) ->
                k to when {
                    p.enum != null -> p.enum.random(random)
                    p.integer -> random.nextInt(-100, 7200)
                    else -> words.random(random)
                }
            }
            roundTrip(listOf(ToolCall(spec.name, jsonArgs(*args.toList().toTypedArray()))), s)
        }
    }

    @Test
    fun noneAskAndChatParseAsTheirOutcomes() = runTest {
        val s = specs(backgroundScope)
        assertEquals(CompactCalls.Parsed.Nothing, CompactCalls.parse(CompactFormat.NOTHING, s))
        assertEquals(CompactCalls.Parsed.Chat, CompactCalls.parse(CompactFormat.CHAT, s))
        assertEquals(CompactCalls.Parsed.Ask("Which one: the Desk Lamp or the Floor Lamp?"), CompactCalls.parse(CompactFormat.ask("Which one: the Desk Lamp or the Floor Lamp?"), s))
    }

    @Test
    fun shortPromptHasTheHomesNamesAndRoutinesAndNoToolDeclarations() = runTest {
        val s = specs(backgroundScope)
        val system = "You are a home assistant.\nLights: Desk Lamp, Hob Spots\nRooms: Study\nScenes: Focus\nThere is one TV.\n"
        val prompt = CompactFormat.shortPrompt(system, s)
        assertTrue(prompt.startsWith(CompactFormat.SHORT_PROMPT_START))
        assertTrue("Lights: Desk Lamp, Hob Spots" in prompt && "Rooms: Study" in prompt && "There is one TV." in prompt)
        assertTrue("Routines: Goodnight" in prompt, prompt)
        assertTrue("control_lights" !in prompt && "You are a home assistant" !in prompt)
        assertTrue(CompactEngine.isCommandPrompt(prompt))
    }

    @Test
    fun routineNamesComeBackWholeEvenWithACommaAndTheShortPromptLineIsUnchanged() = runTest {
        val names = listOf("Goodnight", "Lights, then music", "Back\\slash", "Mr. T.")
        val routines = names.mapIndexed { i, name -> Routine("r$i", name) }
        val tool = RunRoutineTool(RoutineEngine(backgroundScope) { ToolResult(true, "") }) { routines }
        assertEquals(names, CompactFormat.routines(listOf(tool.spec)))
        // The prompt line is the names joined with ", ", as FunctionGemma was trained on: the escape is only inside the description.
        val prompt = CompactFormat.shortPrompt("Lights: Desk Lamp\n", listOf(tool.spec))
        assertEquals(CompactFormat.SHORT_PROMPT_FIRST_LINE + "\nLights: Desk Lamp\nRoutines: Goodnight, Lights, then music, Back\\slash, Mr. T.\n", prompt)
        assertEquals(emptyList(), CompactFormat.routines(listOf(RunRoutineTool(RoutineEngine(backgroundScope) { ToolResult(true, "") }) { emptyList() }.spec)))
    }
}

/** The schema's shape, for building random calls in the round-trip test. */
private object CompactCallsSchema {
    class Prop(val enum: List<String>?, val integer: Boolean)

    fun properties(spec: ToolSpec): Map<String, Prop> {
        val props = spec.parameters["properties"] as kotlinx.serialization.json.JsonObject
        return props.mapValues { (_, v) ->
            val o = v as kotlinx.serialization.json.JsonObject
            Prop(
                (o["enum"] as? kotlinx.serialization.json.JsonArray)?.map { (it as kotlinx.serialization.json.JsonPrimitive).content },
                (o["type"] as kotlinx.serialization.json.JsonPrimitive).content == "integer",
            )
        }
    }

    fun required(spec: ToolSpec): List<String> =
        (spec.parameters["required"] as? kotlinx.serialization.json.JsonArray)?.map { (it as kotlinx.serialization.json.JsonPrimitive).content }.orEmpty()
}
