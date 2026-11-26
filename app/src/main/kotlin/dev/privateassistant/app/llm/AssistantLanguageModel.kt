package dev.privateassistant.app.llm

import dev.privateassistant.assistant.CompactEngine
import dev.privateassistant.assistant.CompactFormat
import dev.privateassistant.assistant.LlmEngine
import dev.privateassistant.assistant.LlmExchange
import dev.privateassistant.assistant.LlmSession
import dev.privateassistant.assistant.LlmStats
import dev.privateassistant.assistant.LlmUnavailableException
import dev.privateassistant.core.ToolSpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The language models as the assistant uses them, for what the command model passes on (docs/MODEL-PLAN.md,
 * "In the app").
 *
 * - **[command] installed** (FunctionGemma 270M fine-tune, ModelCatalog.COMMAND): it answers in the compact format
 *   from the short prompt ([CompactEngine.Style.SHORT]), the stack `llmeval --format short --rules on --chat-model`
 *   scored. It is loaded in the background at start ([prepare]) and stays loaded: no idle unload. A `chat` answer is
 *   the fixed capability reply, or with "Answer general questions" on goes to Gemma 4 ([gemma]).
 * - **[command] missing:** Gemma 4 E2B with the compact format for everything, exactly as before.
 * - **Native tool declarations** (Settings → Advanced, for diagnosis) always use Gemma 4.
 *
 * The two models are never in memory together (~3.5 GB, more than this tablet can spare): every session holds one
 * slot, and opening a session on one model first releases the other. After any Gemma session FunctionGemma is
 * loaded again at once, its instructions read, and Gemma released, so the next command does not wait. Gemma keeps
 * its own short idle unload for when FunctionGemma is not installed.
 *
 * The models decide what a request means; the code around them only validates (CompactCalls), normalises and
 * vetoes (Assistant), whichever model answered. Each request picks its route when its session opens, so a change
 * of setting or an installed file applies from the next request.
 */
