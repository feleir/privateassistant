package dev.privateassistant.app.llm

import dev.privateassistant.assistant.CompactEngine
import dev.privateassistant.assistant.CompactFormat
import dev.privateassistant.assistant.LlmEngine
import dev.privateassistant.assistant.LlmExchange
import dev.privateassistant.assistant.LlmSession
import dev.privateassistant.assistant.LlmStats
import dev.privateassistant.assistant.LlmUnavailableException
import dev.privateassistant.assistant.QuestionAnswerer
import dev.privateassistant.core.ToolSpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The language model as the assistant uses it, for what the command model passes on (docs/MODEL-PLAN.md,
 * "In the app"): FunctionGemma 270M fine-tuned on the compact format (ModelCatalog.COMMAND), answering from the short
 * prompt ([CompactEngine.Style.SHORT]), the stack `llmeval --format short --rules on` scored. It is loaded in the
 * background at start ([prepare]) and stays loaded: no idle unload, and no other language model to make room for.
 *
 * Without its file, or with a file that will not load, the command model answers alone: what it passes on gets
 * "didn't understand" ([isAvailable] false). A `chat` answer goes to [questions] (GeneralQuestions: a decline, or a
 * lookup when the owner has switched lookups on), never to a model's own knowledge; it runs after the command session
 * has closed, so a lookup never holds the model.
 *
 * The model decides what a request means; the code around it only validates (CompactCalls), normalises and vetoes
 * (Assistant). Every session holds [slot], the one lock on the model shared by requests and loads.
 */
class AssistantLanguageModel(
    private val command: ManagedEngine,
    private val scope: CoroutineScope,
    /** What a `chat` answer becomes; null says only what the assistant can do. */
    questions: QuestionAnswerer? = null,
) : LlmEngine {
    /** Which model answered, for the request log. */
    enum class Tier(val label: String) {
        COMMAND("FunctionGemma"),
    }

    /** Held by every open session and by every load, so a load never runs under a request. */
    private val slot = Mutex()

    /** Requests waiting for a session to open, i.e. for the slot or the model's load. */
    private val waiting = MutableStateFlow(0)

    /**
     * True when FunctionGemma's file failed to load (a file with the right checksum that the runtime refuses): it is
     * not tried again for every request, only when [prepare] runs again (the file reinstalled, or the home renamed).
     */
    @Volatile private var commandFailed = false

    /** The model of the session opened last: the one that answered the last request. */
    @Volatile var lastTier: Tier? = null
        private set

    private val compact = CompactEngine(
        Resident(), CompactEngine.Style.SHORT, chatEngine = null, noChatReply = CompactEngine.GENERAL_QUESTIONS_OFF_REPLY,
        questions = questions,
    )

    /** True when FunctionGemma's file is installed and has not failed to load, so it answers commands. */
    val commandTierReady: Boolean get() = command.isAvailable && !commandFailed

    override val isAvailable: Boolean get() = commandTierReady

    override val lastStats: LlmStats? get() = command.lastStats

    /**
     * True while a request waits for the model to load, for "Getting ready…". FunctionGemma loading in the background
     * at start does not count until a request has to wait for it.
     */
    val loading: StateFlow<Boolean> =
        combine(command.loading, waiting) { c, w -> c && w > 0 }
            .stateIn(scope, SharingStarted.Eagerly, false)

    override suspend fun newSession(systemPrompt: String, tools: List<ToolSpec>, history: List<LlmExchange>): LlmSession =
        compact.newSession(systemPrompt, tools, history)

    /**
     * Loads FunctionGemma and reads its instructions for this home ([systemPrompt] and [tools] as the assistant
     * gives them), so the next command reads only itself. Does nothing without its file. A file that will not load is
     * marked failed (requests then fall back to the command model alone) and the failure is thrown.
     */
    suspend fun prepare(systemPrompt: String, tools: List<ToolSpec>) {
        if (!command.isAvailable) return
        val prompt = CompactFormat.shortPrompt(systemPrompt, tools)
        commandFailed = false
        slot.withLock {
            loadCommandTier()
            command.newSession(prompt, emptyList()).close()
        }
    }

    fun setBenchmark(enabled: Boolean) = command.setBenchmark(enabled)

    /** Inside the slot: loads FunctionGemma, or marks it failed so requests fall back to the command model alone. */
    private suspend fun loadCommandTier() {
        try {
            command.load()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            commandFailed = true
            throw LlmUnavailableException("The command tier will not load", e)
        }
    }

    /** FunctionGemma as [CompactEngine] sees it: each session holds the slot. */
    private inner class Resident : LlmEngine {
        override val isAvailable: Boolean get() = commandTierReady
        override val lastStats: LlmStats? get() = command.lastStats

        override suspend fun newSession(systemPrompt: String, tools: List<ToolSpec>, history: List<LlmExchange>): LlmSession {
            if (commandFailed) throw LlmUnavailableException("The command tier will not load")
            waiting.update { it + 1 }
            val session = try {
                slot.lock()
                try {
                    loadCommandTier()
                    command.newSession(systemPrompt, tools, history)
                } catch (t: Throwable) {
                    slot.unlock()
                    throw t
                }
            } finally {
                waiting.update { it - 1 }
            }
            lastTier = Tier.COMMAND
            return Held(session)
        }
    }

    private inner class Held(private val inner: LlmSession) : LlmSession by inner {
        private val closed = AtomicBoolean(false)

        override fun close() {
            if (!closed.compareAndSet(false, true)) return
            try {
                inner.close()
            } finally {
                slot.unlock()
            }
        }
    }
}
