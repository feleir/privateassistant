package dev.privateassistant.app.voice.pipeline

import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * Runs the microphone loop on its own thread and guarantees there is only ever one.
 *
 * Each start gets a new generation; a loop keeps going only while its [Run.current] is true, so a
 * superseded loop leaves at its next check instead of sharing one "running" flag with its successor
 * (which used to leave two loops listening after a quick restart). Nothing here blocks the caller:
 * the new thread itself waits for the previous one to let go of the microphone and models.
 */
class MicRunner(private val name: String = "voice-mic", private val handOverMs: Long = 10_000) {
    private val generation = AtomicInteger(0)
    private val alive = AtomicInteger(0)
    private var last: Thread? = null

    inner class Run(val id: Int) {
        val current: Boolean get() = generation.get() == id
    }

    /** True while the most recent [start] has not been stopped or superseded. */
    val running: Boolean get() = last != null && generation.get() == lastId

    @Volatile private var lastId = -1

    /** Loops that have not finished yet, including superseded ones still winding down. */
    val aliveLoops: Int get() = alive.get()

    @Synchronized
    fun start(loop: (Run) -> Unit): Run {
        val run = Run(generation.incrementAndGet())
        lastId = run.id
        val previous = last
        last = thread(name = name, isDaemon = true) {
            alive.incrementAndGet()
            try {
                // The old loop has already been told to stop and exits within one audio chunk, unless it
                // is mid-transcription; the microphone and native models are only reopened once it has.
                previous?.join(handOverMs)
                if (run.current) loop(run)
            } finally {
                alive.decrementAndGet()
            }
        }
        return run
    }

    /** Tells the current loop to finish; returns at once. */
    @Synchronized
    fun stop() {
        generation.incrementAndGet()
    }
}
