package dev.privateassistant.app.voice

import dev.privateassistant.assistant.Hypotheses
import dev.privateassistant.assistant.Hypothesis

/**
 * The recogniser's alternatives ("n-best"), as the assistant gets them to choose from ([dev.privateassistant.assistant.Assistant.choose]).
 * Android's recogniser is asked for [Hypotheses.MAX] ([android.speech.RecognizerIntent.EXTRA_MAX_RESULTS]) and may
 * give fewer; Moonshine (sherpa-onnx) decodes greedily and gives one. See docs/SPEECH.md, "Alternatives".
 */
object Alternatives {
    /**
     * From [android.speech.SpeechRecognizer.RESULTS_RECOGNITION] and [android.speech.SpeechRecognizer.CONFIDENCE_SCORES]:
     * best first, blank and repeated ones (other capitals or punctuation) dropped. A score of -1 ("not available"),
     * one outside 0-1, or one missing from a short array is no score.
     */
    fun from(texts: List<String>?, scores: FloatArray?): List<Hypothesis> {
        val out = ArrayList<Hypothesis>()
        val seen = HashSet<String>()
        texts.orEmpty().forEachIndexed { i, raw ->
            val text = raw.trim()
            if (text.isEmpty() || !seen.add(key(text))) return@forEachIndexed
            val score = scores?.getOrNull(i)?.takeIf { it in 0f..1f }
            out += Hypothesis(text, score)
            if (out.size == Hypotheses.MAX) return out
        }
        return out
    }

    /**
     * The alternatives as requests: [strip] (removing the wake phrase) applied to each. The top stays first, as it was
     * heard, so the choice can fall back to it; an alternative that is blank once stripped, or reads like one before it,
     * is dropped.
     */
    fun requests(heard: List<Hypothesis>, strip: (String) -> String): List<Hypothesis> {
        val out = ArrayList<Hypothesis>()
        val seen = HashSet<String>()
        heard.forEachIndexed { i, h ->
            val text = strip(h.text).trim()
            if (i > 0 && (text.isEmpty() || key(text) in seen)) return@forEachIndexed
            seen += key(text)
            out += h.copy(text = text)
        }
        return out
    }

    private fun key(text: String) = text.lowercase().replace(Regex("[^\\p{L}\\p{N}' ]"), " ").trim().replace(Regex("\\s+"), " ")
}
