package dev.privateassistant.app.voice

import android.speech.SpeechRecognizer

/** Recognised text and which engine produced it. */
data class Transcript(val text: String, val engine: SpeechEngine)

/**
 * Sends one utterance to the chosen engine. Android's recogniser is used only when chosen and ready;
 * when it fails on an utterance (no match, busy, language pack gone, no answer in time) Moonshine
 * recognises the same audio, so a request is never lost to the choice of engine.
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
) {
    suspend fun transcribe(audio: FloatArray): Transcript {
        if (SpeechEngine.pick(chosen(), status()) == SpeechEngine.ANDROID) {
            when (val r = android(audio)) {
                is AndroidSpeechResult.Text -> return Transcript(r.text, SpeechEngine.ANDROID)
                is AndroidSpeechResult.Failed -> onAndroidFailed(r.error)
            }
        }
        return Transcript(moonshine(audio), SpeechEngine.MOONSHINE)
    }

    companion object {
        /** Failures that say the language pack is not (or no longer) usable, rather than that this utterance was hard. */
        fun languageProblem(error: Int): Boolean =
            error == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE || error == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED
    }
}
