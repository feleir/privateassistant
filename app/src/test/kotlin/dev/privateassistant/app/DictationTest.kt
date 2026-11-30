package dev.privateassistant.app

import dev.privateassistant.app.voice.Dictated
import dev.privateassistant.app.voice.Dictation
import dev.privateassistant.app.voice.DictationPhase
import dev.privateassistant.app.voice.DictationSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The search field's microphone ([Dictation], docs/TV.md "What to watch") with a fake recogniser in the voice loop's
 * place: one take, its text tidied and handed back, the wake phrase off only meanwhile, the TV turned down only while
 * it listens, and nothing else. There is no assistant here to reach: the only way out is the text returned.
 */
class DictationTest {
    /** The voice loop's steps as the test plays them; [steps] keeps their order. */
    private class FakeVoice(
        private val text: String?,
        private val canBegin: Boolean = true,
        private val audio: FloatArray? = FloatArray(1600),
        private val waitForFinish: Boolean = false,
    ) : DictationSource {
        val steps = ArrayList<String>()
        private val take = CompletableDeferred<FloatArray?>()

        override fun begin(): Boolean {
            steps += "begin"
            return canBegin
        }

        override suspend fun record(): FloatArray? {
            steps += "record"
            return if (waitForFinish) take.await() else audio
        }

        override fun finish() {
            steps += "finish"
            take.complete(FloatArray(800))
        }

        override fun cancel() {
            steps += "cancel"
            take.complete(null)
        }

        override suspend fun recognise(audio: FloatArray): String? {
            steps += "recognise"
            return text
        }

        override fun end() {
            steps += "end"
        }

        override val problem: String? = "The microphone isn't allowed."
    }

    private val ducks = ArrayList<Boolean>()

    private fun dictation(voice: FakeVoice, on: Boolean = true) = Dictation(voice, voiceOn = { on }, duck = { ducks += it })

    @Test
    fun theWordsSaidAreHandedBackTidied() = runTest {
        val voice = FakeVoice(" The   Bear. ")
        assertEquals(Dictated.Text("The Bear"), dictation(voice).once())
        assertEquals(listOf("begin", "record", "recognise", "end"), voice.steps)
        // The TV turned down while it listened, then back.
        assertEquals(listOf(true, false), ducks)
    }

    @Test
    fun aSecondTapEndsTheTakeWithWhatWasSaid() = runTest {
        val voice = FakeVoice("Glass House", waitForFinish = true)
        val d = dictation(voice)
        val said = async { d.once() }
        runCurrent()
        assertEquals(DictationPhase.LISTENING, d.phase.value)
        // Another tap while it listens does not start a second one.
        assertEquals(Dictated.Nothing, d.once())
        d.finish()
        assertEquals(Dictated.Text("Glass House"), said.await())
        assertEquals(DictationPhase.IDLE, d.phase.value)
        assertEquals(listOf("begin", "record", "finish", "recognise", "end"), voice.steps)
    }

    @Test
    fun leavingWhileItListensEndsTheTakeWithNothing() = runTest {
        val voice = FakeVoice("never used", waitForFinish = true)
        val d = dictation(voice)
        val said = async { d.once() }
        runCurrent()
        d.cancel()
        assertEquals(Dictated.Nothing, said.await())
        assertEquals(listOf("begin", "record", "cancel", "end"), voice.steps)
        assertEquals(listOf(true, false), ducks)
    }

    @Test
    fun nothingSaidOrNothingMadeOut() = runTest {
        assertEquals(Dictated.Nothing, dictation(FakeVoice("Bear", audio = null)).once())
        assertEquals(Dictated.Nothing, dictation(FakeVoice("  . ")).once())
        assertEquals(Dictated.Nothing, dictation(FakeVoice(null)).once())
    }

    @Test
    fun voiceThatCannotRunSaysWhy() = runTest {
        val voice = FakeVoice("Bear", canBegin = false)
        assertEquals(Dictated.Unavailable("The microphone isn't allowed."), dictation(voice).once())
        assertEquals(listOf("begin", "end"), voice.steps)
        assertTrue("the TV is not touched", ducks.isEmpty())
    }

    @Test
    fun voiceOffDoesNothing() = runTest {
        val voice = FakeVoice("Bear")
        val d = dictation(voice, on = false)
        assertEquals(false, d.available)
        assertTrue(d.once() is Dictated.Unavailable)
        assertTrue(voice.steps.isEmpty())
        assertTrue(ducks.isEmpty())
    }

    @Test
    fun cleaning() {
        assertEquals("The Bear", Dictation.clean("The Bear."))
        assertEquals("Amélie", Dictation.clean("  Amélie!  "))
        assertEquals("What's up, Doc", Dictation.clean("What's up, Doc?"))
        assertNull(Dictation.clean("…"))
        assertNull(Dictation.clean(null))
    }
}
