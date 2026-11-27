package dev.privateassistant.app

import dev.privateassistant.app.voice.pipeline.BargeIn
import dev.privateassistant.app.voice.pipeline.BargeInBar
import dev.privateassistant.app.voice.pipeline.BargeInKeywords
import dev.privateassistant.app.voice.pipeline.Interruption
import dev.privateassistant.app.voice.pipeline.SAMPLE_RATE
import dev.privateassistant.app.voice.pipeline.WakeHit
import dev.privateassistant.app.voice.pipeline.WakeSeed
import dev.privateassistant.app.voice.pipeline.WakeSpotter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * "Let me interrupt it" (Settings → Voice → Speech): the wake phrase or a tap while the tablet talks stops it and starts
 * listening. Synthetic audio: the tablet's echo is speech-like noise at one level, the person's voice a louder one.
 */
class BargeInTest {
    private val chunk = SAMPLE_RATE / 10
    private val rnd = Random(4)

    /** 100 ms of speech-like sound at [rms]: noise under a 4 Hz syllable envelope. */
    private fun sound(rms: Float, chunks: Int = 1): FloatArray {
        val n = chunk * chunks
        val raw = FloatArray(n) { i -> (rnd.nextFloat() * 2 - 1) * (0.6f + 0.4f * sin(2 * PI * 4 * i / SAMPLE_RATE).toFloat()) }
        val r = sqrt(raw.fold(0.0) { a, v -> a + v * v } / n).toFloat()
        return FloatArray(n) { raw[it] * rms / r }
    }

    private fun mix(a: FloatArray, b: FloatArray) = FloatArray(a.size) { a[it] + b[it] }

    /** Fires once, [after] chunks fed, reporting a phrase of [phraseChunks] that ended [lagChunks] before. */
    private class FakeSpotter(var after: Int, val phraseChunks: Int = 8, val lagChunks: Int = 3) : WakeSpotter {
        var fed = 0
        var resets = 0
        override fun accept(samples: FloatArray): WakeHit? {
            fed++
            if (fed != after) return null
            val c = SAMPLE_RATE / 10
            return WakeHit(startAgo = (phraseChunks + lagChunks) * c, endAgo = (lagChunks + 3) * c)
        }

        override fun reset() {
            fed = 0
            resets++
        }
    }

    private val bar = BargeInBar.DEFAULT

    /** Feeds [echoChunks] of the tablet's echo, then [phrase] chunks of the person over it, then echo while it is detected. */
    private fun run(b: BargeIn, echo: Float, voice: Float, echoChunks: Int = 20, phrase: Int = 8, lag: Int = 3): BargeIn.Interrupt? {
        b.begin()
        repeat(echoChunks) { b.accept(sound(echo))?.let { return it } }
        repeat(phrase) { b.accept(mix(sound(echo), sound(voice)))?.let { return it } }
        repeat(lag) { b.accept(sound(echo))?.let { return it } }
        return null
    }

    // ---- The stricter bar ----

    /** While the tablet talks every wake line needs a higher score: its usual bar raised, never lowered. */
    @Test
    fun theBarIsStricterWhileTheTabletTalks() {
        val file = "▁HE Y ▁COMP U TER #0.2500 @wake\n▁TAKE ▁COMP U TER #0.4248 @wake\n"
        val strict = BargeInKeywords.stricter(file, bar)
        val bars = Regex("#([0-9.]+)").findAll(strict).map { it.groupValues[1].toFloat() }.toList()
        assertEquals(2, bars.size)
        assertTrue("standard spelling stricter: $strict", bars[0] > 0.25f)
        assertTrue("own spelling stricter: $strict", bars[1] > 0.4248f)
        assertTrue(bars.all { it <= bar.maxThreshold })
        assertTrue(strict.lines().filter { it.isNotBlank() }.all { it.endsWith("@wake") })
        // The pieces are untouched.
        assertTrue(strict.startsWith("▁HE Y ▁COMP U TER #"))
        assertEquals(bar.threshold(0.25f), bars[0], 1e-4f)
        // A very low bar (a short phrase, or "Sensitive") still gets at least the floor.
        assertTrue(bar.threshold(0.02f) >= bar.minThreshold)
    }

