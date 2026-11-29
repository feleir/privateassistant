package dev.privateassistant.assistant

import dev.privateassistant.core.ToolCall
import dev.privateassistant.core.ToolResult
import dev.privateassistant.core.ToolSpec
import dev.privateassistant.core.i18n.Prompts
import dev.privateassistant.core.i18n.Say

/**
 * Runs [inner] with the compact command format ([CompactCalls]) instead of native tool declarations:
 * the model sees a short instruction and the home's names and answers with command lines, which
 * are parsed and checked against the tools' schemas. Lookups and failures are spoken from the tool's own message.
 *
 * In the app (AssistantLanguageModel; docs/MODEL-PLAN.md, "In the app"): FunctionGemma with [Style.SHORT],
 * no [chatEngine], and [questions] set to [GeneralQuestions], so a `chat` answer becomes a Wikipedia lookup or a
 * decline, never an answer from a model's own knowledge. `llmeval --format short` scores the same prompt and parsing,
 * with no lookup: the command session's own answer is what is scored.
 *
 * [Style.FULL], a [chatEngine] and [CHAT_PROMPT] are for llmeval only (`--format compact`, `--chat-model`), kept from
 * the Gemma 4 rounds (docs/MODEL-PLAN.md, "Candidate models with a short prompt").
 *
 * @param style [Style.SHORT] gives only the home's names ([CompactFormat.shortPrompt]), for a model fine-tuned on the
 *   format; [Style.FULL] describes every tool, for a model that was not trained on it (Gemma 4, llmeval only).
 * @param chatEngine answers a `chat` hand-over when [questions] is null: by default the same engine (llmeval's
 *   `--chat-model`). Null when the command model cannot chat (a 270M fine-tune): [noChatReply] is said instead.
 * @param noChatReply what a `chat` answer says without [questions] or [chatEngine].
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
        specs = tools
        val prompt = when (style) {
            Style.FULL -> {
                val names = systemPrompt.lines().filter { line -> CompactFormat.NAME_LINES.any { line.startsWith(it) } }.joinToString("\n")
                CompactCalls.instructions(tools, names)
            }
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
                CompactCalls.Parsed.Nothing -> LlmTurn(Say.Assistant.leaveIt(), outcome = AssistantReply.Outcome.DECLINED)
                // The model's own sentence when it wrote one ("There is no garage light."), not a bare list of names.
                is CompactCalls.Parsed.Ask -> LlmTurn(
                    parsed.question.takeIf { it.endsWith("?") || it.endsWith(".") } ?: Say.Assistant.whichOne(),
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
            LlmTurn(results.joinToString(" ") { (_, result) -> result.message })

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
        val NO_CHAT_REPLY: String get() = Say.Assistant.noChat()

        /**
         * Said for a `chat` answer when the assistant does not answer from general knowledge (the owner's
         * choice, 25 November 2026): no answer, only what it can do.
         */
        val GENERAL_QUESTIONS_OFF_REPLY: String get() = Say.Assistant.noQuestions()

        /** A chat model's instructions for a `chat` hand-over (llmeval's `--chat-model` only): the language pack's `chat.system`. */
        val CHAT_PROMPT: String get() = Prompts.current.chatSystem()
    }
}
