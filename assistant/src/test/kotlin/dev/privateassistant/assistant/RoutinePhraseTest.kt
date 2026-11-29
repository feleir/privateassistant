package dev.privateassistant.assistant

import dev.privateassistant.core.BuiltInRoutines
import dev.privateassistant.core.Command
import dev.privateassistant.core.Home
import dev.privateassistant.core.HomeLightLevels
import dev.privateassistant.core.LightsTool
import dev.privateassistant.core.Routine
import dev.privateassistant.core.RoutineDirectory
import dev.privateassistant.core.RoutineEngine
import dev.privateassistant.core.RoutineSteps
import dev.privateassistant.core.RunRoutineTool
import dev.privateassistant.core.SceneTool
import dev.privateassistant.core.ToolRegistry
import dev.privateassistant.core.TvTool
import dev.privateassistant.core.str
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A routine's own phrases run it; they never take over a light, scene or TV command. */
@OptIn(ExperimentalCoroutinesApi::class)
class RoutinePhraseTest {
    private val devices = sampleLights() + sampleTv()

    @AfterTest
    fun reset() = RoutineDirectory.publish(BuiltInRoutines.defaults())

    @Test
    fun goodnightRunsTheRoutine() {
        RoutineDirectory.publish(BuiltInRoutines.defaults())
        for (s in listOf("goodnight", "Good night.", "GOODNIGHT!")) {
            val c = RoutineDirectory.callForPhrase(s)
            assertEquals(RunRoutineTool.NAME, c?.name, s)
            assertEquals("Goodnight", c?.args?.str("name"), s)
        }
        // Good morning is off by default, so the phrase is left to the models.
        assertEquals(null, RoutineDirectory.callForPhrase("good morning"))
    }

    /** The owner's routine phrases are looked up only after the command model, so they never take over a device command. */
    @Test
    fun routinePhrasesNeverShadowExistingCommands() = runTest {
        val greedy = Routine(
            "g", "Greedy", phrases = listOf("kitchen off", "tv off", "set the kitchen to 40 percent", "pause"),
            steps = listOf(RoutineSteps.allLightsOff()),
        )
        RoutineDirectory.publish(listOf(greedy))
        val lights = FakeDriver("casambi", sampleLights())
        val tv = FakeDriver("androidtv", sampleTv(true))
        val home = Home(backgroundScope).also { it.addDriver(lights); it.addDriver(tv) }
        lateinit var tools: ToolRegistry
        val engine = RoutineEngine(backgroundScope) { tools.invoke(it) }
        tools = ToolRegistry(listOf(LightsTool(home), SceneTool(home), TvTool(home), RunRoutineTool(engine)))
        runCurrent()
        val assistant = Assistant(home, tools, llm = null, understanding = commandModel)
        for (s in listOf("kitchen off", "tv off", "set the kitchen to 40 percent", "pause")) {
            val reply = assistant.handle(s)
            assertTrue(reply.actions.none { it.first.name == RunRoutineTool.NAME }, "routine took over \"$s\": ${reply.actions}")
        }
        // Disabled routines are never looked up.
        RoutineDirectory.publish(listOf(greedy.copy(enabled = false)))
        assertEquals(null, RoutineDirectory.callForPhrase("kitchen off"))
    }

    @Test
    fun theAssistantRunsEveryStepAndSpeaksOneSummary() = runTest {
        RoutineDirectory.publish(BuiltInRoutines.defaults())
        val lights = FakeDriver("casambi", sampleLights())
        val tv = FakeDriver("androidtv", sampleTv(true))
        val home = Home(backgroundScope).also { it.addDriver(lights); it.addDriver(tv) }
        lateinit var tools: ToolRegistry
        // No Do Not Disturb here, so that step is skipped.
        val engine = RoutineEngine(backgroundScope, lightLevels = HomeLightLevels(home)) { tools.invoke(it) }
        tools = ToolRegistry(listOf(LightsTool(home), SceneTool(home), TvTool(home), RunRoutineTool(engine)))
        runCurrent()
        val reply = Assistant(home, tools, llm = null).handle("Goodnight")
        assertEquals(AssistantReply.Route.FAST_PATH, reply.route)
        assertEquals(AssistantReply.Source.ROUTINE, reply.source)
        assertEquals("Request: routine phrase, done, tools run_routine, 12 ms", reply.logLine(12))
        assertEquals("Goodnight: bedroom at 20 percent, other lights fading off over 5 minutes, TV off.", reply.text)
        assertTrue(("casambi:unit:5" to Command.SetLevel(0.2f)) in lights.log, "${lights.log}")
        assertEquals(listOf<Pair<String, Command>>("androidtv:main" to Command.SetPower(false)), tv.log.toList())
        advanceTimeBy(6 * 60_000L)
        runCurrent()
        // The one light that was on faded to off; lights that were off were never touched.
        assertEquals(Command.SetPower(false), lights.log.last { it.first == "casambi:unit:1" }.second)
        assertTrue(lights.log.none { it.first in setOf("casambi:unit:2", "casambi:unit:3", "casambi:unit:4") }, "${lights.log}")
    }

    /** The app gives the assistant and the routines tool its saved routines: a change counts from the next request. */
    @Test
    fun theRoutinesGivenToTheAssistantAreTheOnesItRuns() = runTest {
        var saved = listOf(Routine("film", "Film night", phrases = listOf("movie time")))
        val home = Home(backgroundScope).also { it.addDriver(FakeDriver("casambi", sampleLights())) }
        lateinit var tools: ToolRegistry
        val engine = RoutineEngine(backgroundScope) { tools.invoke(it) }
        tools = ToolRegistry(listOf(LightsTool(home), RunRoutineTool(engine) { saved }))
        runCurrent()
        val assistant = Assistant(home, tools, llm = null, routines = { saved })

        val first = assistant.handle("movie time")
        assertEquals(AssistantReply.Source.ROUTINE, first.source)
        assertEquals("Film night", first.actions.single().first.args.str("name"))
        assertTrue(first.actions.single().second.ok, "${first.actions}")

        saved = listOf(Routine("film", "Cinema", phrases = listOf("cinema time")))
        val renamed = assistant.handle("cinema time")
        assertEquals(AssistantReply.Source.ROUTINE, renamed.source)
        assertEquals("Cinema", renamed.actions.single().first.args.str("name"))
        assertTrue(renamed.actions.single().second.ok, "${renamed.actions}")
        assertTrue(assistant.handle("movie time").source != AssistantReply.Source.ROUTINE, "the old phrase is gone")
    }
}
