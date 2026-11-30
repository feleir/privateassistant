package dev.privateassistant.assistant

import dev.privateassistant.assistant.AssistantReply.Route
import dev.privateassistant.assistant.eval.AgendaJudge
import dev.privateassistant.assistant.eval.EvalCase
import dev.privateassistant.assistant.eval.EvalRunner
import dev.privateassistant.assistant.eval.EvalSuite
import dev.privateassistant.assistant.eval.SampleHome
import dev.privateassistant.core.Command
import dev.privateassistant.core.ToolCall
import dev.privateassistant.core.ToolResult
import dev.privateassistant.core.ToolSpec
import dev.privateassistant.core.jsonArgs
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class EvalTest {
    /**
     * Wrong actions of the shipped command model (iteration 13) on built-in cases added for FunctionGemma data v7/v8: it
     * opens Disney+ or Prime Video on "search disney plus for …", "anything new on disney plus" and "new releases on
     * prime video" without searching/browsing (docs/TV.md, "Search on the TV"; docs/NLU.md, iteration 14). Left for its
     * next round.
     */
    private val KNOWN_GAPS = setOf(
        "can you search disney plus for frozen",
        "anything new on disney plus",
        "new releases on prime video",
    )

    private val cases = EvalSuite.build(EvalSuite.loadTemplates(), SampleHome.devices)

    /** Guards the command model: it may decline a request, but must not act wrongly. */
    @Test
    fun commandModelNeverActsWronglyOnTheSampleHome() = runBlocking {
        val report = EvalRunner(SampleHome.devices, understanding = commandModel).run(cases)
        val wrong = report.outcomes.filter { it.wrongAction && it.case.utterance !in KNOWN_GAPS }
        assertEquals(emptyList(), wrong.map { "${it.case.utterance} -> ${it.got} (wanted ${it.expected})" })
        // A known gap must still be one: when the command model stops grabbing it, take it off the list.
        assertEquals(KNOWN_GAPS, report.outcomes.filter { it.wrongAction && it.case.utterance in KNOWN_GAPS }.map { it.case.utterance }.toSet())
        // Asking back on a real request is not a wrong action, but it should be rare (decision rule: at most 5%).
        val unneeded = report.outcomes.filter { !it.case.expectNothing && it.heldBack }
        assertTrue(unneeded.size <= report.outcomes.size / 100, "unneeded questions: ${unneeded.map { "${it.case.utterance} -> ${it.reply}" }}")
        val simple = report.outcomes.filter { it.case.category == "simple" }
        assertTrue(simple.size > 60)
        assertTrue(simple.count { it.route == Route.FAST_PATH } >= simple.size * 95 / 100, "simple commands should not need the language model")
        assertTrue(report.toText().contains("not run"))
    }

    @Test
    fun casesAreStableAndSkipWhatTheHomeLacks() {
        assertEquals(cases.map { it.utterance }, EvalSuite.build(EvalSuite.loadTemplates(), SampleHome.devices).map { it.utterance })
        val noTvNoScenes = SampleHome.devices.filter { it.isLight }
        val reduced = EvalSuite.build(EvalSuite.loadTemplates(), noTvNoScenes)
        assertTrue(reduced.none { it.category == "tv" })
        assertTrue(reduced.none { c -> c.acceptable.flatten().any { it.name == "activate_scene" } })
        assertTrue(reduced.none { "{" in it.utterance })
    }

    /** A scripted model shows the scoring: right effect passes, wrong light fails, acting on a question fails. */
    @Test
    fun modelAnswersAreJudgedByEffect() = runBlocking {
        val llm = object : LlmEngine {
            override val isAvailable = true
            override suspend fun newSession(systemPrompt: String, tools: List<ToolSpec>, history: List<LlmExchange>) = object : LlmSession {
                override suspend fun send(userText: String, preamble: String?): LlmTurn = when {
                    // Differently worded target, same lights: should pass.
                    userText.startsWith("it's too dark in the") ->
                        LlmTurn("", listOf(ToolCall("control_lights", jsonArgs("target" to userText.substringAfter("in the ") + " lights", "brightness" to "100"))))
                    // Wrong light: should fail.
                    userText.startsWith("we don't need") -> LlmTurn("", listOf(ToolCall("control_lights", jsonArgs("target" to "all", "action" to "off"))))
                    // Acting on a general question: should fail.
                    userText == "tell me a joke" -> LlmTurn("", listOf(ToolCall("control_lights", jsonArgs("target" to "all", "action" to "on"))))
                    else -> LlmTurn("I'm not sure.")
                }
                override suspend fun sendToolResults(results: List<Pair<ToolCall, ToolResult>>) = LlmTurn("Done.")
                override fun close() {}
            }
        }
        val report = EvalRunner(SampleHome.devices, llm = llm, understanding = null, veto = false).run(cases)
        fun outcomes(prefix: String) = report.outcomes.filter { it.case.utterance.startsWith(prefix) }
        assertTrue(outcomes("it's too dark").let { it.isNotEmpty() && it.all { o -> o.passed && o.route == Route.MODEL } })
        assertTrue(outcomes("we don't need").let { it.isNotEmpty() && it.none { o -> o.passed } })
        assertTrue(outcomes("tell me a joke").none { it.passed })
        assertTrue(outcomes("what's the capital").all { it.passed })
        assertTrue(report.modelAccuracy > 0.0 && report.modelAccuracy < 0.5)
        assertTrue(report.verdict().contains("rarely chooses"))
        assertEquals("level:40", EvalRunner.signature(Command.SetLevel(0.42f)))
        assertEquals("white:warm", EvalRunner.signature(Command.SetColorTemp(2700)))
    }

    /** With the command model skipped every case reaches the language model, follow-ups included, and engine speed is reported. */
    @Test
    fun skippingTheCommandModelScoresTheLanguageModelOnEveryCase() = runBlocking {
        val seen = ArrayList<String>()
        val llm = object : LlmEngine {
            override val isAvailable = true
            override val lastStats = LlmStats(prefillTokens = 40, prefillTokensPerSecond = 200.0, decodeTokens = 12, decodeTokensPerSecond = 9.5, timeToFirstTokenSeconds = 0.4)
            override suspend fun newSession(systemPrompt: String, tools: List<ToolSpec>, history: List<LlmExchange>) = object : LlmSession {
                override suspend fun send(userText: String, preamble: String?): LlmTurn {
                    seen += userText
                    return LlmTurn("I'm not sure.")
                }
                override suspend fun sendToolResults(results: List<Pair<ToolCall, ToolResult>>) = LlmTurn("Done.")
                override fun close() {}
            }
        }
        val report = EvalRunner(SampleHome.devices, llm = llm, skipUnderstanding = true).run(cases)
        assertTrue(report.outcomes.all { it.route == Route.MODEL })
        assertTrue(seen.any { it.startsWith("turn on the ") })
        assertTrue(seen.contains("undo"))
        val text = report.toText()
        assertTrue(text.contains("Command model skipped"))
        assertTrue(text.contains("writing 9.5 tokens/s"), text)
    }

    /** Alarms, reminders and lists are judged by what the call does: the same alarm passes, another hour or day does not. */
    @Test
    fun agendaCallsAreJudgedByWhatTheyDo() = runBlocking {
        val judge = AgendaJudge(this)
        suspend fun same(a: ToolCall, b: ToolCall) = judge.effect(a) == judge.effect(b)
        fun alarm(vararg a: Pair<String, Any?>) = ToolCall("alarm", jsonArgs(*a))
        fun reminder(vararg a: Pair<String, Any?>) = ToolCall("reminder", jsonArgs(*a))
        fun lists(vararg a: Pair<String, Any?>) = ToolCall("lists", jsonArgs(*a))
        assertTrue(same(alarm("action" to "set", "time" to "6:30"), alarm("action" to "set", "time" to "half past six")))
        assertTrue(same(alarm("action" to "set", "time" to "4 pm", "day" to "today"), alarm("action" to "set", "time" to "4", "day" to "this afternoon")))
        assertTrue(same(alarm("action" to "set", "time" to "7", "repeat" to "weekdays"), alarm("action" to "set", "time" to "seven", "repeat" to "every weekday")))
        assertFalse(same(alarm("action" to "set", "time" to "7"), alarm("action" to "set", "time" to "7", "day" to "friday")))
        assertFalse(same(alarm("action" to "set", "time" to "6:30"), alarm("action" to "set", "time" to "6:15")))
        assertFalse(same(alarm("action" to "stop"), alarm("action" to "list")))
        assertTrue(same(alarm("action" to "snooze"), alarm("action" to "snooze", "minutes" to 10)))
        assertFalse(same(alarm("action" to "snooze", "minutes" to 5), alarm("action" to "snooze")))
        assertTrue(same(alarm("action" to "cancel", "time" to "7"), alarm("action" to "cancel", "time" to "7 o'clock")))
        assertFalse(same(alarm("action" to "cancel", "time" to "7"), alarm("action" to "cancel", "time" to "7:15")))
        assertTrue(same(reminder("action" to "add", "in" to "1.5 hours", "text" to "collect the parcel"), reminder("action" to "add", "in" to "an hour and a half", "text" to "to collect the parcel")))
        assertFalse(same(reminder("action" to "add", "time" to "5", "text" to "call mum"), reminder("action" to "add", "time" to "5", "text" to "call dad")))
        assertTrue(same(reminder("action" to "cancel", "about" to "bank"), reminder("action" to "cancel", "about" to "call the bank")))
        assertFalse(same(reminder("action" to "cancel", "about" to "bank"), reminder("action" to "cancel", "about" to "call")))
        assertTrue(same(lists("action" to "add", "list" to "shopping", "items" to "eggs, bread"), lists("action" to "add", "items" to "eggs and bread")))
        assertFalse(same(lists("action" to "add", "list" to "todo", "items" to "milk"), lists("action" to "add", "items" to "milk")))
        assertTrue(same(lists("action" to "remove", "list" to "todo", "items" to "fix the gate"), lists("action" to "remove", "items" to "fix the gate")))
        assertFalse(same(lists("action" to "read", "list" to "todo"), lists("action" to "read")))
        coroutineContext.cancelChildren()
    }

    /** "Undo" is judged by the lights' final state: doing nothing after a change fails. */
    @Test
    fun undoIsJudgedByTheFinalState() = runBlocking {
        val case = { say: String -> EvalCase("undo", say, emptyList(), expectNothing = false, before = listOf("turn off the kitchen"), expectRestored = true) }
        val report = EvalRunner(SampleHome.devices).run(listOf(case("undo"), case("hello there")))
        assertEquals(listOf(true, false), report.outcomes.map { it.passed })
        val followUps = cases.filter { it.category == "followup" || it.category == "undo" }
        assertTrue(followUps.size > 20 && followUps.any { it.before.isNotEmpty() })
    }
}
