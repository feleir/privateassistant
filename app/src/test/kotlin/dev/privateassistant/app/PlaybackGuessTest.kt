package dev.privateassistant.app

import dev.privateassistant.app.drivers.PlaybackGuess
import dev.privateassistant.core.Playback
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** After a tap on Play or Pause the button shows the result at once; the TV's next reading has the last word. */
class PlaybackGuessTest {
    @Test
    fun theGuessLastsUntilAReadingOrAFewSeconds() = runTest {
        val reported = MutableStateFlow<Playback?>(Playback.PLAYING)
        val guess = PlaybackGuess(backgroundScope, reported, holdMillis = 4_000)
        runCurrent()
        assertNull(guess.guess.value)

        guess.expect(Playback.PAUSED)
        assertEquals(Playback.PAUSED, guess.guess.value)
        assertEquals(Playback.PAUSED, guess.shown(reported.value))
        advanceTimeBy(3_900)
        assertEquals(Playback.PAUSED, guess.guess.value)
        // The TV never followed the key: its real state is back.
        advanceTimeBy(200)
        assertNull(guess.guess.value)
        assertEquals(Playback.PLAYING, guess.shown(reported.value))

        // A reading ends the guess at once, whatever it says.
        guess.expect(Playback.PAUSED)
        advanceTimeBy(500)
        reported.value = Playback.PAUSED
        runCurrent()
        assertNull(guess.guess.value)
        assertEquals(Playback.PAUSED, guess.shown(reported.value))

        // A second tap restarts the wait.
        guess.expect(Playback.PLAYING)
        advanceTimeBy(3_000)
        guess.expect(Playback.PAUSED)
        advanceTimeBy(3_000)
        assertEquals(Playback.PAUSED, guess.guess.value)

        // The toggle has no expected state: nothing to guess.
        guess.expect(null)
        assertNull(guess.guess.value)
    }
}
