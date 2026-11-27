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
 *
 * @param style [Style.FULL] describes every tool for a model that was not trained on the format (Gemma 4);
 *   [Style.SHORT] gives only the home's names ([CompactFormat.shortPrompt]), for a model fine-tuned on it.
 * @param chatEngine answers a `chat` hand-over; by default the same engine (llmeval's `--chat-model`). Null when
 *   the command model cannot chat (a 270M fine-tune): [noChatReply] is said instead of an answer.
 * @param noChatReply what a `chat` answer says without [chatEngine].
 * @param questions answers a `chat` hand-over instead of any chat model (in the app [GeneralQuestions]: a lookup,
 *   never an answer from a model's own knowledge), after the command session has closed.
 */
class CompactEngine(
    private val inner: LlmEngine,
    private val style: Style = Style.FULL,
    private val chatEngine: LlmEngine? = inner,
    private val noChatReply: String = NO_CHAT_REPLY,
    private val questions: QuestionAnswerer? = null,
) : LlmEngine {
    enum class Style { FULL, SHORT }

    override val isAvailable: Boolean get() = inner.isAvailable
    override val lastStats: LlmStats? get() = inner.lastStats

    /** The tools of the last session, for scoring: the inner session itself is given none. */
    @Volatile var specs: List<ToolSpec> = emptyList()
        private set

    override suspend fun newSession(systemPrompt: String, tools: List<ToolSpec>, history: List<LlmExchange>): LlmSession {
        val names = systemPrompt.lines().filter { line -> NAME_LINES.any { line.startsWith(it) } }.joinToString("\n")
        specs = tools
        val prompt = when (style) {
            Style.FULL -> CompactCalls.instructions(tools, names)
            Style.SHORT -> CompactFormat.shortPrompt(systemPrompt, tools)
        }
        val commands = inner.newSession(prompt, emptyList(), history)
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
                CompactCalls.Parsed.Nothing -> LlmTurn("Okay, I'll leave it.", outcome = AssistantReply.Outcome.DECLINED)
                // The model's own sentence when it wrote one ("There is no garage light."), not a bare list of names.
                is CompactCalls.Parsed.Ask -> LlmTurn(
                    parsed.question.takeIf { it.endsWith("?") || it.endsWith(".") } ?: "Which one do you mean?",
                    outcome = AssistantReply.Outcome.ASKED,
                )
                CompactCalls.Parsed.Chat -> chat(userText, preamble)
                // Worded by the assistant's reply writer when it has one (Assistant.runModel), after this session closes.
                CompactCalls.Parsed.Reply -> LlmTurn(ACKNOWLEDGEMENT_REPLY, outcome = AssistantReply.Outcome.REPLIED)
                is CompactCalls.Parsed.Invalid -> LlmTurn(Assistant.DIDNT_UNDERSTAND)
            }
        }

        /** Sessions never overlap (see [LlmEngine.newSession]), so the command session closes first. */
        private suspend fun chat(userText: String, preamble: String?): LlmTurn {
            open?.close()
            open = null
            questions?.let { return it.answer(userText) }
            val engine = chatEngine ?: return LlmTurn(noChatReply)
            val chat = engine.newSession(CHAT_PROMPT, emptyList(), history)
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

        /** True for a command session's instructions, in either style; false for a chat session's. */
        fun isCommandPrompt(prompt: String): Boolean =
            prompt.startsWith(COMMAND_PROMPT_START) || prompt.startsWith(CompactFormat.SHORT_PROMPT_START)

        /** Said for a `chat` answer when no chat model is available. */
        const val NO_CHAT_REPLY = "That's a question for the chat model, which isn't loaded."

        /**
         * Said for a `chat` answer when the assistant does not answer from general knowledge (the owner's
         * choice, 25 November 2026): no answer, only what it can do.
         */
        const val GENERAL_QUESTIONS_OFF_REPLY =
            "Sorry, I don't answer general questions. I can control the lights, scenes and the TV, set timers, alarms and " +
                "reminders, keep your lists, and tell you the time, the weather and the news."

        private val NAME_LINES = listOf("Lights:", "Light groups:", "Rooms:", "Scenes:", "There is", "TV apps:")

        private const val CHAT_PROMPT =
            "You are a home assistant running privately on a tablet. You are heard through a speaker: answer in one or two short " +
                "plain sentences, no lists, no markdown. Answer from your own knowledge and say when you are unsure."
    }
}
