package dev.privateassistant.app.voice

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The fallback recogniser released after five minutes unused (docs/MEMORY.md S5). */
class IdleReleaseTest {
    private var clock = 0L
    private val idle = IdleRelease(IdleRelease.FALLBACK_RECOGNISER_MILLIS) { clock }

    @Test
    fun nothingIsDueBeforeTheModelIsUsed() {
        clock = 60 * 60_000L
        assertFalse(idle.due())
    }

    @Test
    fun dueFiveMinutesAfterTheLastUse() {
        idle.used()
        clock = 5 * 60_000L - 1
        assertFalse(idle.due())
        clock = 5 * 60_000L
        assertTrue(idle.due())
    }

    /** Released once: not due again until the model is loaded and used again. */
    @Test
    fun dueOnlyOncePerUse() {
        idle.used()
        clock = 6 * 60_000L
        assertTrue(idle.due())
        clock = 20 * 60_000L
        assertFalse(idle.due())
        idle.used()
        clock = 26 * 60_000L
        assertTrue(idle.due())
    }

    /** Each use starts the five minutes again. */
    @Test
    fun aUseStartsTheWaitAgain() {
        idle.used()
        clock = 4 * 60_000L
        idle.used()
        clock = 8 * 60_000L
        assertFalse(idle.due())
        clock = 9 * 60_000L
        assertTrue(idle.due())
    }
}
