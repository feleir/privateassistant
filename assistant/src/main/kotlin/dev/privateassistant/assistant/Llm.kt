package dev.privateassistant.assistant

import dev.privateassistant.core.ToolCall
import dev.privateassistant.core.ToolResult
import dev.privateassistant.core.ToolSpec
import dev.privateassistant.core.i18n.Prompts

/**
 * What the model produced in one turn: text for the user, tool calls, or both. [outcome] marks a turn with no
 * calls that asks back ([AssistantReply.Outcome.ASKED]) or deliberately does nothing ([AssistantReply.Outcome.DECLINED]),
 * as a compact-format model's `ask(...)` and `none` do (CompactEngine). [outsideText] marks text from outside the
 * home (a looked-up answer, GeneralQuestions): spoken, but never handed back to the model in a later request.
 */
data class LlmTurn(
    val text: String,
    val toolCalls: List<ToolCall> = emptyList(),
    val outcome: AssistantReply.Outcome = AssistantReply.Outcome.DONE,
    val outsideText: Boolean = false,
)

/** One earlier request and the answer that was spoken, for follow-ups like "and the bedroom?". */
data class LlmExchange(val user: String, val assistant: String)

/** Speed of the most recent model turn, when the engine can measure it. */
data class LlmStats(
    val prefillTokens: Int,
    val prefillTokensPerSecond: Double,
    val decodeTokens: Int,
    val decodeTokensPerSecond: Double,
    val timeToFirstTokenSeconds: Double,
)

/**
 * One conversation with the model. Not thread-safe; calls are sequential.
 *
 * [send] and [sendToolResults] must stop promptly when the calling coroutine is cancelled (the
 * timeout and the Stop button rely on it), and [close] must return promptly too: an
 * implementation backed by a blocking native call cancels it and finishes closing in the
 * background. Until that has happened the engine must not start another session.
 */
interface LlmSession : AutoCloseable {
    /**
     * The user's request. [preamble] is per-request context, such as the current time, that
     * belongs in the same user turn ahead of the text and never in the cached instructions.
     *
     * The turn may not be the model's own words: in the app a `chat` answer is handed to GeneralQuestions
     * (CompactEngine), and the turn is then a Wikipedia lookup or a decline, with [LlmTurn.outsideText] set for a
     * looked-up answer.
     */
    suspend fun send(userText: String, preamble: String? = null): LlmTurn

    /**
     * [send], handing [onText] each piece of the answer's text as it is written, so it can be spoken before it is
     * finished (docs/TALKER.md, "Streaming into speech"). [onText] may be called on any thread and must return at
     * once. The default, for an engine that cannot stream, hands over the whole text once [send] has returned.
     */
    suspend fun stream(userText: String, preamble: String? = null, onText: (String) -> Unit): LlmTurn =
        send(userText, preamble).also { if (it.text.isNotEmpty()) onText(it.text) }

    /** Returns the results of the tool calls from the previous turn and gets the model's follow-up. */
    suspend fun sendToolResults(results: List<Pair<ToolCall, ToolResult>>): LlmTurn
}

/**
 * An on-device language model that may call tools. The app provides the implementation (FunctionGemma through
 * CompactEngine, which turns its compact command lines into tool calls); this module only depends on the contract
 * so it can be tested with a scripted fake.
 */
interface LlmEngine {
    /** False until a model is downloaded and can be loaded. */
    val isAvailable: Boolean

    /**
     * Opens a conversation. [systemPrompt] and [tools] stay the same from one request to the next
     * (no clock in them), so an implementation may process them once and reuse the result.
     * [history] holds the last one or two exchanges, oldest first, for follow-up questions.
     * Sessions never overlap: a second call waits until the first session is closed.
     */
    suspend fun newSession(systemPrompt: String, tools: List<ToolSpec>, history: List<LlmExchange> = emptyList()): LlmSession

    /** Measurements of the most recent turn, or null when the engine does not measure. */
    val lastStats: LlmStats? get() = null
}

/**
 * Thrown by [LlmEngine.newSession] when the model cannot be used at all (its file is installed but will not load):
 * the assistant answers as it does with no model, instead of reporting a failure.
 */
class LlmUnavailableException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * How the first user turn is written when an engine cannot keep history as separate messages. The labels are the
 * language pack's (`command.earlier`, `command.user`, `command.you`, `command.request`), which FunctionGemma was trained
 * on in English.
 */
object LlmPrompt {
    fun firstTurn(userText: String, preamble: String?, history: List<LlmExchange>): String = buildString {
        val prompts = Prompts.current
        if (history.isNotEmpty()) {
            append(prompts.commandEarlier()).append('\n')
            for (h in history) {
                append(prompts.commandUser(h.user)).append('\n')
                append(prompts.commandYou(h.assistant)).append('\n')
            }
            append('\n')
        }
        if (!preamble.isNullOrBlank()) append(preamble.trim()).append('\n')
        append(if (history.isNotEmpty() || !preamble.isNullOrBlank()) prompts.commandRequest(userText) else userText)
    }
}
