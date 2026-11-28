package dev.privateassistant.app

import android.os.SystemClock
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The app's own talker ([AppGraph.talker]) in the benchmark's process. The app loads it at start when "Look things up
 * online" or "Word replies with the talker" is on, so a benchmark that loads a talker of its own would hold two (about
 * 1 GB more), and one that measures FunctionGemma would count the talker loading beside it (docs/MEMORY.md, section
 * 1). Benchmarks either hold it off or wait for it; the owner's settings are never touched.
 */
internal object AppTalker {
    /** Keeps the app's talker unloaded in this process and waits until it is; true if it was loaded or loading. */
    suspend fun holdOff(graph: AppGraph): Boolean {
        graph.holdTalkerOff(true)
        var was = false
        // A load still running when the hold came finishes first (load and unload take turns), then is undone.
        repeat(3) {
            if (graph.talker.loaded) was = true
            graph.talker.unload()
            delay(500)
        }
        return was || graph.talker.loaded
    }

    /** Lets the app's talker load again (when it has a job). */
    fun release(graph: AppGraph) = graph.holdTalkerOff(false)

    /** Waits until the app's talker is loaded and its instructions are ready; false when it is not within [timeoutMillis]. */
    suspend fun awaitLoaded(graph: AppGraph, timeoutMillis: Long = 60_000): Boolean {
        graph.holdTalkerOff(false)
        return withTimeoutOrNull(timeoutMillis) {
            while (!graph.talker.loaded) delay(250)
            // Its two sets of instructions follow the load: the next request waits for them anyway.
            graph.talker.prepare(dev.privateassistant.assistant.ModelLookupAnswerer.INSTRUCTIONS)
            true
        } ?: false
    }

    /** Waits (at most [maxMillis]) until this process's resident memory has stopped moving, and returns it. */
    suspend fun settle(maxMillis: Long = 90_000): Pair<Memory, Long> {
        val started = SystemClock.elapsedRealtime()
        var last = Memory.now()
        var still = 0
        while (still < 5 && SystemClock.elapsedRealtime() - started < maxMillis) {
            delay(1000)
            val now = Memory.now()
            still = if (kotlin.math.abs(now.rssMb - last.rssMb) <= 5) still + 1 else 0
            last = now
        }
        return last to (SystemClock.elapsedRealtime() - started) / 1000
    }
}
