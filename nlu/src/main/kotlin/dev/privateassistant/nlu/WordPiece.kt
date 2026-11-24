package dev.privateassistant.nlu

import java.text.Normalizer

/**
 * BERT's uncased tokenizer: the same text clean-up, lower-casing, accent stripping, punctuation
 * splitting and greedy longest-match WordPiece as the Python `BertTokenizer`, so the ids match
 * the ones the model was trained on (checked against Python on a few hundred sentences).
 */
class WordPieceTokenizer(vocab: List<String>) {
    private val ids: Map<String, Int> = vocab.withIndex().associate { (i, t) -> t to i }
    private val tokens: List<String> = vocab
    val cls = id("[CLS]")
    val sep = id("[SEP]")
    val unk = id("[UNK]")

    private fun id(token: String) = ids[token] ?: error("vocabulary has no $token")

    fun token(id: Int): String = tokens[id]

    /** Ids with [CLS] and [SEP], at most [maxLen] in all; [truncated] says whether text was cut off. */
    data class Encoding(val ids: IntArray, val pieces: List<String>, val truncated: Boolean)

    fun encode(text: String, maxLen: Int): Encoding {
        val pieces = ArrayList<Int>()
        for (word in basicTokens(text)) pieces += wordPieces(word)
        val room = maxLen - 2
        val kept = if (pieces.size > room) pieces.subList(0, room) else pieces
        val out = IntArray(kept.size + 2)
        out[0] = cls
        kept.forEachIndexed { i, v -> out[i + 1] = v }
        out[out.size - 1] = sep
        return Encoding(out, out.map { tokens[it] }, pieces.size > room)
    }

    /** Whitespace and punctuation split of cleaned, lower-cased, accent-free text. */
    fun basicTokens(text: String): List<String> {
        val cleaned = StringBuilder(text.length + 8)
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            i += Character.charCount(cp)
            when {
                cp == 0 || cp == 0xFFFD || isControl(cp) -> {}
                isWhitespace(cp) -> cleaned.append(' ')
                isCjk(cp) -> cleaned.append(' ').appendCodePoint(cp).append(' ')
                else -> cleaned.appendCodePoint(cp)
            }
        }
        val out = ArrayList<String>()
        for (raw in cleaned.split(' ')) {
            if (raw.isEmpty()) continue
            val word = stripAccents(raw.lowercase())
            val current = StringBuilder()
            var j = 0
            while (j < word.length) {
                val cp = word.codePointAt(j)
                j += Character.charCount(cp)
                if (isPunctuation(cp)) {
                    if (current.isNotEmpty()) out += current.toString()
                    current.setLength(0)
                    out += String(Character.toChars(cp))
                } else {
                    current.appendCodePoint(cp)
                }
            }
            if (current.isNotEmpty()) out += current.toString()
        }
        return out
    }

    private fun wordPieces(word: String): List<Int> {
        if (word.codePointCount(0, word.length) > MAX_CHARS_PER_WORD) return listOf(unk)
        val out = ArrayList<Int>()
        var start = 0
        while (start < word.length) {
            var end = word.length
            var found = -1
            while (start < end) {
                val sub = (if (start > 0) "##" else "") + word.substring(start, end)
                val id = ids[sub]
                if (id != null) {
                    found = id
                    break
                }
                end = word.offsetByCodePoints(end, -1)
            }
            if (found < 0) return listOf(unk)
            out += found
            start = end
        }
        return out
    }

    companion object {
        private const val MAX_CHARS_PER_WORD = 100

        fun load(lines: Sequence<String>): WordPieceTokenizer = WordPieceTokenizer(lines.map { it.trimEnd('\r', '\n') }.toList())

        private fun stripAccents(s: String): String {
            val nfd = Normalizer.normalize(s, Normalizer.Form.NFD)
            val sb = StringBuilder(nfd.length)
            var i = 0
            while (i < nfd.length) {
                val cp = nfd.codePointAt(i)
                i += Character.charCount(cp)
                if (Character.getType(cp) != Character.NON_SPACING_MARK.toInt()) sb.appendCodePoint(cp)
            }
            return sb.toString()
        }

        private fun isWhitespace(cp: Int): Boolean =
            cp == ' '.code || cp == '\t'.code || cp == '\n'.code || cp == '\r'.code || Character.getType(cp) == Character.SPACE_SEPARATOR.toInt()

        private fun isControl(cp: Int): Boolean {
            if (cp == '\t'.code || cp == '\n'.code || cp == '\r'.code) return false
            val t = Character.getType(cp)
            return t == Character.CONTROL.toInt() || t == Character.FORMAT.toInt() ||
                t == Character.PRIVATE_USE.toInt() || t == Character.SURROGATE.toInt() || t == Character.UNASSIGNED.toInt()
        }

        private fun isPunctuation(cp: Int): Boolean {
            if (cp in 33..47 || cp in 58..64 || cp in 91..96 || cp in 123..126) return true
            return when (Character.getType(cp).toByte()) {
                Character.CONNECTOR_PUNCTUATION, Character.DASH_PUNCTUATION, Character.START_PUNCTUATION,
                Character.END_PUNCTUATION, Character.INITIAL_QUOTE_PUNCTUATION, Character.FINAL_QUOTE_PUNCTUATION,
                Character.OTHER_PUNCTUATION -> true
                else -> false
            }
        }

        private fun isCjk(cp: Int): Boolean =
            cp in 0x4E00..0x9FFF || cp in 0x3400..0x4DBF || cp in 0x20000..0x2A6DF || cp in 0x2A700..0x2B73F ||
                cp in 0x2B740..0x2B81F || cp in 0x2B820..0x2CEAF || cp in 0xF900..0xFAFF || cp in 0x2F800..0x2FA1F
    }
}
