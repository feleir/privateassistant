package dev.privateassistant.app.llm

import android.util.Log
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.OpenApiTool
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.tool
import dev.privateassistant.assistant.LlmEngine
import dev.privateassistant.assistant.LlmSession
import dev.privateassistant.assistant.LlmTurn
import dev.privateassistant.core.ToolCall
import dev.privateassistant.core.ToolResult
import dev.privateassistant.core.ToolSpec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File

/**
 * Gemma running on the tablet through LiteRT-LM, with native tool calling.
 *
 * The model costs well over a gigabyte of memory, so it is loaded on first use
 * and released after [idleUnloadMillis] without a request.
 */
class LiteRtLlmEngine(
    private val modelFile: () -> File?,
    private val cacheDir: File,
    private val useGpu: () -> Boolean,
    private val scope: CoroutineScope,
    private val idleUnloadMillis: Long = 10 * 60_000,
) : LlmEngine {
    private val lock = Mutex()
    private var engine: Engine? = null
    private var loadedPath: String? = null
    private var unloadJob: Job? = null

    override val isAvailable: Boolean get() = modelFile()?.exists() == true

    /** Loads the model ahead of the first request so that request is not slow. */
    fun warmUp() {
        scope.launch { runCatching { lock.withLock { ensureEngine() } } }
    }

    suspend fun unload() = lock.withLock { release() }

    override suspend fun newSession(systemPrompt: String, tools: List<ToolSpec>): LlmSession = lock.withLock {
        val e = ensureEngine()
        val conversation = withContext(Dispatchers.Default) {
            e.createConversation(
                ConversationConfig(
                    systemInstruction = Contents.of(systemPrompt),
                    tools = tools.map { tool(SpecTool(it)) },
                    samplerConfig = SamplerConfig(topK = 40, topP = 0.95, temperature = 0.3),
                    automaticToolCalling = false,
                ),
            )
        }
        Session(conversation)
    }

    private suspend fun ensureEngine(): Engine {
        val file = modelFile() ?: error("Language model is not installed")
        unloadJob?.cancel()
        engine?.let { if (loadedPath == file.path) return it else release() }
        val created = withContext(Dispatchers.Default) {
            val backends = if (useGpu()) listOf(Backend.GPU(), Backend.CPU()) else listOf(Backend.CPU())
            var last: Throwable? = null
            for (backend in backends) {
                try {
                    val candidate = Engine(EngineConfig(modelPath = file.path, backend = backend, cacheDir = cacheDir.path))
                    candidate.initialize()
                    Log.i(TAG, "Language model loaded on ${backend.javaClass.simpleName}")
                    return@withContext candidate
                } catch (t: Throwable) {
                    Log.w(TAG, "Loading on ${backend.javaClass.simpleName} failed", t)
                    last = t
                }
            }
            throw IllegalStateException("Could not load the language model", last)
        }
        engine = created
        loadedPath = file.path
        return created
    }

    private fun release() {
        runCatching { engine?.close() }
        engine = null
        loadedPath = null
    }

    private fun scheduleUnload() {
        unloadJob?.cancel()
        unloadJob = scope.launch {
            delay(idleUnloadMillis)
            lock.withLock { release() }
        }
    }

    private inner class Session(private val conversation: Conversation) : LlmSession {
        override suspend fun send(userText: String): LlmTurn = withContext(Dispatchers.Default) {
            turn(conversation.sendMessage(userText))
        }

        override suspend fun sendToolResults(results: List<Pair<ToolCall, ToolResult>>): LlmTurn = withContext(Dispatchers.Default) {
            val responses = results.map { (call, result) -> Content.ToolResponse(call.name, result.toJson().toString()) }
            turn(conversation.sendMessage(Message.tool(Contents.of(responses))))
        }

        private fun turn(message: Message): LlmTurn {
            val calls = message.toolCalls.map { ToolCall(it.name, toJson(it.arguments) as? JsonObject ?: JsonObject(emptyMap())) }
            val text = message.contents.contents.filterIsInstance<Content.Text>().joinToString("") { it.text }
            return LlmTurn(text, calls)
        }

        override fun close() {
            runCatching { conversation.close() }
            scheduleUnload()
        }
    }

    /** Describes a tool to the model. Execution stays in the app, so [execute] is never used. */
    private class SpecTool(private val spec: ToolSpec) : OpenApiTool {
        override fun getToolDescriptionJsonString(): String = spec.toJson().toString()
        override fun execute(paramsJsonString: String): String = "{}"
    }

    companion object {
        private const val TAG = "LiteRtLlm"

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
