package dev.privateassistant.app.voice

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A whole answer in a natural voice ([playNatural]): whether its audio was made now or kept from an earlier answer,
 * it is played at one peak level ([levelled]), so a quiet voice such as Cori is as easy to hear as Lessac was.
 */
class NaturalAnswerTest {
    private fun peak(x: FloatArray) = x.maxOf { kotlin.math.abs(it) }

    @Test
    fun aWholeAnswerIsPlayedLevelled() = runBlocking {
        val quiet = FloatArray(2205) { i -> 0.2f * kotlin.math.sin(i / 10.0).toFloat() }
        var played: Pair<FloatArray, Int>? = null
        assertTrue(playNatural(quiet to 22050) { samples, rate -> played = samples to rate })
        assertEquals(LEVEL_PEAK, peak(played!!.first), 0.001f)
        assertEquals(22050, played!!.second)
    }

    /** Nothing made (no voice on the tablet, or it made no audio): nothing is played, and the caller falls back. */
    @Test
    fun nothingMadeIsNothingPlayed() = runBlocking {
        var played: FloatArray? = null
        assertFalse(playNatural(null) { samples, _ -> played = samples })
        assertNull(played)
    }

    /** Speech over the answer stops it: the cancellation is passed on, never taken for a voice that failed. */
    @Test(expected = CancellationException::class)
    fun aStoppedAnswerIsPassedOn(): Unit = runBlocking {
        failuresOnly { playNatural(FloatArray(100) { 0.1f } to 22050) { _, _ -> throw CancellationException("barge-in") } }
        Unit
    }
}
