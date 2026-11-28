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
 * "Thanks", "cheers", "great, thanks" (the owner's decision, 27 November 2026): a short spoken reply, no tool and no
 * lookup. The command model passes them on (it has no intent for them); FunctionGemma answers `reply`
 * ([CompactFormat.REPLY]); the reply writer (the talker) words it from the request alone, else [ACKNOWLEDGEMENT_REPLY].
 * Nothing here recognises the words: the models decide.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AcknowledgementTest {
    private class Rig(scope: TestScope) {
        val lights = FakeDriver("casambi", sampleLights())
        val home = Home(scope.backgroundScope, HomeConfig()).also { it.addDriver(lights) }
        val tools = ToolRegistry(listOf(LightsTool(home), SceneTool(home)))
    }

    /** Answers every request with [line]; counts its sessions. */
    private class OneLine(private val line: String) : LlmEngine {
        override val isAvailable = true
        var sessions = 0
        override suspend fun newSession(systemPrompt: String, tools: List<ToolSpec>, history: List<LlmExchange>): LlmSession {
            sessions++
            return object : LlmSession {
                override suspend fun send(userText: String, preamble: String?) = LlmTurn(line)
                override suspend fun sendToolResults(results: List<Pair<ToolCall, ToolResult>>) = LlmTurn("")
                override fun close() {}
            }
        }
    }

    private val noLookup = QuestionAnswerer { error("an acknowledgement must not be looked up") }

    @Test
    fun theReplyLineParses() {
        assertEquals(CompactCalls.Parsed.Reply, CompactCalls.parse("reply", emptyList()))
        assertEquals(CompactCalls.Parsed.Reply, CompactCalls.parse(" Reply \n", emptyList()))
    }

    @Test
    fun anAcknowledgementGetsAShortReplyWithNoToolAndNoLookup() = runTest {
        val rig = Rig(this)
        runCurrent()
        val engine = CompactEngine(OneLine(CompactFormat.REPLY), CompactEngine.Style.SHORT, chatEngine = null, questions = noLookup)
        val reply = Assistant(rig.home, rig.tools, engine, useUnderstanding = false).handle("thanks")
        assertEquals(ACKNOWLEDGEMENT_REPLY, reply.text)
        assertEquals(AssistantReply.Outcome.REPLIED, reply.outcome)
        assertEquals(AssistantReply.Route.MODEL, reply.route)
        assertTrue(reply.actions.isEmpty())
        assertTrue(rig.lights.log.isEmpty())
        assertEquals("Request: language model (FunctionGemma), replied, tools none, 300 ms", reply.logLine(300, tier = "FunctionGemma"))
    }

    /** The talker words it from the request alone (no results); the fixed sentence is the fallback. */
    @Test
    fun theReplyWriterWordsItFromTheRequestAlone() = runTest {
        val rig = Rig(this)
        runCurrent()
        val seen = ArrayList<ReplyInput>()
        val writer = ReplyWriter { input -> seen += input; "Any time." }
        val engine = CompactEngine(OneLine(CompactFormat.REPLY), CompactEngine.Style.SHORT, chatEngine = null, questions = noLookup)
        val reply = Assistant(rig.home, rig.tools, engine, useUnderstanding = false, replyWriter = { writer }).handle("great, thanks")
        assertEquals("Any time.", reply.text)
        assertEquals(AssistantReply.Outcome.REPLIED, reply.outcome)
        val input = seen.single()
        assertEquals("great, thanks", input.request)
        assertTrue(input.steps.isEmpty())
        assertEquals(AssistantReply.Outcome.REPLIED, input.outcome)
        assertEquals(ACKNOWLEDGEMENT_REPLY, input.template)
    }

    @Test
    fun aFailingOrBlankWriterFallsBackToThePlainReply() = runTest {
        val rig = Rig(this)
        runCurrent()
        for (writer in listOf(ReplyWriter { "" }, ReplyWriter { error("talker crashed") })) {
            val engine = CompactEngine(OneLine(CompactFormat.REPLY), CompactEngine.Style.SHORT, chatEngine = null, questions = noLookup)
            val reply = Assistant(rig.home, rig.tools, engine, useUnderstanding = false, replyWriter = { writer }).handle("cheers")
            assertEquals(ACKNOWLEDGEMENT_REPLY, reply.text)
        }
    }

    /** The talker gets the request with no results; untrained or late, its fallback is the plain reply. */
    @Test
    fun theModelReplyWriterAsksTheTalkerWithNoResults() = runTest {
        val asked = ArrayList<String>()
        val talker = object : LlmEngine {
            override val isAvailable = true
            override suspend fun newSession(systemPrompt: String, tools: List<ToolSpec>, history: List<LlmExchange>) = object : LlmSession {
                override suspend fun send(userText: String, preamble: String?): LlmTurn { asked += userText; return LlmTurn("You're very welcome.") }
                override suspend fun sendToolResults(results: List<Pair<ToolCall, ToolResult>>) = LlmTurn("")
                override fun close() {}
            }
        }
        val input = ReplyInput("thank you", emptyList(), AssistantReply.Outcome.REPLIED)
        val draft = ModelReplyWriter(talker).draft(input)
        assertEquals("You're very welcome.", draft.text)
        assertTrue(draft.fromModel)
        assertEquals("Request: thank you\nResults:\nReply:", asked.single())
        // A reply that claims something happened is refused: the plain reply is said instead.
        val claims = object : LlmEngine {
            override val isAvailable = true
            override suspend fun newSession(systemPrompt: String, tools: List<ToolSpec>, history: List<LlmExchange>) = object : LlmSession {
                override suspend fun send(userText: String, preamble: String?) = LlmTurn("You're welcome, the Kitchen lights are off.")
                override suspend fun sendToolResults(results: List<Pair<ToolCall, ToolResult>>) = LlmTurn("")
                override fun close() {}
            }
        }
        val refused = ModelReplyWriter(claims).draft(ReplyInput("thank you", emptyList(), AssistantReply.Outcome.REPLIED, names = listOf("Kitchen")))
        assertEquals(ACKNOWLEDGEMENT_REPLY, refused.text)
        assertTrue(!refused.fromModel)
        assertEquals(ACKNOWLEDGEMENT_REPLY, ModelReplyWriter(null).draft(input).text)
    }

    /** The talker as the app runs it: what it was asked (instructions, request), and how long it takes to answer. */
    private class Talker(private val answer: String, private val millis: Long = 0) : LlmEngine {
        override val isAvailable = true
        val asked = ArrayList<Triple<String, List<ToolSpec>, String>>()
        override suspend fun newSession(systemPrompt: String, tools: List<ToolSpec>, history: List<LlmExchange>) = object : LlmSession {
            override suspend fun send(userText: String, preamble: String?): LlmTurn {
                asked += Triple(systemPrompt, tools, userText)
                kotlinx.coroutines.delay(millis)
                return LlmTurn(answer)
            }
            override suspend fun sendToolResults(results: List<Pair<ToolCall, ToolResult>>) = LlmTurn("")
            override fun close() {}
        }
    }

    /**
     * The fine-tuned talker (`talker-v1.gguf`, docs/TALKER.md "The fine-tune, round 1") was trained on acknowledgements
     * as `finetune/talker_data.py ack-cases` writes them: [ModelReplyWriter.SYSTEM_PROMPT] as the instructions and
     * `Request: <what was said>\nResults:\nReply:` as the request, with no results. With "Word replies with the talker"
     * on, FunctionGemma's `reply` reaches it in exactly that form, and its trained answers are spoken.
     */
    @Test
    fun withTheTalkerOnAnAcknowledgementReachesItInTheTrainedForm() = runTest {
        for (trained in listOf("You're welcome.", "You're very welcome.", "You're welcome, any time.")) {
            val rig = Rig(this)
            runCurrent()
            val talker = Talker(trained)
            val command = OneLine(CompactFormat.REPLY)
            val engine = CompactEngine(command, CompactEngine.Style.SHORT, chatEngine = null, questions = noLookup)
            val reply = Assistant(rig.home, rig.tools, engine, useUnderstanding = false, replyWriter = { ModelReplyWriter(talker) }).handle("Thanks a lot!")
            assertEquals(trained, reply.text)
            assertEquals(AssistantReply.Outcome.REPLIED, reply.outcome)
            val (system, tools, request) = talker.asked.single()
            assertEquals(ModelReplyWriter.SYSTEM_PROMPT, system)
            assertTrue(tools.isEmpty())
            assertEquals("Request: Thanks a lot!\nResults:\nReply:", request)
            assertEquals(1, command.sessions)
            assertTrue(rig.lights.log.isEmpty())
        }
    }

    /** A late talker, a refused answer or no talker file: the fixed "You're welcome.", never an empty template. */
    @Test
    fun withTheTalkerOnItsFallbackIsYoureWelcome() = runTest {
        val unavailable = object : LlmEngine {
            override val isAvailable = false
            override suspend fun newSession(systemPrompt: String, tools: List<ToolSpec>, history: List<LlmExchange>): LlmSession = error("not installed")
        }
        for (talker in listOf(Talker("You're welcome.", millis = 60_000), Talker("Your timer is set."), Talker(""), unavailable)) {
            val rig = Rig(this)
            runCurrent()
            val engine = CompactEngine(OneLine(CompactFormat.REPLY), CompactEngine.Style.SHORT, chatEngine = null, questions = noLookup)
            val writer = ModelReplyWriter(talker, budgetMillis = 2_000)
            val reply = Assistant(rig.home, rig.tools, engine, useUnderstanding = false, replyWriter = { writer }).handle("cheers")
            assertEquals("You're welcome.", reply.text, "$talker")
            assertEquals(AssistantReply.Outcome.REPLIED, reply.outcome)
        }
    }

    /** "Word replies with the talker" off (no reply writer): FunctionGemma's `reply` is said as the fixed sentence, the talker is not asked. */
    @Test
    fun withTheTalkerOffTheTalkerIsNotAsked() = runTest {
        val rig = Rig(this)
        runCurrent()
        val talker = Talker("Any time.")
        val engine = CompactEngine(OneLine(CompactFormat.REPLY), CompactEngine.Style.SHORT, chatEngine = null, questions = noLookup)
        val writer = ModelReplyWriter(talker)
        val on = false
        val reply = Assistant(rig.home, rig.tools, engine, useUnderstanding = false, replyWriter = { writer.takeIf { on } }).handle("thanks")
        assertEquals("You're welcome.", reply.text)
        assertEquals(AssistantReply.Outcome.REPLIED, reply.outcome)
        assertTrue(talker.asked.isEmpty())
    }

    /** With nothing in the input, the guard lets a short courtesy through and nothing that claims or asks anything. */
    @Test
    fun theGuardOnAnAcknowledgementReply() {
        val input = ReplyInput("thanks", emptyList(), AssistantReply.Outcome.REPLIED, names = listOf("Kitchen", "Floor Lamp"))
        for (ok in listOf("You're welcome.", "Any time.", "Glad to help.", "Happy to help!", "My pleasure.", "You're very welcome."))
            assertEquals(null, ReplyGuard.check(ok, input), ok)
        for (bad in listOf("No problem.", "Anything else?", "The kitchen is off.", "Your timer is set for 10 minutes.", "Floor Lamp on, you're welcome."))
            assertTrue(ReplyGuard.check(bad, input) != null, bad)
    }

    /**
     * The shipped command model has no intent for acknowledgements: it passes them all on to the language model
     * (it does not decline them as "nothing", which would say "Okay, I'll leave things as they are."). "No thanks"
     * is a refusal: declined, or passed on to be declined.
     */
    @Test
    fun theCommandModelPassesAcknowledgementsOn() {
        val planner = CommandPlanner(commandModel.table, HomeConfig(), { true })
        val devices = sampleLights() + sampleTv()
        var passedOn = 0
        val asked = ArrayList<String>()
        for (text in listOf(
            "thanks", "thank you", "cheers", "great, thanks", "thanks a lot", "thank you very much", "lovely, thank you", "perfect, thanks",
            "perfect", "nice one", "thanks, that's all", "cheers mate", "thanks so much", "that's great, thanks", "thank you so much",
            "much appreciated", "ok thanks", "brilliant", "well done",
        )) {
            for (last in listOf(null, ToolCall("control_lights", dev.privateassistant.core.jsonArgs("target" to "Kitchen", "action" to "on")))) {
                val plan = planner.plan(commandModel.read(text), devices, last, null, talking = last != null)
                // Never acted on or declined; a question back ("nice one" read as "the nice one") is a miss, not an action.
                assertTrue(plan !is CommandPlanner.Plan.Call && plan !is CommandPlanner.Plan.Decline && plan !is CommandPlanner.Plan.Undo, "$text (after ${last?.args}): $plan")
                if (plan is CommandPlanner.Plan.Model) passedOn++ else asked += text
            }
        }
        assertTrue(passedOn >= 36, "passed on $passedOn of 38; asked back: $asked")
        // Declined here, or passed on (FunctionGemma is trained to answer it `none`); never acted on.
        val no = planner.plan(commandModel.read("no thanks"), devices, null, null, false)
        assertTrue(no is CommandPlanner.Plan.Decline || no is CommandPlanner.Plan.Model, "no thanks: $no")
    }
}
