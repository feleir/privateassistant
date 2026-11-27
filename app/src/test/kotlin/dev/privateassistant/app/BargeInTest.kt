package dev.privateassistant.app

import dev.privateassistant.app.data.AppSettings
import dev.privateassistant.app.data.SettingsStore
import dev.privateassistant.app.voice.pipeline.BargeIn
import dev.privateassistant.app.voice.pipeline.BargeInBar
import dev.privateassistant.app.voice.pipeline.BargeInKeywords
import dev.privateassistant.app.voice.pipeline.InterruptBy
import dev.privateassistant.app.voice.pipeline.Interruption
import dev.privateassistant.app.voice.pipeline.SAMPLE_RATE
import dev.privateassistant.app.voice.pipeline.SpeechSegmenter
import dev.privateassistant.app.voice.pipeline.WakeHit
import dev.privateassistant.app.voice.pipeline.WakeSeed
import dev.privateassistant.app.voice.pipeline.WakeSpotter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * "Let me interrupt it" (Settings → Voice → Speech): speaking, the wake phrase or a tap while the tablet talks stops it
 * and starts listening. Synthetic audio: the tablet's echo is speech-like noise at one level, the person's voice a louder
 * one. The voice detector is scripted ([FakeVad]); what Silero itself calls speech is measured in docs/SPEECH.md.
 */
class BargeInTest {
    @get:Rule val tmp = TemporaryFolder()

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

    /**
     * Silero as the app sets it up for barge-in, scripted: [voice] is whether the model takes what is fed now for speech.
     * Like Silero it reports speech only once [need] chunks in a row were (BargeInBar.speechMinSeconds), and keeps
     * reporting it until [hangover] chunks are not, or it is reset.
     */
    private class FakeVad(val need: Int = 4, val hangover: Int = 7) : SpeechSegmenter {
        var voice = false
        var fed = 0
        var resets = 0
        private var run = 0
        private var quiet = 0
        private var on = false
        override val speaking: Boolean get() = on

        override fun accept(samples: FloatArray) {
            fed++
            if (voice) {
                quiet = 0
                if (++run >= need) on = true
            } else {
                run = 0
                if (on && ++quiet >= hangover) {
                    on = false
                    quiet = 0
                }
            }
        }

        override fun flush() {}

        override fun drain(): List<IntRange> = emptyList()

        override fun reset() {
            run = 0
            quiet = 0
            on = false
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
        var by = InterruptBy.WAKE_PHRASE
        var hit: BargeIn.Interrupt? = null
        val seed: WakeSeed.Seed? get() = hit?.seed
    }

