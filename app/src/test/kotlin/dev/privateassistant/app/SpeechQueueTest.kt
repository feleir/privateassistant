package dev.privateassistant.app

import dev.privateassistant.app.voice.SpeechQueue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The queue an answer is said into while it is written (docs/TALKER.md, "Streaming into speech"): the next part is made
 * while one plays, the speaker is held once for the whole answer, and Stop and a different reply stop it cleanly.
 */
class SpeechQueueTest {
    /** Makes a part in [makeMillis] and plays it in [playMillis]; records what happened when, in virtual time. */
    private class FakeVoice(
        val scope: TestScope,
        val makeMillis: Long = 100,
        val playMillis: Long = 300,
        val failMaking: String? = null,
        val failPlaying: String? = null,
    ) : SpeechQueue.Voice {
        val events = ArrayList<String>()
        val played = ArrayList<String>()
        var holding = 0
        var held = 0
        var focus = 0
        var cancelledPlaying = false
        private fun at(e: String) {
            events += "${scope.testScheduler.currentTime} $e"
        }

        override suspend fun <T> exclusive(block: suspend () -> T): T {
            held++
            holding++
            try {
                return block()
            } finally {
                holding--
            }
        }

        override fun focus(on: Boolean) {
            focus += if (on) 1 else -1
            at(if (on) "focus" else "unfocus")
        }

        override suspend fun prepare(text: String) {
            at("prepare $text")
            delay(makeMillis)
        }

        override suspend fun make(text: String): SpeechQueue.Part {
            if (text == failMaking) throw IllegalStateException("voice broke")
            at("make $text")
            delay(makeMillis)
            return Made(text)
        }

        override suspend fun play(part: SpeechQueue.Part) {
            at("play ${part.text}${if (part is Made) "" else " (unmade)"}")
            if (part is Made && part.text == failPlaying) throw IllegalStateException("audio track broke")
            try {
                delay(playMillis)
            } catch (c: CancellationException) {
                cancelledPlaying = true
                throw c
            }
            played += part.text
            at("played ${part.text}")
        }
    }

    private class Made(text: String) : SpeechQueue.Part(text)

    @Test
    fun partsPlayInOrderAndTheNextIsMadeWhileOnePlays() = runTest {
        val voice = FakeVoice(this)
        val queue = SpeechQueue(this, voice)
        queue.say("Wikipedia says:")
        queue.say("Roux is a mixture of flour and fat.")
        queue.say("It thickens sauces.")
        assertTrue(queue.finish("Wikipedia says: Roux is a mixture of flour and fat. It thickens sauces."))
        assertEquals(listOf("Wikipedia says:", "Roux is a mixture of flour and fat.", "It thickens sauces."), voice.played)
        for (e in listOf(
            "0 make Wikipedia says:",
            "100 focus", "100 play Wikipedia says:",
            // Made while the source plays, so it starts the moment the source ends: no gap.
            "100 make Roux is a mixture of flour and fat.",
            "400 played Wikipedia says:", "400 play Roux is a mixture of flour and fat.",
            "400 make It thickens sauces.",
            "700 played Roux is a mixture of flour and fat.", "700 play It thickens sauces.",
            "1000 played It thickens sauces.", "1000 unfocus",
        )) assertTrue("$e in ${voice.events}", e in voice.events)
        assertEquals(11, voice.events.size)
        assertEquals("the speaker is held once, for the whole answer", 1, voice.held)
        assertEquals(0, voice.holding)
        assertEquals(0, voice.focus)
    }

    @Test
    fun aPreparedPartIsMadeAheadWithoutPlayingOrTakingFocus() = runTest {
        val voice = FakeVoice(this)
        val queue = SpeechQueue(this, voice)
        queue.prepare("Wikipedia says:")
        advanceUntilIdle()
        assertEquals(listOf("0 prepare Wikipedia says:"), voice.events)
        assertFalse(queue.saidAnything)
        // The talker declined: nothing was said, the reply is the caller's to speak, and the speaker is free again.
        assertFalse(queue.finish("Sorry, I couldn't find an answer to that."))
        assertEquals(emptyList<String>(), voice.played)
        assertEquals(0, voice.holding)
        assertEquals(listOf("0 prepare Wikipedia says:"), voice.events)
    }

    @Test
    fun finishSaysTheRestOfTheReplyInSentences() = runTest {
        val voice = FakeVoice(this)
        val queue = SpeechQueue(this, voice)
        queue.say("Wikipedia says:")
        assertTrue(queue.saidAnything)
        // A fallback the answerer did not say itself: the rest is said after what was, one sentence at a time.
        assertTrue(queue.finish("Wikipedia says: Lima is the capital of Peru. It is on the coast."))
        assertEquals(listOf("Wikipedia says:", "Lima is the capital of Peru.", "It is on the coast."), voice.played)
    }