    // ---- Speaking → wake heard → interrupt ----

    /** Said clearly louder than the tablet's echo: it interrupts, and the seed starts at the phrase. */
    @Test
    fun aWakePhraseLouderThanTheEchoInterrupts() {
        val spotter = FakeSpotter(after = 20 + 8 + 3)
        val b = BargeIn(bar, spotter)
        val hit = run(b, echo = 0.01f, voice = 0.08f)
        assertNotNull("interrupted", hit)
        hit!!
        assertTrue("ratio ${hit.ratio}", hit.ratio >= bar.echoRatio)
        assertEquals(0.01f, hit.echo, 0.004f)
        // The seed begins with the phrase, not the tablet's voice before it: 8 + 3 chunks.
        assertEquals(11 * chunk, hit.seed.audio.size)
        assertEquals(1, b.interrupts)
    }

    /** The tablet's own voice at its own level is never a wake: the phrase must stand out from the echo. */
    @Test
    fun aWakeAtTheEchoLevelIsTheTabletItself() {
        val spotter = FakeSpotter(after = 20 + 8 + 3)
        val b = BargeIn(bar, spotter)
        val hit = run(b, echo = 0.05f, voice = 0.0f)
        assertNull(hit)
        assertEquals(1, b.heard)
        assertEquals(1, b.tooQuiet)
        assertEquals(0, b.interrupts)
        // Numbers only, for the tablet test: no words.
        val summary = b.summary()
        assertTrue(summary, summary.contains("heard 1") && summary.contains("too quiet 1"))
    }

    /** In its first moments of speech no echo level is known yet, so nothing interrupts it then (a tap still does). */
    @Test
    fun noInterruptionBeforeTheEchoIsKnown() {
        val spotter = FakeSpotter(after = 2, phraseChunks = 1, lagChunks = 0)
        val b = BargeIn(bar, spotter)
        b.begin()
        assertNull(b.accept(sound(0.2f)))
        assertNull(b.accept(sound(0.2f)))
        assertEquals(1, b.heard)
        assertEquals(0, b.interrupts)
    }

    /** Every new answer starts afresh: the detector and the echo level are forgotten. */
    @Test
    fun eachAnswerStartsAfresh() {
        val spotter = FakeSpotter(after = 1000)
        val b = BargeIn(bar, spotter)
        b.begin()
        repeat(10) { b.accept(sound(0.3f)) }
        b.begin()
        assertEquals(2, spotter.resets)
        assertEquals(0f, b.echoLevel, 0f)
    }

    /**
     * The tablet's voice is never given to the recogniser: after the phrase, audio no louder than the echo bar is
     * silenced (in the seed and for the first moments of listening), while the person's own words are kept.
     */
    @Test
    fun theTabletsVoiceIsNotFedToTheRecogniser() {
        val spotter = FakeSpotter(after = 20 + 8 + 3, phraseChunks = 8, lagChunks = 3)
        val b = BargeIn(bar, spotter)
        val hit = run(b, echo = 0.02f, voice = 0.1f)!!
        val audio = hit.seed.audio
        // The 3 chunks after the phrase were the tablet alone: silent now.
        val tail = audio.copyOfRange(audio.size - 3 * chunk, audio.size)
        assertTrue(tail.all { it == 0f })
        // The phrase itself is kept as heard (the wake phrase is removed from the text later).
        assertTrue(audio.copyOfRange(0, 8 * chunk).any { it != 0f })
        assertTrue(hit.seed.wakeEnd in 0..audio.size)

        // Listening right after: the echo's tail is silenced, the person's voice is not.
        assertTrue(b.clean(sound(0.02f), hit).all { it == 0f })
        val words = sound(0.1f)
        assertTrue(b.clean(words, hit).contentEquals(words))
    }

