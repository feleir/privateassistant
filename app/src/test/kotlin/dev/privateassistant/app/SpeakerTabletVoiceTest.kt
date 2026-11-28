package dev.privateassistant.app

import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import androidx.test.core.app.ApplicationProvider
import dev.privateassistant.app.voice.Speaker
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowTextToSpeech
import java.util.Locale

/** The tablet's own voice, set on Android's speech engine before every answer. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SpeakerTabletVoiceTest {
    @After
    fun reset() = ShadowTextToSpeech.reset()

    private val gba = Voice("en-gb-x-gba-local", Locale.UK, Voice.QUALITY_HIGH, Voice.LATENCY_NORMAL, false, emptySet())
    private val sfg = Voice("en-us-x-sfg-local", Locale.US, Voice.QUALITY_VERY_HIGH, Voice.LATENCY_NORMAL, false, emptySet())
    private val online = Voice("en-us-x-iol-network", Locale.US, Voice.QUALITY_VERY_HIGH, Voice.LATENCY_NORMAL, true, emptySet())
    private val notInstalled = Voice("en-au-x-aua-local", Locale.forLanguageTag("en-AU"), Voice.QUALITY_HIGH, Voice.LATENCY_NORMAL, false, setOf(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED))

    private fun engine(vararg voices: Voice): TextToSpeech {
        voices.forEach { ShadowTextToSpeech.addVoice(it) }
        return TextToSpeech(ApplicationProvider.getApplicationContext()) {}
    }

    /** The voice switches on the next answer: each answer sets the voice chosen at that moment. */
    @Test
    fun theChosenVoiceIsSetForEachAnswer() {
        val tts = engine(gba, sfg)
        assertTrue(Speaker.applyTabletVoice(ApplicationProvider.getApplicationContext(), tts, "en-gb-x-gba-local"))
        assertEquals(gba, shadowOf(tts).currentVoice)
        assertTrue(Speaker.applyTabletVoice(ApplicationProvider.getApplicationContext(), tts, "en-us-x-sfg-local"))
        assertEquals(sfg, shadowOf(tts).currentVoice)
    }

    /** What the assistant says never leaves the tablet: a voice that needs the internet is not used, even when chosen. */
    @Test
    fun aVoiceThatNeedsTheInternetIsNeverSet() {
        val tts = engine(online, gba)
        assertTrue(Speaker.applyTabletVoice(ApplicationProvider.getApplicationContext(), tts, "en-us-x-iol-network"))
        assertEquals(gba, shadowOf(tts).currentVoice)
        assertTrue(Speaker.applyTabletVoice(ApplicationProvider.getApplicationContext(), tts, null))
        assertEquals(gba, shadowOf(tts).currentVoice)
    }

    @Test
    fun withOnlyVoicesThatNeedTheInternetTheTabletVoiceStaysSilent() {
        val tts = engine(online, notInstalled)
        assertFalse(Speaker.applyTabletVoice(ApplicationProvider.getApplicationContext(), tts, null))
        assertNull(shadowOf(tts).currentVoice)
    }

    /** An engine that lists no voices at all is asked for American English, as before the voice list. */
    @Test
    fun anEngineWithoutAVoiceListGetsTheLanguage() {
        val tts = engine()
        assertTrue(Speaker.applyTabletVoice(ApplicationProvider.getApplicationContext(), tts, "en-gb-x-gba-local"))
        assertEquals(Locale.US, shadowOf(tts).currentLanguage)
    }

    @Test
    fun theEnginesVoicesAreListedWithWhatTheyNeed() {
        val tts = engine(gba, online, notInstalled)
        val list = Speaker.tabletVoicesOf(ApplicationProvider.getApplicationContext(), tts)
        assertEquals(listOf("en-gb-x-gba-local"), list.offered.map { it.name })
        assertEquals(1, list.online)
        assertEquals(1, list.notInstalled)
    }
}
