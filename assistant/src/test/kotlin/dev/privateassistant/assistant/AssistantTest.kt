package dev.privateassistant.assistant

import dev.privateassistant.core.Command
import dev.privateassistant.core.Home
import dev.privateassistant.core.HomeConfig
import dev.privateassistant.core.LightsTool
import dev.privateassistant.core.SceneTool
import dev.privateassistant.core.StatusTool
import dev.privateassistant.core.ToolCall
import dev.privateassistant.core.ToolRegistry
import dev.privateassistant.core.ToolResult
import dev.privateassistant.core.ToolSpec
import dev.privateassistant.core.TvAppTool
import dev.privateassistant.core.TvTool
import dev.privateassistant.core.jsonArgs
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class AssistantTest {
    private class Rig(scope: TestScope, config: HomeConfig = HomeConfig(), tvOn: Boolean? = true) {
        val lights = FakeDriver("casambi", sampleLights())
        val tv = FakeDriver("androidtv", sampleTv(tvOn))
        val home = Home(scope.backgroundScope, config).also {
            it.addDriver(lights)
            it.addDriver(tv)
        }
        val tools = ToolRegistry(listOf(LightsTool(home), SceneTool(home), TvTool(home), TvAppTool(home), StatusTool(home)))
    }

    private class ScriptedLlm(turns: List<LlmTurn>) : LlmEngine {
        override val isAvailable = true
        var prompt = ""
        var preamble: String? = null
        var history: List<LlmExchange> = emptyList()
        val received = ArrayList<String>()
        private val it = turns.iterator()
        override suspend fun newSession(systemPrompt: String, tools: List<ToolSpec>, history: List<LlmExchange>): LlmSession {
            prompt = systemPrompt
            this.history = history
            return object : LlmSession {
                override suspend fun send(userText: String, preamble: String?): LlmTurn =
                    it.next().also { received += userText; this@ScriptedLlm.preamble = preamble }
                override suspend fun sendToolResults(results: List<Pair<ToolCall, ToolResult>>): LlmTurn =
                    it.next().also { received += results.joinToString { r -> r.second.message } }
                override fun close() {}
            }
        }
    }

    @Test
    fun roomCommandReachesEveryLightInTheRoom() = runTest {
        val rig = Rig(this)
        runCurrent()
        val reply = Assistant(rig.home, rig.tools, null, understanding = commandModel).handle("turn off the living room")
        assertEquals(AssistantReply.Route.FAST_PATH, reply.route)
        // The rig's living-room lights are off already: the reply says so, and the command still reaches both.
        assertEquals("The Living Room lights are already off.", reply.text)
        assertEquals<List<Pair<String, Command>>>(
            listOf("casambi:unit:3" to Command.SetPower(false), "casambi:unit:4" to Command.SetPower(false)),
            rig.lights.log,
        )
    }

    @Test
    fun aRoomTheOwnerMadeIsReachedByVoice() = runTest {
        // Floor Lamp (Living Room) and Bedroom (no room) put together in the owner's own room.
        val rig = Rig(this, HomeConfig(rooms = mapOf("casambi:unit:3" to "Study", "casambi:unit:5" to "Study")))
        runCurrent()
        val reply = Assistant(rig.home, rig.tools, null, understanding = commandModel).handle("turn off the study")
        assertEquals(AssistantReply.Route.FAST_PATH, reply.route)
        assertEquals<List<Pair<String, Command>>>(
            listOf("casambi:unit:3" to Command.SetPower(false), "casambi:unit:5" to Command.SetPower(false)),
            rig.lights.log,
        )
    }

    @Test
    fun aLightMovedOutOfAGroupRoomIsNotSwitchedThroughTheGroup() = runTest {
        val rig = Rig(this, HomeConfig(rooms = mapOf("casambi:unit:2" to "Study")))
        rig.lights.devices.value = rig.lights.devices.value.map {
            if (it.id == "casambi:group:1") it.copy(memberIds = listOf("casambi:unit:1", "casambi:unit:2")) else it
        }
        runCurrent()
        Assistant(rig.home, rig.tools, null, understanding = commandModel).handle("turn off the kitchen")
        assertEquals<List<Pair<String, Command>>>(listOf("casambi:unit:1" to Command.SetPower(false)), rig.lights.log)
    }

    @Test
    fun groupNameWinsOverUnitsThatShareIt() = runTest {
        val rig = Rig(this)
        runCurrent()
        Assistant(rig.home, rig.tools, null, understanding = commandModel).handle("set the kitchen to 30 percent")
        assertEquals<List<Pair<String, Command>>>(listOf("casambi:group:1" to Command.SetLevel(0.3f)), rig.lights.log)
    }

    @Test
    fun unsupportedCapabilityIsSkippedNotSent() = runTest {
        val rig = Rig(this)
        runCurrent()
        val reply = Assistant(rig.home, rig.tools, null, understanding = commandModel).handle("make the living room blue")
        // Only the floor lamp has colour.
        assertEquals<List<Pair<String, Command>>>(listOf("casambi:unit:3" to Command.SetColor(0x0000FF)), rig.lights.log)
        assertTrue(reply.text.contains("blue"))
    }

    @Test
    fun theLightsMeansDefaultRoomWhenSet() = runTest {
        val rig = Rig(this, HomeConfig(defaultRoom = "Kitchen"))
        runCurrent()
        Assistant(rig.home, rig.tools, null, understanding = commandModel).handle("turn on the lights")
        assertEquals(setOf("casambi:unit:1", "casambi:unit:2"), rig.lights.log.map { it.first }.toSet())
    }

    @Test
    fun tvPowerIsNotToggledWhenAlreadyInThatState() = runTest {
        val rig = Rig(this, tvOn = true)
        runCurrent()
        val a = Assistant(rig.home, rig.tools, null, understanding = commandModel)
        assertEquals("The TV is already on.", a.handle("turn on the tv").text)
        assertTrue(rig.tv.log.isEmpty())
        a.handle("turn off the tv")
        assertEquals<List<Pair<String, Command>>>(listOf("androidtv:main" to Command.SetPower(false)), rig.tv.log)
    }

    @Test
    fun modelToolCallsAreExecutedAndAnswerReturned() = runTest {
        val rig = Rig(this)
        runCurrent()
        val llm = ScriptedLlm(
            listOf(
                LlmTurn("", listOf(ToolCall("control_lights", jsonArgs("target" to "living room", "brightness" to "20", "white" to "warm")))),
                LlmTurn("I've made the **living room** cosy."),
            ),
        )
        val reply = Assistant(rig.home, rig.tools, llm, understanding = commandModel, skipReplyAfterActions = false)
            .handle("make it cozy in the living room")
        assertEquals(AssistantReply.Route.MODEL, reply.route)
        assertEquals("I've made the living room cosy.", reply.text)
        assertEquals(1, reply.actions.size)
        assertTrue(rig.lights.log.contains("casambi:unit:3" to Command.SetColorTemp(2700)))
        assertTrue(rig.lights.log.contains("casambi:unit:4" to Command.SetLevel(0.2f)))
        assertTrue(llm.prompt.contains("Floor Lamp") && llm.prompt.contains("Movie Time"))
    }

    @Test
    fun successfulActionsAreConfirmedByTheToolWithoutASecondModelTurn() = runTest {
        val rig = Rig(this)
        runCurrent()
        // Only one turn is scripted: asking the model again would fail the request.
        val llm = ScriptedLlm(
            listOf(LlmTurn("", listOf(ToolCall("control_lights", jsonArgs("target" to "living room", "brightness" to "20"))))),
        )
        val reply = Assistant(rig.home, rig.tools, llm, useUnderstanding = false).handle("make it cozy in the living room")
        assertEquals(AssistantReply.Route.MODEL, reply.route)
        assertEquals(reply.actions.single().second.message, reply.text)
        assertTrue(reply.actions.single().second.ok)
        assertEquals(1, llm.received.size)
    }

    @Test
    fun readOnlyToolResultsStillGoBackToTheModel() = runTest {
        val rig = Rig(this)
        runCurrent()
        val llm = ScriptedLlm(listOf(LlmTurn("", listOf(ToolCall(StatusTool.NAME))), LlmTurn("Two lights are on.")))
        val reply = Assistant(rig.home, rig.tools, llm, useUnderstanding = false).handle("is anything still on downstairs")
        assertEquals("Two lights are on.", reply.text)
        assertEquals(2, llm.received.size)
    }

    @Test
    fun vetoedActionStillGoesBackToTheModel() = runTest {
        val rig = Rig(this)
        runCurrent()
        val llm = ScriptedLlm(
            listOf(LlmTurn("", listOf(ToolCall("control_lights", jsonArgs("target" to "bedroom", "action" to "off")))), LlmTurn("Which lights?")),
        )
        val reply = Assistant(rig.home, rig.tools, llm, useUnderstanding = false).handle("I'll do it myself later")
        assertEquals("Which lights?", reply.text)
        assertTrue(rig.lights.log.isEmpty())
    }

    @Test
    fun unknownToolFromModelIsReportedBackNotExecuted() = runTest {
        val rig = Rig(this)
        runCurrent()
        val llm = ScriptedLlm(listOf(LlmTurn("", listOf(ToolCall("unlock_door"))), LlmTurn("I can't do that.")))
        val reply = Assistant(rig.home, rig.tools, llm, understanding = commandModel).handle("unlock the front door")
        assertEquals("I can't do that.", reply.text)
        assertTrue(llm.received.last().contains("unlock_door"))
        assertTrue(rig.lights.log.isEmpty() && rig.tv.log.isEmpty())
    }

    /** An engine that needs [loadMillis] to load the model and read its instructions, then answers [answerMillis] later. */
    private class SlowStartLlm(private val loadMillis: Long, private val answerMillis: Long) : LlmEngine {
        override val isAvailable = true
        override suspend fun newSession(systemPrompt: String, tools: List<ToolSpec>, history: List<LlmExchange>): LlmSession {
            delay(loadMillis)
            return object : LlmSession {
                override suspend fun send(userText: String, preamble: String?): LlmTurn {
                    delay(answerMillis)
                    return LlmTurn("Paris.")
                }
                override suspend fun sendToolResults(results: List<Pair<ToolCall, ToolResult>>) = LlmTurn("")
                override fun close() {}
            }
        }
    }

    @Test
    fun loadingTheModelDoesNotUseUpTheAnswerTimeout() = runTest {
        // Measured on the tablet: the first request after a load spends 30-45 s loading and reading the
        // instructions, which alone used up the 45 s limit, so the first question always "took too long".
        val rig = Rig(this)
        runCurrent()
        val reply = Assistant(rig.home, rig.tools, SlowStartLlm(loadMillis = 60_000, answerMillis = 3_000), useUnderstanding = false)
            .handle("what is the capital of France")
        assertEquals("Paris.", reply.text)
    }

    @Test
    fun aSlowAnswerStillTimesOut() = runTest {
        val rig = Rig(this)
        runCurrent()
        val reply = Assistant(rig.home, rig.tools, SlowStartLlm(loadMillis = 1_000, answerMillis = 60_000), useUnderstanding = false)
            .handle("what is the capital of France")
        assertEquals("Sorry, that took too long.", reply.text)
    }

    @Test
    fun withoutModelComplexRequestsAreDeclined() = runTest {
        val rig = Rig(this)
        runCurrent()
        assertEquals(AssistantReply.Route.UNAVAILABLE, Assistant(rig.home, rig.tools, null, understanding = commandModel).handle("tell me a joke").route)
    }
}
