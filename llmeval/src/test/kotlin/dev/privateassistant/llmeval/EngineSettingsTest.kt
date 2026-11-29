package dev.privateassistant.llmeval

import dev.privateassistant.assistant.LiteRtSettings
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The desktop engine is only a fair stand-in for the tablet's if it drives the library the same way.
 * These lines decide what the model sees and how it answers; each must read the same in both engines.
 *
 * The app's engine hosts only the command tier (FunctionGemma), so it has no tool declarations, no thinking flags and
 * no second short prompt; the desktop engine keeps them for the retired models llmeval can still score. Its limits
 * are the command tier's ([LiteRtSettings]), which the shipped file needs: a 1,024-token KV cache.
 */
class EngineSettingsTest {
    private val app = File(System.getProperty("app.engine.source") ?: "../app/src/main/kotlin/dev/privateassistant/app/llm/LiteRtLlmEngine.kt").readText()
    private val desktop = File("src/main/kotlin/dev/privateassistant/llmeval/JvmLiteRtLlmEngine.kt").readText()

    private val mustMatch = listOf(
        "systemInstruction = Contents.of(systemPrompt)",
        "samplerConfig = SamplerConfig(",
        "automaticToolCalling = false",
        "prefillPrefaceOnInit = prefill",
        "maxOutputToken = outputTokens",
        "return base!!.clone()",
        "c.sendMessage(LlmPrompt.firstTurn(userText, preamble, history))",
        "Content.ToolResponse(call.name, mapOf(\"ok\" to result.ok, \"message\" to result.message))",
        "c.sendMessage(Message.tool(Contents.of(responses)))",
        "for (maxTokens in listOf<Int?>(contextTokens, null))",
        "LiteRtSettings.toJson(it.arguments)",
    )

    @Test
    fun desktopEngineConfiguresTheModelLikeTheApp() {
        for (line in mustMatch) {
            assertTrue(line in app, "the app's engine no longer contains: $line")
            assertTrue(line in desktop, "the desktop engine does not contain: $line")
        }
        assertEquals(lineWith(app, "SamplerConfig(topK"), lineWith(desktop, "SamplerConfig(topK"))
    }

    @Test
    fun appEngineHasOnlyTheCommandTiersPath() {
        for (line in listOf(
            "require(tools.isEmpty())",
            "tools = emptyList()",
            "base = create(e, systemPrompt, prefill = true)",
            "val backend = Backend.CPU()",
        )) {
            assertTrue(line in app, "the app's engine no longer contains: $line")
        }
        for (gone in listOf("SpecTool", "ThinkingConfig", "enable_thinking", "Backend.GPU", "SHORT_PROMPT_CHARS")) {
            assertFalse(gone in app, "the app's engine has $gone again: the command tier takes none; see the class KDoc")
        }
        // The desktop engine still declares tools and turns thinking off for those retired models.
        assertTrue("base = create(e, systemPrompt, tools, prefill = true)" in desktop)
        assertTrue("thinkingConfig = if (withThinkingOff) ThinkingConfig(enableThinking = false) else null" in desktop)
    }

    @Test
    fun appLimitsAreTheCommandTiers() {
        assertTrue("private val contextTokens: Int = LiteRtSettings.COMMAND_TIER_CONTEXT_TOKENS" in app)
        assertTrue("private val outputTokens: Int = LiteRtSettings.COMMAND_TIER_OUTPUT_TOKENS" in app)
        // The shipped FunctionGemma file was converted with a 1,024-token KV cache (…_ekv1024.litertlm).
        assertEquals(1024, LiteRtSettings.COMMAND_TIER_CONTEXT_TOKENS)
        assertEquals(128, LiteRtSettings.COMMAND_TIER_OUTPUT_TOKENS)
    }

    private fun lineWith(src: String, needle: String) = src.lines().first { needle in it }.trim()
}
