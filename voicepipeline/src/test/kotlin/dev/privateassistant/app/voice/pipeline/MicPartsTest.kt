package dev.privateassistant.app.voice.pipeline

import dev.privateassistant.app.voice.pipeline.MicParts.Part
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The order the voice loop lets go of what its microphone thread opened ([MicParts]), as its finally block did before
 * MicResources: Android's callback, the recorder (stopped, then released), the wake spotter, the stricter spotter and the
 * second voice detector (each unhooked from the barge-in listeners first), the voice detector, the recogniser.
 */
class MicPartsTest {
    private val released = mutableListOf<String>()

    /** Opens every part in the order the loop does: the detectors and recogniser, the recorder, then the barge-in ones. */
    private fun openAsTheLoopDoes(parts: MicParts) {
        parts.hold(Part.WAKE, "wake") { released += it }
        parts.hold(Part.VAD, "vad") { released += it }
        parts.hold(Part.RECOGNISER, "recogniser") { released += it }
        parts.hold(Part.RECORDING, "record") { released += "$it stop" }
        parts.hold(Part.RECORDER, "record") { released += "$it release" }
        parts.hold(Part.SILENCE_WATCH, "callback") { released += it }
        parts.hold(Part.STRICT_WAKE, "strict") { released += it }
        parts.hold(Part.SPEECH_OVER, "speech over") { released += it }
    }

    @Test
    fun theOrderIsTheLoopsOwn() {
        assertEquals(
            listOf(Part.SILENCE_WATCH, Part.RECORDING, Part.RECORDER, Part.WAKE, Part.STRICT_WAKE, Part.SPEECH_OVER, Part.VAD, Part.RECOGNISER),
            Part.entries,
        )
        val parts = MicParts()
        openAsTheLoopDoes(parts)
        parts.close()
        assertEquals(listOf("callback", "record stop", "record release", "wake", "strict", "speech over", "vad", "recogniser"), released)
    }

    @Test
    fun aReleaseThatFailsDoesNotKeepTheRestHeld() {
        val parts = MicParts()
        openAsTheLoopDoes(parts)
        // Stopping a recorder that never started throws on Android.
        parts.hold(Part.RECORDING, "record") { throw IllegalStateException("not recording") }
        parts.close()
        assertEquals(listOf("callback", "record release", "wake", "strict", "speech over", "vad", "recogniser"), released)
    }

    @Test
    fun onlyWhatWasOpenedIsReleasedAndOnlyOnce() {
        // The loop stopped while setting up: the wake spotter and the voice detector only.
        val parts = MicParts()
        parts.hold(Part.WAKE, "wake") { released += it }
        parts.hold(Part.VAD, "vad") { released += it }
        parts.close()
        parts.close()
        assertEquals(listOf("wake", "vad"), released)
    }

    @Test
    fun theRecogniserLetGoOfEarlyIsNotReleasedAgain() {
        val parts = MicParts()
        parts.hold(Part.RECOGNISER, "first") { released += it }
        assertTrue(parts.holds(Part.RECOGNISER))
        // Unused for five minutes while Android's recogniser answers.
        parts.release(Part.RECOGNISER)
        assertFalse(parts.holds(Part.RECOGNISER))
        // Loaded again when Android next fails.
        parts.hold(Part.RECOGNISER, "second") { released += it }
        parts.close()
        assertEquals(listOf("first", "second"), released)
    }

    private class Spotter(val name: String, val log: MutableList<String>) : WakeSpotter {
        override fun accept(samples: FloatArray): WakeHit? {
            log += "$name heard"
            return null
        }

        override fun reset() {
            log += "$name reset"
        }
    }

    @Test
    fun theStricterSpotterIsUnhookedBeforeItIsReleased() {
        val hook = WakeSpotterHook()
        // Nothing attached: nothing heard, nothing reset.
        assertNull(hook.accept(FloatArray(1)))
        hook.reset()
        val strict = Spotter("strict", released)
        hook.attach(strict)
        hook.accept(FloatArray(1))
        val parts = MicParts()
        parts.hold(Part.STRICT_WAKE, strict) { mine ->
            hook.detach(mine)
            released += if (hook.detector == null) "strict released, unhooked" else "strict released while hooked"
        }
        parts.close()
        assertEquals(listOf("strict heard", "strict released, unhooked"), released)
    }

    @Test
    fun anOldLoopDoesNotUnhookANewerLoopsDetector() {
        val hook = WakeSpotterHook()
        val old = Spotter("old", released)
        val newer = Spotter("newer", released)
        hook.attach(old)
        hook.attach(newer)
        hook.detach(old)
        assertSame(newer, hook.detector)
        val speech = SpeechSegmenterHook()
        assertFalse(speech.speaking)
        assertEquals(emptyList<IntRange>(), speech.drain())
    }
}
