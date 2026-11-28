package dev.privateassistant.core

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Splits a wake phrase into the sub-word pieces the wake-word model listens for.
 *
 * The model is open-vocabulary: any phrase works without retraining, as long as
 * it is written in the model's own pieces. Those come from a SentencePiece
 * unigram model shipped next to it; this is a minimal reader and Viterbi
 * segmenter for that file, so users can type their own phrase on the tablet.
 */
class WakePhraseTokenizer private constructor(private val scores: Map<String, Float>) {
    private val longest = scores.keys.maxOf { it.length }

    /**
     * @return the pieces joined by spaces (the keyword-file format), or null when the
     * phrase is empty or contains something the model has no piece for (digits, accents).
     */
    fun tokenize(phrase: String): String? {
        val words = phrase.uppercase().replace('’', '\'').split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return null
        val text = words.joinToString("") { SPACE + it }
        val n = text.length
        // best[i] = highest total score of any segmentation of text[0, i)
        val best = FloatArray(n + 1) { Float.NEGATIVE_INFINITY }
        val from = IntArray(n + 1) { -1 }
        best[0] = 0f
        for (end in 1..n) {
            for (start in maxOf(0, end - longest) until end) {
                if (best[start] == Float.NEGATIVE_INFINITY) continue
                val score = scores[text.substring(start, end)] ?: continue
                val total = best[start] + score
                if (total > best[end]) {
                    best[end] = total
                    from[end] = start
                }
            }
        }
        if (from[n] < 0) return null
        val pieces = ArrayList<String>()
        var end = n
        while (end > 0) {
            pieces += text.substring(from[end], end)
            end = from[end]
        }
        return pieces.asReversed().joinToString(" ")
    }

    companion object {
        private const val SPACE = "▁"

        /** Reads the `pieces` of a serialized SentencePiece model (a protobuf). */
        fun load(model: ByteArray): WakePhraseTokenizer {
            // Type 1 is a normal piece; control and unknown pieces never appear in text.
            val scores = pieces(model).filter { it.type == 1 }.associate { it.text to it.score }
            require(scores.isNotEmpty()) { "Not a SentencePiece model" }
            return WakePhraseTokenizer(scores)
        }

        /** One entry of a SentencePiece model's vocabulary: [type] 1 is normal, 2 unknown, 3 control. */
        data class Piece(val text: String, val score: Float, val type: Int)

        /** Every piece of a serialized SentencePiece model, in the model's order (a piece's id is its index). */
        fun pieces(model: ByteArray): List<Piece> {
            val out = ArrayList<Piece>()
            forEachField(model, 0, model.size) { field, wire, start, length ->
                if (field == 1 && wire == 2) {
                    var piece: String? = null
                    var score = 0f
                    var type = 1
                    forEachField(model, start, start + length) { f, w, s, l ->
                        when {
                            f == 1 && w == 2 -> piece = String(model, s, l, Charsets.UTF_8)
                            f == 2 && w == 5 -> score = ByteBuffer.wrap(model, s, 4).order(ByteOrder.LITTLE_ENDIAN).float
                            f == 3 && w == 0 -> type = l
                        }
                    }
                    piece?.let { out += Piece(it, score, type) }
                }
            }
            return out
        }

        /**
         * The model's vocabulary as sherpa-onnx reads it for hotwords (`bpe.vocab`): one `piece<TAB>score` line per
         * piece, in the model's order, as sherpa-onnx's `scripts/export_bpe_vocab.py` writes it with SentencePiece.
         */
        fun vocabFile(model: ByteArray): String = pieces(model).joinToString("") { "${it.text}\t${it.score}\n" }

        /** Calls [visit] with (field, wireType, valueStart, lengthOrVarintValue) for each field in a protobuf message. */
        private inline fun forEachField(b: ByteArray, from: Int, to: Int, visit: (Int, Int, Int, Int) -> Unit) {
            var i = from
            while (i < to) {
                var key = 0L
                var shift = 0
                while (true) {
                    val x = b[i++].toInt() and 0xFF
                    key = key or ((x and 0x7F).toLong() shl shift)
                    shift += 7
                    if (x < 0x80) break
                }
                val field = (key ushr 3).toInt()
                when (val wire = (key and 7).toInt()) {
                    0 -> {
                        var v = 0L
                        var s = 0
                        while (true) {
                            val x = b[i++].toInt() and 0xFF
                            v = v or ((x and 0x7F).toLong() shl s)
                            s += 7
                            if (x < 0x80) break
                        }
                        visit(field, wire, i, v.toInt())
                    }
                    1 -> { visit(field, wire, i, 8); i += 8 }
                    5 -> { visit(field, wire, i, 4); i += 4 }
                    2 -> {
                        var len = 0
                        var s = 0
                        while (true) {
                            val x = b[i++].toInt() and 0xFF
                            len = len or ((x and 0x7F) shl s)
                            s += 7
                            if (x < 0x80) break
                        }
                        visit(field, wire, i, len)
                        i += len
                    }
                    else -> throw IllegalArgumentException("Unsupported protobuf wire type $wire")
                }
            }
        }
    }
}
