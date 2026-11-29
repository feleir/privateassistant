package dev.privateassistant.llmeval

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
import dev.privateassistant.assistant.LiteRtSettings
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
import kotlinx.serialization.json.JsonObject
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The app's `LiteRtLlmEngine`, on the desktop build of the same library (litertlm-jvm).
 *
 * Kept line for line with the Android engine where it matters for answers: the instructions are
 * processed once into a base conversation (`prefillPrefaceOnInit`) and each request runs on a
 * `clone()`; tool calls are handled by the app (`automaticToolCalling = false`); tool results go
 * back as maps; the sampler is the same ([EngineSettingsTest] checks these lines against the app's
 * source). The app's engine hosts only the command tier, so it dropped what this one keeps for the
 * retired models llmeval can still score: tool declarations (`--format native`), thinking turned
 * off, and a second short prompt (the compact format's chat prompt) read without replacing the
 * processed instructions. Android logging, the idle unload and the GPU option are left out: the
 * evaluation runs on the CPU, as the app does.
 *
 * @param threads CPU threads for the native engine, or null for the library's default (as in the app).
 * @param contextTokens, outputTokens llmeval's own limits by default ([MAX_CONTEXT_TOKENS], [MAX_OUTPUT_TOKENS]),
 *   larger than the app's command tier's ([LiteRtSettings]); smaller for the reply writer (`--writer`).
 */
class JvmLiteRtLlmEngine(
    private val modelFile: File,
    private val cacheDir: File,
    private val threads: Int? = null,
    private val benchmark: Boolean = true,
    private val log: (String) -> Unit = { System.err.println(it) },
    private val contextTokens: Int = MAX_CONTEXT_TOKENS,
    private val outputTokens: Int = MAX_OUTPUT_TOKENS,
) : EvalEngine {
    private val runner = SerialRunner("language-model")

    // Touched only on the runner's thread.
    private var engine: Engine? = null
    private var base: Conversation? = null
    private var baseKey: String? = null
    private var cloneWorks = true
    private var thinkingConfigWorks = true

    @Volatile private var stats: LlmStats? = null

    /** Context size the model was actually loaded with: [contextTokens], or null for the file's default. */
    @Volatile override var loadedContext: Int? = null
        private set

    /** Seconds spent loading the model file (not counting the instructions). */
    @Volatile override var loadSeconds: Double = 0.0
        private set

    override val isAvailable: Boolean get() = modelFile.exists()

    override val lastStats: LlmStats? get() = stats

    /** False when cloning the processed instructions failed and each request reads them afresh. */
    override val reusesInstructions: Boolean get() = cloneWorks

    /**
     * Most tokens one conversation held after a turn (instructions, history, request and answer), by
     * the first words of its instructions: what decides the context size ([MAX_CONTEXT_TOKENS]).
     */
    override val peakTokens = java.util.concurrent.ConcurrentHashMap<String, Int>()

    override suspend fun newSession(systemPrompt: String, tools: List<ToolSpec>, history: List<LlmExchange>): LlmSession {
        runner.acquire()
        val session = Session(history, systemPrompt.take(40))
        try {
            runner.call { session.conversation = open(systemPrompt, tools) }
        } catch (t: Throwable) {
            session.close()
            throw t
        }
        return session
    }

    override fun close() {
        kotlinx.coroutines.runBlocking { runner.exclusive { release() } }
    }

    // ---- runner thread only --------------------------------------------------

    private fun open(systemPrompt: String, tools: List<ToolSpec>): Conversation {
        val e = ensureEngine()
        if (cloneWorks) {
            val key = systemPrompt + "\u0000" + tools.joinToString("\u0000") { it.toJson().toString() }
            // The compact format's chat conversation is read afresh, so the processed command instructions stay.
            if (tools.isEmpty() && systemPrompt.length < SHORT_PROMPT_CHARS && base?.isAlive == true && baseKey != key) return create(e, systemPrompt, tools, prefill = false)
            try {
                if (baseKey != key || base?.isAlive != true) {
                    closeBase()
                    base = create(e, systemPrompt, tools, prefill = true)
                    baseKey = key
                }
                return base!!.clone()
            } catch (t: Throwable) {
                log("Reusing the processed instructions failed; each request will read them afresh: $t")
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
                log("Conversation with thinking turned off was refused; using the model's default: $t")
                thinkingConfigWorks = false
            }
        }
        return e.createConversation(config(withThinkingOff = false))
    }

    @OptIn(ExperimentalApi::class)
    private fun ensureEngine(): Engine {
        engine?.let { return it }
        ExperimentalFlags.enableBenchmark = benchmark
        var last: Throwable? = null
        val backend = if (threads != null) Backend.CPU(threads) else Backend.CPU()
        for (maxTokens in listOf<Int?>(contextTokens, null)) {
            try {
                val start = System.nanoTime()
                cacheDir.mkdirs()
                val candidate = Engine(EngineConfig(modelPath = modelFile.path, backend = backend, maxNumTokens = maxTokens, cacheDir = cacheDir.path))
                candidate.initialize()
                loadSeconds = (System.nanoTime() - start) / 1e9
                log("Language model loaded on CPU, context ${maxTokens ?: "default"}, in %.1f s".format(loadSeconds))
                engine = candidate
                loadedContext = maxTokens
                return candidate
            } catch (t: Throwable) {
                log("Loading with context ${maxTokens ?: "default"} failed: $t")
                last = t
            }
        }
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

    private inner class Session(private val history: List<LlmExchange>, private val promptStart: String) : LlmSession {
        @Volatile var conversation: Conversation? = null
        private val closed = AtomicBoolean(false)
        private val busy = AtomicBoolean(false)

        override suspend fun send(userText: String, preamble: String?): LlmTurn = ask { c ->
            c.sendMessage(LlmPrompt.firstTurn(userText, preamble, history))
        }

        override suspend fun sendToolResults(results: List<Pair<ToolCall, ToolResult>>): LlmTurn = ask { c ->
            val responses = results.map { (call, result) -> Content.ToolResponse(call.name, mapOf("ok" to result.ok, "message" to result.message)) }
            c.sendMessage(Message.tool(Contents.of(responses)))
        }

        private suspend fun ask(block: (Conversation) -> Message): LlmTurn {
            check(!closed.get()) { "Session is closed" }
            val message = runner.call(onCancel = ::stop) {
                val c = conversation ?: error("Conversation is not open")
                busy.set(true)
                try {
                    block(c).also {
                        recordStats(c)
                        val tokens: Int? = try { c.getTokenCount() } catch (t: Throwable) { null }
                        if (tokens != null) peakTokens.merge(promptStart, tokens) { a, b -> maxOf(a, b) }
                    }
                } finally {
                    busy.set(false)
                }
            }
            return turn(message)
        }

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
            runner.release {
                runCatching { conversation?.takeIf { it.isAlive }?.close() }
                conversation = null
            }
        }
    }

    private class SpecTool(private val spec: ToolSpec) : OpenApiTool {
        override fun getToolDescriptionJsonString(): String = spec.toJson().toString()
        override fun execute(paramsJsonString: String): String = "{}"
    }

    companion object {
        /** llmeval's default context, sized for the retired models' longer prompts; the command tier's is [LiteRtSettings.COMMAND_TIER_CONTEXT_TOKENS]. */
        const val MAX_CONTEXT_TOKENS = 3072

        /** llmeval's default longest answer; the command tier's is [LiteRtSettings.COMMAND_TIER_OUTPUT_TOKENS]. */
        const val MAX_OUTPUT_TOKENS = 256

        /**
         * Prompts shorter than this with no tools (the compact format's chat prompt, ~330 characters) are read afresh
         * and do not replace the base conversation. The app's engine has no such second prompt.
         */
        const val SHORT_PROMPT_CHARS = 1000
    }
}
