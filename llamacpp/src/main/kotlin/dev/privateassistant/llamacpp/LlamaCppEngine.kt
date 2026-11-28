package dev.privateassistant.llamacpp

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
import java.io.File
import java.security.MessageDigest

/**
 * A resident GGUF model in llama.cpp, CPU only, for rewriting jobs without tools: wording the spoken reply after
 * the tools ran ([dev.privateassistant.assistant.ModelReplyWriter] takes it as its [LlmEngine]) and wording a
 * short answer from a looked-up summary ([generate] with the lookup instructions). See docs/MODEL-PLAN.md.
 *
 * - The model file is mapped (mmap) and its weights repacked for this CPU into llama.cpp's own memory; the tensors
 *   used as they are (the embedding, read a row at a time) stay in the mapping, as clean file pages Android can drop
 *   and read again, instead of a second anonymous copy (docs/MEMORY.md T2: 150 MB less on the tablet, no slower). The
 *   pages llama.cpp read in at load and no longer needs are dropped afterwards ([Config.dropMapped]). It stays loaded
 *   until [unload].
 * - Each distinct instruction prompt (the system prompt) is processed once ever: its sequence state is saved
 *   (`llama_state_seq_get_data`) to a file under [stateDir], keyed by the model file, the context size and the exact
 *   prefix tokens, and restored (`llama_state_seq_set_data`) from that file when the other instructions were used
 *   last, and after a process restart (16–70 ms). The state is not kept in memory as well (6.7 and 20 MB for the two
 *   prompts, docs/MEMORY.md T5), unless its file could not be written. When the same prompt is still in the context
 *   and the model's memory can be cut back (attention-only models), the request's tokens are simply removed
 *   afterwards, and nothing is restored at all.
 * - One request at a time, on one worker thread ([SerialRunner]); a cancelled caller (timeout, Stop) returns at
 *   once and the native work stops at the next graph step through llama.cpp's abort callback.
 *
 * [libraryDir]: null loads `libpa_llama.so` from the APK (llama.cpp compiled in by this module's CMake build); a
 * directory loads the official prebuilt libraries from there instead (measurements without an NDK, see
 * tools/build-jni-prebuilt.sh).
 */