    /** "Hey computer, what's…" in one breath: words said straight after the phrase, over the echo, are kept. */
    @Test
    fun wordsSaidInTheSameBreathAreKept() {
        val spotter = FakeSpotter(after = 20 + 8 + 3, phraseChunks = 8, lagChunks = 3)
        val b = BargeIn(bar, spotter)
        b.begin()
        repeat(20) { b.accept(sound(0.02f)) }
        repeat(8) { b.accept(mix(sound(0.02f), sound(0.1f))) }
        var hit: BargeIn.Interrupt? = null
        repeat(3) { hit = hit ?: b.accept(mix(sound(0.02f), sound(0.1f))) }
        val audio = hit!!.seed.audio
        assertTrue(audio.copyOfRange(audio.size - 3 * chunk, audio.size).any { it != 0f })
    }

    // ---- The voice loop's side: speaking, a wake, a tap, the switch ----

    private class Loop {
        val events = mutableListOf<String>()
        var enabled = true
        var seed: WakeSeed.Seed? = null
    }

    private fun interruption(loop: Loop, spotter: WakeSpotter) = Interruption(
        enabled = { loop.enabled },
        bargeIn = BargeIn(bar, spotter),
        stopSpeaking = { loop.events += "speech stopped" },
        listen = { seed -> loop.seed = seed; loop.events += "listening" },
    )

    /** Speaking → wake phrase heard → speech cancelled → listening, with the phrase as the start of the request. */
    @Test
    fun speakingThenAWakeStopsAndListens() {
        val loop = Loop()
        val i = interruption(loop, FakeSpotter(after = 20 + 8 + 3))
        assertTrue("the microphone stays on while it talks", i.micNeeded(speaking = true, wakeOn = true))
        i.speakingStarted()
        repeat(20) { assertFalse(i.hear(sound(0.01f))) }
        repeat(8) { assertFalse(i.hear(mix(sound(0.01f), sound(0.08f)))) }
        repeat(2) { assertFalse(i.hear(sound(0.01f))) }
        assertTrue(i.hear(sound(0.01f)))
        assertEquals(listOf("speech stopped", "listening"), loop.events)
        assertNotNull(loop.seed)
    }

    /** A tap on the answer while it talks does the same, without a seed. */
    @Test
    fun aTapWhileSpeakingStopsAndListens() {
        val loop = Loop()
        val i = interruption(loop, FakeSpotter(after = 1000))
        assertTrue(i.tap(speaking = true))
        assertEquals(listOf("speech stopped", "listening"), loop.events)
        assertNull(loop.seed)
        // Not while it is not talking: the tap is left to what it did before (turn the page, put the answer away).
        loop.events.clear()
        assertFalse(i.tap(speaking = false))
        assertTrue(loop.events.isEmpty())
    }

    /** With "Let me interrupt it" off: the microphone stays shut while it talks, nothing heard counts, and a tap only stops. */
    @Test
    fun noBargeInWhileTheSwitchIsOff() {
        val loop = Loop().apply { enabled = false }
        val i = interruption(loop, FakeSpotter(after = 1))
        assertFalse(i.micNeeded(speaking = true, wakeOn = true))
        i.speakingStarted()
        assertFalse(i.hear(sound(0.3f)))
        assertFalse(i.tap(speaking = true))
        assertTrue(loop.events.isEmpty())
    }

    /** Without the wake phrase switched on there is nothing to listen for while it talks; a tap still interrupts. */
    @Test
    fun withoutTheWakePhraseOnlyATapInterrupts() {
        val loop = Loop()
        val i = interruption(loop, FakeSpotter(after = 1))
        assertFalse(i.micNeeded(speaking = true, wakeOn = false))
        assertFalse(i.micNeeded(speaking = false, wakeOn = true))
        assertTrue(i.tap(speaking = true))
    }
}
