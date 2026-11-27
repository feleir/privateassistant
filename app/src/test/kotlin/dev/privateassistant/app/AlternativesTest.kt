package dev.privateassistant.app

import dev.privateassistant.app.voice.Alternatives
import dev.privateassistant.app.voice.AndroidSpeechResult
import dev.privateassistant.app.voice.OnDeviceSpeech
import dev.privateassistant.app.voice.SpeechEngine
import dev.privateassistant.app.voice.SpeechRouter
import dev.privateassistant.app.voice.pipeline.WakeSeed
import dev.privateassistant.assistant.Hypothesis
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/** The recogniser's alternatives as the assistant gets them to choose from (docs/SPEECH.md, "Alternatives"). */
class AlternativesTest {
    @Test
    fun androidResultsBecomeHypothesesWithTheirScores() {
        val h = Alternatives.from(arrayListOf("Blake", "play", "plate"), floatArrayOf(0.6f, 0.4f, 0.1f))
        assertEquals(listOf(Hypothesis("Blake", 0.6f), Hypothesis("play", 0.4f), Hypothesis("plate", 0.1f)), h)
    }

    @Test
    fun aMissingScoreIsNoScore() {
        // SpeechRecognizer.CONFIDENCE_SCORES uses -1 for "not available"; the array may be missing or shorter.
        assertEquals(listOf(Hypothesis("Blake", null), Hypothesis("play", 0.4f)), Alternatives.from(arrayListOf("Blake", "play"), floatArrayOf(-1f, 0.4f)))
        assertEquals(listOf(Hypothesis("Blake", 0.7f), Hypothesis("play", null)), Alternatives.from(arrayListOf("Blake", "play"), floatArrayOf(0.7f)))
        assertEquals(listOf(Hypothesis("Blake"), Hypothesis("play")), Alternatives.from(arrayListOf("Blake", "play"), null))
        assertEquals(listOf(Hypothesis("x", null)), Alternatives.from(arrayListOf("x"), floatArrayOf(Float.NaN)))
        assertEquals(listOf(Hypothesis("x", null)), Alternatives.from(arrayListOf("x"), floatArrayOf(1.5f)))
    }

    @Test
    fun blankAndRepeatedAlternativesAreDropped() {
        // Recognisers often repeat the top with other capitals or punctuation; the first spelling and score are kept.
        val h = Alternatives.from(arrayListOf(" Play. ", "play", "", "Play!", "pray"), floatArrayOf(0.5f, 0.4f, 0.3f, 0.2f, 0.1f))
        assertEquals(listOf(Hypothesis("Play.", 0.5f), Hypothesis("pray", 0.1f)), h)
        assertEquals(emptyList<Hypothesis>(), Alternatives.from(null, null))
        assertEquals(emptyList<Hypothesis>(), Alternatives.from(arrayListOf("  "), null))
    }

    @Test
    fun atMostFiveAreKept() {
        assertEquals(5, Alternatives.from(ArrayList((1..9).map { "word $it" }), null).size)
    }

    @Test
    fun theWakePhraseIsRemovedFromEveryAlternative() {
        val heard = listOf(Hypothesis("Hey computer, Blake.", 0.5f), Hypothesis("Hey computer play", 0.4f), Hypothesis("hey computer", 0.3f), Hypothesis("A computer play", 0.2f))
        val requests = Alternatives.requests(heard) { WakeSeed.strip(it, "hey computer") }
        // "play" said twice over is one alternative; the wake phrase alone is none.
        assertEquals(listOf(Hypothesis("Blake.", 0.5f), Hypothesis("Play", 0.4f)), requests)
    }

    @Test
    fun theTopStaysFirstEvenIfAnAlternativeReadsTheSameOnceTheWakePhraseIsGone() {
        val requests = Alternatives.requests(listOf(Hypothesis("play"), Hypothesis("hey computer play"))) { WakeSeed.strip(it, "hey computer") }
        assertEquals(listOf(Hypothesis("play")), requests)
    }

    @Test
    fun theRouterHandsOnAndroidsAlternativesAndMoonshineGivesOne() = runBlocking {
        val alternatives = listOf(Hypothesis("Blake", 0.5f), Hypothesis("play", 0.45f))
        val android = SpeechRouter({ SpeechEngine.ANDROID }, { OnDeviceSpeech.READY }, { AndroidSpeechResult.Text(alternatives) }, { "moonshine" })
        val t = android.transcribe(FloatArray(10))
        assertEquals("Blake", t.text)
        assertEquals(alternatives, t.alternatives)
        val moonshine = SpeechRouter({ SpeechEngine.MOONSHINE }, { OnDeviceSpeech.READY }, { AndroidSpeechResult.Text("x") }, { "play" })
        assertEquals(listOf(Hypothesis("play")), moonshine.transcribe(FloatArray(10)).alternatives)
    }

    @Test
    fun aFailedAndroidRequestSaysWhyInTheTranscript() = runBlocking {
        // For the "what it heard" list: that Android gave up (error 7, no match) and Moonshine answered.
        val router = SpeechRouter({ SpeechEngine.ANDROID }, { OnDeviceSpeech.READY }, { AndroidSpeechResult.Failed(7) }, { "play" })
        val t = router.transcribe(FloatArray(10))
        assertEquals(SpeechEngine.MOONSHINE, t.engine)
        assertEquals(7, t.androidError)
    }
}
