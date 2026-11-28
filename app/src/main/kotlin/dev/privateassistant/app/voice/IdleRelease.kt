package dev.privateassistant.app.voice

/**
 * When a model that is only a fallback has gone unused long enough to be released (docs/MEMORY.md S5): the offline
 * recogniser loaded once Android's recogniser failed is 100–250 MB and loads again in 1.4–2.3 s when next needed.
 * Not thread-safe: the microphone thread alone asks it. [now] is in milliseconds.
 */
class IdleRelease(private val idleMillis: Long, private val now: () -> Long) {
    private var lastUsed: Long? = null

    /** The model was used (or loaded) just now. */
    fun used() {
        lastUsed = now()
    }

    /** True once, [idleMillis] after the last [used]; then false until it is used again. */
    fun due(): Boolean {
        val last = lastUsed ?: return false
        if (now() - last < idleMillis) return false
        lastUsed = null
        return true
    }

    companion object {
        /** The fallback recogniser is released after five minutes without being needed. */
        const val FALLBACK_RECOGNISER_MILLIS = 5 * 60_000L
    }
}
