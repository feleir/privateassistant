package dev.privateassistant.app

import dev.privateassistant.app.voice.VoiceController
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AnswerClearTest {
    @Test
    fun aSpokenAnswerClearsSoonAfterTheVoiceEnds() {
        // Heard across the room: the bar should go back to the wake prompt instead of waiting for "OK".
        assertTrue(VoiceController.answerClearMillis(spoken = true, text = "Kitchen off.") <= 5_000)
    }

    @Test
    fun aTypedAnswerStaysLongEnoughToRead() {
        assertTrue(VoiceController.answerClearMillis(spoken = false, text = "Kitchen off.") >= 10_000)
    }

    @Test
    fun aLongAnswerStaysLongerThanAShortOne() {
        val short = "Kitchen off."
        val long = "The hall light is off, the kitchen island is on at 80% and the floor lamp in the living room is at 35%. " +
            "Tomorrow will be cloudy with light rain from the afternoon, five to eleven degrees."
        for (spoken in listOf(true, false)) {
            assertTrue(VoiceController.answerClearMillis(spoken, long) > VoiceController.answerClearMillis(spoken, short))
        }
        // About 0.4 s a word: some 35 words stay well over ten seconds even when spoken.
        assertTrue(VoiceController.answerClearMillis(spoken = true, text = long) >= 14_000)
    }

    @Test
    fun theAccessibilityTimeoutCanOnlyLengthenIt() {
        // Android's "Time to take action" set to two minutes: the answer waits that long.
        assertEquals(120_000L, VoiceController.answerClearMillis(spoken = true, text = "Kitchen off.") { maxOf(it, 120_000L) })
    }
}
