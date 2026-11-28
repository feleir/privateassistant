package dev.privateassistant.assistant

import dev.privateassistant.core.i18n.Words

/**
 * Converts spoken numbers ("twenty five", "a hundred", "half") to digits so one set of patterns handles both. The number
 * words are the language pack's (`values.json` `numbers`, through [Words]).
 */
object Numbers {
    fun wordsToDigits(text: String): String {
        val numbers = Words.current.values.numbers
        val units = numbers.units
        val tens = numbers.tens
        val out = ArrayList<String>()
        var acc: Int? = null
        fun flush() {
            acc?.let { out += it.toString() }
            acc = null
        }
        val tokens = text.split(' ').filter { it.isNotEmpty() }
        var i = 0
        while (i < tokens.size) {
            val t = tokens[i]
            val next = tokens.getOrNull(i + 1)
            when {
                t in tens -> {
                    flush()
                    acc = tens.getValue(t)
                    if (next != null && next in units && units.getValue(next) in 1..9) {
                        acc = acc!! + units.getValue(next)
                        i++
                    }
                }
                t in units -> {
                    flush()
                    acc = units.getValue(t)
                }
                t in numbers.hundred -> acc = (acc ?: 1) * 100
                t in numbers.one && next in numbers.hundred -> {
                    flush()
                    acc = 100
                    i++
                }
                else -> {
                    flush()
                    out += t
                }
            }
            i++
        }
        flush()
        return out.joinToString(" ")
    }
}
