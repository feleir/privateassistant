package dev.privateassistant.assistant

import dev.privateassistant.core.ToolCall
import dev.privateassistant.core.ToolResult
import dev.privateassistant.core.ToolSpec

/**
 * Runs [inner] with the compact command format ([CompactCalls]) instead of native tool declarations:
 * the model sees a short instruction and the home's names and answers with one command line, which
 * is parsed and checked against the tools' schemas. A `chat` answer is handed to a short chat
 * conversation on the same engine; lookups and failures are spoken from the tool's own message.
 *
 * Experimental (docs/MODEL-PLAN.md, "Candidate models with a short prompt"): scored with
 * `llmeval --format compact` before the app uses it.
 */
class CompactEngine(private val inner: LlmEngine) : LlmEngine {
    override val isAvailable: Boolean get() = inner.isAvailable
    override val lastStats: LlmStats? get() = inner.lastStats

    /** The tools of the last session, for scoring: the inner session itself is given none. */
    @Volatile var specs: List<ToolSpec> = emptyList()
        private set

    override suspend fun newSession(systemPrompt: String, tools: List<ToolSpec>, history: List<LlmExchange>): LlmSession {
        val names = systemPrompt.lines().filter { line -> NAME_LINES.any { line.startsWith(it) } }.joinToString("\n")
        specs = tools
        val commands = inner.newSession(CompactCalls.instructions(tools, names), emptyList(), history)
        return Session(commands, tools, history)
    }

    private inner class Session(
        private var open: LlmSession?,
        private val tools: List<ToolSpec>,
        private val history: List<LlmExchange>,
    ) : LlmSession {
        override suspend fun send(userText: String, preamble: String?): LlmTurn {
            val session = checkNotNull(open) { "Session is closed" }
            val answer = session.send(userText, preamble)
            return when (val parsed = CompactCalls.parse(answer.text, tools)) {
                is CompactCalls.Parsed.Calls -> LlmTurn("", parsed.calls)
                CompactCalls.Parsed.Nothing -> LlmTurn("Okay, I'll leave it.")
                // The model's own sentence when it wrote one ("There is no garage light."), not a bare list of names.
                is CompactCalls.Parsed.Ask -> LlmTurn(parsed.question.takeIf { it.endsWith("?") || it.endsWith(".") } ?: "Which one do you mean?")
                CompactCalls.Parsed.Chat -> chat(userText, preamble)
                is CompactCalls.Parsed.Invalid -> LlmTurn("Sorry, I didn't understand that. Please say it another way.")
            }
        }

        /** Sessions never overlap (see [LlmEngine.newSession]), so the command session closes first. */
        private suspend fun chat(userText: String, preamble: String?): LlmTurn {
            open?.close()
            open = null
            val chat = inner.newSession(CHAT_PROMPT, emptyList(), history)
            open = chat
            return LlmTurn(chat.send(userText, preamble).text)
        }

        // Lookups (weather, time, status) and failures: the tool's sentence is the answer.
        override suspend fun sendToolResults(results: List<Pair<ToolCall, ToolResult>>): LlmTurn =
            LlmTurn(results.joinToString(" ") { it.second.message })

        override fun close() {
            open?.close()
            open = null
        }
    }

    companion object {
        /** How the command instructions begin, so a recorded session can be told apart from a chat one. */
        val COMMAND_PROMPT_START: String = CompactCalls.instructions(emptyList(), "").substringBefore('.')

        private val NAME_LINES = listOf("Lights:", "Light groups:", "Rooms:", "Scenes:", "There is", "TV apps:")

        private const val CHAT_PROMPT =
            "You are a home assistant running privately on a tablet. You are heard through a speaker: answer in one or two short " +
                "plain sentences, no lists, no markdown. Answer from your own knowledge and say when you are unsure."
    }
}
