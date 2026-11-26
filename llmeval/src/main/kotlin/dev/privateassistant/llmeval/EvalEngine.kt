package dev.privateassistant.llmeval

import dev.privateassistant.assistant.LlmEngine
import java.io.File

/** What the harness reads from an engine besides its answers: load time, reuse of the instructions, context. */
interface EvalEngine : LlmEngine, AutoCloseable {
    /** Seconds spent loading the model (not counting the instructions). */
    val loadSeconds: Double

    /** False when the processed instructions could not be reused and each request reads them afresh. */
    val reusesInstructions: Boolean

    /** Context the model was loaded with, or null for the file's default. */
    val loadedContext: Int?

    /** Most tokens one conversation held, by the first 40 characters of its instructions. */
    val peakTokens: Map<String, Int>

    companion object {
        /**
         * The engine for a model file: a `.gguf` runs in llama.cpp's llama-server ([LlamaServerEngine]), anything
         * else in LiteRT-LM ([JvmLiteRtLlmEngine]), the app's runtime.
         *
         * @param llamaServer the llama-server binary (`--llama-server`, else `$LLAMA_SERVER`, else `llama-server` on the PATH).
         * @param llamaArgs extra llama-server arguments (`--llama-args "-ngl 99"`).
         * @param llamaUrl a llama-server that is already running with [model] (`--llama-url`), e.g. on the tablet.
         */
        fun forModel(model: File, cacheDir: File, threads: Int?, llamaServer: String?, llamaArgs: String?, llamaUrl: String? = null): EvalEngine =
            if (model.name.endsWith(".gguf")) {
                LlamaServerEngine(
                    model, File(llamaServer ?: System.getenv("LLAMA_SERVER") ?: "llama-server"), threads,
                    serverArgs = llamaArgs.orEmpty().split(' ').filter { it.isNotBlank() }, url = llamaUrl,
                )
            } else {
                JvmLiteRtLlmEngine(model, cacheDir, threads)
            }
    }
}
