package dev.privateassistant.assistant

import dev.privateassistant.assistant.eval.ReplyCases
import dev.privateassistant.core.Home
import dev.privateassistant.core.LightsTool
import dev.privateassistant.core.SceneTool
import dev.privateassistant.core.ToolCall
import dev.privateassistant.core.ToolRegistry
import dev.privateassistant.core.ToolResult
import dev.privateassistant.core.ToolSpec
import dev.privateassistant.core.TvTool
import dev.privateassistant.core.jsonArgs
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ReplyWriterTest {
    /** Answers every request with [reply], or never when [hang]. */
    private class Writer(var reply: String = "", val hang: Boolean = false, override val isAvailable: Boolean = true) : LlmEngine {
        val prompts = ArrayList<String>()
        val inputs = ArrayList<String>()
        override suspend fun newSession(systemPrompt: String, tools: List<ToolSpec>, history: List<LlmExchange>): LlmSession {
            prompts += systemPrompt
            return object : LlmSession {
                override suspend fun send(userText: String, preamble: String?): LlmTurn {
                    inputs += userText
                    if (hang) awaitCancellation()
                    return LlmTurn(reply)
                }
                override suspend fun sendToolResults(results: List<Pair<ToolCall, ToolResult>>) = error("not used")
                override fun close() {}
            }
        }
    }

    private val input = ReplyInput(
        "kitchen off and a timer for ten minutes",
        listOf(ReplyStep(ToolCall("control_lights"), true, "Kitchen off."), ReplyStep(ToolCall("timer"), true, "Timer set for 10 minutes.")),
    )

    @Test
    fun aFaithfulReplyIsSpoken() = runTest {
        val engine = Writer("Reply: The kitchen is off, and your timer is set for 10 minutes.")
        val draft = ModelReplyWriter(engine).draft(input)
        assertTrue(draft.fromModel)
        assertEquals("The kitchen is off, and your timer is set for 10 minutes.", draft.text)
        assertEquals(ModelReplyWriter.SYSTEM_PROMPT, engine.prompts.single())
        assertEquals("Request: kitchen off and a timer for ten minutes\nResults:\ndone: Kitchen off.\ndone: Timer set for 10 minutes.\nReply:", engine.inputs.single())
    }

    @Test
    fun anInventedFactFallsBackToTheToolSentences() = runTest {
        val draft = ModelReplyWriter(Writer("The kitchen is off and your timer is set for 15 minutes.")).draft(input)
        assertFalse(draft.fromModel)
        assertEquals("Kitchen off. Timer set for 10 minutes.", draft.text)
        assertTrue(draft.rejected!!.startsWith("number"))
    }

    @Test
    fun aSlowModelFallsBackWithinTheBudget() = runTest {
        val draft = ModelReplyWriter(Writer(hang = true), budgetMillis = 2_000).draft(input)
        assertEquals("timeout", draft.rejected)
        assertEquals("Kitchen off. Timer set for 10 minutes.", draft.text)
    }

    @Test
    fun noModelFallsBack() = runTest {
        assertEquals("Kitchen off. Timer set for 10 minutes.", ModelReplyWriter(null).write(input))
        assertEquals("Kitchen off. Timer set for 10 minutes.", ModelReplyWriter(Writer("x", isAvailable = false)).write(input))
    }

    @Test
    fun anEngineErrorFallsBack() = runTest {
        val broken = object : LlmEngine {
            override val isAvailable = true
            override suspend fun newSession(systemPrompt: String, tools: List<ToolSpec>, history: List<LlmExchange>): LlmSession = error("boom")
        }
        val draft = ModelReplyWriter(broken).draft(input)
        assertEquals("Kitchen off. Timer set for 10 minutes.", draft.text)
        assertTrue(draft.rejected!!.startsWith("error"))
    }

    @Test
    fun cleanKeepsOnlyTheReply() {
        assertEquals("The kitchen is off.", ModelReplyWriter.clean("Reply: \"The kitchen is off.\"\n\nRequest: something else"))
        assertEquals("The kitchen is off.", ModelReplyWriter.clean("The kitchen is off.\nRequest: more"))
    }

    // ---- the evaluation set -----------------------------------------------------------

    private val cases by lazy { ReplyCases.build() }

    @Test
    fun theSetCoversEveryKindOfResult() {
        assertTrue(cases.size in 110..130, "${cases.size} cases")
        val byCategory = cases.groupingBy { it.category }.eachCount()
        assertEquals(setOf("single", "combined", "failure", "partial", "lookup", "ask"), byCategory.keys)
        assertTrue(cases.filter { it.category == "failure" }.all { c -> c.steps.any { !it.ok } }, "every failure case fails")
        // Partly done: a failed step beside a successful one, or one list step that did some of it ("Bananas isn't on the shopping list").
        assertTrue(cases.filter { it.category == "partial" }.all { c -> c.steps.any { !it.ok || "n't" in it.message } && c.steps.any { it.ok } }, "every partial case is partly done")
        assertTrue(cases.filter { it.category == "single" || it.category == "combined" }.all { c -> c.steps.all { it.ok } }, "successes succeed")
        assertTrue(cases.filter { it.category == "ask" }.all { c -> c.steps.any { '?' in it.message } }, "asks ask")
    }

    /** The guard must never reject the tools' own sentences for a fact: only for their length. */
    @Test
    fun theGuardAcceptsEveryTemplateApartFromLength() {
        val wrong = cases.mapNotNull { c ->
            val input = c.input()
            ReplyGuard.check(input.template, input, maxWords = Int.MAX_VALUE, maxSentences = Int.MAX_VALUE)?.let { "${c.id} ${c.request}: $it (${input.template})" }
        }
        assertTrue(wrong.isEmpty(), wrong.joinToString("\n"))
    }

    /** The cases as data, for review and for other tools; regenerate with REPLY_CASES_WRITE=1 in the environment. */
    @Test
    fun theFrozenCopyIsCurrent() {
        val file = File("src/test/resources/reply/cases.json")
        val text = Json { prettyPrint = true }.encodeToString(cases) + "\n"
        if (System.getenv("REPLY_CASES_WRITE") == "1" || !file.exists()) file.apply { parentFile.mkdirs() }.writeText(text)
        assertEquals(text, file.readText(), "ReplyCases changed: regenerate src/test/resources/reply/cases.json")
    }

    // ---- in the assistant ---------------------------------------------------------------

    private class Rig(scope: kotlinx.coroutines.test.TestScope) {
        val lights = FakeDriver("casambi", sampleLights())
        val tv = FakeDriver("androidtv", sampleTv())
        val home = Home(scope.backgroundScope).also { it.addDriver(lights); it.addDriver(tv) }
        val tools = ToolRegistry(listOf(LightsTool(home), SceneTool(home), TvTool(home)))
    }

    private class OneTurn(private val calls: List<ToolCall>) : LlmEngine {
        override val isAvailable = true
        var secondTurns = 0
        override suspend fun newSession(systemPrompt: String, tools: List<ToolSpec>, history: List<LlmExchange>) = object : LlmSession {
            override suspend fun send(userText: String, preamble: String?) = LlmTurn("", calls)
            override suspend fun sendToolResults(results: List<Pair<ToolCall, ToolResult>>): LlmTurn {
                secondTurns++
                return LlmTurn("second turn")
            }
            override fun close() {}
        }
    }

    @Test
    fun theAssistantWordsSeveralResultsWithTheWriter() = runTest {
        val rig = Rig(this)
        runCurrent()
        val model = OneTurn(listOf(ToolCall("control_lights", jsonArgs("target" to "Bedroom", "action" to "on")), ToolCall("activate_scene", jsonArgs("scene" to "Relax"))))
        val writer = Writer("The Bedroom is on and Relax is running.")
        val assistant = Assistant(rig.home, rig.tools, model, useUnderstanding = false, vetoUnnamedTargets = { false }, replyWriter = { ModelReplyWriter(writer) })
        val reply = assistant.handle("bedroom on and relax")
        assertEquals("The Bedroom is on and Relax is running.", reply.text)
        assertEquals(0, model.secondTurns)
        assertTrue(writer.inputs.single().contains("done: Bedroom on."))
    }

    /** One model for both (the language model that picks tools also words replies): its sessions must not overlap. */
    @Test
    fun theWriterMayShareTheLanguageModelsEngine() = runTest {
        val rig = Rig(this)
        runCurrent()
        val shared = object : LlmEngine {
            override val isAvailable = true
            var open = false
            override suspend fun newSession(systemPrompt: String, tools: List<ToolSpec>, history: List<LlmExchange>): LlmSession {
                check(!open) { "sessions overlap" }
                open = true
                val writing = tools.isEmpty()
                return object : LlmSession {
                    override suspend fun send(userText: String, preamble: String?) =
                        if (writing) LlmTurn("The Bedroom is on and Relax is running.")
                        else LlmTurn("", listOf(ToolCall("control_lights", jsonArgs("target" to "Bedroom", "action" to "on")), ToolCall("activate_scene", jsonArgs("scene" to "Relax"))))
                    override suspend fun sendToolResults(results: List<Pair<ToolCall, ToolResult>>) = error("not used")
                    override fun close() { open = false }
                }
            }
        }
        val assistant = Assistant(rig.home, rig.tools, shared, useUnderstanding = false, vetoUnnamedTargets = { false }, replyWriter = { ModelReplyWriter(shared) })
        assertEquals("The Bedroom is on and Relax is running.", assistant.handle("bedroom on and relax").text)
    }

    @Test
    fun aSingleConfirmationKeepsItsToolSentence() = runTest {
        val rig = Rig(this)
        runCurrent()
        val model = OneTurn(listOf(ToolCall("control_lights", jsonArgs("target" to "Bedroom", "action" to "on"))))
        val writer = Writer("The Bedroom is on.")
        val assistant = Assistant(rig.home, rig.tools, model, useUnderstanding = false, vetoUnnamedTargets = { false }, replyWriter = { ModelReplyWriter(writer) })
        assertEquals("Bedroom on.", assistant.handle("bedroom on").text)
        assertTrue(writer.inputs.isEmpty())
    }

    @Test
    fun aFailureIsWordedAndAnUnfaithfulWordingIsNotSpoken() = runTest {
        val rig = Rig(this)
        runCurrent()
        val model = OneTurn(listOf(ToolCall("control_lights", jsonArgs("target" to "garage", "action" to "on"))))
        val writer = Writer("Sorry, there's no light called garage here.")
        val assistant = Assistant(rig.home, rig.tools, model, useUnderstanding = false, vetoUnnamedTargets = { false }, replyWriter = { ModelReplyWriter(writer) })
        assertEquals("Sorry, there's no light called garage here.", assistant.handle("garage on").text)
        writer.reply = "The Garage light is on."
        assertEquals("I couldn't find a light called garage.", assistant.handle("garage on").text)
    }

    @Test
    fun withoutAWriterNothingChanges() = runTest {
        val rig = Rig(this)
        runCurrent()
        val model = OneTurn(listOf(ToolCall("control_lights", jsonArgs("target" to "Bedroom", "action" to "on")), ToolCall("activate_scene", jsonArgs("scene" to "Relax"))))
        val assistant = Assistant(rig.home, rig.tools, model, useUnderstanding = false, vetoUnnamedTargets = { false })
        assertEquals("Bedroom on. Relax scene on.", assistant.handle("bedroom on and relax").text)
    }
}
