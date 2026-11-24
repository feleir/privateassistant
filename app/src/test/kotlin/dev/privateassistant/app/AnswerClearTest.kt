package dev.privateassistant.app

import dev.privateassistant.app.voice.VoiceController
import org.junit.Test
import kotlin.test.assertTrue

class AnswerClearTest {
    @Test
    fun aSpokenAnswerClearsSoonAfterTheVoiceEnds() {
        // Heard across the room: the bar should go back to the wake prompt instead of waiting for "OK".
        assertTrue(VoiceController.answerClearMillis(spoken = true) <= 5_000)
    }

    @Test
    fun aTypedAnswerStaysLongEnoughToRead() {
        assertTrue(VoiceController.answerClearMillis(spoken = false) >= 10_000)
    }
}
