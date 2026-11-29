package dev.privateassistant.llmeval

import dev.privateassistant.assistant.LlmEngine
import dev.privateassistant.assistant.LlmExchange
import dev.privateassistant.assistant.LlmSession
import dev.privateassistant.assistant.LlmStats
import dev.privateassistant.assistant.LlmTurn
import dev.privateassistant.core.ToolCall
import dev.privateassistant.core.ToolResult
import dev.privateassistant.core.ToolSpec

/** One model turn as the assistant saw it. */
data class RecordedTurn(
    /** "user" for the request, "tool" for tool results handed back. */
    val kind: String,
    val input: String,
    val text: String,
    val calls: List<ToolCall>,
    val millis: Long,
    val stats: LlmStats?,
    val error: String? = null,
)

class RecordedSession(val systemPrompt: String, val tools: List<ToolSpec>, val history: List<LlmExchange>) {
    val turns = ArrayList<RecordedTurn>()

    /** What the user said in this request and the earlier ones it carries. */
    var said: String = history.joinToString(" ") { it.user }
    val calls: List<ToolCall> get() = turns.flatMap { it.calls }
}

/**
 * Changes what the model is shown, to compare instructions or tool descriptions without touching
 * the assistant. [APP] passes the app's own text through unchanged.
 */
class PromptVariant(
    val name: String,
    val describe: String,
    val systemPrompt: (String) -> String = { it },
    val tools: (List<ToolSpec>) -> List<ToolSpec> = { it },
    /**
     * Applied to each call before the app's tools see it, with the words of the request and the earlier
     * requests: to measure a more forgiving or a stricter tool. Null drops the call.
     */
    val rewrite: (ToolCall, String) -> ToolCall? = { call, _ -> call },
) {
    companion object {
        val APP = PromptVariant("app", "The app's instructions and tool descriptions, unchanged.")
    }
}

/** Said instead when a variant's [PromptVariant.rewrite] drops every call of a turn. */
const val DROPPED_REPLY = "Which one do you mean?"

/** Wraps an engine, applies a [PromptVariant] and records every session and turn. */
class RecordingEngine(private val inner: LlmEngine, private val variant: PromptVariant = PromptVariant.APP) : LlmEngine {
    val sessions = ArrayList<RecordedSession>()

    override val isAvailable: Boolean get() = inner.isAvailable
    override val lastStats: LlmStats? get() = inner.lastStats

    override suspend fun newSession(systemPrompt: String, tools: List<ToolSpec>, history: List<LlmExchange>): LlmSession {
        val prompt = variant.systemPrompt(systemPrompt)
        val specs = variant.tools(tools)
        val log = RecordedSession(prompt, specs, history)
        synchronized(sessions) { sessions += log }
        val session = inner.newSession(prompt, specs, history)
        return object : LlmSession {
            override suspend fun send(userText: String, preamble: String?): LlmTurn {
                log.said = (log.said + " " + userText).trim()
                return record(log, "user", listOfNotNull(preamble, userText).joinToString("\n")) { session.send(userText, preamble) }
            }

            override suspend fun sendToolResults(results: List<Pair<ToolCall, ToolResult>>): LlmTurn =
                record(log, "tool", results.joinToString("; ") { (call, result) -> "${call.name}: ${result.message}" }) { session.sendToolResults(results) }

            override fun close() = session.close()
        }
    }

    private suspend fun record(log: RecordedSession, kind: String, input: String, block: suspend () -> LlmTurn): LlmTurn {
        val start = System.nanoTime()
        try {
            val turn = block().let { t ->
                if (t.toolCalls.isEmpty()) return@let t
                val kept = t.toolCalls.mapNotNull { variant.rewrite(it, log.said) }
                if (kept.isEmpty() && t.text.isBlank()) LlmTurn(DROPPED_REPLY) else t.copy(toolCalls = kept)
            }
            synchronized(sessions) { log.turns += RecordedTurn(kind, input, turn.text, turn.toolCalls, (System.nanoTime() - start) / 1_000_000, inner.lastStats) }
            return turn
        } catch (t: Throwable) {
            synchronized(sessions) { log.turns += RecordedTurn(kind, input, "", emptyList(), (System.nanoTime() - start) / 1_000_000, null, t.toString()) }
            throw t
        }
    }
}
