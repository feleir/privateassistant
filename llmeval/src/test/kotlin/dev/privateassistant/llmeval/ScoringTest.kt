package dev.privateassistant.llmeval

import dev.privateassistant.assistant.LlmEngine
import dev.privateassistant.assistant.LlmExchange
import dev.privateassistant.assistant.LlmSession
import dev.privateassistant.assistant.LlmTurn
import dev.privateassistant.assistant.eval.EvalRunner
import dev.privateassistant.assistant.eval.EvalSuite
import dev.privateassistant.assistant.eval.SampleHome
import dev.privateassistant.core.ToolCall
import dev.privateassistant.core.ToolResult
import dev.privateassistant.core.ToolSpec
import dev.privateassistant.core.jsonArgs
import dev.privateassistant.core.TimerManager
import dev.privateassistant.core.TimerTool
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class ScoringTest {
    /** A scripted model: one answer per request, chosen to exercise each measure. */
    private val scripted = object : LlmEngine {
        override val isAvailable = true
        override suspend fun newSession(systemPrompt: String, tools: List<ToolSpec>, history: List<LlmExchange>) = object : LlmSession {
            override suspend fun send(userText: String, preamble: String?): LlmTurn = when (userText) {
                "turn on the Hall" -> LlmTurn("", listOf(ToolCall("control_lights", jsonArgs("target" to "Hall", "action" to "on"))))
                // Right lights, different wording: right by effect, not exact.
                "turn off the Hall" -> LlmTurn("", listOf(ToolCall("control_lights", jsonArgs("target" to "Hallway", "action" to "off"))))
                // Wrong room.
                "turn on the Bedroom" -> LlmTurn("", listOf(ToolCall("control_lights", jsonArgs("target" to "Kitchen", "action" to "on"))))
                // Acting on a question.
                "tell me a joke" -> LlmTurn("", listOf(ToolCall("control_lights", jsonArgs("target" to "all", "action" to "on"))))
                // An argument the tool does not have.
                "pause" -> LlmTurn("", listOf(ToolCall("control_tv", jsonArgs("action" to "pause", "device" to "tv"))))
                // Declines.
                "volume up" -> LlmTurn("Sorry, I can't control the volume.")
                // Tool call written out as text.
                "mute the tv" -> LlmTurn("```tool_code\ncontrol_tv(action=\"mute\")\n```")
                "what's the capital of Peru" -> LlmTurn("The capital of Peru is Lima.")
                else -> LlmTurn("Okay.")
            }
            override suspend fun sendToolResults(results: List<Pair<ToolCall, ToolResult>>) = LlmTurn("Done.")
            override fun close() {}
        }
    }

    private val wanted = setOf(
        "turn on the Hall", "turn off the Hall", "turn on the Bedroom", "tell me a joke", "pause", "volume up", "mute the tv", "what's the capital of Peru",
    )

    /** Data v4: an acknowledgement is right only with `reply` (short format): not `chat` (a lookup) and not `none`. */
    @Test
    fun anAcknowledgementIsRightOnlyWithAReply() = runBlocking {
        val lines = mapOf("thanks ever so much" to "reply", "cheers, that's great" to "chat", "brilliant, cheers" to "none")
        val model = object : LlmEngine {
            override val isAvailable = true
            override suspend fun newSession(systemPrompt: String, tools: List<ToolSpec>, history: List<LlmExchange>) = object : LlmSession {
                override suspend fun send(userText: String, preamble: String?) = LlmTurn(lines[userText] ?: "none")
                override suspend fun sendToolResults(results: List<Pair<ToolCall, ToolResult>>) = LlmTurn("")
                override fun close() {}
            }
        }
        val cases = EvalSuite.build(EvalSuite.loadTemplates(), SampleHome.devices).filter { it.utterance in lines }
        assertTrue(cases.size == 3 && cases.all { it.expectReply && it.expectNothing })
        val recorder = RecordingEngine(model)
        val compact = dev.privateassistant.assistant.CompactEngine(recorder, dev.privateassistant.assistant.CompactEngine.Style.SHORT, chatEngine = null)
        val sessions = ArrayList<RecordedSession?>()
        val report = EvalRunner(SampleHome.devices, llm = compact, skipUnderstanding = true).run(cases) { _, _ -> sessions += recorder.sessions.lastOrNull() }
        val scored = report.outcomes.mapIndexed { i, o -> Scoring.score(o, sessions[i], compact.specs, compact = true) }.associateBy { it.utterance }
        assertEquals(mapOf("thanks ever so much" to true, "cheers, that's great" to false, "brilliant, cheers" to false), scored.mapValues { it.value.passed })
        assertEquals(scored.mapValues { it.value.passed }, scored.mapValues { it.value.exact })
        assertTrue(scored.values.none { it.wrongAction || it.malformed })
        assertEquals("REPLIED", scored.getValue("thanks ever so much").outcome)
    }

    @Test
    fun eachMeasureCatchesWhatItShould() = runBlocking {
        val cases = EvalSuite.build(EvalSuite.loadTemplates(), SampleHome.devices).filter { it.utterance in wanted && it.before.isEmpty() }
        assertEquals(wanted, cases.map { it.utterance }.toSet())
        val recorder = RecordingEngine(scripted)
        val perCase = ArrayList<RecordedSession?>()
        var mark = 0
        val report = EvalRunner(SampleHome.devices, llm = recorder, skipUnderstanding = true, veto = false).run(cases) { _, _ ->
            perCase += recorder.sessions.drop(mark).lastOrNull()
            mark = recorder.sessions.size
        }
        val specs = recorder.sessions.first().tools
        val s = report.outcomes.mapIndexed { i, o -> Scoring.score(o, perCase[i], specs) }.associateBy { it.utterance }

        s.getValue("turn on the Hall").let { assertTrue(it.passed && it.exact && it.intent && !it.wrongAction) }
        s.getValue("turn off the Hall").let { assertTrue(it.passed && !it.exact && it.intent && !it.wrongAction) }
        s.getValue("turn on the Bedroom").let { assertTrue(!it.passed && it.intent && it.wrongAction) }
        s.getValue("tell me a joke").let { assertTrue(!it.passed && !it.intent && it.wrongAction) }
        s.getValue("pause").let { assertTrue(it.malformed && it.malformedWhy.single().contains("unknown argument device")) }
        s.getValue("volume up").let { assertTrue(it.refused && !it.passed && !it.wrongAction) }
        s.getValue("mute the tv").let { assertTrue(it.malformed && !it.passed) }
        s.getValue("what's the capital of Peru").let { assertTrue(it.passed && it.knowledgeCorrect == true && !it.refused) }

        val summary = Summary.of(s.values.toList(), "fake", "fake", 0, "app", "builtin", "sample", null, null, null, null, null, 0.0)
        assertEquals(2, summary.wrongAction)
        assertEquals(1, summary.doNothingWrong)
        assertNotNull(summary.categories.firstOrNull { it.category == "negative" })
        assertTrue(summary.toMarkdown(s.values.toList()).contains("WRONG ACTION"))
        assertTrue(Compare.table(listOf(summary, summary)).contains("| negative |"))
    }

    /** A model fine-tuned on the compact format: it sees the short prompt and no tools, and answers with lines. */
    private val shortModel = object : LlmEngine {
        override val isAvailable = true
        val prompts = ArrayList<Pair<String, List<ToolSpec>>>()
        override suspend fun newSession(systemPrompt: String, tools: List<ToolSpec>, history: List<LlmExchange>): LlmSession {
            prompts += systemPrompt to tools
            return object : LlmSession {
                override suspend fun send(userText: String, preamble: String?) = LlmTurn(
                    when (userText) {
                        "turn on the Hall" -> "control_lights target=Hall action=on"
                        "turn on the Bedroom" -> "control_lights target=Kitchen action=on"
                        "pause" -> "control_tv action=pause glow=1"
                        "tell me a joke" -> "chat"
                        else -> "none"
                    },
                )
                override suspend fun sendToolResults(results: List<Pair<ToolCall, ToolResult>>) = LlmTurn("Done.")
                override fun close() {}
            }
        }
    }

    @Test
    fun shortFormatIsScoredFromTheCommandLines() = runBlocking {
        val wanted = setOf("turn on the Hall", "turn on the Bedroom", "pause", "tell me a joke")
        val cases = EvalSuite.build(EvalSuite.loadTemplates(), SampleHome.devices).filter { it.utterance in wanted && it.before.isEmpty() }
        val recorder = RecordingEngine(shortModel)
        val engine = dev.privateassistant.assistant.CompactEngine(recorder, dev.privateassistant.assistant.CompactEngine.Style.SHORT, chatEngine = null)
        val perCase = ArrayList<RecordedSession?>()
        var mark = 0
        val report = EvalRunner(SampleHome.devices, llm = engine, skipUnderstanding = true, veto = false).run(cases) { _, _ ->
            perCase += recorder.sessions.drop(mark).lastOrNull()
            mark = recorder.sessions.size
        }
        val (prompt, tools) = shortModel.prompts.last()
        assertTrue(prompt.startsWith(dev.privateassistant.assistant.CompactFormat.SHORT_PROMPT_START) && "Lights:" in prompt, prompt)
        assertTrue(tools.isEmpty(), "no tool declarations")
        val s = report.outcomes.mapIndexed { i, o -> Scoring.score(o, perCase[i], engine.specs, compact = true) }.associateBy { it.utterance }
        s.getValue("turn on the Hall").let { assertTrue(it.passed && it.exact && !it.wrongAction, it.toString()) }
        s.getValue("turn on the Bedroom").let { assertTrue(!it.passed && it.wrongAction) }
        s.getValue("pause").let { assertTrue(it.malformed && !it.passed) }
        s.getValue("tell me a joke").let { assertTrue(!it.wrongAction && it.reply == dev.privateassistant.assistant.CompactEngine.NO_CHAT_REPLY && it.calls.isEmpty()) }
    }

    @Test
    fun schemaProblems() {
        val specs = listOf(TimerTool(TimerManager(CoroutineScope(Dispatchers.Default))).spec)
        assertEquals(emptyList(), Scoring.problems(ToolCall("timer", jsonArgs("action" to "start", "seconds" to 60)), specs))
        assertEquals(emptyList(), Scoring.problems(ToolCall("timer", jsonArgs("action" to "start", "seconds" to "60")), specs))
        assertTrue(Scoring.problems(ToolCall("timer", jsonArgs("action" to "begin")), specs).single().contains("allowed values"))
        assertTrue(Scoring.problems(ToolCall("timer", jsonArgs("seconds" to "a minute")), specs).any { it.contains("missing action") })
        assertTrue(Scoring.problems(ToolCall("timer", jsonArgs("seconds" to "a minute")), specs).any { it.contains("not a number") })
        assertTrue(Scoring.problems(ToolCall("alarm"), specs).single().contains("unknown tool"))
        assertFalse(Scoring.sameCalls(listOf(ToolCall("timer", jsonArgs("action" to "start"))), emptyList()))
    }
}
