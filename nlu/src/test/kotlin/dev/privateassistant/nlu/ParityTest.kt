package dev.privateassistant.nlu

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The Kotlin tokenizer and encoder against the Python ones (nlu/train/export.py writes the
 * fixtures from the same model file): identical WordPiece ids, and logits within float rounding.
 */
class ParityTest {
    @Serializable
    private data class Fixture(
        val text: String,
        val ids: List<Int>,
        val intent_logits: List<Float>,
        val slot_argmax: List<Int>,
        val slot_logits_first: List<Float>,
    )

    // The English pack's folder (nlu= in core's lang/en/pack.properties); Gradle passes it as nlu.model.
    private val dir = File(System.getProperty("nlu.model") ?: "assets/nlu/en")
    private val fixtures: List<Fixture> = Json.decodeFromString(
        checkNotNull(javaClass.getResourceAsStream("/parity/parity.json")).use { it.readBytes().decodeToString() },
    )
    private val tokenizer = File(dir, "vocab.txt").useLines { WordPieceTokenizer.load(it) }
    private val encoder = JointEncoder.load(File(dir, "model.bin").inputStream())

    @Test
    fun tokenIdsMatchPython() {
        val wrong = fixtures.filter { tokenizer.encode(it.text, encoder.config.max_len).ids.toList() != it.ids }
            .map { "\"${it.text}\": ${tokenizer.encode(it.text, encoder.config.max_len).pieces} vs ${it.ids}" }
        assertEquals(emptyList(), wrong)
        assertTrue(fixtures.size >= 300, "only ${fixtures.size} parity sentences")
    }

    @Test
    fun logitsMatchPython() {
        var worst = 0f
        for (f in fixtures) {
            val out = encoder.forward(f.ids.toIntArray())
            for ((a, b) in out.intentLogits.zip(f.intent_logits)) worst = maxOf(worst, abs(a - b))
            for ((a, b) in out.slotLogits[0].zip(f.slot_logits_first)) worst = maxOf(worst, abs(a - b))
            assertEquals(f.slot_argmax, out.slotLogits.map { row -> row.indices.maxBy { row[it] } }, f.text)
            assertEquals(f.intent_logits.indices.maxBy { f.intent_logits[it] }, out.intentLogits.indices.maxBy { out.intentLogits[it] }, f.text)
        }
        assertTrue(worst < 2e-3f, "largest logit difference $worst")
    }

    @Test
    fun spansAreReadBackIntoWords() {
        val pieces = listOf("[CLS]", "turn", "off", "the", "lid", "##ding", "room", "[SEP]")
        val labels = listOf("O", "O", "O", "O", "B-target", "I-target", "I-target", "O")
        assertEquals(mapOf("target" to "lidding room"), JointNlu.spans(pieces, labels))
        // Two separate spans of one slot are joined; an I- tag after O starts a new span.
        assertEquals(
            mapOf("target" to "lights office"),
            JointNlu.spans(listOf("lights", "in", "the", "office"), listOf("B-target", "O", "O", "I-target")),
        )
    }

    @Test
    fun erfIsAccurate() {
        for (x in listOf(-2f, -1f, -0.3f, 0f, 0.2f, 0.7f, 1.5f, 2f)) {
            assertTrue(abs(JointEncoder.erf(x) - erfReference(x.toDouble()).toFloat()) < 2e-6f, "erf($x)")
        }
    }

    /** Taylor series, exact enough for |x| <= 2. */
    private fun erfReference(x: Double): Double {
        var sum = 0.0
        var term = x
        var n = 0
        while (abs(term) > 1e-17 || n < 5) {
            sum += term / (2 * n + 1)
            n++
            term *= -x * x / n
            if (n > 200) break
        }
        return 2 / Math.sqrt(Math.PI) * sum
    }

    /** Prints the time per sentence on this machine; docs/NLU.md estimates the tablet from it. */
    @Test
    fun latency() {
        val nlu = JointNlu(tokenizer, encoder)
        val sentences = fixtures.map { it.text }.filter { it.isNotBlank() }
        repeat(3) { sentences.forEach { nlu.parse(it) } }
        val times = sentences.map { s ->
            val start = System.nanoTime()
            nlu.parse(s)
            (System.nanoTime() - start) / 1e6
        }.sorted()
        val tokens = sentences.map { tokenizer.encode(it, encoder.config.max_len).ids.size }.average()
        println("Command model latency on this JVM: median %.2f ms, 90th percentile %.2f ms, %.1f tokens on average, %d layers x %d hidden"
            .format(times[times.size / 2], times[times.size * 9 / 10], tokens, encoder.config.layers, encoder.config.hidden))
    }
}
