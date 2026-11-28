package dev.privateassistant.llmeval

import dev.privateassistant.assistant.LlmEngine
import dev.privateassistant.assistant.LlmExchange
import dev.privateassistant.assistant.LlmSession
import dev.privateassistant.assistant.LlmTurn
import dev.privateassistant.core.ToolCall
import dev.privateassistant.core.ToolResult
import dev.privateassistant.core.ToolSpec
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DevSplitTest {
    @Test
    fun exactAndOutcomeAreDevEvalsMeasures() {
        // Lines in any order are the same answer; a different value is not.
        assertTrue(DevSplit.same("control_lights target=Hall action=off\ncontrol_lights target=Den action=off", "control_lights target=Den action=off\n control_lights target=Hall action=off "))
        assertFalse(DevSplit.same("control_lights target=Hall action=off", "control_lights target=Hall action=on"))
        assertFalse(DevSplit.same("ask(Which one?)", "ask(Which light?)"))
        assertEquals("ask", DevSplit.outcome("ask(Which one?)"))
        assertEquals("none", DevSplit.outcome("none"))
        assertEquals("chat", DevSplit.outcome("chat"))
        assertEquals("empty", DevSplit.outcome("  "))
        assertEquals("calls:control_lights,control_tv", DevSplit.outcome("control_tv action=off\ncontrol_lights target=TV action=off"))
    }

    @Test
    fun eachRowIsSentAsWrittenWithItsOwnInstructionsAndScoredPerKind() {
        val file = File.createTempFile("dev", ".jsonl").apply { deleteOnExit() }
        fun row(kind: String, system: String, user: String, target: String) =
            """{"kind":"$kind","system":"$system","tools":[],"messages":[{"role":"user","content":"$user"},{"role":"assistant","content":"$target"}]}"""
        file.writeText(
            listOf(
                row("tv_alone", "Home A", "Now: x\\nRequest: tv off", "control_tv action=off"),
                row("tv_alone", "Home B", "Now: y\\nRequest: switch the tv off", "control_tv action=off"),
                row("comparison", "Home A", "Now: z\\nRequest: the lamp is brighter than the old one", "none"),
            ).joinToString("\n"),
        )
        val rows = DevSplit.read(file)
        val seen = ArrayList<Pair<String, String>>()
        val engine = object : LlmEngine {
            override val isAvailable = true
            override suspend fun newSession(systemPrompt: String, tools: List<ToolSpec>, history: List<LlmExchange>): LlmSession {
                assertTrue(tools.isEmpty() && history.isEmpty())
                return object : LlmSession {
                    override suspend fun send(userText: String, preamble: String?): LlmTurn {
                        seen += systemPrompt to userText
                        return LlmTurn(if ("switch" in userText) "control_lights target=TV action=off" else if ("brighter" in userText) "none" else "control_tv action=off")
                    }
                    override suspend fun sendToolResults(results: List<Pair<ToolCall, ToolResult>>) = LlmTurn("")
                    override fun close() {}
                }
            }
        }
        val answers = DevSplit.answer(engine, rows)
        assertEquals(listOf("Home A" to "Now: x\nRequest: tv off", "Home B" to "Now: y\nRequest: switch the tv off", "Home A" to "Now: z\nRequest: the lamp is brighter than the old one"), seen)
        val table = DevSplit.table(rows, answers)
        assertTrue(Regex("comparison +1 +exact 100.0%").containsMatchIn(table), table)
        assertTrue(Regex("tv_alone +2 +exact +50.0%").containsMatchIn(table), table)
        assertTrue(Regex("all +3 +exact +66.7%").containsMatchIn(table), table)
    }
}