class AssistantLanguageModel(
    private val gemma: ManagedEngine,
    private val command: ManagedEngine?,
    private val scope: CoroutineScope,
    private val nativeTools: () -> Boolean,
    /** Off (the default): a `chat` answer is a fixed reply listing what the assistant can do, not an answer from knowledge. */
    private val answerGeneralQuestions: () -> Boolean = { false },
) : LlmEngine {
    /** Which model answered, for the request log. */
    enum class Tier(val label: String) {
        COMMAND("FunctionGemma"),
        GEMMA_COMPACT("Gemma 4 compact"),
        GEMMA_NATIVE("Gemma 4 native tools"),
        GEMMA_CHAT("Gemma 4 chat"),
    }

    /** Held by every open session and by every load or unload, so at most one model is in memory. */
    private val slot = Mutex()

    /** Requests waiting for a session to open, i.e. for the slot or a model's load. */
    private val waiting = MutableStateFlow(0)

    /** The short prompt of the last command session, to read again when FunctionGemma comes back after Gemma. */
    @Volatile private var commandPrompt: String? = null

    /** The model of the session opened last: the one that answered the last request. */
    @Volatile var lastTier: Tier? = null
        private set

    private val commandTier = Resident(Tier.COMMAND)
    private val withChat = CompactEngine(commandTier, CompactEngine.Style.SHORT, chatEngine = Resident(Tier.GEMMA_CHAT))
    private val withoutChat = CompactEngine(commandTier, CompactEngine.Style.SHORT, chatEngine = null, noChatReply = CompactEngine.GENERAL_QUESTIONS_OFF_REPLY)
    private val withoutGemma = CompactEngine(commandTier, CompactEngine.Style.SHORT, chatEngine = null, noChatReply = NO_GEMMA_FOR_CHAT_REPLY)
    private val gemmaCompact = Resident(Tier.GEMMA_COMPACT)
    private val compact = CompactEngine(gemmaCompact)
    private val compactNoChat = CompactEngine(gemmaCompact, chatEngine = null, noChatReply = CompactEngine.GENERAL_QUESTIONS_OFF_REPLY)
    private val gemmaNative = Resident(Tier.GEMMA_NATIVE)

    /**
     * True when FunctionGemma's file failed to load (a file with the right checksum that the runtime refuses): it is
     * not tried again for every request, only when [prepare] runs again (the file reinstalled, or the home renamed).
     */
    @Volatile private var commandFailed = false

    /** True when FunctionGemma's file is installed and has not failed to load, so it answers commands. */
    val commandTierReady: Boolean get() = command?.isAvailable == true && !commandFailed

    override val isAvailable: Boolean get() = gemma.isAvailable || commandTierReady

    override val lastStats: LlmStats? get() = (if (lastTier == Tier.COMMAND) command else gemma)?.lastStats

    /**
     * True while a request waits for a model to load, for "Getting ready…". FunctionGemma loading in the background
     * at start, or coming back after a general question, does not count until a request has to wait for it.
     */
    val loading: StateFlow<Boolean> =
        combine(gemma.loading, command?.loading ?: flowOf(false), waiting) { g, c, w -> (g || c) && w > 0 }
            .stateIn(scope, SharingStarted.Eagerly, false)

    override suspend fun newSession(systemPrompt: String, tools: List<ToolSpec>, history: List<LlmExchange>): LlmSession {
        val general = answerGeneralQuestions()
        val engine: LlmEngine = when {
            nativeTools() && gemma.isAvailable -> gemmaNative
            commandTierReady -> if (!general) withoutChat else if (gemma.isAvailable) withChat else withoutGemma
            general -> compact
            else -> compactNoChat
        }
        return engine.newSession(systemPrompt, tools, history)
    }

    /**
     * Loads FunctionGemma and reads its instructions for this home ([systemPrompt] and [tools] as the assistant
     * gives them), so the next command reads only itself. Releases Gemma first. Does nothing without FunctionGemma:
     * Gemma is still loaded only when a request needs it.
     */
    suspend fun prepare(systemPrompt: String, tools: List<ToolSpec>) {
        val c = command?.takeIf { it.isAvailable } ?: return
        commandPrompt = CompactFormat.shortPrompt(systemPrompt, tools)
        commandFailed = false
        slot.withLock {
            loadCommandTier(c)
            bringBack(c)
        }
    }

    /** Inside the slot: loads FunctionGemma, or marks it failed so requests fall back to the command model alone. */
    private suspend fun loadCommandTier(c: ManagedEngine) {
        try {
            c.load()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            commandFailed = true
            throw LlmUnavailableException("The command tier will not load", e)
        }
    }

    /** Releases Gemma (for a change of the graphics-chip setting, or after a benchmark). FunctionGemma stays loaded. */
    suspend fun unload() = slot.withLock { gemma.unload() }

    fun setBenchmark(enabled: Boolean) {
        gemma.setBenchmark(enabled)
        command?.setBenchmark(enabled)
    }

    /** Inside the slot: Gemma out, FunctionGemma in with its instructions read. */
    private suspend fun bringBack(c: ManagedEngine) {
        gemma.unload()
        c.load()
        commandPrompt?.let { prompt -> c.newSession(prompt, emptyList()).close() }
    }

    private fun restoreCommandTier() {
        val c = command?.takeIf { it.isAvailable } ?: return
        scope.launch {
            try {
                slot.withLock { bringBack(c) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The next command loads it instead; only the type, as everywhere in this log.
                android.util.Log.w("Assistant", "Reloading the command tier failed: ${e.javaClass.simpleName}")
            }
        }
    }

    /** One model as [CompactEngine] sees it: each session holds the slot, with the other model released first. */
    private inner class Resident(private val tier: Tier) : LlmEngine {
        private val engine: ManagedEngine get() = if (tier == Tier.COMMAND) checkNotNull(command) else gemma
        private val other: ManagedEngine? get() = if (tier == Tier.COMMAND) gemma else command

        override val isAvailable: Boolean get() = engine.isAvailable
        override val lastStats: LlmStats? get() = engine.lastStats

        override suspend fun newSession(systemPrompt: String, tools: List<ToolSpec>, history: List<LlmExchange>): LlmSession {
            waiting.update { it + 1 }
            val session = try {
                slot.lock()
                try {
                    other?.unload()
                    if (tier == Tier.COMMAND) loadCommandTier(engine)
                    engine.newSession(systemPrompt, tools, history)
                } catch (t: Throwable) {
                    slot.unlock()
                    throw t
                }
            } finally {
                waiting.update { it - 1 }
            }
            if (tier == Tier.COMMAND) commandPrompt = systemPrompt
            lastTier = tier
            return Held(session, tier)
        }
    }

    private inner class Held(private val inner: LlmSession, private val tier: Tier) : LlmSession by inner {
        private val closed = AtomicBoolean(false)

        override fun close() {
            if (!closed.compareAndSet(false, true)) return
            try {
                inner.close()
            } finally {
                slot.unlock()
                if (tier != Tier.COMMAND) restoreCommandTier()
            }
        }
    }

    companion object {
        /** A `chat` answer with general questions on, when Gemma 4 is not installed. */
        const val NO_GEMMA_FOR_CHAT_REPLY = "To answer general questions I need the language model: download it in Settings."
    }
}
