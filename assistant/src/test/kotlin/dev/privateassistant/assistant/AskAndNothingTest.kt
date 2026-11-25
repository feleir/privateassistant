package dev.privateassistant.assistant

import dev.privateassistant.core.Capability
import dev.privateassistant.core.Command
import dev.privateassistant.core.Device
import dev.privateassistant.core.DeviceKind
import dev.privateassistant.core.DeviceState
import dev.privateassistant.core.Home
import dev.privateassistant.core.LightsTool
import dev.privateassistant.core.SceneTool
import dev.privateassistant.core.ToolCall
import dev.privateassistant.core.ToolRegistry
import dev.privateassistant.core.ToolResult
import dev.privateassistant.core.ToolSpec
import dev.privateassistant.core.TvTool
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * "Nothing", "ask" and corrections in the assistant: a sentence that asks for nothing and a
 * question back are answered at once, without loading the language model; a correction changes
 * the last command; the answer to a question completes the call that was waiting.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AskAndNothingTest {
    /** A language model that counts how often it was loaded; it never answers usefully. */
    private class CountingLlm : LlmEngine {
        override val isAvailable = true
        var sessions = 0
        override suspend fun newSession(systemPrompt: String, tools: List<ToolSpec>, history: List<LlmExchange>): LlmSession {
            sessions++
            return object : LlmSession {
                override suspend fun send(userText: String, preamble: String?) = LlmTurn("Hm.")
                override suspend fun sendToolResults(results: List<Pair<ToolCall, ToolResult>>) = LlmTurn("Hm.")
                override fun close() {}
            }
        }
    }

    private val lamps = sampleLights() + listOf(
        Device("casambi:unit:6", "Bedside Lamp", DeviceKind.LIGHT, setOf(Capability.ON_OFF, Capability.DIM), DeviceState(on = false, level = 0f), room = "Bedroom"),
    )

    private inner class Rig(scope: TestScope, readings: Map<String, Reading>, devices: List<Device> = lamps) {
        val lights = FakeDriver("casambi", devices)
        val tv = FakeDriver("androidtv", sampleTv())
        val home = Home(scope.backgroundScope).also {
            it.addDriver(lights)
            it.addDriver(tv)
        }
        val llm = CountingLlm()
        val tools = ToolRegistry(listOf(LightsTool(home), SceneTool(home), TvTool(home)))
        val assistant = Assistant(home, tools, llm, understanding = FakeUnderstanding(readings))

        suspend fun say(text: String): AssistantReply {
            lights.log.clear()
            return assistant.handle(text)
        }
    }

    private fun r(intent: String, vararg slots: Pair<String, String>) = Reading(intent, 0.99f, slots.toMap())

    @Test
    fun nothingIsAnsweredAtOnceWithoutTheLanguageModel() = runTest {
        val rig = Rig(this, mapOf("don't turn off the hall" to r("nothing"), "she switched the kitchen off" to r("nothing")))
        runCurrent()
        for (s in listOf("don't turn off the hall", "she switched the kitchen off")) {
            val reply = rig.say(s)
            assertEquals(AssistantReply.Route.FAST_PATH, reply.route, s)
            assertEquals(AssistantReply.Outcome.DECLINED, reply.outcome, s)
            assertEquals("Okay, I'll leave things as they are.", reply.text)
            assertTrue(reply.actions.isEmpty() && rig.lights.log.isEmpty())
        }
        assertEquals(0, rig.llm.sessions, "the language model was loaded")
    }

    @Test
    fun aVagueRequestAndAnAmbiguousLightAreAskedAboutWithoutTheLanguageModel() = runTest {
        val rig = Rig(
            this,
            mapOf(
                "do the thing" to r("ask"),
                "turn on the lamp" to r("lights_on", "target" to "lamp"),
                "turn on the garage" to r("lights_on", "target" to "garage"),
                "turn it off" to r("lights_off"),
            ),
        )
        runCurrent()
        assertEquals("What would you like me to do?", rig.say("do the thing").text)
        assertEquals("Which one do you mean: Floor Lamp or Bedside Lamp?", rig.say("turn on the lamp").text)
        assertEquals("I don't know a light called garage. Which one do you mean?", rig.say("turn on the garage").text)
        val reply = rig.say("turn it off")
        assertEquals("Which lights do you mean?", reply.text)
        assertEquals(AssistantReply.Outcome.ASKED, reply.outcome)
        assertEquals(AssistantReply.Route.FAST_PATH, reply.route)
        assertTrue(rig.lights.log.isEmpty(), "a question acted: ${rig.lights.log}")
        assertEquals(0, rig.llm.sessions, "the language model was loaded")
    }

    @Test
    fun theAnswerCompletesTheCallThatWasWaiting() = runTest {
        val rig = Rig(
            this,
            mapOf(
                "dim the lamp to forty" to r("lights_set_brightness", "target" to "lamp", "level" to "forty"),
                "the bedside one" to r("followup_target", "target" to "bedside"),
                "the floor lamp" to r("followup_target", "target" to "floor lamp"),
            ),
        )
        runCurrent()
        rig.say("dim the lamp to forty")
        assertTrue(rig.lights.log.isEmpty())
        rig.say("the bedside one")
        assertEquals<List<Pair<String, Command>>>(listOf("casambi:unit:6" to Command.SetLevel(0.4f)), rig.lights.log)
        // The question is answered once; the same words again are a follow-up of the bedside lamp's call.
        rig.say("the floor lamp")
        assertEquals<List<Pair<String, Command>>>(listOf("casambi:unit:3" to Command.SetLevel(0.4f)), rig.lights.log)
        assertEquals(0, rig.llm.sessions)
    }

    @Test
    fun iMeantTheBedroomPutsTheKitchenBackAndDoesTheBedroom() = runTest {
        val rig = Rig(this, mapOf("turn on the living room" to r("lights_on", "target" to "living room"), "I meant the bedroom" to r("correct_target", "target" to "bedroom")))
        runCurrent()
        rig.say("turn on the living room")
        val reply = rig.say("I meant the bedroom")
        // Floor Lamp and Sofa Spots go back off; the light called Bedroom goes on.
        assertEquals<List<Pair<String, Command>>>(
            listOf(
                "casambi:unit:3" to Command.SetPower(false), "casambi:unit:4" to Command.SetPower(false),
                "casambi:unit:5" to Command.SetPower(true),
            ),
            rig.lights.log,
        )
        assertEquals(AssistantReply.Outcome.DONE, reply.outcome)
        assertEquals(0, rig.llm.sessions)
    }

    @Test
    fun noTheOtherOnePutsItBackAndAsks() = runTest {
        val rig = Rig(
            this,
            mapOf(
                "turn on the floor lamp" to r("lights_on", "target" to "floor lamp"),
                "no, the other one" to r("correct_other"),
                "the bedside lamp" to r("followup_target", "target" to "bedside lamp"),
            ),
        )
        runCurrent()
        rig.say("turn on the floor lamp")
        val reply = rig.say("no, the other one")
        assertEquals("Which one did you mean?", reply.text)
        assertEquals(AssistantReply.Outcome.ASKED, reply.outcome)
        assertEquals<List<Pair<String, Command>>>(listOf("casambi:unit:3" to Command.SetPower(false)), rig.lights.log)
        rig.say("the bedside lamp")
        assertEquals<List<Pair<String, Command>>>(listOf("casambi:unit:6" to Command.SetPower(true)), rig.lights.log)
    }

    @Test
    fun notThatMuchTakesBackHalfTheChange() = runTest {
        val rig = Rig(this, mapOf("brighter in the kitchen" to r("lights_brighter", "target" to "kitchen"), "not that much" to r("correct_less")))
        runCurrent()
        rig.say("brighter in the kitchen")
        rig.say("not that much")
        assertEquals<List<Pair<String, Command>>>(listOf("casambi:group:1" to Command.AdjustLevel(-0.12f)), rig.lights.log)
    }

    /** The shipped model: sentences that ask for nothing, vague ones and corrections, end to end. */
    @Test
    fun theTrainedModelDeclinesAsksAndCorrectsWithoutTheLanguageModel() = runTest {
        val lights = FakeDriver("casambi", lamps)
        val home = Home(backgroundScope).also { it.addDriver(lights) }
        val llm = CountingLlm()
        val assistant = Assistant(home, ToolRegistry(listOf(LightsTool(home), SceneTool(home))), llm, understanding = commandModel)
        runCurrent()
        for (s in listOf("don't turn off the living room", "my son switched the kitchen lights on", "Sarah, can you turn the kitchen off?", "I'll switch the floor lamp off myself")) {
            val reply = assistant.handle(s)
            assertEquals(AssistantReply.Outcome.DECLINED, reply.outcome, s)
        }
        assertEquals(AssistantReply.Outcome.ASKED, assistant.handle("do the thing").outcome)
        assertEquals("Which one do you mean: Floor Lamp or Bedside Lamp?", assistant.handle("dim the lamp").text)
        assertTrue(lights.log.isEmpty(), "acted: ${lights.log}")
        assertEquals(0, llm.sessions, "the language model was loaded")

        assistant.handle("turn on the living room")
        lights.log.clear()
        assistant.handle("no, I meant the bedroom")
        assertEquals<List<Pair<String, Command>>>(
            listOf("casambi:unit:3" to Command.SetPower(false), "casambi:unit:4" to Command.SetPower(false), "casambi:unit:5" to Command.SetPower(true)),
            lights.log,
        )
        assertEquals(0, llm.sessions)
    }

    @Test
    fun anOwnersRoutinePhraseWinsOverAQuestionOrARefusal() = runTest {
        dev.privateassistant.core.RoutineDirectory.publish(
            listOf(dev.privateassistant.core.Routine("u", "Usual", phrases = listOf("the usual"), steps = listOf(dev.privateassistant.core.RoutineSteps.allLightsOff()))),
        )
        try {
            val lights = FakeDriver("casambi", lamps)
            val home = Home(backgroundScope).also { it.addDriver(lights) }
            lateinit var tools: ToolRegistry
            val engine = dev.privateassistant.core.RoutineEngine(backgroundScope) { tools.invoke(it) }
            tools = ToolRegistry(listOf(LightsTool(home), SceneTool(home), dev.privateassistant.core.RunRoutineTool(engine)))
            runCurrent()
            val reply = Assistant(home, tools, null, understanding = FakeUnderstanding(mapOf("the usual" to r("ask")))).handle("the usual")
            assertTrue(reply.actions.any { it.first.name == dev.privateassistant.core.RunRoutineTool.NAME }, reply.toString())
        } finally {
            dev.privateassistant.core.RoutineDirectory.publish(dev.privateassistant.core.BuiltInRoutines.defaults())
        }
    }
}
