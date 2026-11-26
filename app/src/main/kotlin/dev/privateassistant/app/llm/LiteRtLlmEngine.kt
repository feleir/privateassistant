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
import com.google.ai.edge.litertlm.OpenApiTool
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.ThinkingConfig
import com.google.ai.edge.litertlm.tool
import dev.privateassistant.assistant.LlmEngine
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
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Gemma running on the tablet through LiteRT-LM. It takes native tool declarations; the app wraps it
 * in the compact command format instead (AssistantLanguageModel), which gives it none.
 *
 * Gemma costs well over a gigabyte of memory, so it is loaded on first use and released after
 * [idleUnloadMillis] without a request. The command tier (FunctionGemma, ~0.9 GB) is loaded at start
 * and never released for idleness ([idleUnloadMillis] null): a cold start during use is what the
 * owner ruled out (AssistantLanguageModel swaps it out only while Gemma answers a general question).
 *
 * Every native call runs on one worker thread through [SerialRunner], one session at a time. A
 * cancelled request (timeout or Stop) returns at once after asking the native call to stop with
 * `cancelProcess()`; the next session starts only once that call has ended and its conversation is
 * closed.
 *
 * The fixed instructions and tool list are processed once into a base conversation
 * (`prefillPrefaceOnInit`), and each request runs on a `clone()` of it, so only the request itself
 * is read by the model. The base is rebuilt when the instructions change, i.e. when devices are
 * added, removed or renamed. If cloning fails, each request falls back to a fresh conversation.
 * A short prompt without tools (the compact format's chat conversation) is read afresh instead of
 * replacing the base, so a question does not make the next command read its instructions again.
 */
class LiteRtLlmEngine(
    private val modelFile: () -> File?,
    private val cacheDir: File,
    private val useGpu: () -> Boolean,
    private val scope: CoroutineScope,
    /** How long the model stays loaded after its last session; null keeps it loaded until [unload]. */
    private val idleUnloadMillis: Long? = 10 * 60_000,
    /** The context window and the longest answer; the reply writer's small model uses less (AppGraph). */
    private val contextTokens: Int = MAX_CONTEXT_TOKENS,
    private val outputTokens: Int = MAX_OUTPUT_TOKENS,
    private val tag: String = TAG,
    /**
     * True (Gemma): a short prompt without tools is the compact format's chat conversation, read afresh so it does not
     * replace the processed command instructions. False for an engine with one kind of prompt only (the command
     * tier, whose short prompt is its command instructions): a changed prompt replaces the processed one.
     */
    private val shortPromptIsChat: Boolean = true,
) : ManagedEngine {
    private val runner = SerialRunner("language-model")

    // Touched only on the runner's thread.
    private var engine: Engine? = null
    private var loadedKey: String? = null
    private var base: Conversation? = null
    private var baseKey: String? = null
    private var cloneWorks = true
    private var thinkingConfigWorks = true

    @Volatile private var unloadJob: Job? = null
    @Volatile private var benchmark = false
    @Volatile private var stats: LlmStats? = null

    private val _loading = MutableStateFlow(false)

    /** True while the model is being loaded into memory, so the screen can say "Getting ready…" rather than look stuck. */
    override val loading: StateFlow<Boolean> = _loading.asStateFlow()

    override val isAvailable: Boolean get() = modelFile()?.exists() == true

    override val lastStats: LlmStats? get() = stats

    /** Loads the model ahead of the first request so that request is not slow. */
    fun warmUp() {
        scope.launch { runCatching { runner.exclusive { ensureEngine() } } }
    }

    override suspend fun load() {
        unloadJob?.cancel()
        runner.exclusive { ensureEngine() }
        scheduleUnload()
    }

    override suspend fun unload() {
        unloadJob?.cancel()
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

    override suspend fun newSession(systemPrompt: String, tools: List<ToolSpec>, history: List<LlmExchange>): LlmSession {
        runner.acquire()
        unloadJob?.cancel()
        val session = Session(history)
        try {
            runner.call { session.conversation = open(systemPrompt, tools) }
        } catch (t: Throwable) {
            session.close()
            throw t
        }
        return session
    }

    // ---- runner thread only --------------------------------------------------

    private fun open(systemPrompt: String, tools: List<ToolSpec>): Conversation {
        val e = ensureEngine()
        if (cloneWorks) {
            val key = systemPrompt + "\u0000" + tools.joinToString("\u0000") { it.toJson().toString() }
            if (!shortPromptIsChat && baseKey != key) closeBase()
            if (tools.isEmpty() && systemPrompt.length < SHORT_PROMPT_CHARS && base?.isAlive == true && baseKey != key) return create(e, systemPrompt, tools, prefill = false)
            try {
                if (baseKey != key || base?.isAlive != true) {
                    closeBase()
                    base = create(e, systemPrompt, tools, prefill = true)
                    baseKey = key
                }
                return base!!.clone()
            } catch (t: Throwable) {
                Log.w(tag, "Reusing the processed instructions failed; each request will read them afresh", t)
                cloneWorks = false
                closeBase()
            }
        }
        return create(e, systemPrompt, tools, prefill = false)
    }

    private fun create(e: Engine, systemPrompt: String, tools: List<ToolSpec>, prefill: Boolean): Conversation {
        fun config(withThinkingOff: Boolean) = ConversationConfig(
            systemInstruction = Contents.of(systemPrompt),
            tools = tools.map { tool(SpecTool(it)) },
            samplerConfig = SamplerConfig(topK = 40, topP = 0.95, temperature = 0.3),
            automaticToolCalling = false,
            extraContext = if (withThinkingOff) mapOf("enable_thinking" to false) else emptyMap(),
            prefillPrefaceOnInit = prefill,
            maxOutputToken = outputTokens,
            thinkingConfig = if (withThinkingOff) ThinkingConfig(enableThinking = false) else null,
        )
        if (thinkingConfigWorks) {
            try {
                return e.createConversation(config(withThinkingOff = true))
            } catch (t: Throwable) {
                Log.w(tag, "Conversation with thinking turned off was refused; using the model's default", t)
                thinkingConfigWorks = false
            }
        }
        return e.createConversation(config(withThinkingOff = false))
    }

    @OptIn(ExperimentalApi::class)
    private fun ensureEngine(): Engine {
        val file = modelFile() ?: error("Language model is not installed")
        val gpu = useGpu()
        val measure = benchmark
        val key = "${file.path}|$gpu|$measure"
        engine?.let { if (loadedKey == key) return it else release() }
        ExperimentalFlags.enableBenchmark = measure
        // Only for the screen ("Getting ready…"): a load from storage takes 30-45 s on the tablet.
        _loading.value = true
        val backends = if (gpu) listOf(Backend.GPU(), Backend.CPU()) else listOf(Backend.CPU())
        var last: Throwable? = null
        for (backend in backends) {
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
                    return candidate
                } catch (t: Throwable) {
                    Log.w(tag, "Loading on ${backend.javaClass.simpleName} with context ${maxTokens ?: "default"} failed", t)
                    last = t
                }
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

    private fun scheduleUnload() {
        unloadJob?.cancel()
        val idle = idleUnloadMillis ?: return
        unloadJob = scope.launch {
            delay(idle)
            runner.exclusive { release() }
        }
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
            val calls = message.toolCalls.map { ToolCall(it.name, toJson(it.arguments) as? JsonObject ?: JsonObject(emptyMap())) }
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
                scheduleUnload()
            }
        }
    }

    /** Describes a tool to the model. Execution stays in the app, so [execute] is never used. */
    private class SpecTool(private val spec: ToolSpec) : OpenApiTool {
        override fun getToolDescriptionJsonString(): String = spec.toJson().toString()
        override fun execute(paramsJsonString: String): String = "{}"
    }

    companion object {
        private const val TAG = "LiteRtLlm"

        /**
         * Context window. A compact-format command conversation held at most 1,828 tokens on blind set
         * 2's home, two earlier exchanges included, so 2,048 leaves too little for a larger home or a
         * long earlier answer. On the tablet a smaller window answers faster (median per command 2.3 s
         * at 2,048, 2.6 s at 3,072, 2.9-3.1 s at 4,096; memory the same within noise), so 3,072
         * (docs/MODEL-PLAN.md). Native tool declarations (diagnosis only) take about 2,450 and still fit.
         */
        const val MAX_CONTEXT_TOKENS = 3072

        /** A spoken answer is a sentence or two; this bounds a runaway answer to a few seconds. */
        const val MAX_OUTPUT_TOKENS = 256

        /** Prompts shorter than this with no tools (the compact chat prompt, ~330 characters) do not replace the base conversation. */
        const val SHORT_PROMPT_CHARS = 1000

        fun toJson(value: Any?): JsonElement = when (value) {
            null -> JsonNull
            is JsonElement -> value
            is Boolean -> JsonPrimitive(value)
            is Number -> JsonPrimitive(value)
            is String -> JsonPrimitive(value)
            is Map<*, *> -> JsonObject(value.entries.associate { (k, v) -> k.toString() to toJson(v) })
            is Iterable<*> -> JsonArray(value.map { toJson(it) })
            is Array<*> -> JsonArray(value.map { toJson(it) })
            else -> JsonPrimitive(value.toString())
        }
    }
}
