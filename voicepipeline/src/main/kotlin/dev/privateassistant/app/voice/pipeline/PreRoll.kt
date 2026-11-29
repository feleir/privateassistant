package dev.privateassistant.app.voice.pipeline

import kotlin.math.ceil

/**
 * Microphone audio kept from a fence onwards, so a follow-up window that opens a moment late still hears the start of
 * what was said (docs/SPEECH.md, "No lost first word").
 *
 * The voice loop starts recording as soon as the tablet has finished saying an answer, and [start]s this with a fence
 * [FollowUp.ECHO_MS][dev.privateassistant.app.voice.FollowUp.ECHO_MS] later. When the window opens, [take] hands the
 * listening session everything captured since the fence: never the tablet's own voice or the room's echo of it, and
 * nothing lost to the microphone starting up or to the window opening late.
 *
 * When a sample was captured is worked out from when the reads returned: a sample can only have been captured before
 * the read that returned it, so each read gives a latest possible time for every sample so far, and the earliest of
 * those (the read that came back most promptly) is used. A read that comes back late, because the loop stalled or
 * audio was waiting in the recorder's buffer, therefore never makes older audio look newer. The estimate is late by
 * the platform's own capture delay (about 10 ms), which the fence's margin covers.
 */
class PreRoll(private val capacity: Int = SAMPLE_RATE * 2) {
    private val ring = AudioRing(capacity)
    private var fenceNanos = Long.MAX_VALUE

    /** Samples written since [start]. */
    private var written = 0L

    /** The smallest (read time − samples written so far) seen: sample k was captured no later than this + k / rate. */
    private var originNanos = Long.MAX_VALUE

    /** Forgets everything; from now on only audio captured at or after [fenceNanos] (System.nanoTime) is handed on. */
    fun start(fenceNanos: Long) {
        ring.clear()
        written = 0
        originNanos = Long.MAX_VALUE
        this.fenceNanos = fenceNanos
    }

    /** [samples] just returned by a read that came back at [readAtNanos] (System.nanoTime). */
    fun write(samples: FloatArray, readAtNanos: Long) {
        if (samples.isEmpty()) return
        ring.write(samples)
        written += samples.size
        originNanos = minOf(originNanos, readAtNanos - nanos(written))
    }

    /** True once audio captured after the fence has been written: the window may open without hearing anything older. */
    val pastFence: Boolean
        get() = fenceNanos != Long.MAX_VALUE && originNanos != Long.MAX_VALUE && originNanos + nanos(written) >= fenceNanos

    /** The audio captured since the fence, at most [maxSamples] of the newest, oldest first; empty before the fence. */
    fun take(maxSamples: Int = MAX_SAMPLES): FloatArray {
        if (!pastFence) return FloatArray(0)
        // The first sample whose latest possible capture time is at or after the fence.
        val first = ceil((fenceNanos - originNanos).toDouble() * SAMPLE_RATE / 1e9).toLong().coerceAtLeast(0)
        val available = (written - maxOf(first, written - ring.size)).coerceIn(0, Int.MAX_VALUE.toLong()).toInt()
        return ring.last(minOf(available, maxSamples))
    }

    private fun nanos(samples: Long): Long = samples * 1_000_000_000L / SAMPLE_RATE

    companion object {
        /** At most this much is handed on: 0.8 s, enough for a first word said while the window was opening. */
        const val MAX_SAMPLES = SAMPLE_RATE * 8 / 10
    }
}
