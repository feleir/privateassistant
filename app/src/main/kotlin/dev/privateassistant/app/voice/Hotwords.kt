package dev.privateassistant.app.voice

import java.util.Locale

/**
 * The home's names as sherpa-onnx hotwords (contextual biasing), for a recogniser decoded with modified beam search
 * (the zipformer, [dev.privateassistant.app.models.RecogniserFamily.ZIPFORMER_TRANSDUCER]): rooms, groups, scenes,
 * routines, TV apps, lists and lights from [SpeechHints], without its command words, which are ordinary words the model
 * already knows. The format is sherpa-onnx's: one phrase per line, in the model's own letters (GigaSpeech's tokens are
 * upper-case A-Z and the apostrophe); a stream takes them separated by `/` (OfflineRecognizer.createStream(hotwords)).
 */
object Hotwords {
    /** A long list dilutes the boost and costs decoding time; SpeechHints keeps at most this many too. */
    const val MAX = SpeechHints.MAX_HINTS

    /** [hints] without [commandWords] (compared without case). */
    fun names(hints: List<String>, commandWords: List<String>): List<String> {
        val common = commandWords.map { it.lowercase(Locale.ROOT) }.toSet()
        return hints.filter { it.lowercase(Locale.ROOT) !in common }
    }

    /**
     * Each name in the model's letters: "Disney+" as DISNEY PLUS, "&" as AND, hyphens and other marks as spaces. A
     * name with a digit or a letter outside A-Z (the model has no tokens for them) is left out; repeats once.
     */
    fun lines(names: List<String>): List<String> {
        val out = LinkedHashSet<String>()
        for (raw in names) {
            val spelled = raw.replace('’', '\'').replace("+", " plus ").replace("&", " and ").uppercase(Locale.ROOT)
            if (spelled.any { it.isDigit() || (it.isLetter() && it !in 'A'..'Z') }) continue
            val line = spelled.replace(Regex("[^A-Z']+"), " ").trim()
            if (line.isEmpty() || line.all { it == '\'' }) continue
            out += line
            if (out.size == MAX) break
        }
        return out.toList()
    }

    /** What OfflineRecognizer.createStream takes: the lines joined by `/`. */
    fun stream(names: List<String>): String = lines(names).joinToString("/")

    /** The zipformer answers in capitals: "TURN ON THE KITCHEN" as "Turn on the kitchen". */
    fun sentence(text: String): String = text.trim().lowercase(Locale.ROOT).replaceFirstChar { it.titlecase(Locale.ROOT) }
}
