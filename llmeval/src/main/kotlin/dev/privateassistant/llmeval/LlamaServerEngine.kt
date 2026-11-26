package dev.privateassistant.llmeval

import dev.privateassistant.assistant.LlmEngine
import dev.privateassistant.assistant.LlmExchange
import dev.privateassistant.assistant.LlmPrompt
import dev.privateassistant.assistant.LlmSession
import dev.privateassistant.assistant.LlmStats
import dev.privateassistant.assistant.LlmTurn
import dev.privateassistant.core.ToolCall
import dev.privateassistant.core.ToolResult
import dev.privateassistant.core.ToolSpec
import kotlinx.coroutines.future.await
import kotlinx.coroutines.sync.Mutex
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import java.net.ServerSocket
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

/**
 * The bridge engine: a GGUF model run by llama.cpp's `llama-server` on this computer, so that models with no
 * LiteRT-LM build (Qwen3, Qwen3.5, LFM2, Granite…) are scored by the same harness, prompts and scorer as the
 * app's engine (docs/MODEL-PLAN.md, "Replacing Gemma 4: resident models").
 *
 * Kept as close to [JvmLiteRtLlmEngine] as the server allows:
 * - the same sampler (top-k 40, top-p 0.95, temperature 0.3), output limit and context;
 * - the instructions are a system message and the request is [LlmPrompt.firstTurn], so history goes in the user
 *   turn exactly as the app writes it;
 * - thinking is off (`enable_thinking: false` for the chat template);
 * - the processed instructions are reused: one server slot, and llama-server keeps the common prefix of the last
 *   prompt in its cache (`cache_prompt`), so each request reads only its own tokens, as a `clone()` does;
 * - native tools (`--format native`) go as OpenAI-style function declarations and come back as `tool_calls`,
 *   parsed by llama-server from the model's own chat template (`--jinja`).
 *
 * The server runs on the CPU unless [serverArgs] say otherwise (`-ngl 99` for Metal), so its speed is comparable
 * with the CPU-only LiteRT-LM runs, not with the tablet.
 *
 * @param server path to the `llama-server` binary.
 * @param serverArgs extra arguments for llama-server, e.g. `-ngl 99` or `--cache-type-k q8_0`.
 * @param url an already running llama-server to use instead of starting one, e.g. one on the tablet reached through
 *   `adb forward tcp:8190 tcp:8190` (`--llama-url http://127.0.0.1:8190`): then the speed columns are the tablet's.
 *   [server], [serverArgs], [threads] and [contextTokens] are the server's own business; the load time is not known.
 */
