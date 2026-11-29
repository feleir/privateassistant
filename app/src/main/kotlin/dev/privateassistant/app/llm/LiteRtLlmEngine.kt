package dev.privateassistant.app.llm

import android.util.Log
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.ExperimentalApi
import com.google.ai.edge.litertlm.ExperimentalFlags
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.SamplerConfig
import dev.privateassistant.assistant.LiteRtSettings
import dev.privateassistant.assistant.LlmExchange
import dev.privateassistant.assistant.LlmPrompt
import dev.privateassistant.assistant.LlmSession
import dev.privateassistant.assistant.LlmStats
import dev.privateassistant.assistant.LlmTurn
import dev.privateassistant.assistant.SerialRunner
import dev.privateassistant.core.ToolCall
import dev.privateassistant.core.ToolResult
import dev.privateassistant.core.ToolSpec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.JsonObject
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * A language model running on the tablet through LiteRT-LM: the command tier (FunctionGemma, AssistantLanguageModel;
 * AppGraph.commandTierEngine), and nothing else in the app. It has only what that tier uses: the CPU, no tool
 * declarations (the compact format's short prompt names the home instead), one prompt at a time, and no release
 * for idleness, since a cold start during use is what the owner ruled out. Its defaults are the command tier's
 * ([LiteRtSettings]). ReplyWriterBenchmark (androidTest) drives it on the tablet.
 *
 * llmeval's JvmLiteRtLlmEngine drives the library the same way on the desktop and keeps the paths this one dropped
 * (tool declarations, thinking turned off, a second short prompt) for the retired models it can still score.
 * EngineSettingsTest pins the lines of this file that decide what the model sees and how it answers (the
 * conversation and sampler config, the request's first turn, the tool results, the limits): it fails unless both
 * engines contain each line exactly, so change them in both files together.
 *
 * Every native call runs on one worker thread through [SerialRunner], one session at a time. A
 * cancelled request (timeout or Stop) returns at once after asking the native call to stop with
 * `cancelProcess()`; the next session starts only once that call has ended and its conversation is
 * closed.
 *
 * The instructions are processed once into a base conversation (`prefillPrefaceOnInit`), and each
 * request runs on a `clone()` of it, so only the request itself is read by the model. A changed
 * prompt replaces the base, i.e. when devices are added, removed or renamed. If cloning fails, each
 * request falls back to a fresh conversation.
 */
class LiteRtLlmEngine(
    private val modelFile: () -> File?,
    private val cacheDir: File,
    /** The context window; the command tier's file holds 1,024 tokens. */
    private val contextTokens: Int = LiteRtSettings.COMMAND_TIER_CONTEXT_TOKENS,
    /** The longest answer. */
    private val outputTokens: Int = LiteRtSettings.COMMAND_TIER_OUTPUT_TOKENS,
    private val tag: String = TAG,
) : ManagedEngine {
    /**
     * The arguments AppGraph's call still passes, which now have one allowed value each: the CPU, no idle unload,
     * and a prompt that replaces the processed one. Remove this once AppGraph calls the primary constructor.
     */
    @Deprecated("The command tier's engine has no GPU, idle unload or chat prompt", ReplaceWith("LiteRtLlmEngine(modelFile, cacheDir, contextTokens, outputTokens, tag)"))
    constructor(
        modelFile: () -> File?,
        cacheDir: File,
        useGpu: () -> Boolean,
        @Suppress("UNUSED_PARAMETER") scope: CoroutineScope,
        idleUnloadMillis: Long?,
        contextTokens: Int,
        outputTokens: Int,
        tag: String,
        shortPromptIsChat: Boolean,
    ) : this(modelFile, cacheDir, contextTokens, outputTokens, tag) {
        require(!useGpu()) { "The command tier runs on the CPU only" }
        require(idleUnloadMillis == null) { "The command tier is never released for idleness" }
        require(!shortPromptIsChat) { "The command tier's short prompt is its instructions" }
    }

    private val runner = SerialRunner("language-model")

    // Touched only on the runner's thread.
    private var engine: Engine? = null
    private var loadedKey: String? = null
    private var base: Conversation? = null
    private var baseKey: String? = null
    private var cloneWorks = true

    @Volatile private var benchmark = false
    @Volatile private var stats: LlmStats? = null

    private val _loading = MutableStateFlow(false)

    /** True while the model is being loaded into memory, so the screen can say "Getting ready…" rather than look stuck. */
    override val loading: StateFlow<Boolean> = _loading.asStateFlow()

    override val isAvailable: Boolean get() = modelFile()?.exists() == true

    override val lastStats: LlmStats? get() = stats

    override suspend fun load() {
        runner.exclusive { ensureEngine() }
    }

    override suspend fun unload() {
        runner.exclusive { release() }
    }

    /**
     * Turns on the engine's own speed measurements ([lastStats]) for evaluation runs. The engine
     * is reloaded on the next request when this changes.
     */
    override fun setBenchmark(enabled: Boolean) {
        benchmark = enabled
        if (!enabled) stats = null
    }

    /** [tools] must be empty: the command tier gets its tools as the short prompt's names, never as declarations. */
    override suspend fun newSession(systemPrompt: String, tools: List<ToolSpec>, history: List<LlmExchange>): LlmSession {
        require(tools.isEmpty()) { "This engine takes no tool declarations" }
        runner.acquire()
        val session = Session(history)
        try {
            runner.call { session.conversation = open(systemPrompt) }
        } catch (t: Throwable) {
            session.close()
            throw t
        }
        return session
    }

    /**
     * Brings the model back into memory after Android swapped it out (an idle FunctionGemma was entirely in zram after
     * ~27 minutes, and its first command then took ~1.6 s instead of ~0.35 s; docs/MODEL-PLAN.md).
     *
     * The cheapest touch that reaches every page a command needs: a one-token answer to a one-word message on a
     * clone of the processed instructions, exactly a request's own path cut short. The prefill runs every layer, so
     * every weight is read; attending over the instructions reads their KV cache; the clone and its activations
     * allocate what a request allocates. On a warm model that is one short prefill (the word and the chat template's
     * turn markers, the 32-token signature) and one decode step, a fraction of a command (ReplyWriterBenchmark#commandTier
     * measures it; not run on the tablet yet). Cheaper options miss part of it: a fresh `Session.runPrefill` uses its own
     * empty KV cache, not the base conversation's; there is no call to page memory in without computing; and mlock is
     * capped at 64 KB for the app's process. A full answer would decode up to 128 tokens for nothing.
     *
     * Runs as a session (one at a time on the runner), and cancelling it stops the native call with `cancelProcess()`,
     * as a request's does, so a real request is never held up by it. Nothing is answered when the model is not loaded
     * or its instructions have not been read yet.
     */
    override suspend fun touch() {
        runner.acquire()
        val probe = java.util.concurrent.atomic.AtomicReference<Conversation?>()
        try {
            runner.call(onCancel = { runCatching { probe.get()?.takeIf { it.isAlive }?.cancelProcess() } }) {
                val b = base?.takeIf { engine != null && cloneWorks && it.isAlive } ?: return@call
                val c = b.clone()
                probe.set(c)
                c.sendMessage(TOUCH_TEXT, maxOutputToken = 1)
            }
        } finally {
            runner.release {
                runCatching { probe.get()?.takeIf { it.isAlive }?.close() }
                probe.set(null)
            }
        }
    }

    // ---- runner thread only --------------------------------------------------

    private fun open(systemPrompt: String): Conversation {
        val e = ensureEngine()
        if (cloneWorks) {
            try {
                // A changed prompt (the home's names changed) replaces the processed one.
                if (baseKey != systemPrompt || base?.isAlive != true) {
                    closeBase()
                    base = create(e, systemPrompt, prefill = true)
                    baseKey = systemPrompt
                }
                return base!!.clone()
            } catch (t: Throwable) {
                Log.w(tag, "Reusing the processed instructions failed; each request will read them afresh", t)
                cloneWorks = false
                closeBase()
            }
        }
        return create(e, systemPrompt, prefill = false)
    }

    private fun create(e: Engine, systemPrompt: String, prefill: Boolean): Conversation = e.createConversation(
        ConversationConfig(
            systemInstruction = Contents.of(systemPrompt),
            tools = emptyList(),
            samplerConfig = SamplerConfig(topK = 40, topP = 0.95, temperature = 0.3),
            automaticToolCalling = false,
            prefillPrefaceOnInit = prefill,
            maxOutputToken = outputTokens,
        ),
    )

    @OptIn(ExperimentalApi::class)
    private fun ensureEngine(): Engine {
        val file = modelFile() ?: error("Language model is not installed")
        val measure = benchmark
        val key = "${file.path}|$measure"
        engine?.let { if (loadedKey == key) return it else release() }
        ExperimentalFlags.enableBenchmark = measure
        // Only for the screen ("Getting ready…"), while the file loads.
        _loading.value = true
        val backend = Backend.CPU()
        cacheDir.mkdirs()
        var last: Throwable? = null
        // A bounded context keeps memory and the worst-case answer time in check; if the model
        // file does not accept the size, it is loaded with its own default instead.
        for (maxTokens in listOf<Int?>(contextTokens, null)) {
            try {
                val candidate = Engine(EngineConfig(modelPath = file.path, backend = backend, maxNumTokens = maxTokens, cacheDir = cacheDir.path))
                candidate.initialize()
                Log.i(tag, "Language model loaded on ${backend.javaClass.simpleName}, context ${maxTokens ?: "default"}")
                engine = candidate
                loadedKey = key
                _loading.value = false
                // The caches of a model since replaced are never read again (LiteRtCache).
                runCatching { LiteRtCache.deleteStale(cacheDir, listOf(file)) }
                return candidate
            } catch (t: Throwable) {
                Log.w(tag, "Loading on ${backend.javaClass.simpleName} with context ${maxTokens ?: "default"} failed", t)
                last = t
            }
        }
        _loading.value = false
        throw IllegalStateException("Could not load the language model", last)
    }

    private fun closeBase() {
        runCatching { base?.takeIf { it.isAlive }?.close() }
        base = null
        baseKey = null
    }

    private fun release() {
        closeBase()
        runCatching { engine?.close() }
        engine = null
        loadedKey = null
    }

    @OptIn(ExperimentalApi::class)
    private fun recordStats(conversation: Conversation) {
        if (!benchmark) return
        stats = runCatching {
            val info = conversation.getBenchmarkInfo()
            LlmStats(
                prefillTokens = info.lastPrefillTokenCount,
                prefillTokensPerSecond = info.lastPrefillTokensPerSecond,
                decodeTokens = info.lastDecodeTokenCount,
                decodeTokensPerSecond = info.lastDecodeTokensPerSecond,
                timeToFirstTokenSeconds = info.timeToFirstTokenInSecond,
            )
        }.getOrNull()
    }

    private inner class Session(private val history: List<LlmExchange>) : LlmSession {
        /** Set on the runner thread once the conversation is open. */
        @Volatile var conversation: Conversation? = null
        private val closed = AtomicBoolean(false)
        private val busy = AtomicBoolean(false)

        override suspend fun send(userText: String, preamble: String?): LlmTurn = ask { c ->
            // History and the time go into this user turn, not the instructions, so the processed
            // instructions in the base conversation stay valid from one request to the next.
            c.sendMessage(LlmPrompt.firstTurn(userText, preamble, history))
        }

        override suspend fun sendToolResults(results: List<Pair<ToolCall, ToolResult>>): LlmTurn = ask { c ->
            // A map is turned into a JSON object by the library; a string would be encoded a second time.
            val responses = results.map { (call, result) -> Content.ToolResponse(call.name, mapOf("ok" to result.ok, "message" to result.message)) }
            c.sendMessage(Message.tool(Contents.of(responses)))
        }

        private suspend fun ask(block: (Conversation) -> Message): LlmTurn {
            check(!closed.get()) { "Session is closed" }
            val message = runner.call(onCancel = ::stop) {
                val c = conversation ?: error("Conversation is not open")
                busy.set(true)
                try {
                    block(c).also { recordStats(c) }
                } finally {
                    busy.set(false)
                }
            }
            return turn(message)
        }

        /** Asks a running native call to stop; called from the cancelling thread. */
        private fun stop() {
            if (busy.get()) runCatching { conversation?.takeIf { it.isAlive }?.cancelProcess() }
        }

        private fun turn(message: Message): LlmTurn {
            val calls = message.toolCalls.map { ToolCall(it.name, LiteRtSettings.toJson(it.arguments) as? JsonObject ?: JsonObject(emptyMap())) }
            val text = message.contents.contents.filterIsInstance<Content.Text>().joinToString("") { it.text }
            return LlmTurn(text, calls)
        }

        override fun close() {
            if (!closed.compareAndSet(false, true)) return
            stop()
            // Runs after any call still in progress, then lets the next session in.
            runner.release {
                runCatching { conversation?.takeIf { it.isAlive }?.close() }
                conversation = null
            }
        }
    }

    companion object {
        private const val TAG = "LiteRtLlm"

        /** What [touch] sends, answered with one token. */
        private const val TOUCH_TEXT = "ok"
    }
}