    private fun interruption(loop: Loop, spotter: WakeSpotter, vad: SpeechSegmenter? = null) = Interruption(
        enabled = { loop.enabled },
        by = { loop.by },
        bargeIn = BargeIn(bar, spotter, vad),
        stopSpeaking = { loop.events += "speech stopped" },
        listen = { hit -> loop.hit = hit; loop.events += "listening" },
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

    /**
     * "Only by the wake phrase" without the wake phrase switched on: nothing to listen for while it talks; a tap still
     * interrupts.
     */
    @Test
    fun withoutTheWakePhraseOnlyATapInterrupts() {
        val loop = Loop()
        val i = interruption(loop, FakeSpotter(after = 1))
        assertFalse(i.micNeeded(speaking = true, wakeOn = false))
        assertFalse(i.micNeeded(speaking = false, wakeOn = true))
        assertTrue(i.tap(speaking = true))
    }

    // ---- Interrupting by speaking: no wake phrase, no tap ----

    /** Feeds [chunks] of [sound] with the voice detector told whether the model would take it for speech. */
    private fun feed(b: BargeIn, vad: FakeVad, chunks: Int, voice: Boolean, sound: () -> FloatArray): BargeIn.Interrupt? {
        vad.voice = voice
        repeat(chunks) { b.accept(sound())?.let { return it } }
        return null
    }

    private fun silence() = FloatArray(chunk)

    /**
     * The tablet's echo canceller leaves nothing of its voice (measured: echo 0 on every answer). Someone starts talking:
     * it interrupts as soon as the detector has heard enough speech to be a person, with the speech as the request.
     */
    @Test
    fun speakingOverASilentEchoInterrupts() {
        val vad = FakeVad()
        val b = BargeIn(bar, FakeSpotter(after = 1000), vad)
        b.begin()
        assertNull(feed(b, vad, 20, voice = false) { silence() })
        var chunks = 0
        vad.voice = true
        var hit: BargeIn.Interrupt? = null
        while (hit == null && chunks < 20) {
            hit = b.accept(sound(0.05f))
            chunks++
        }
        assertNotNull("interrupted", hit)
        hit!!
        assertTrue(hit.bySpeech)
        // At the detector's minimum, not later: four chunks of speech here.
        assertEquals(vad.need, chunks)
        assertEquals(0f, hit.echo, 0f)
        assertEquals(0.05f, hit.phrase, 0.01f)
        assertEquals(chunks * 100, hit.ms)
        assertEquals(1, b.interrupts)
        assertEquals(1, b.speechHeard)
    }

    /** The request starts where the speech did (one 100 ms piece before it, for a soft first sound), not in the tablet's voice. */
    @Test
    fun theSeedStartsAtTheSpeech() {
        val vad = FakeVad()
        val b = BargeIn(bar, FakeSpotter(after = 1000), vad)
        b.begin()
        // A little of the tablet's voice comes back here, well under a person's.
        assertNull(feed(b, vad, 20, voice = false) { sound(0.003f) })
        val hit = feed(b, vad, 10, voice = true) { mix(sound(0.003f), sound(0.06f)) }!!
        val audio = hit.seed.audio
        assertEquals((vad.need + 1) * chunk, audio.size)
        // The piece before the speech was the tablet alone: silenced. The speech itself is kept as heard.
        assertTrue(audio.copyOfRange(0, chunk).all { it == 0f })
        for (k in 1..vad.need) assertTrue("speech piece $k kept", audio.copyOfRange(k * chunk, (k + 1) * chunk).any { it != 0f })
        // No wake phrase in it: nothing is to be cut from the front of what is recognised.
        assertEquals(0, hit.seed.wakeEnd)
        assertEquals(0.003f, hit.echo, 0.001f)
        // Listening right after: the echo's tail is silenced, the person's voice is not.
        assertTrue(b.clean(sound(0.003f), hit).all { it == 0f })
        val words = sound(0.06f)
        assertTrue(b.clean(words, hit).contentEquals(words))
    }

    /** Speech that began a little before the detector was sure (a pause between words) is still in the seed. */
    @Test
    fun theSeedReachesBackOverAShortPause() {
        val vad = FakeVad()
        val b = BargeIn(bar, FakeSpotter(after = 1000), vad)
        b.begin()
        assertNull(feed(b, vad, 20, voice = false) { silence() })
        // "Wait," (two pieces, too short for the detector to call it a person), a 200 ms pause, then the rest.
        assertNull(feed(b, vad, 2, voice = true) { sound(0.06f) })
        assertNull(feed(b, vad, 2, voice = false) { silence() })
        val hit = feed(b, vad, 10, voice = true) { sound(0.06f) }!!
        // Lead, "wait", the pause, and the four pieces that made it sure.
        assertEquals((1 + 2 + 2 + vad.need) * chunk, hit.seed.audio.size)
        assertEquals((2 + 2 + vad.need) * 100, hit.ms)
    }

    /** A clatter, a cough, a tap on the worktop: too short for the detector to call it a person, so nothing happens. */
    @Test
    fun aShortBurstDoesNotInterrupt() {
        val vad = FakeVad()
        val b = BargeIn(bar, FakeSpotter(after = 1000), vad)
        b.begin()
        assertNull(feed(b, vad, 20, voice = false) { silence() })
        repeat(5) {
            assertNull(feed(b, vad, vad.need - 1, voice = true) { sound(0.3f) })
            assertNull(feed(b, vad, 5, voice = false) { silence() })
        }
        assertEquals(0, b.speechHeard)
        assertEquals(0, b.interrupts)
    }

    /** Loud noise the detector does not take for speech (a tap running, the extractor fan, a pan on the hob) never interrupts. */
    @Test
    fun loudNoiseThatIsNotSpeechDoesNotInterrupt() {
        val vad = FakeVad()
        val b = BargeIn(bar, FakeSpotter(after = 1000), vad)
        b.begin()
        assertNull(feed(b, vad, 20, voice = false) { silence() })
        assertNull(feed(b, vad, 30, voice = false) { sound(0.3f) })
        assertEquals(0, b.speechHeard)
        assertEquals(0, b.interrupts)
    }

    /**
     * The detector fooled for long enough (a clatter of dishes it scored as speech), but the sound was one loud moment and
     * the rest quiet: not a person talking. The detector is reset, so what follows is judged afresh.
     */
    @Test
    fun oneLoudMomentTheDetectorTookForSpeechDoesNotInterrupt() {
        val vad = FakeVad()
        val b = BargeIn(bar, FakeSpotter(after = 1000), vad)
        b.begin()
        assertNull(feed(b, vad, 20, voice = false) { silence() })
        vad.voice = true
        assertNull(b.accept(sound(0.3f)))
        repeat(vad.need - 1) { assertNull(b.accept(sound(0.002f))) }
        assertEquals(1, b.speechHeard)
        assertEquals(1, b.speechTooShort)
        assertEquals(0, b.interrupts)
        assertEquals(2, vad.resets)
    }

    /**
     * On a tablet whose echo canceller leaves its voice in, the detector hears the tablet talking all the time. Speech at
     * the echo's level is the tablet itself and never interrupts; a person clearly louder than it does.
     */
    @Test
    fun speechAtTheEchoLevelDoesNotInterrupt() {
        val vad = FakeVad()
        val b = BargeIn(bar, FakeSpotter(after = 1000), vad)
        b.begin()
        assertNull(feed(b, vad, 60, voice = true) { sound(0.03f) })
        assertEquals(0, b.interrupts)
        assertTrue("judged more than once", b.speechHeard > 2)
        assertTrue(b.speechTooQuiet > 0)
        assertEquals(b.speechHeard, b.speechTooQuiet + b.speechTooSoon)
        assertTrue(b.summary(), b.summary().contains("speech heard ${b.speechHeard}, too quiet ${b.speechTooQuiet}"))
        // Someone talking over it, well above it: interrupted at the next judgement.
        val hit = feed(b, vad, 10, voice = true) { mix(sound(0.03f), sound(0.12f)) }
        assertNotNull(hit)
        assertTrue(hit!!.ratio >= bar.echoRatio)
    }

    /** With the echo at nothing, the tablet's faint leftovers or a voice far off in another room still need a floor. */
    @Test
    fun speechBelowTheFloorDoesNotInterrupt() {
        val vad = FakeVad()
        val b = BargeIn(bar, FakeSpotter(after = 1000), vad)
        b.begin()
        assertNull(feed(b, vad, 20, voice = false) { silence() })
        assertNull(feed(b, vad, 20, voice = true) { sound(bar.minSpeechLevel / 2) })
        assertEquals(0, b.interrupts)
        assertTrue(b.speechTooSoft > 0)
        assertEquals(0, b.speechTooQuiet)
    }

    /** Speech in the tablet's first moments, before its echo can be known, does not count (as for the wake phrase). */
    @Test
    fun noInterruptionBySpeechBeforeTheEchoIsKnown() {
        val vad = FakeVad()
        val b = BargeIn(bar, FakeSpotter(after = 1000), vad)
        b.begin()
        assertNull(feed(b, vad, vad.need, voice = true) { sound(0.1f) })
        assertEquals(1, b.speechTooSoon)
        assertEquals(0, b.interrupts)
    }

    /** With "Only by the wake phrase" the voice detector is not even fed; with the wake phrase off its detector is not. */
    @Test
    fun eachWayCanBeLeftOut() {
        val vad = FakeVad()
        val spotter = FakeSpotter(after = 1000)
        val b = BargeIn(bar, spotter, vad)
        b.begin()
        repeat(30) { assertNull(b.accept(sound(0.1f), wake = true, speech = false)) }
        assertEquals(0, vad.fed)
        assertEquals(30, spotter.fed)
        repeat(30) { b.accept(sound(0.1f), wake = false, speech = true) }
        assertEquals(30, spotter.fed)
        assertTrue(vad.fed > 0)
    }

    /** Every answer starts afresh for the voice detector too. */
    @Test
    fun eachAnswerResetsTheVoiceDetector() {
        val vad = FakeVad()
        val b = BargeIn(bar, FakeSpotter(after = 1000), vad)
        b.begin()
        feed(b, vad, 3, voice = true) { sound(0.1f) }
        b.begin()
        assertFalse(vad.speaking)
        assertEquals(2, vad.resets)
        assertEquals(0, b.speechHeard)
    }

    /** The voice loop: speaking over it stops it and listens, the speech handed on as the start of the request. */
    @Test
    fun speakingOverItStopsAndListens() {
        val loop = Loop().apply { by = InterruptBy.SPEAKING }
        val vad = FakeVad()
        val i = interruption(loop, FakeSpotter(after = 1000), vad)
        i.speakingStarted()
        vad.voice = false
        repeat(20) { assertFalse(i.hear(silence(), wakeOn = true)) }
        vad.voice = true
        repeat(vad.need - 1) { assertFalse(i.hear(sound(0.05f), wakeOn = true)) }
        assertTrue(i.hear(sound(0.05f), wakeOn = true))
        assertEquals(listOf("speech stopped", "listening"), loop.events)
        assertTrue(loop.hit!!.bySpeech)
        assertTrue(i.last!!.bySpeech)
    }

    /** "By speaking" needs the microphone while it talks even with the wake phrase off; "Only by the wake phrase" does not. */
    @Test
    fun theMicrophoneWhileItTalksFollowsTheChoice() {
        val loop = Loop().apply { by = InterruptBy.SPEAKING }
        val vad = FakeVad()
        val i = interruption(loop, FakeSpotter(after = 1), vad)
        assertTrue(i.micNeeded(speaking = true, wakeOn = false))
        assertTrue(i.listensForSpeech())
        assertFalse(i.micNeeded(speaking = false, wakeOn = false))
        loop.by = InterruptBy.WAKE_PHRASE
        assertFalse(i.micNeeded(speaking = true, wakeOn = false))
        assertFalse(i.listensForSpeech())
        assertTrue(i.micNeeded(speaking = true, wakeOn = true))
        // Only the wake phrase: speech over it is not listened for at all.
        i.speakingStarted()
        vad.voice = true
        repeat(30) { i.hear(sound(0.1f), wakeOn = false) }
        assertEquals(0, vad.fed)
        assertTrue(loop.events.isEmpty())
        // Switched off: neither.
        loop.by = InterruptBy.SPEAKING
        loop.enabled = false
        assertFalse(i.micNeeded(speaking = true, wakeOn = true))
        assertFalse(i.listensForSpeech())
    }

    /**
     * The saved setting: the switch stays, and the new choice defaults to "By speaking". A settings file from before the
     * choice (the switch alone) reads as on and by speaking, or off as it was; an unknown key reads as the default.
     */
    @Test
    fun theChoiceDefaultsToSpeakingAndOldFilesKeepTheirSwitch() {
        assertEquals(InterruptBy.SPEAKING, InterruptBy.DEFAULT)
        assertEquals(InterruptBy.DEFAULT.key, AppSettings().interruptBy)
        for (e in InterruptBy.entries) assertEquals(e, InterruptBy.fromKey(e.key))
        assertEquals(InterruptBy.DEFAULT, InterruptBy.fromKey("shout"))
        assertEquals(InterruptBy.DEFAULT, InterruptBy.fromKey(null))

        val on = File(tmp.root, "on.json").apply { writeText("""{ "voiceEnabled": true, "interruptEnabled": true }""") }
        SettingsStore(on).value.let {
            assertTrue(it.interruptEnabled)
            assertEquals(InterruptBy.SPEAKING, InterruptBy.fromKey(it.interruptBy))
        }
        val off = File(tmp.root, "off.json").apply { writeText("""{ "voiceEnabled": true, "interruptEnabled": false }""") }
        assertFalse(SettingsStore(off).value.interruptEnabled)

        val saved = File(tmp.root, "saved.json")
        SettingsStore(saved).update { it.copy(interruptBy = InterruptBy.WAKE_PHRASE.key) }
        assertEquals(InterruptBy.WAKE_PHRASE.key, SettingsStore(saved).value.interruptBy)
    }
}