    @Test
    fun aReplyThatIsNotWhatWasBeingSaidStopsTheQueueAndIsLeftToTheCaller() = runTest {
        val voice = FakeVoice(this)
        val queue = SpeechQueue(this, voice)
        queue.say("Wikipedia says:")
        queue.say("Lima is the capital of Peru.")
        advanceTimeBy(150)
        assertFalse(queue.finish("Sorry, that took too long."))
        advanceUntilIdle()
        assertTrue(voice.cancelledPlaying)
        assertEquals(emptyList<String>(), voice.played)
        assertEquals(0, voice.holding)
        assertEquals(0, voice.focus)
    }

    @Test
    fun aReplyIsComparedAsTheAssistantTidiesIt() = runTest {
        val voice = FakeVoice(this)
        val queue = SpeechQueue(this, voice)
        queue.say("Wikipedia says:")
        queue.say("Lima is  the capital of Peru.")
        assertTrue(queue.finish("Wikipedia says: Lima is the capital of Peru."))
        assertEquals(listOf("Wikipedia says:", "Lima is  the capital of Peru."), voice.played)
    }

    @Test
    fun cancelStopsAtOnceAndNothingMoreIsSaid() = runTest {
        val voice = FakeVoice(this)
        val queue = SpeechQueue(this, voice)
        queue.say("Wikipedia says:")
        queue.say("Lima is the capital of Peru.")
        advanceTimeBy(150)
        queue.cancel()
        // Stopped by the user: the caller must not say the reply again.
        assertTrue(queue.finish("Wikipedia says: Lima is the capital of Peru."))
        queue.say("It is on the coast.")
        advanceUntilIdle()
        assertTrue(voice.cancelledPlaying)
        assertEquals(emptyList<String>(), voice.played)
        assertEquals(0, voice.holding)
        assertEquals(0, voice.focus)
    }

    @Test
    fun theScreenHearsOfEachPartAsItBegins() = runTest {
        val voice = FakeVoice(this)
        val started = ArrayList<String>()
        val queue = SpeechQueue(this, voice) { started += "${testScheduler.currentTime} $it" }
        queue.say("Wikipedia says:")
        queue.say("Lima is the capital of Peru.")
        queue.finish("Wikipedia says: Lima is the capital of Peru.")
        assertEquals(listOf("100 Wikipedia says:", "400 Lima is the capital of Peru."), started)
    }

    @Test
    fun aPartTheVoiceCannotMakeIsStillGivenToItToSay() = runTest {
        val voice = FakeVoice(this, failMaking = "Lima is the capital of Peru.")
        val queue = SpeechQueue(this, voice)
        queue.say("Wikipedia says:")
        queue.say("Lima is the capital of Peru.")
        assertTrue(queue.finish("Wikipedia says: Lima is the capital of Peru."))
        assertEquals(listOf("Wikipedia says:", "Lima is the capital of Peru."), voice.played)
        assertTrue(voice.events.any { it.endsWith("play Lima is the capital of Peru. (unmade)") })
    }

    /**
     * A part made but not played (the audio track failed) is said again as a plain part, as the voice says what it
     * could not make, instead of being skipped in silence; the failure is told, by its type only.
     */
    @Test
    fun aPartThatFailsToPlayIsSaidPlainlyNotSkipped() = runTest {
        val voice = FakeVoice(this, failPlaying = "Lima is the capital of Peru.")
        val problems = ArrayList<String>()
        val queue = SpeechQueue(this, voice, log = { problems += it })
        queue.say("Wikipedia says:")
        queue.say("Lima is the capital of Peru.")
        assertTrue(queue.finish("Wikipedia says: Lima is the capital of Peru."))
        assertEquals(listOf("Wikipedia says:", "Lima is the capital of Peru."), voice.played)
        assertTrue(voice.events.any { it.endsWith("play Lima is the capital of Peru. (unmade)") })
        assertEquals(listOf("A part failed to play (java.lang.IllegalStateException); saying it plainly"), problems)
    }

    @Test
    fun cancellingTheRequestStopsTheQueue() = runTest {
        val voice = FakeVoice(this)
        val request = launch {
            val queue = SpeechQueue(this, voice)
            queue.say("Wikipedia says:")
            queue.say("Lima is the capital of Peru.")
            queue.finish("Wikipedia says: Lima is the capital of Peru.")
        }
        advanceTimeBy(150)
        request.cancel()
        advanceUntilIdle()
        assertTrue(voice.cancelledPlaying)
        assertEquals(emptyList<String>(), voice.played)
        assertEquals(0, voice.holding)
        assertEquals(0, voice.focus)
    }

    @Test
    fun partsSaidFromAnotherThreadKeepTheirOrder() = runTest {
        val voice = FakeVoice(this, makeMillis = 1, playMillis = 1)
        val queue = SpeechQueue(this, voice)
        // The talker's pieces arrive on its own thread; the first part starts the queue here.
        queue.say("Part 1.")
        val writer = async(kotlinx.coroutines.Dispatchers.Default) { (2..50).forEach { queue.say("Part $it.") } }
        writer.await()
        runCurrent()
        assertTrue(queue.finish((1..50).joinToString(" ") { "Part $it." }))
        assertEquals((1..50).map { "Part $it." }, voice.played)
    }
}
