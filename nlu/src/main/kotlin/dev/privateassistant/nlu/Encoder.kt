package dev.privateassistant.nlu

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.exp
import kotlin.math.sqrt

@Serializable
data class EncoderConfig(
    val layers: Int,
    val hidden: Int,
    val heads: Int,
    val intermediate: Int,
    val vocab: Int,
    val eps: Double,
    /** Longest input in WordPiece tokens, [CLS] and [SEP] included. */
    val max_len: Int,
)

@Serializable
private data class TensorEntry(val name: String, val shape: List<Int>, val dtype: String, val offset: Int, val scales: Int? = null)

@Serializable
private data class Header(val config: EncoderConfig, val intents: List<String>, val slots: List<String>, val base: String = "", val tensors: List<TensorEntry>)

/**
 * The forward pass of a small BERT encoder with an intent head on [CLS] and a slot-tag head on
 * every token, in plain Kotlin. Nothing native: it runs the same on the JVM and on Android, and
 * needs no second copy of ONNX Runtime next to the one the speech library brings.
 *
 * Weights come from `model.bin` written by `nlu/train/export.py`: matrices are int8 with a float
 * scale per row, dequantised once at load; the word embeddings stay int8 (they are most of the
 * file) and are dequantised per looked-up row.
 */
class JointEncoder private constructor(
    val config: EncoderConfig,
    val intents: List<String>,
    val slots: List<String>,
    private val word: QuantRows,
    private val position: FloatArray,
    private val type: FloatArray,
    private val embG: FloatArray,
    private val embB: FloatArray,
    private val layers: List<Layer>,
    private val intentHead: Linear,
    private val slotHead: Linear,
) {
    private class QuantRows(val data: ByteArray, val scales: FloatArray, val cols: Int) {
        fun row(r: Int, out: FloatArray) {
            val s = scales[r]
            val base = r * cols
            for (c in 0 until cols) out[c] = data[base + c] * s
        }
    }

    /** y = W x + b with W stored row-major as [out][in]. */
    private class Linear(val w: FloatArray, val b: FloatArray, val inDim: Int, val outDim: Int) {
        fun apply(x: FloatArray, xOff: Int, y: FloatArray, yOff: Int) {
            for (o in 0 until outDim) {
                var acc = 0f
                val base = o * inDim
                var i = 0
                // Unrolled by four: about twice as fast on the JVM and ART as the plain loop.
                while (i + 3 < inDim) {
                    acc += w[base + i] * x[xOff + i] + w[base + i + 1] * x[xOff + i + 1] +
                        w[base + i + 2] * x[xOff + i + 2] + w[base + i + 3] * x[xOff + i + 3]
                    i += 4
                }
                while (i < inDim) {
                    acc += w[base + i] * x[xOff + i]
                    i++
                }
                y[yOff + o] = acc + b[o]
            }
        }

        /** Applies to each of [n] row vectors of [x]. */
        fun applyAll(x: FloatArray, n: Int): FloatArray {
            val y = FloatArray(n * outDim)
            for (t in 0 until n) apply(x, t * inDim, y, t * outDim)
            return y
        }
    }

    private class Layer(
        val q: Linear, val k: Linear, val v: Linear, val o: Linear, val ff1: Linear, val ff2: Linear,
        val ln1g: FloatArray, val ln1b: FloatArray, val ln2g: FloatArray, val ln2b: FloatArray,
    )

    /** Raw scores: one row of [intents] logits and, per token, a row of [slots] logits. */
    class Output(val intentLogits: FloatArray, val slotLogits: Array<FloatArray>)

    fun forward(ids: IntArray): Output {
        val n = ids.size
        require(n in 1..config.max_len) { "input of $n tokens; at most ${config.max_len}" }
        val h = config.hidden
        val x = FloatArray(n * h)
        val row = FloatArray(h)
        for (t in 0 until n) {
            word.row(ids[t], row)
            for (c in 0 until h) x[t * h + c] = row[c] + position[t * h + c] + type[c]
        }
        layerNorm(x, n, embG, embB)
        val heads = config.heads
        val dh = h / heads
        val scale = (1.0 / sqrt(dh.toDouble())).toFloat()
        val scores = FloatArray(n)
        for (layer in layers) {
            val q = layer.q.applyAll(x, n)
            val k = layer.k.applyAll(x, n)
            val v = layer.v.applyAll(x, n)
            val ctx = FloatArray(n * h)
            for (hh in 0 until heads) {
                val off = hh * dh
                for (i in 0 until n) {
                    var max = Float.NEGATIVE_INFINITY
                    for (j in 0 until n) {
                        var dot = 0f
                        for (d in 0 until dh) dot += q[i * h + off + d] * k[j * h + off + d]
                        scores[j] = dot * scale
                        if (scores[j] > max) max = scores[j]
                    }
                    var sum = 0f
                    for (j in 0 until n) {
                        scores[j] = exp(scores[j] - max)
                        sum += scores[j]
                    }
                    for (j in 0 until n) {
                        val p = scores[j] / sum
                        for (d in 0 until dh) ctx[i * h + off + d] += p * v[j * h + off + d]
                    }
                }
            }
            val attn = layer.o.applyAll(ctx, n)
            for (i in x.indices) x[i] += attn[i]
            layerNorm(x, n, layer.ln1g, layer.ln1b)
            val ff = layer.ff1.applyAll(x, n)
            for (i in ff.indices) ff[i] = gelu(ff[i])
            val out = layer.ff2.applyAll(ff, n)
            for (i in x.indices) x[i] += out[i]
            layerNorm(x, n, layer.ln2g, layer.ln2b)
        }
        val intent = FloatArray(intents.size)
        intentHead.apply(x, 0, intent, 0)
        val slotOut = Array(n) { t -> FloatArray(slots.size).also { slotHead.apply(x, t * h, it, 0) } }
        return Output(intent, slotOut)
    }

    private fun layerNorm(x: FloatArray, n: Int, g: FloatArray, b: FloatArray) {
        val h = config.hidden
        val eps = config.eps
        for (t in 0 until n) {
            val off = t * h
            var mean = 0.0
            for (c in 0 until h) mean += x[off + c]
            mean /= h
            var variance = 0.0
            for (c in 0 until h) {
                val d = x[off + c] - mean
                variance += d * d
            }
            variance /= h
            val inv = 1.0 / sqrt(variance + eps)
            for (c in 0 until h) x[off + c] = ((x[off + c] - mean) * inv).toFloat() * g[c] + b[c]
        }
    }

    companion object {
        private val MAGIC = byteArrayOf('P'.code.toByte(), 'A'.code.toByte(), 'N'.code.toByte(), 'L'.code.toByte(), 'U'.code.toByte(), 1, 0, 0)
        private val json = Json { ignoreUnknownKeys = true }

        fun load(input: InputStream): JointEncoder = load(input.use { it.readBytes() })

        fun load(bytes: ByteArray): JointEncoder {
            require(bytes.size > 12 && bytes.copyOfRange(0, 8).contentEquals(MAGIC)) { "not an NLU model file" }
            val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val headerLen = buf.getInt(8)
            val header = json.decodeFromString(Header.serializer(), String(bytes, 12, headerLen, Charsets.UTF_8))
            val base = 12 + headerLen
            val byName = header.tensors.associateBy { it.name }

            fun entry(name: String) = byName[name] ?: error("model.bin has no tensor $name")
            fun floats(offset: Int, count: Int) = FloatArray(count).also { out ->
                val fb = ByteBuffer.wrap(bytes, base + offset, count * 4).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
                fb.get(out)
            }
            fun tensor(name: String): FloatArray {
                val e = entry(name)
                val count = e.shape.fold(1) { a, b -> a * b }
                if (e.dtype == "f32") return floats(e.offset, count)
                val rows = e.shape[0]
                val cols = count / rows
                val scales = floats(e.scales!!, rows)
                return FloatArray(count) { i -> bytes[base + e.offset + i] * scales[i / cols] }
            }
            fun linear(name: String): Linear {
                val e = entry("$name.w")
                return Linear(tensor("$name.w"), tensor("$name.b"), e.shape[1], e.shape[0])
            }

            val cfg = header.config
            val w = entry("word")
            require(w.dtype == "i8" && w.shape[1] == cfg.hidden)
            val word = QuantRows(bytes.copyOfRange(base + w.offset, base + w.offset + w.shape[0] * w.shape[1]), floats(w.scales!!, w.shape[0]), w.shape[1])
            val layers = (0 until cfg.layers).map { i ->
                Layer(
                    linear("l$i.q"), linear("l$i.k"), linear("l$i.v"), linear("l$i.o"), linear("l$i.ff1"), linear("l$i.ff2"),
                    tensor("l$i.ln1.g"), tensor("l$i.ln1.b"), tensor("l$i.ln2.g"), tensor("l$i.ln2.b"),
                )
            }
            return JointEncoder(
                cfg, header.intents, header.slots, word, tensor("position"), tensor("type"),
                tensor("emb_ln.g"), tensor("emb_ln.b"), layers, linear("intent"), linear("slot"),
            )
        }

        /** GELU with erf, as BERT uses it; erf from Abramowitz and Stegun 7.1.26 (error below 1.5e-7). */
        fun gelu(x: Float): Float = 0.5f * x * (1f + erf(x / 1.4142135f))

        fun erf(x: Float): Float {
            val sign = if (x < 0) -1f else 1f
            val a = kotlin.math.abs(x)
            val t = 1f / (1f + 0.3275911f * a)
            val y = 1f - (((((1.0614054f * t - 1.4531521f) * t) + 1.4214138f) * t - 0.28449672f) * t + 0.2548296f) * t * exp(-a * a)
            return sign * y
        }
    }
}
