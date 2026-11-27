package dev.privateassistant.app.voice

import dev.privateassistant.core.Text

/**
 * Scoring recognised text against what was said, for the speech benchmark (androidTest SpeechBenchmark).
 * Both sides are normalised first, so "10" and "ten", "Disney+" and "disney plus", or a full stop do
 * not count as errors: only words the assistant would read differently do.
 */
object SpeechScore {
    private val ONES = listOf(
        "zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten",
        "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen",
    )
    private val TENS = listOf("", "", "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety")

    private fun number(n: Int): List<String> = when {
        n < 20 -> listOf(ONES[n])
        n % 10 == 0 -> listOf(TENS[n / 10])
        else -> listOf(TENS[n / 10], ONES[n % 10])
    }

    fun words(text: String): List<String> =
        Text.fold(text)
            .replace("+", " plus ").replace("%", " percent ")
            .replace(Regex("[^\\p{L}0-9' ]"), " ")
            .split(' ').map { it.trim('\'') }.filter { it.isNotEmpty() }
            .flatMap { w -> w.toIntOrNull()?.takeIf { it in 0..99 }?.let(::number) ?: listOf(w) }

    /** Word-level edit distance between the reference and the hypothesis. */
    fun errors(reference: String, hypothesis: String): Int {
        val r = words(reference)
        val h = words(hypothesis)
        var prev = IntArray(h.size + 1) { it }
        for (i in 1..r.size) {
            val cur = IntArray(h.size + 1)
            cur[0] = i
            for (j in 1..h.size) cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + if (r[i - 1] == h[j - 1]) 0 else 1)
            prev = cur
        }
        return prev[h.size]
    }

    fun wordErrorRate(reference: String, hypothesis: String): Double = errors(reference, hypothesis).toDouble() / words(reference).size.coerceAtLeast(1)

    /** All errors over all reference words, so long sentences weigh more than one-word commands. */
    fun corpusWordErrorRate(pairs: List<Pair<String, String>>): Double =
        pairs.sumOf { errors(it.first, it.second) }.toDouble() / pairs.sumOf { words(it.first).size }.coerceAtLeast(1)

    fun exact(reference: String, hypothesis: String): Boolean = words(reference) == words(hypothesis)
}
