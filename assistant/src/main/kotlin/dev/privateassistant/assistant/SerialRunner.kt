package dev.privateassistant.assistant

import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Runs blocking native model calls on one thread, for one session at a time.
 *
 * A native call cannot be interrupted, only asked to stop. [call] therefore returns to its caller
 * as soon as the caller is cancelled (after asking the call to stop through `onCancel`), while the
 * call itself keeps the worker thread until it really ends. [release] queues the session's clean-up
 * behind that call and only then lets the next session in, so two sessions never overlap and a
 * new request cannot start while an abandoned one is still running natively.
 */
class SerialRunner(threadName: String = "language-model") {
    private val gate = Mutex()
    private val executor: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, threadName).apply { isDaemon = true }
    }

    /** Suspends until no other session holds the runner. Each [acquire] must be followed by one [release]. */
    suspend fun acquire() = gate.lock()

    /**
     * Runs [cleanUp] on the worker thread once any running call has ended, then lets the next
     * session in. Returns at once.
     */
    fun release(cleanUp: () -> Unit = {}) {
        executor.execute {
            try {
                cleanUp()
            } catch (_: Throwable) {
                // Clean-up failures must not keep the runner locked.
            } finally {
                gate.unlock()
            }
        }
    }

    /**
     * Runs [block] on the worker thread. If the caller is cancelled, [onCancel] is called on the
     * cancelling thread (to ask the native call to stop) and this returns immediately; [block]
     * still runs to its end on the worker. A block that has not started when the caller is
     * cancelled is skipped.
     */
    suspend fun <T> call(onCancel: () -> Unit = {}, block: () -> T): T = suspendCancellableCoroutine { cont ->
        executor.execute {
            if (!cont.isActive) return@execute
            val result = runCatching(block)
            // Resuming a cancelled continuation is ignored, which is what an abandoned call wants.
            result.fold({ cont.resume(it) }, { cont.resumeWithException(it) })
        }
        cont.invokeOnCancellation { runCatching(onCancel) }
    }

    /** Runs [block] when no session is open, e.g. to load or unload the model. */
    suspend fun <T> exclusive(block: () -> T): T {
        acquire()
        try {
            return call(block = block)
        } finally {
            release()
        }
    }
}
