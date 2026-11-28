package dev.privateassistant.app.voice

import org.junit.Assert.assertEquals
import org.junit.Test

/** Whisper's tags for what is not speech, as it wrote them on the tablet for silence, noise and a hum. */
class WhisperTextTest {
    @Test
    fun tagsForWhatIsNotSpeechAreTakenOut() {
        for (tag in listOf("[ Silence ]", "[ Sound Effects ]", "[ Music ]", "[BLANK_AUDIO]", "(laughs)", "*coughs*", " [ Silence ] [ Music ] ", "[", "(buzzer", "(static)", "* * * * * *", "...")) {
            assertEquals(tag, "", WhisperText.clean(tag))
        }
        assertEquals("Turn on the kitchen.", WhisperText.clean("[ Music ] Turn on the kitchen. (sighs)"))
    }

    @Test
    fun wordsAreLeftAsTheyAre() {
        assertEquals("Set the floor lamp to 50%.", WhisperText.clean(" Set the floor lamp to 50%."))
        assertEquals("Open Disney+", WhisperText.clean("Open Disney+"))
    }
}
