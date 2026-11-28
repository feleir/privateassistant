package dev.privateassistant.app.voice

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FailuresOnlyTest {
    @Test
    fun aFailureIsCaught() = runBlocking {
        val r = failuresOnly<Int> { throw IllegalStateException("voice broke") }
        assertTrue(r.exceptionOrNull() is IllegalStateException)
    }

    @Test
    fun aValueIsKept() = runBlocking {
        assertEquals(3, failuresOnly { 3 }.getOrNull())
    }

    /** An interruption (barge-in, Stop) cancels the speech: that is not a broken voice, so no fallback voice may run. */
    @Test(expected = CancellationException::class)
    fun aCancellationIsNotAFailure(): Unit = runBlocking {
        failuresOnly<Unit> { throw CancellationException("interrupted") }
        Unit
    }
}
