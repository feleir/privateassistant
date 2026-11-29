package dev.privateassistant.app.voice

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * An answer said in parts while it is written (lookups, [SpeechQueue]) is as loud as the same answer said whole
 * ([playNatural]): its parts share one gain ([AnswerLevel]), the one [levelled] gives the whole answer once its loudest
 * part has been heard, and no part goes over [LEVEL_PEAK].
 */
class StreamedAnswerLevelTest {
    private fun peak(x: FloatArray) = x.maxOf { kotlin.math.abs(it) }

    /** A sentence of [n] samples peaking at [at]. */
    private fun part(at: Float, n: Int = 2205) = FloatArray(n) { i -> at * kotlin.math.sin(i / 10.0).toFloat() }.also {
        it[n / 2] = at
    }

    @Test
    fun aQuietPartIsAsLoudAsAWholeAnswer() {
        val quiet = part(0.2f)
        val played = AnswerLevel().of(quiet)
        assertEquals(LEVEL_PEAK, peak(played), 0.001f)
        assertArrayEquals(levelled(quiet), played, 0.0001f)
    }

    /** Loud then quiet: the quiet part keeps the loud one's gain, so the answer sounds as it does said whole. */
    @Test
    fun laterPartsKeepTheGainOfTheLoudestSoFar() {
        val loud = part(0.3f)
        val quiet = part(0.1f)
        val level = AnswerLevel()
        val first = level.of(loud)
        val second = level.of(quiet)
        assertEquals(LEVEL_PEAK, peak(first), 0.001f)
        assertEquals(0.1f * LEVEL_PEAK / 0.3f, peak(second), 0.001f)
        assertArrayEquals(levelled(loud + quiet), first + second, 0.0001f)
    }

    /** Quiet then loud: the louder part lowers the gain from there on, and no part is played over the peak level. */
    @Test
    fun aLouderPartLowersTheGainWithoutClipping() {
        val level = AnswerLevel()
        val played = listOf(part(0.1f), part(0.35f), part(0.2f)).map { level.of(it) }
        played.forEach { assertTrue(peak(it) <= LEVEL_PEAK + 0.001f) }
        assertEquals(LEVEL_PEAK, peak(played[1]), 0.001f)
        assertEquals(0.2f * LEVEL_PEAK / 0.35f, peak(played[2]), 0.001f)
    }

    /** As a whole answer: never more than four times louder, and silence stays silent. */
    @Test
    fun aNearSilentPartIsNotTurnedIntoNoise() {
        val level = AnswerLevel()
        assertArrayEquals(FloatArray(100), level.of(FloatArray(100)), 0f)
        assertEquals(0.04f, peak(level.of(part(0.01f))), 0.0001f)
    }

    /** A part kept for later answers ("Wikipedia says:") is played levelled but kept as made. */
    @Test
    fun aKeptPartIsNotChanged() {
        val kept = part(0.2f)
        val copy = kept.copyOf()
        AnswerLevel().of(kept)
        assertArrayEquals(copy, kept, 0f)
    }

    /** Each answer starts afresh: a loud answer before does not make the next one quiet. */
    @Test
    fun eachAnswerHasItsOwnLevel() {
        AnswerLevel().of(part(0.6f))
        assertEquals(LEVEL_PEAK, peak(AnswerLevel().of(part(0.2f))), 0.001f)
    }
}
