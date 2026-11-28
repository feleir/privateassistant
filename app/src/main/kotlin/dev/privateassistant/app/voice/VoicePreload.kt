package dev.privateassistant.app.voice

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import java.io.File

// The answering voice loaded ahead of the first answer (docs/SPEECH.md, "Voices"): Cori takes about 2.8 s to load on
// the tablet, which the first answer after a start used to wait for.

/**
 * The one natural voice kept loaded: [get] loads the voice in a folder once and keeps it, and a voice from another
 * folder releases it first, so two are never held at once. Not thread-safe: Speaker uses it under its speaking lock.
 *
 * @param load the voice in a folder, or null when it has no model.
 * @param log one line per load, with its time: "preloaded" for a [get] with `preload`, else "loaded".
 */
internal class VoiceSlot<T : Any>(
    private val load: (File) -> T?,
    private val release: (T) -> Unit,
    private val log: (String) -> Unit = {},
    private val nanos: () -> Long = System::nanoTime,
) {
    private var held: T? = null

    /** The folder of the voice held, or null. */
    var dir: String? = null
        private set

    /** The voice in [voiceDir]: the one held if it is that one, else loaded now (the one held released first). */
    fun get(voiceDir: File, preload: Boolean = false): T? {
        held?.takeIf { dir == voiceDir.path }?.let { return it }
        val start = nanos()
        clear()
        val voice = load(voiceDir) ?: return null
        held = voice
        dir = voiceDir.path
        log("Voice ${voiceDir.name} ${if (preload) "preloaded" else "loaded"} in ${(nanos() - start) / 1_000_000} ms")
        return voice
    }

    /**
     * Releases the voice held unless it is the one in [keepDir] (the answering voice's folder; null when a tablet voice
     * answers): a voice borrowed for something else is not kept. True if one was released.
     */
    fun releaseUnless(keepDir: String?): Boolean {
        if (held == null || dir == keepDir) return false
        clear()
        return true
    }

    /** Releases the voice held, if any. */
    fun clear() {
        val voice = held ?: return
        held = null
        dir = null
        release(voice)
    }
}

/**
 * Keeps the voice that will answer ready while voice is on: [wanted] is that voice's route (Settings' choice, after
 * its fallbacks), or null while voice is off. A route is [preload]ed [settleMillis] after it is wanted, so start-up
 * and quick changes in the voice list come first; a route already preloaded is not loaded again. Null releases at
 * once. A failure is [log]ged (its type only) and the answer loads the voice itself, as before.
 */
suspend fun keepVoiceLoaded(
    wanted: Flow<SpeechRoute?>,
    settleMillis: Long,
    preload: suspend (SpeechRoute) -> Unit,
    release: suspend () -> Unit,
    log: (String) -> Unit = {},
) {
    wanted.distinctUntilChanged().collectLatest { route ->
        try {
            if (route == null) {
                release()
            } else {
                delay(settleMillis)
                preload(route)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("Preloading the voice failed (${e.javaClass.simpleName})")
        }
    }
}
