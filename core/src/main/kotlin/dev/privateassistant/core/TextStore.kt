package dev.privateassistant.core

/**
 * Somewhere to keep one small JSON document. The app backs it with a crash-safe file
 * (DurableFiles); tests use [MemoryTextStore].
 */
interface TextStore {
    fun read(): String?
    fun write(text: String)
}

class MemoryTextStore(var text: String? = null) : TextStore {
    override fun read(): String? = text
    override fun write(text: String) {
        this.text = text
    }
}
