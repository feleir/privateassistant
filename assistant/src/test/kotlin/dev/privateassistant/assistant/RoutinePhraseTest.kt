package dev.privateassistant.assistant

import dev.privateassistant.core.BuiltInRoutines
import dev.privateassistant.core.Command
import dev.privateassistant.core.Home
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
        val engine = RoutineEngine(backgroundScope) { tools.invoke(it) }
        tools = ToolRegistry(listOf(LightsTool(home), SceneTool(home), TvTool(home), RunRoutineTool(engine)))
        runCurrent()
        val reply = Assistant(home, tools, llm = null).handle("Goodnight")
        assertEquals(AssistantReply.Route.FAST_PATH, reply.route)
        assertEquals("All lights off. TV off.", reply.text)
        assertTrue(lights.log.isNotEmpty() && lights.log.all { it.second == Command.SetPower(false) })
        assertEquals(listOf<Pair<String, Command>>("androidtv:main" to Command.SetPower(false)), tv.log.toList())
    }
}
