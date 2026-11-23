package dev.privateassistant.assistant

import dev.privateassistant.core.ToolCall
import dev.privateassistant.core.ToolResult
import dev.privateassistant.core.ToolSpec

/** What the model produced in one turn: text for the user, tool calls, or both. */
data class LlmTurn(val text: String, val toolCalls: List<ToolCall> = emptyList())

/** One conversation with the model. Not thread-safe; calls are sequential. */
interface LlmSession : AutoCloseable {
    suspend fun send(userText: String): LlmTurn

    /** Returns the results of the tool calls from the previous turn and gets the model's follow-up. */
    suspend fun sendToolResults(results: List<Pair<ToolCall, ToolResult>>): LlmTurn
}

/**
 * An on-device language model with native tool calling. The app provides the
 * implementation; this module only depends on the contract so it can be tested
 * with a scripted fake.
 */
interface LlmEngine {
    /** False until a model is downloaded and can be loaded. */
    val isAvailable: Boolean

    suspend fun newSession(systemPrompt: String, tools: List<ToolSpec>): LlmSession
}
