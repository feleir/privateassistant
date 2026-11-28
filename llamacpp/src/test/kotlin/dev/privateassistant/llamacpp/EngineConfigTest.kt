package dev.privateassistant.llamacpp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The talker's context (docs/MEMORY.md, T3): 1,024 tokens, with room to spare for its longest requests. */
class EngineConfigTest {
    private val config = LlamaCppEngine.Config()

    @Test
    fun theContextIs1024Tokens() {
        assertEquals(1024, config.contextTokens)
    }

    /**
     * The longest lookup: 58 tokens of instructions, a question and a 1,200-character summary (about 277 tokens at
     * most) and 80 written. At least twice that request fits.
     */
    @Test
    fun theLongestLookupFitsTwice() {
        assertTrue(config.room(prefixTokens = 58, maxTokens = 80) >= 2 * 277)
    }

    /** Replies: 175 tokens of instructions and 64 written leave room for a request and results of 700 tokens. */
    @Test
    fun repliesHaveRoomForLongResults() {
        assertTrue(config.room(prefixTokens = 175) >= 700)
    }

    /** What does not fit is refused before any work (the caller then says the fixed sentences). */
    @Test
    fun roomIsTheContextLessTheInstructionsAndTheAnswer() {
        assertEquals(1024 - 175 - 64, config.room(175))
        assertEquals(0, LlamaCppEngine.Config(contextTokens = 300).room(220, 80))
    }
}
