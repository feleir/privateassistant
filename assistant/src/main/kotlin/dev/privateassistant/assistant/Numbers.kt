package dev.privateassistant.assistant

/** Converts spoken numbers ("twenty five", "a hundred", "half") to digits so one set of patterns handles both. */
object Numbers {
    private val units = mapOf(
        "zero" to 0, "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5, "six" to 6, "seven" to 7,
        "eight" to 8, "nine" to 9, "ten" to 10, "eleven" to 11, "twelve" to 12, "thirteen" to 13, "fourteen" to 14,
        "fifteen" to 15, "sixteen" to 16, "seventeen" to 17, "eighteen" to 18, "nineteen" to 19,
    )
    private val tens = mapOf(
        "twenty" to 20, "thirty" to 30, "forty" to 40, "fifty" to 50, "sixty" to 60, "seventy" to 70,
        "eighty" to 80, "ninety" to 90,
    )

    fun wordsToDigits(text: String): String {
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
                t == "hundred" -> acc = (acc ?: 1) * 100
                (t == "a" || t == "an") && next == "hundred" -> {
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
