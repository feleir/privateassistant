package dev.privateassistant.core

import java.text.Normalizer
import java.util.Locale

/**
 * The one way text is folded before names and words are compared: "Salón", "salon" and "SALÓN" are
 * the same key. Only for matching; what is shown or spoken keeps its own spelling.
 */
object Text {
    private val LIGATURES = mapOf('ß' to "ss", 'æ' to "ae", 'œ' to "oe", 'ø' to "o", 'ł' to "l")

    /**
     * Lower case (Locale.ROOT), Unicode NFD with the non-spacing marks dropped, then ß, æ, œ, ø and ł
     * spelled out. The first two steps are exactly what the command model's tokenizer does
     * (nlu WordPieceTokenizer, as BERT's uncased one), so "ñ" is "n" on both sides and a name folded here
     * equals the words the model hands over for it. Everything else (spaces, punctuation, digits) is
     * left for each caller to clean as it always has.
     */
    fun fold(text: String): String {
        val nfd = Normalizer.normalize(text.lowercase(Locale.ROOT), Normalizer.Form.NFD)
        val out = StringBuilder(nfd.length)
        var i = 0
        while (i < nfd.length) {
            val cp = nfd.codePointAt(i)
            i += Character.charCount(cp)
            if (Character.getType(cp) == Character.NON_SPACING_MARK.toInt()) continue
            val spelled = if (cp <= 0xFFFF) LIGATURES[cp.toChar()] else null
            if (spelled != null) out.append(spelled) else out.appendCodePoint(cp)
        }
        return out.toString()
    }
}
