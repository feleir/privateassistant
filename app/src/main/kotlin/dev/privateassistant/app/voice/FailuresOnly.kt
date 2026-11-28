package dev.privateassistant.app.voice

import kotlinx.coroutines.CancellationException

/**
 * [runCatching] for speech, except that a cancellation is passed on: an interruption (barge-in, Stop, a new request)
 * is not a broken voice, so it must never trigger the fallback voice.
 */
internal suspend inline fun <T> failuresOnly(crossinline block: suspend () -> T): Result<T> =
    try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        Result.failure(e)
    }
