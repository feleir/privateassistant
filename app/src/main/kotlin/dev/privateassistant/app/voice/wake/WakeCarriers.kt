package dev.privateassistant.app.voice.wake

import dev.privateassistant.app.voice.pipeline.SAMPLE_RATE

/**
 * Extra negatives the tablet makes itself, in its own voice: the phrase's last word after the short words that
 * most often come before a noun in talk ("the", "a", "my", "your", "you have a"). A spelling of the user's that
 * also fires on these ("you computer" fires on "a new computer") would wake for every mention of the word, so its
 * bar is set above them or it is dropped. Built from the phrase, so any phrase works; measured in
 * docs/WAKE-WORD.md.
 */
object WakeCarriers {
    private val templates = listOf(
        "{w}", "the {w}", "my {w} is here", "is your {w} there", "do you have a {w}", "I like the {w}", "we need a {w}", "and the {w} too",
        "a new {w}", "this {w} is old", "that {w}", "our {w}", "her {w}", "his big {w}",
    )

    fun sentences(phrase: String): List<String> {
        val last = phrase.trim().split(Regex("\\s+")).last().lowercase()
        return templates.map { it.replace("{w}", last) }
    }

    /** Speech from the voice's own rate to the microphone's (16 kHz), by linear interpolation. */
    fun resample(samples: FloatArray, rate: Int): FloatArray {
        if (rate == SAMPLE_RATE || samples.isEmpty()) return samples
        val n = (samples.size.toLong() * SAMPLE_RATE / rate).toInt()
        val step = rate.toDouble() / SAMPLE_RATE
        return FloatArray(n) { i ->
            val pos = i * step
            val j = pos.toInt().coerceAtMost(samples.size - 1)
            val k = (j + 1).coerceAtMost(samples.size - 1)
            val f = (pos - j).toFloat()
            samples[j] * (1 - f) + samples[k] * f
        }
    }
}
