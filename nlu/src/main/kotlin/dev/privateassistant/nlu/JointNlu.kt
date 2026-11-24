package dev.privateassistant.nlu

import java.io.File
import java.io.InputStream
import kotlin.math.exp

/** What the model read in one sentence. */
data class NluResult(
    val intent: String,
    /** Softmax probability of [intent]. */
    val intentProbability: Float,
    /**
     * The least certain decision in the sentence: the intent's probability or the lowest
     * per-token probability of the slot type (B- and I- together), whichever is smaller.
     */
    val confidence: Float,
    /** Slot name → the words tagged with it, as written in the sentence (lower-cased). Several spans of one slot are joined with a space. */
    val slots: Map<String, String>,
    /** True when the sentence was longer than the model reads; the end was not seen. */
    val truncated: Boolean,
)

/**
 * Joint intent classification and slot tagging with a small BERT encoder, entirely in Kotlin.
 * Thread-safe: [parse] keeps no state between calls.
 */
class JointNlu(private val tokenizer: WordPieceTokenizer, private val encoder: JointEncoder) {
    val intents: List<String> get() = encoder.intents
    val slotTypes: Set<String> get() = encoder.slots.filter { it != "O" }.map { it.substring(2) }.toSet()
    private val slotType: List<String> = encoder.slots.map { if (it == "O") it else it.substring(2) }

    fun parse(text: String): NluResult {
        val enc = tokenizer.encode(text, encoder.config.max_len)
        val out = encoder.forward(enc.ids)
        val intentP = softmax(out.intentLogits)
        val best = intentP.indices.maxBy { intentP[it] }
        var minSlotP = 1f
        val labels = ArrayList<String>(enc.ids.size)
        for (t in enc.ids.indices) {
            val p = softmax(out.slotLogits[t])
            val k = p.indices.maxBy { p[it] }
            labels += encoder.slots[k]
            // How sure the model is of the token's slot type: B-x and I-x count together, since
            // whether a word starts a span or continues it rarely changes the value.
            val type = slotType[k]
            var pType = 0f
            for (j in p.indices) if (slotType[j] == type) pType += p[j]
            // [CLS] and [SEP] carry no slot; their tag is not a decision about the sentence.
            if (t != 0 && t != enc.ids.size - 1 && pType < minSlotP) minSlotP = pType
        }
        return NluResult(
            intent = encoder.intents[best],
            intentProbability = intentP[best],
            confidence = minOf(intentP[best], minSlotP),
            slots = spans(enc.pieces, labels),
            truncated = enc.truncated,
        )
    }

    companion object {
        fun load(model: InputStream, vocab: InputStream): JointNlu =
            JointNlu(vocab.bufferedReader().useLines { WordPieceTokenizer.load(it) }, JointEncoder.load(model))

        /** Loads `model.bin` and `vocab.txt` from [dir]. */
        fun load(dir: File): JointNlu = load(File(dir, "model.bin").inputStream(), File(dir, "vocab.txt").inputStream())

        fun softmax(x: FloatArray): FloatArray {
            val max = x.max()
            val e = FloatArray(x.size) { exp(x[it] - max) }
            val sum = e.sum()
            for (i in e.indices) e[i] /= sum
            return e
        }

        /**
         * Reads BIO tags back into words: a span starts at B-x (or at I-x after something else)
         * and continues while I-x follows; "##" pieces are glued back onto their word.
         */
        fun spans(pieces: List<String>, labels: List<String>): Map<String, String> {
            val found = ArrayList<Pair<String, MutableList<String>>>()
            var current: Pair<String, MutableList<String>>? = null
            for ((piece, label) in pieces.zip(labels)) {
                if (label == "O" || piece == "[CLS]" || piece == "[SEP]") {
                    current = null
                    continue
                }
                val slot = label.substring(2)
                if (label[0] == 'B' || current == null || current.first != slot) {
                    current = slot to mutableListOf(piece)
                    found += current
                } else {
                    current.second += piece
                }
            }
            val joined = LinkedHashMap<String, String>()
            for ((slot, ps) in found) {
                val text = ps.joinToString(" ").replace(" ##", "")
                joined[slot] = joined[slot]?.let { "$it $text" } ?: text
            }
            return joined
        }
    }
}
