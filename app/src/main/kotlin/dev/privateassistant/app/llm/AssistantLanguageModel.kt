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
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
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
 * "In the app"): FunctionGemma 270M fine-tuned on the compact format (ModelCatalog.COMMAND_TIER), answering from the short
 * prompt ([CompactEngine.Style.SHORT]), the stack `llmeval --format short --rules on` scored. It is loaded in the
 * background at start ([prepare]) and stays loaded: no idle unload, and no other language model to make room for.
 *
 * Without its file, or with a file that will not load, the command model answers alone: what it passes on gets
 * "didn't understand" ([isAvailable] false). A `chat` answer goes to [questions] (GeneralQuestions: a decline, or a
 * lookup when the owner has switched lookups on), never to a model's own knowledge; it runs after the command session
 * has closed, so a lookup never holds the model.
 *
 * The model decides what a request means; the code around it only validates (CompactCalls), normalises and vetoes
 * (Assistant). Every session holds [slot], the one lock on the model shared by requests, loads and [warm]'s touch.
 */
class AssistantLanguageModel(
    private val commandTier: ManagedEngine,
    private val scope: CoroutineScope,
    /** What a `chat` answer becomes; null says only what the assistant can do. */
    questions: QuestionAnswerer? = null,
    /** Milliseconds, for how long the model has been idle ([warm]). */
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
) : LlmEngine {
    /**
     * Which model answered, for the request log. One value since FunctionGemma became the only language model that
     * picks tools; kept for the log line (AssistantReply.logLine) and for LanguageTiersTest, which checks [lastTier].
     */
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
    @Volatile private var commandTierFailed = false

    /** When the model last worked: a request, a load or a touch. Null before the first. */
    @Volatile private var lastUsedAt: Long? = null

    /** The touch [warm] started, while it runs; a request cancels it. Guarded by [warmLock]. */
    private var warming: Job? = null
    private val warmLock = Any()

    /** The model of the session opened last: the one that answered the last request. */
    @Volatile var lastTier: Tier? = null
        private set

    private val compact = CompactEngine(
        Resident(), CompactEngine.Style.SHORT, chatEngine = null, noChatReply = CompactEngine.GENERAL_QUESTIONS_OFF_REPLY,
        questions = questions,
    )

    /** True when FunctionGemma's file is installed and has not failed to load, so it answers commands. */
    val commandTierReady: Boolean get() = commandTier.isAvailable && !commandTierFailed

    override val isAvailable: Boolean get() = commandTierReady

    override val lastStats: LlmStats? get() = commandTier.lastStats

    /**
     * True while a request waits for the model to load, for "Getting ready…". FunctionGemma loading in the background
     * at start does not count until a request has to wait for it.
     */
    val loading: StateFlow<Boolean> =
        combine(commandTier.loading, waiting) { c, w -> c && w > 0 }
            .stateIn(scope, SharingStarted.Eagerly, false)

    override suspend fun newSession(systemPrompt: String, tools: List<ToolSpec>, history: List<LlmExchange>): LlmSession =
        compact.newSession(systemPrompt, tools, history)

    /**
     * Loads FunctionGemma and reads its instructions for this home ([systemPrompt] and [tools] as the assistant
     * gives them), so the next command reads only itself. Does nothing without its file. A file that will not load is
     * marked failed (requests then fall back to the command model alone) and the failure is thrown.
     */
    suspend fun prepare(systemPrompt: String, tools: List<ToolSpec>) {
        if (!commandTier.isAvailable) return
        val prompt = CompactFormat.shortPrompt(systemPrompt, tools)
        commandTierFailed = false
        slot.withLock {
            loadCommandTier()
            commandTier.newSession(prompt, emptyList()).close()
            lastUsedAt = clock()
        }
    }

    /**
     * For the wake word (and a tap on the microphone): a request is coming in a second or two. An idle FunctionGemma
     * is swapped out by Android (all of it in zram after ~27 minutes), and its first command then costs ~1.6 s instead
     * of ~0.35 s; touching it now brings its pages back while the user is still speaking ([ManagedEngine.touch]).
     *
     * Touches only when it can help and never in a request's way: the tier must be working, idle for at least
     * [WARM_AFTER_IDLE_MILLIS] (a model used a moment ago is still in memory), and the model's lock free (a request or a
     * load running is already touching it). The touch holds the lock like a session; a request that arrives meanwhile
     * stops it and goes ahead. Returns at once; true when a touch was started.
     */
    fun warm(): Boolean {
        if (!commandTierReady) return false
        val last = lastUsedAt
        if (last != null && clock() - last < WARM_AFTER_IDLE_MILLIS) return false
        synchronized(warmLock) {
            if (warming?.isActive == true || !slot.tryLock()) return false
            // ATOMIC: the lock just taken is always given back, even if the scope is cancelled before this starts.
            warming = scope.launch(start = CoroutineStart.ATOMIC) {
                try {
                    commandTier.touch()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // A failed touch only means the next request pages the model in itself.
                } finally {
                    lastUsedAt = clock()
                    slot.unlock()
                }
            }
        }
        return true
    }

    fun setBenchmark(enabled: Boolean) = commandTier.setBenchmark(enabled)

    /** Inside the slot: loads FunctionGemma, or marks it failed so requests fall back to the command model alone. */
    private suspend fun loadCommandTier() {
        try {
            commandTier.load()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            commandTierFailed = true
            throw LlmUnavailableException("The command tier will not load", e)
        }
    }

    /** FunctionGemma as [CompactEngine] sees it: each session holds the slot. */
    private inner class Resident : LlmEngine {
        override val isAvailable: Boolean get() = commandTierReady
        override val lastStats: LlmStats? get() = commandTier.lastStats

        override suspend fun newSession(systemPrompt: String, tools: List<ToolSpec>, history: List<LlmExchange>): LlmSession {
            if (commandTierFailed) throw LlmUnavailableException("The command tier will not load")
            // A touch started by the wake word must not hold this request up.
            synchronized(warmLock) { warming?.cancel() }
            waiting.update { it + 1 }
            val session = try {
                slot.lock()
                try {
                    loadCommandTier()
                    commandTier.newSession(systemPrompt, tools, history)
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
                lastUsedAt = clock()
                slot.unlock()
            }
        }
    }

    companion object {
        /**
         * How long the model must have been idle before the wake word touches it. Android swapped the idle model out
         * over tens of minutes, and a model used a minute ago is still in memory, so a touch then only spends CPU.
         */
        const val WARM_AFTER_IDLE_MILLIS = 60_000L
    }
}
