package dev.privateassistant.app.voice

import android.speech.SpeechRecognizer
import dev.privateassistant.assistant.Hypothesis

/**
 * Recognised text and which engine produced it. [alternatives] are the recogniser's hypotheses, best first, the first
 * being [text]; [androidError] is Android's error code when Android was tried and failed, so Moonshine answered.
 */
data class Transcript(
    val text: String,
    val engine: SpeechEngine,
    val alternatives: List<Hypothesis> = listOf(Hypothesis(text)),
    val androidError: Int? = null,
    /** Which offline recogniser answered ("Whisper base.en"), when it was ours; null for Android's or when not known. */
    val model: String? = null,
)

/**
 * Sends one utterance to the chosen engine. Android's recogniser is used only when chosen and ready;
 * when it fails on an utterance (no match, busy, language pack gone, no answer in time) our offline
 * recogniser (Moonshine, or the one chosen in Settings) recognises the same audio, so a request is never
 * lost to the choice of engine.
 *
 * Plain Kotlin around three functions, so the routing is unit-tested without a recogniser.
 */
class SpeechRouter(
    private val chosen: () -> SpeechEngine,
    private val status: () -> OnDeviceSpeech,
    private val android: suspend (FloatArray) -> AndroidSpeechResult,
    private val moonshine: (FloatArray) -> String,
    /** Told about each Android failure, e.g. to check the language pack again; called on the caller's thread. */
    private val onAndroidFailed: (error: Int) -> Unit = {},
    /** The name of the offline recogniser [moonshine] runs ("Moonshine Tiny", "Whisper base.en"), for the heard list. */
    private val offlineName: () -> String? = { null },
) {
    suspend fun transcribe(audio: FloatArray): Transcript {
        var failed: Int? = null
        if (SpeechEngine.pick(chosen(), status()) == SpeechEngine.ANDROID) {
            when (val r = android(audio)) {
                is AndroidSpeechResult.Text -> return Transcript(r.text, SpeechEngine.ANDROID, r.hypotheses)
                is AndroidSpeechResult.Failed -> {
                    failed = r.error
                    onAndroidFailed(r.error)
                }
            }
        }
        val text = moonshine(audio)
        return Transcript(text, SpeechEngine.MOONSHINE, androidError = failed, model = offlineName())
    }

    companion object {
        /** Failures that say the language pack is not (or no longer) usable, rather than that this utterance was hard. */
        fun languageProblem(error: Int): Boolean =
            error == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE || error == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED
    }
}
