package dev.privateassistant.assistant

import dev.privateassistant.core.Home
import dev.privateassistant.core.HomeConfig
import dev.privateassistant.core.LightsTool
import dev.privateassistant.core.SceneTool
import dev.privateassistant.core.ToolCall
import dev.privateassistant.core.ToolRegistry
import dev.privateassistant.core.ToolResult
import dev.privateassistant.core.ToolSpec
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * What a fine-tuned command model's `ask(...)` and `none` become (CompactEngine, Style.SHORT): the same
 * outcomes as the command model's questions back and refusals, so the log and the screen tell them apart
 * from an answer. Nothing is switched for either.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ModelOutcomeTest {
    private class Rig(scope: TestScope) {
        val lights = FakeDriver("casambi", sampleLights())
        val home = Home(scope.backgroundScope, HomeConfig()).also { it.addDriver(lights) }
        val tools = ToolRegistry(listOf(LightsTool(home), SceneTool(home)))
    }

    /** Answers every request with [line], as a fine-tuned model writes it. */
    private class OneLine(private val line: String) : LlmEngine {
        override val isAvailable = true
        var prompt = ""
        override suspend fun newSession(systemPrompt: String, tools: List<ToolSpec>, history: List<LlmExchange>): LlmSession {
            prompt = systemPrompt
            return object : LlmSession {
                override suspend fun send(userText: String, preamble: String?) = LlmTurn(line)
                override suspend fun sendToolResults(results: List<Pair<ToolCall, ToolResult>>) = LlmTurn("")
                override fun close() {}
            }
        }
    }

    private suspend fun TestScope.say(line: String, utterance: String): Pair<AssistantReply, Rig> {
        val rig = Rig(this)
        runCurrent()
        val inner = OneLine(line)
        val reply = Assistant(rig.home, rig.tools, CompactEngine(inner, CompactEngine.Style.SHORT, chatEngine = null), useUnderstanding = false).handle(utterance)
        assertTrue(inner.prompt.startsWith(CompactFormat.SHORT_PROMPT_START), "the short prompt, not Gemma's")
        return reply to rig
    }

    @Test
    fun aQuestionBackIsAskedAndChangesNothing() = runTest {
        val (reply, rig) = say("ask(There is no sauna. Which light do you mean?)", "light up the sauna")
        assertEquals("There is no sauna. Which light do you mean?", reply.text)
        assertEquals(AssistantReply.Outcome.ASKED, reply.outcome)
        assertEquals(AssistantReply.Route.MODEL, reply.route)
        assertTrue(rig.lights.log.isEmpty())
        assertEquals("Request: language model (FunctionGemma), asked, tools none, 900 ms", reply.logLine(900, tier = "FunctionGemma"))
    }

    @Test
    fun nothingToDoIsDeclined() = runTest {
        val (reply, rig) = say("none", "I'll do the kitchen myself")
        assertEquals(AssistantReply.Outcome.DECLINED, reply.outcome)
        assertTrue(rig.lights.log.isEmpty())
    }

    @Test
    fun aCommandIsDone() = runTest {
        val (reply, rig) = say("control_lights target=Kitchen action=off", "kitchen off please")
        assertEquals(AssistantReply.Outcome.DONE, reply.outcome)
        assertEquals(1, rig.lights.log.size)
    }

    /** The veto still stands between the fine-tuned model and the lights: a target the user never said is not switched. */
    @Test
    fun aCallOnATargetNobodySaidIsVetoed() = runTest {
        val (reply, rig) = say("control_lights target=Kitchen action=off", "switch it off")
        assertTrue(rig.lights.log.isEmpty(), "vetoed")
        assertTrue(reply.actions.isEmpty())
        assertTrue("say the name" in reply.text, reply.text)
    }
}
