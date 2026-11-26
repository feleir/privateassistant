package dev.privateassistant.llmeval

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The desktop engine is only a fair stand-in for the tablet's if it drives the library the same way.
 * These lines decide what the model sees and how it answers; each must read the same in both engines.
 */
class EngineSettingsTest {
    private val app = File(System.getProperty("app.engine.source") ?: "../app/src/main/kotlin/dev/privateassistant/app/llm/LiteRtLlmEngine.kt").readText()
    private val desktop = File("src/main/kotlin/dev/privateassistant/llmeval/JvmLiteRtLlmEngine.kt").readText()

    private val mustMatch = listOf(
        "systemInstruction = Contents.of(systemPrompt)",
        "tools = tools.map { tool(SpecTool(it)) }",
        "samplerConfig = SamplerConfig(",
        "automaticToolCalling = false",
        "extraContext = if (withThinkingOff) mapOf(\"enable_thinking\" to false) else emptyMap()",
        "prefillPrefaceOnInit = prefill",
        "maxOutputToken = outputTokens",
        "private val outputTokens: Int = MAX_OUTPUT_TOKENS",
        "private val contextTokens: Int = MAX_CONTEXT_TOKENS",
        "thinkingConfig = if (withThinkingOff) ThinkingConfig(enableThinking = false) else null",
        "base = create(e, systemPrompt, tools, prefill = true)",
        "return base!!.clone()",
        "c.sendMessage(LlmPrompt.firstTurn(userText, preamble, history))",
        "Content.ToolResponse(call.name, mapOf(\"ok\" to result.ok, \"message\" to result.message))",
        "c.sendMessage(Message.tool(Contents.of(responses)))",
        "override fun getToolDescriptionJsonString(): String = spec.toJson().toString()",
        "for (maxTokens in listOf<Int?>(contextTokens, null))",
        "if (tools.isEmpty() && systemPrompt.length < SHORT_PROMPT_CHARS && base?.isAlive == true && baseKey != key) return create(e, systemPrompt, tools, prefill = false)",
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
    fun limitsAreTheApps() {
        fun constant(src: String, name: String) = Regex("const val $name = (\\d+)").find(src)?.groupValues?.get(1)
        for (name in listOf("MAX_CONTEXT_TOKENS", "MAX_OUTPUT_TOKENS", "SHORT_PROMPT_CHARS")) {
            assertEquals(constant(app, name), constant(desktop, name), name)
            assertEquals(constant(app, name), when (name) {
                "MAX_CONTEXT_TOKENS" -> JvmLiteRtLlmEngine.MAX_CONTEXT_TOKENS
                "SHORT_PROMPT_CHARS" -> JvmLiteRtLlmEngine.SHORT_PROMPT_CHARS
                else -> JvmLiteRtLlmEngine.MAX_OUTPUT_TOKENS
            }.toString())
        }
    }

    private fun lineWith(src: String, needle: String) = src.lines().first { needle in it }.trim()
}