class LlamaServerEngine(
    private val modelFile: File,
    private val server: File,
    private val threads: Int? = null,
    private val contextTokens: Int = JvmLiteRtLlmEngine.MAX_CONTEXT_TOKENS,
    private val outputTokens: Int = JvmLiteRtLlmEngine.MAX_OUTPUT_TOKENS,
    private val serverArgs: List<String> = emptyList(),
    private val log: (String) -> Unit = { System.err.println(it) },
    private val url: String? = null,
) : EvalEngine {
    private val http: HttpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()
    private val gate = Mutex()
    private var process: Process? = null
    private var base: String? = url?.trimEnd('/')

    @Volatile private var stats: LlmStats? = null

    override val isAvailable: Boolean get() = url != null || (modelFile.exists() && server.canExecute())
    override val lastStats: LlmStats? get() = stats

    @Volatile override var loadSeconds: Double = 0.0
        private set

    override val reusesInstructions: Boolean get() = true

    override val loadedContext: Int get() = contextTokens

    override val peakTokens = java.util.concurrent.ConcurrentHashMap<String, Int>()

    override suspend fun newSession(systemPrompt: String, tools: List<ToolSpec>, history: List<LlmExchange>): LlmSession {
        gate.lock()
        try {
            ensureServer()
        } catch (t: Throwable) {
            gate.unlock()
            throw t
        }
        return Session(systemPrompt, tools, history)
    }

    override fun close() {
        process?.let { p ->
            p.destroy()
            if (!p.waitFor(5, java.util.concurrent.TimeUnit.SECONDS)) p.destroyForcibly()
        }
        process = null
    }

    @Synchronized
    private fun ensureServer() {
        if (url != null) {
            check(healthy(url.trimEnd('/'))) { "No llama-server answers at $url" }
            return
        }
        if (process?.isAlive == true) return
        val port = ServerSocket(0).use { it.localPort }
        val command = serverCommand(server, modelFile, port, contextTokens, threads, serverArgs)
        val logFile = File(System.getProperty("java.io.tmpdir"), "llmeval-llama-server-$port.log")
        log("Starting ${command.joinToString(" ")} (log: $logFile)")
        val start = System.nanoTime()
        val p = ProcessBuilder(command).redirectErrorStream(true).redirectOutput(logFile).start()
        process = p
        Runtime.getRuntime().addShutdownHook(Thread { p.destroyForcibly() })
        val deadline = System.nanoTime() + 180_000_000_000L
        while (System.nanoTime() < deadline) {
            check(p.isAlive) { "llama-server exited (${p.exitValue()}); see $logFile:\n" + logFile.readText().takeLast(2000) }
            if (healthy("http://127.0.0.1:$port")) {
                base = "http://127.0.0.1:$port"
                loadSeconds = (System.nanoTime() - start) / 1e9
                log("Language model loaded by llama-server, context $contextTokens, in %.1f s".format(loadSeconds))
                return
            }
            Thread.sleep(200)
        }
        p.destroyForcibly()
        error("llama-server did not become ready in 180 s; see $logFile")
    }

    private fun healthy(at: String): Boolean = runCatching {
        http.send(HttpRequest.newBuilder(URI("$at/health")).timeout(Duration.ofSeconds(2)).GET().build(), HttpResponse.BodyHandlers.ofString()).statusCode() == 200
    }.getOrDefault(false)

    private suspend fun complete(body: JsonObject): JsonObject {
        val request = HttpRequest.newBuilder(URI("$base/v1/chat/completions"))
            .header("Content-Type", "application/json")
            .timeout(Duration.ofMinutes(5))
            .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
            .build()
        // Cancelling the coroutine cancels the future, which closes the connection; llama-server then stops the slot.
        val response = http.sendAsync(request, HttpResponse.BodyHandlers.ofString()).await()
        check(response.statusCode() == 200) { "llama-server ${response.statusCode()}: ${response.body().take(500)}" }
        return Json.parseToJsonElement(response.body()).jsonObject
    }

    private inner class Session(
        private val systemPrompt: String,
        private val tools: List<ToolSpec>,
        private val history: List<LlmExchange>,
    ) : LlmSession {
        private val messages = ArrayList<JsonObject>()
        private var pendingCalls: List<Pair<String, ToolCall>> = emptyList()
        private var closed = false

        override suspend fun send(userText: String, preamble: String?): LlmTurn {
            check(!closed) { "Session is closed" }
            // No system turn without instructions (the reply writer's PLAIN prompting), as LiteRT-LM sends none.
            if (messages.isEmpty() && systemPrompt.isNotBlank()) messages += message("system", systemPrompt)
            messages += message("user", LlmPrompt.firstTurn(userText, preamble, history))
            return ask()
        }

        override suspend fun sendToolResults(results: List<Pair<ToolCall, ToolResult>>): LlmTurn {
            check(!closed) { "Session is closed" }
            for ((i, pair) in results.withIndex()) {
                val (call, result) = pair
                val id = pendingCalls.getOrNull(i)?.takeIf { it.second.name == call.name }?.first ?: "call_$i"
                messages += buildJsonObject {
                    put("role", "tool")
                    put("tool_call_id", id)
                    put("name", call.name)
                    put("content", buildJsonObject { put("ok", result.ok); put("message", result.message) }.toString())
                }
            }
            return ask()
        }

        private suspend fun ask(): LlmTurn {
            val response = complete(requestBody(messages, tools, outputTokens))
            val parsed = parseResponse(response)
            stats = parsed.stats
            parsed.totalTokens?.let { n -> peakTokens.merge(systemPrompt.take(40), n) { a, b -> maxOf(a, b) } }
            messages += parsed.assistantMessage
            pendingCalls = parsed.calls
            return LlmTurn(parsed.text, parsed.calls.map { it.second })
        }

        override fun close() {
            if (closed) return
            closed = true
            gate.unlock()
        }
    }

    /** One completion as the harness needs it. */
    data class Parsed(
        val text: String,
        /** Tool-call ids with the calls, in order. */
        val calls: List<Pair<String, ToolCall>>,
        val assistantMessage: JsonObject,
        val stats: LlmStats?,
        /** Prompt plus answer tokens: what the conversation holds after this turn. */
        val totalTokens: Int?,
    )

    companion object {
        /** The llama-server command line: one slot, Jinja chat template, the app's context, no web UI. */
        fun serverCommand(server: File, model: File, port: Int, context: Int, threads: Int?, extra: List<String>): List<String> = buildList {
            add(server.path)
            addAll(listOf("-m", model.path, "--host", "127.0.0.1", "--port", port.toString()))
            addAll(listOf("-c", context.toString(), "-np", "1", "--jinja", "--no-webui"))
            if (extra.none { it == "-ngl" || it == "--n-gpu-layers" || it == "--gpu-layers" }) addAll(listOf("-ngl", "0"))
            threads?.let { addAll(listOf("-t", it.toString())) }
            addAll(extra)
        }

        fun message(role: String, content: String): JsonObject = buildJsonObject {
            put("role", role)
            put("content", content)
        }

        /** The request: the app's sampler and output limit, thinking off, the prompt prefix kept in the server's cache. */
        fun requestBody(messages: List<JsonObject>, tools: List<ToolSpec>, maxTokens: Int): JsonObject = buildJsonObject {
            put("messages", JsonArray(messages))
            if (tools.isNotEmpty()) {
                put("tools", buildJsonArray {
                    for (t in tools) add(buildJsonObject {
                        put("type", "function")
                        put("function", buildJsonObject {
                            put("name", t.name)
                            put("description", t.description)
                            put("parameters", t.parameters)
                        })
                    })
                })
            }
            put("temperature", 0.3)
            put("top_k", 40)
            put("top_p", 0.95)
            put("max_tokens", maxTokens)
            put("cache_prompt", true)
            put("chat_template_kwargs", buildJsonObject { put("enable_thinking", false) })
        }

        /** Reads an OpenAI-style chat completion from llama-server, with its `timings` when present. */
        fun parseResponse(response: JsonObject): Parsed {
            val message = response["choices"]?.jsonArray?.firstOrNull()?.jsonObject?.get("message")?.jsonObject
                ?: error("No message in the response: ${response.toString().take(300)}")
            val text = (message["content"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            val calls = (message["tool_calls"] as? JsonArray).orEmpty().mapIndexed { i, el ->
                val o = el.jsonObject
                val fn = o["function"]?.jsonObject ?: JsonObject(emptyMap())
                val name = fn["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val args: JsonObject = when (val a = fn["arguments"]) {
                    is JsonObject -> a
                    is JsonPrimitive -> runCatching { Json.parseToJsonElement(a.content).jsonObject }.getOrDefault(JsonObject(emptyMap()))
                    else -> JsonObject(emptyMap())
                }
                ((o["id"] as? JsonPrimitive)?.contentOrNull ?: "call_$i") to ToolCall(name, args)
            }
            val assistant = buildJsonObject {
                put("role", "assistant")
                put("content", text)
                message["tool_calls"]?.let { put("tool_calls", it) }
            }
            val t = response["timings"] as? JsonObject
            fun num(o: JsonObject?, key: String): Double? = (o?.get(key) as? JsonPrimitive)?.doubleOrNull
            val stats = t?.let {
                LlmStats(
                    prefillTokens = num(it, "prompt_n")?.toInt() ?: 0,
                    prefillTokensPerSecond = num(it, "prompt_per_second") ?: 0.0,
                    decodeTokens = num(it, "predicted_n")?.toInt() ?: 0,
                    decodeTokensPerSecond = num(it, "predicted_per_second") ?: 0.0,
                    timeToFirstTokenSeconds = (num(it, "prompt_ms") ?: 0.0) / 1000.0,
                )
            }
            val usage = response["usage"] as? JsonObject
            val total = (usage?.get("total_tokens") as? JsonPrimitive)?.intOrNull
                ?: listOfNotNull((usage?.get("prompt_tokens") as? JsonPrimitive)?.intOrNull, (usage?.get("completion_tokens") as? JsonPrimitive)?.intOrNull)
                    .takeIf { it.isNotEmpty() }?.sum()
            return Parsed(text, calls, assistant, stats, total)
        }

        private fun JsonArray?.orEmpty(): List<JsonElement> = this ?: emptyList()
    }
}
