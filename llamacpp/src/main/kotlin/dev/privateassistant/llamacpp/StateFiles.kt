package dev.privateassistant.llamacpp

import java.security.MessageDigest

/**
 * Names of the saved instruction states. Each name carries a generation: the model file, the llama.cpp tag and the
 * settings the state was made with. When any of them changes (a new model file copied in, a new llama.cpp pin) the
 * old states can never be read again, so they are [stale] and deleted instead of being left on disk.
 */
internal object StateFiles {
    const val PREFIX = "llama-prefix-"
    private const val VERSION = 1

    fun generation(llamaCppTag: String, modelName: String?, modelBytes: Long, modelModified: Long, contextTokens: Int): String {
        val d = MessageDigest.getInstance("SHA-256")
        d.update("$VERSION|$llamaCppTag|$modelName|$modelBytes|$modelModified|$contextTokens".toByteArray())
        return hex(d.digest()).take(16)
    }

    /** The file for one state; [header] is the state's own key (generation plus the exact instruction tokens). */
    fun name(generation: String, header: ByteArray): String = "$PREFIX$generation-${hex(header).takeLast(32)}.bin"

    /** Our state files (and their leftover temporary files) that belong to another generation. */
    fun stale(names: List<String>, generation: String): List<String> =
        names.filter { it.startsWith(PREFIX) && !it.startsWith("$PREFIX$generation-") }

    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
}
