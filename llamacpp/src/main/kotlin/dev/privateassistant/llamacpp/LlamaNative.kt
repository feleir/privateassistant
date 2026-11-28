package dev.privateassistant.llamacpp

import java.io.File

/**
 * The JNI bridge (src/main/cpp/pa_llama.c) to llama.cpp's C API. Handles are native pointers; [LlamaCppEngine]
 * owns them and calls these from one thread at a time, except [setAbort].
 */
internal object LlamaNative {
    @Volatile private var loaded = false

    /**
     * Loads the native code once per process. With [libraryDir] null: the APK's own `libpa_llama.so`, with
     * llama.cpp compiled in by the module's CMake build. With a directory: the official prebuilt Android libraries
     * of the pinned release plus a `libpa_llama.so` built against them (tools/build-jni-prebuilt.sh), loaded by
     * path, and llama.cpp's CPU variants found there.
     */
    @Synchronized
    fun load(libraryDir: File?) {
        if (loaded) return
        if (libraryDir == null) {
            System.loadLibrary("pa_llama")
        } else {
            for (name in listOf("libggml-base.so", "libggml.so", "libllama.so", "libpa_llama.so")) {
                System.load(File(libraryDir, name).absolutePath)
            }
        }
        backendInit(libraryDir?.absolutePath)
        loaded = true
    }

    @JvmStatic external fun backendInit(libDir: String?)
    @JvmStatic external fun modelLoad(path: String, mmap: Boolean, repack: Boolean): Long
    @JvmStatic external fun modelFree(model: Long)
    @JvmStatic external fun dropMappedPages(path: String): Long
    @JvmStatic external fun modelInfo(model: Long): String
    @JvmStatic external fun chatTemplate(model: Long): ByteArray?
    @JvmStatic external fun contextNew(model: Long, nCtx: Int, nBatch: Int, nUbatch: Int, nThreads: Int): Long
    @JvmStatic external fun contextFree(ctx: Long)
    @JvmStatic external fun tokenize(model: Long, utf8: ByteArray, addSpecial: Boolean, parseSpecial: Boolean): IntArray?
    @JvmStatic external fun tokenPiece(model: Long, token: Int): ByteArray
    @JvmStatic external fun isEog(model: Long, token: Int): Boolean
    @JvmStatic external fun decode(ctx: Long, tokens: IntArray, startPos: Int, seq: Int, logitsLast: Boolean): Int
    @JvmStatic external fun setAbort(ctx: Long, value: Boolean)
    @JvmStatic external fun memoryClear(ctx: Long)
    @JvmStatic external fun seqRm(ctx: Long, seq: Int, p0: Int, p1: Int): Boolean
    @JvmStatic external fun seqPosMax(ctx: Long, seq: Int): Int
    @JvmStatic external fun stateGet(ctx: Long, seq: Int): Long
    @JvmStatic external fun stateSet(ctx: Long, blob: Long, seq: Int): Long
    @JvmStatic external fun blobSize(blob: Long): Long
    @JvmStatic external fun blobFree(blob: Long)
    @JvmStatic external fun blobSave(blob: Long, path: String, header: ByteArray): Boolean
    @JvmStatic external fun blobLoad(path: String, header: ByteArray): Long
    @JvmStatic external fun samplerNew(topK: Int, topP: Float, temperature: Float, seed: Int): Long
    @JvmStatic external fun samplerFree(sampler: Long)
    @JvmStatic external fun samplerReset(sampler: Long)
    @JvmStatic external fun sample(sampler: Long, ctx: Long): Int
    @JvmStatic external fun perf(ctx: Long): DoubleArray
    @JvmStatic external fun perfReset(ctx: Long)
}