class LlamaCppEngine(
    private val modelFile: () -> File?,
    private val stateDir: File,
    val config: Config = Config(),
    private val libraryDir: File? = null,
) : LlmEngine {
    data class Config(
        /**
         * The talker's longest request is about 415 tokens (a lookup: 58 of instructions, up to ~277 of question and
         * summary, 80 written), so 1,024 leaves a 2.5× margin and costs 56 MiB less KV cache than 1,536 (docs/MEMORY.md
         * T3). A request that does not fit fails before any work, and its caller says the fixed sentences instead.
         */
        val contextTokens: Int = DEFAULT_CONTEXT_TOKENS,
        /** Tokens per llama_process call; the abort callback is checked between its ubatches. */
        val batchTokens: Int = 256,
        /** Physical batch: small, as measured (-ub 64), which also trims the compute buffer. */
        val ubatchTokens: Int = 64,
        val threads: Int = 2,
        val mmap: Boolean = true,
        val repack: Boolean = true,
        /** With [mmap]: the file's pages llama.cpp read in at load are dropped afterwards (LlamaNative.dropMappedPages). */
        val dropMapped: Boolean = true,
        val topK: Int = 40,
        val topP: Float = 0.95f,
        val temperature: Float = 0.3f,
        val maxTokens: Int = 64,
        val seed: Int = 1234,
    ) {
        /** The request tokens that fit after [prefixTokens] of instructions with [maxTokens] still to write. */
        fun room(prefixTokens: Int, maxTokens: Int = this.maxTokens): Int = contextTokens - prefixTokens - maxTokens
    }

    /** Where the instructions' state came from for one request. */
    enum class PrefixSource {
        /** Still in the context from the previous request with the same instructions. */
        KEPT,

        /** Restored from a copy in memory: kept only when its file could not be written. */
        MEMORY,

        /** Restored from the saved file (after the other instructions were used, or after a process start). */
        FILE,

        /** Processed now, then saved. */
        COMPUTED,
    }

    data class LoadInfo(
        val millis: Long,
        val description: String,
        val parameters: Long,
        val bytes: Long,
        val recurrent: Boolean,
        val hybrid: Boolean,
        val format: ChatFormat,
        /** The file's pages dropped after the load ([Config.dropMapped]). */
        val droppedBytes: Long = 0,
    )

    data class PrefixInfo(val source: PrefixSource, val tokens: Int, val millis: Double, val stateBytes: Long)

    data class Generation(
        val text: String,
        val prefix: PrefixInfo,
        /** The request's own tokens read after the instructions. */
        val promptTokens: Int,
        val promptMillis: Double,
        val outputTokens: Int,
        val outputMillis: Double,
        /** From the call to the first piece of visible text. */
        val firstTextMillis: Double,
        val totalMillis: Double,
        val stop: Stop,
    )

    enum class Stop { END, LENGTH, CANCELLED }

    /**
     * Instructions processed before: their tokens, the file their state is saved in and its size. [blob] is a copy in
     * memory only when that file could not be written (0 otherwise).
     */
    private class Prefix(val tokens: IntArray, val header: ByteArray, val file: File, val stateBytes: Long, val blob: Long = 0L)

    private val runner = SerialRunner("llama-cpp")
    private var model = 0L
    private var ctx = 0L
    private var sampler = 0L
    private var format: ChatFormat = ChatFormat.CHATML
    private var info: LoadInfo? = null
    private val prefixes = HashMap<String, Prefix>()

    /** The instructions whose state alone fills sequence 0 right now, if any. */
    private var resident: String? = null

    @Volatile private var abort = false

    @Volatile override var lastStats: LlmStats? = null
        private set

    /** The most recent [generate] (also through [newSession]), for measurements. */
    @Volatile var lastGeneration: Generation? = null
        private set

    override val isAvailable: Boolean get() = modelFile()?.isFile == true

    val loaded: Boolean get() = info != null

    /** Loads the model and creates the context if not done yet. */
    suspend fun load(): LoadInfo = runner.exclusive { ensureLoaded() }

    /** Frees the context, the model and the in-memory states (the files stay). */
    suspend fun unload() = runner.exclusive { release() }

    /** Makes sure [systemPrompt]'s state exists (processing and saving it if needed), e.g. at app start. */
    suspend fun prepare(systemPrompt: String): PrefixInfo = runner.exclusive {
        ensureLoaded()
        ensurePrefix(systemPrompt)
    }

    /** Deletes the saved instruction states of every model (they are rebuilt on the next request). */
    suspend fun forgetSavedStates() = runner.exclusive {
        stateDir.listFiles { f -> f.name.startsWith(StateFiles.PREFIX) }?.forEach { it.delete() }
        Unit
    }

    /**
     * One reply: [systemPrompt]'s state, then [userText] as the user turn, written until the end of the turn or
     * [maxTokens]. [onText] gets each piece of text as it is written (on the worker thread).
     */
    suspend fun generate(
        systemPrompt: String,
        userText: String,
        maxTokens: Int = config.maxTokens,
        onText: ((String) -> Unit)? = null,
    ): Generation {
        runner.acquire()
        try {
            return runner.call(onCancel = { cancelNative() }) { generateNow(systemPrompt, userText, maxTokens, onText) }
        } finally {
            runner.release {
                abort = false
                if (ctx != 0L) LlamaNative.setAbort(ctx, false)
            }
        }
    }

    override suspend fun newSession(systemPrompt: String, tools: List<ToolSpec>, history: List<LlmExchange>): LlmSession =
        object : LlmSession {
            override suspend fun send(userText: String, preamble: String?): LlmTurn {
                val g = generate(systemPrompt, LlmPrompt.firstTurn(userText, preamble, history))
                return LlmTurn(g.text)
            }

            // Each piece as the generation loop writes it (on the worker thread), for speech that starts before the end.
            override suspend fun stream(userText: String, preamble: String?, onText: (String) -> Unit): LlmTurn {
                val g = generate(systemPrompt, LlmPrompt.firstTurn(userText, preamble, history), onText = onText)
                return LlmTurn(g.text)
            }

            override suspend fun sendToolResults(results: List<Pair<ToolCall, ToolResult>>): LlmTurn =
                throw UnsupportedOperationException("LlamaCppEngine has no tool calling; it only rewrites text")

            override fun close() {}
        }

    private fun cancelNative() {
        abort = true
        val c = ctx
        if (c != 0L) LlamaNative.setAbort(c, true)
    }

    private fun ensureLoaded(): LoadInfo {
        info?.let { return it }
        LlamaNative.load(libraryDir)
        val file = checkNotNull(modelFile()?.takeIf { it.isFile }) { "no model file" }
        val start = System.nanoTime()
        val m = LlamaNative.modelLoad(file.absolutePath, config.mmap, config.repack)
        check(m != 0L) { "llama.cpp could not load ${file.name}" }
        val c = LlamaNative.contextNew(m, config.contextTokens, config.batchTokens, config.ubatchTokens, config.threads)
        if (c == 0L) {
            LlamaNative.modelFree(m)
            error("llama.cpp could not create a context of ${config.contextTokens} tokens")
        }
        val template = LlamaNative.chatTemplate(m)?.toString(Charsets.UTF_8)
        val f = ChatFormat.detect(template)
        if (f == null) {
            LlamaNative.contextFree(c)
            LlamaNative.modelFree(m)
            error("unknown chat template in ${file.name}")
        }
        model = m
        ctx = c
        format = f
        sampler = LlamaNative.samplerNew(config.topK, config.topP, config.temperature, config.seed)
        // The repacked tensors' source pages stay mapped after the load; nothing reads them again.
        val dropped = if (config.mmap && config.dropMapped) LlamaNative.dropMappedPages(file.canonicalPath) else 0L
        val parts = LlamaNative.modelInfo(m).split('|')
        val loadInfo = LoadInfo(
            millis = (System.nanoTime() - start) / 1_000_000,
            description = parts[0],
            parameters = parts[1].toLong(),
            bytes = parts[2].toLong(),
            recurrent = parts[3] == "1",
            hybrid = parts[4] == "1",
            format = f,
            droppedBytes = dropped,
        )
        info = loadInfo
        return loadInfo
    }

    private fun release() {
        prefixes.values.forEach { if (it.blob != 0L) LlamaNative.blobFree(it.blob) }
        prefixes.clear()
        resident = null
        if (sampler != 0L) LlamaNative.samplerFree(sampler)
        if (ctx != 0L) LlamaNative.contextFree(ctx)
        if (model != 0L) LlamaNative.modelFree(model)
        sampler = 0L
        ctx = 0L
        model = 0L
        info = null
    }

    private fun tokens(text: String, addSpecial: Boolean, parseSpecial: Boolean): IntArray =
        checkNotNull(LlamaNative.tokenize(model, text.toByteArray(Charsets.UTF_8), addSpecial, parseSpecial)) { "tokenize failed" }

    /** Leaves sequence 0 holding exactly [system]'s instructions (positions 0 until their length). */
    private fun ensurePrefix(system: String): PrefixInfo {
        val start = System.nanoTime()
        fun ms() = (System.nanoTime() - start) / 1e6
        val known = prefixes[system]
        if (known != null && resident == system) return PrefixInfo(PrefixSource.KEPT, known.tokens.size, ms(), known.stateBytes)
        resident = null
        if (known != null && known.blob != 0L) {
            LlamaNative.memoryClear(ctx)
            check(LlamaNative.stateSet(ctx, known.blob, 0) > 0L) { "restoring the instructions failed" }
            resident = system
            return PrefixInfo(PrefixSource.MEMORY, known.tokens.size, ms(), known.stateBytes)
        }
        val toks = known?.tokens ?: tokens(format.prefix(system), addSpecial = true, parseSpecial = true)
        val header = known?.header ?: stateHeader(toks)
        val generation = stateGeneration()
        val file = known?.file ?: File(stateDir, StateFiles.name(generation, header))
        restoreFromFile(file, header)?.let { bytes ->
            prefixes[system] = Prefix(toks, header, file, bytes)
            resident = system
            return PrefixInfo(PrefixSource.FILE, toks.size, ms(), bytes)
        }
        prefixes.remove(system)
        LlamaNative.memoryClear(ctx)
        val rc = LlamaNative.decode(ctx, toks, 0, 0, true)
        check(rc == 0) { if (rc == 2) "cancelled" else "processing the instructions failed ($rc)" }
        val blob = LlamaNative.stateGet(ctx, 0)
        check(blob != 0L) { "saving the instructions' state failed" }
        val bytes = LlamaNative.blobSize(blob)
        resident = system
        stateDir.mkdirs()
        // States made for another model file or llama.cpp can never be read again: delete them, not keep them.
        stateDir.list()?.let { names -> StateFiles.stale(names.toList(), generation).forEach { File(stateDir, it).delete() } }
        val tmp = File(stateDir, file.name + ".tmp")
        val saved = LlamaNative.blobSave(blob, tmp.absolutePath, header) && tmp.renameTo(file)
        if (!saved) tmp.delete()
        // Saved: restored from its file when needed again, so no copy stays in memory. Not saved: the copy is kept.
        if (saved) LlamaNative.blobFree(blob)
        prefixes[system] = Prefix(toks, header, file, bytes, blob = if (saved) 0L else blob)
        return PrefixInfo(PrefixSource.COMPUTED, toks.size, ms(), bytes)
    }

    /** Sequence 0 holding the state saved in [file] (its size), or null when there is none or it is not this one's. */
    private fun restoreFromFile(file: File, header: ByteArray): Long? {
        if (!file.isFile) return null
        val blob = LlamaNative.blobLoad(file.absolutePath, header)
        if (blob != 0L) {
            try {
                LlamaNative.memoryClear(ctx)
                if (LlamaNative.stateSet(ctx, blob, 0) > 0L) return LlamaNative.blobSize(blob)
            } finally {
                LlamaNative.blobFree(blob)
            }
        }
        file.delete()
        return null
    }

    private fun stateGeneration(): String {
        val f = modelFile()
        return StateFiles.generation(LLAMA_CPP_TAG, f?.name, f?.length() ?: 0L, f?.lastModified() ?: 0L, config.contextTokens)
    }

    /** Ties a saved state to this model file, these settings, this llama.cpp and these exact tokens. */
    private fun stateHeader(prefixTokens: IntArray): ByteArray {
        val f = modelFile()
        val d = MessageDigest.getInstance("SHA-256")
        d.update("$STATE_VERSION|$LLAMA_CPP_TAG|${f?.name}|${f?.length()}|${f?.lastModified()}|${config.contextTokens}|".toByteArray())
        for (t in prefixTokens) d.update(byteArrayOf((t shr 24).toByte(), (t shr 16).toByte(), (t shr 8).toByte(), t.toByte()))
        return MAGIC + d.digest()
    }

    private fun generateNow(system: String, user: String, maxTokens: Int, onText: ((String) -> Unit)?): Generation {
        val start = System.nanoTime()
        fun ms() = (System.nanoTime() - start) / 1e6
        ensureLoaded()
        val prefix = ensurePrefix(system)
        val prompt = tokens(user, addSpecial = false, parseSpecial = false) + tokens(format.userClose, addSpecial = false, parseSpecial = true)
        val room = config.room(prefix.tokens, maxTokens)
        require(prompt.size <= room) { "request of ${prompt.size} tokens does not fit (room for $room)" }
        resident = null
        LlamaNative.perfReset(ctx)
        val promptStart = System.nanoTime()
        var rc = LlamaNative.decode(ctx, prompt, prefix.tokens, 0, true)
        val promptMillis = (System.nanoTime() - promptStart) / 1e6
        val text = StringBuilder()
        val utf8 = Utf8Stream()
        var firstText = -1.0
        var pos = prefix.tokens + prompt.size
        var produced = 0
        var stop = Stop.LENGTH
        val outStart = System.nanoTime()
        LlamaNative.samplerReset(sampler)
        if (rc != 0) stop = if (rc == 2 || abort) Stop.CANCELLED else error("decode failed ($rc)")
        while (rc == 0 && produced < maxTokens) {
            if (abort) {
                stop = Stop.CANCELLED
                break
            }
            val tok = LlamaNative.sample(sampler, ctx)
            if (LlamaNative.isEog(model, tok)) {
                stop = Stop.END
                break
            }
            produced++
            val piece = utf8.push(LlamaNative.tokenPiece(model, tok))
            if (piece.isNotEmpty()) {
                if (firstText < 0 && piece.isNotBlank()) firstText = ms()
                text.append(piece)
                onText?.invoke(piece)
            }
            if (produced == maxTokens) break
            rc = LlamaNative.decode(ctx, intArrayOf(tok), pos, 0, true)
            pos++
            if (rc != 0) stop = if (rc == 2 || abort) Stop.CANCELLED else error("decode failed ($rc)")
        }
        val rest = utf8.flush()
        if (rest.isNotEmpty()) {
            text.append(rest)
            onText?.invoke(rest)
        }
        val outMillis = (System.nanoTime() - outStart) / 1e6
        // Cut the request back off; a model with recurrent state cannot, and is restored next time instead.
        if (stop != Stop.CANCELLED && LlamaNative.seqRm(ctx, 0, prefix.tokens, -1)) resident = system
        val total = ms()
        lastStats = LlmStats(
            prefillTokens = prompt.size,
            prefillTokensPerSecond = if (promptMillis > 0) prompt.size * 1000 / promptMillis else 0.0,
            decodeTokens = produced,
            decodeTokensPerSecond = if (outMillis > 0) produced * 1000 / outMillis else 0.0,
            timeToFirstTokenSeconds = (if (firstText >= 0) firstText else total) / 1000,
        )
        return Generation(text.toString().trim(), prefix, prompt.size, promptMillis, produced, outMillis,
            if (firstText >= 0) firstText else total, total, stop).also { lastGeneration = it }
    }

    companion object {
        /** The llama.cpp release this module is built and measured with (also in build.gradle.kts). */
        const val LLAMA_CPP_TAG = "v1.1.0"

        /** [Config.contextTokens] unless set otherwise. */
        const val DEFAULT_CONTEXT_TOKENS = 1024
        private const val STATE_VERSION = 1
        private val MAGIC = "PALLAMA1".toByteArray()

        private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
    }
}
