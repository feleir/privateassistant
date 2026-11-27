package dev.privateassistant.assistant

import dev.privateassistant.core.ClockWords
import dev.privateassistant.core.Colors
import dev.privateassistant.core.ListBook
import dev.privateassistant.core.Text

/**
 * Turns a value the model has already found in a sentence ("forty percent", "an hour and a
 * half", "warm white") into the number or keyword a tool takes. These functions never decide
 * what a sentence means; they only convert one extracted value, and return null when the value
 * is not something they can convert, so the request goes to the language model instead.
 */
object SlotValues {
    private fun words(text: String): List<String> =
        Numbers.wordsToDigits(Text.fold(text).replace("%", " percent ").replace(Regex("[^\\p{L}0-9.: ]"), " ").replace(Regex("(?<![0-9])\\.|\\.(?![0-9])"), " ")
            .replace(Regex("\\s+"), " ").trim()).split(' ').filter { it.isNotEmpty() }

    private fun firstNumber(tokens: List<String>): Double? = tokens.firstNotNullOfOrNull { it.toDoubleOrNull() }

    /** Absolute brightness or volume, 0-100: "forty", "75 percent", "half", "full". */
    fun percent(text: String): Int? {
        val t = words(text)
        // Fractions first: "three quarters" is 75, not 3.
        val parts = firstNumber(t) ?: 1.0
        when {
            t.any { it == "quarter" || it == "quarters" } -> return Math.round(25 * parts).toInt().takeIf { it in 0..100 }
            t.any { it == "third" || it == "thirds" } -> return Math.round(100 * parts / 3).toInt().takeIf { it in 0..100 }
            t.any { it == "half" } -> return 50
        }
        firstNumber(t)?.let { return Math.round(it).toInt().takeIf { n -> n in 0..100 } }
        val s = t.joinToString(" ")
        return when {
            t.any { it in FULL } || "as bright" in s -> 100
            t.any { it in LOW } -> 10
            else -> null
        }
    }

    /** Size of a relative brightness change in percent: "a bit" 10, "a lot" 40, "20 percent" 20, otherwise 25. */
    fun step(text: String?): Int? {
        if (text.isNullOrBlank()) return DEFAULT_STEP
        val t = words(text)
        firstNumber(t)?.let { return Math.round(it).toInt().takeIf { n -> n in 1..100 } }
        return when {
            t.any { it in SMALL } -> 10
            t.any { it in LARGE } -> 40
            else -> DEFAULT_STEP
        }
    }

    /** A number of volume steps: "by five" 5, "a bit" 2, "a lot" 6. */
    fun count(text: String?): Int? {
        if (text.isNullOrBlank()) return null
        val t = words(text)
        firstNumber(t)?.let { return Math.round(it).toInt().takeIf { n -> n in 1..20 } }
        return when {
            t.any { it in SMALL } -> 2
            t.any { it in LARGE } -> 6
            else -> null
        }
    }

    /** Duration in seconds: "ten minutes", "an hour and a half", "1 hour 15 minutes", "half a minute". */
    fun seconds(text: String): Long? {
        val t = words(text).map { if (it == "a" || it == "an") "1" else it }
        var total = 0.0
        var pending: Double? = null
        var fraction = false
        var lastUnit = 0
        var i = 0
        while (i < t.size) {
            val w = t[i]
            val n = w.toDoubleOrNull()
            val unit = UNITS[w]
            when {
                // The "an" of "half an hour" or "a quarter of an hour" is not another one.
                n != null -> if (!(fraction && n == 1.0)) {
                    if (t.getOrNull(i + 1) == "and" && t.getOrNull(i + 2) == "1" && t.getOrNull(i + 3) == "half") {
                        pending = n + 0.5
                        i += 3
                    } else {
                        pending = n
                    }
                }
                // "an hour and a half": half of the unit just said.
                w == "half" && lastUnit > 0 && t.getOrNull(i - 1) == "1" && t.getOrNull(i - 2) == "and" -> {
                    total += lastUnit / 2.0
                    pending = null
                }
                w == "half" -> {
                    pending = 0.5 * (pending ?: 1.0)
                    fraction = true
                }
                w == "quarter" -> {
                    pending = 0.25 * (pending ?: 1.0)
                    fraction = true
                }
                w == "couple" -> pending = 2.0
                w == "few" -> pending = 3.0
                unit != null -> {
                    total += (pending ?: 1.0) * unit
                    pending = null
                    fraction = false
                    lastUnit = unit
                }
            }
            i++
        }
        // A number left without its unit ("an hour 15") is too unclear to guess.
        if (pending != null || lastUnit == 0) return null
        return Math.round(total).takeIf { it > 0 }
    }

    /** White tone keyword the lights tool takes: warm, neutral, cool or daylight. */
    fun whiteTone(text: String): String? {
        val t = words(text).filterNot { it in setOf("a", "the", "light", "lights", "lighting", "tone", "colour", "color", "please", "more", "bit") }
            .map { COMPARATIVE[it] ?: it }
        if (t.isEmpty()) return null
        val key = t.joinToString(" ")
        val kelvin = Colors.whites[key] ?: Colors.whites[t.filterNot { it == "white" }.joinToString(" ")] ?: return null
        return when {
            kelvin <= 3200 -> "warm"
            kelvin <= 4400 -> "neutral"
            kelvin <= 5700 -> "cool"
            else -> "daylight"
        }
    }

    /** A colour the lights tool knows, or null. */
    fun color(text: String): String? = words(text).filterNot { it == "the" || it == "colour" || it == "color" }.joinToString(" ").takeIf { it in Colors.named }

    /** "today" or "tomorrow"; null for any other day, which the weather tool cannot give. */
    fun day(text: String): String? {
        val t = words(text)
        return when {
            "tomorrow" in t -> "tomorrow"
            t.any { it in TODAY } -> "today"
            else -> null
        }
    }

    /**
     * A clock time as 24-hour "HH:MM": "seven thirty", "7:30 pm", "half past six", "quarter to
     * eight", "six o'clock in the evening". Without am or pm the hour is kept as said.
     */
    fun clockTime(text: String): String? {
        val raw = text.lowercase().replace("o'clock", " ").replace("oclock", " ").replace("a.m.", " am ").replace("p.m.", " pm ")
        val pm = Regex("\\b(pm|evening|tonight|afternoon|night)\\b").containsMatchIn(raw)
        val am = Regex("\\b(am|morning)\\b").containsMatchIn(raw)
        val t = words(raw.replace(":", " : ")).filterNot { it in setOf("at", "in", "the", "am", "pm", "morning", "evening", "tonight", "afternoon", "night", "oh") }
        var hour: Int
        var minute = 0
        val nums = t.mapNotNull { it.toIntOrNull() }
        when {
            "past" in t || "to" in t -> {
                val rel = t.indexOfFirst { it == "past" || it == "to" }
                val before = t.subList(0, rel)
                val m = when {
                    "half" in before -> 30
                    "quarter" in before -> 15
                    else -> before.mapNotNull { it.toIntOrNull() }.firstOrNull() ?: return null
                }
                hour = t.subList(rel + 1, t.size).mapNotNull { it.toIntOrNull() }.firstOrNull() ?: return null
                if (t[rel] == "past") minute = m else {
                    minute = 60 - m
                    hour = (hour + 23) % 24
                    if (hour == 0) hour = 12
                }
            }
            ":" in t && nums.size >= 2 -> {
                hour = nums[0]
                minute = nums[1]
            }
            nums.size == 1 && nums[0] >= 100 -> {
                hour = nums[0] / 100
                minute = nums[0] % 100
            }
            nums.size >= 2 -> {
                hour = nums[0]
                minute = nums[1]
            }
            nums.size == 1 -> hour = nums[0]
            else -> return null
        }
        if (hour !in 0..23 || minute !in 0..59) return null
        if (pm && hour in 1..11) hour += 12
        if (am && hour == 12) hour = 0
        return "%02d:%02d".format(hour, minute)
    }

    /** Whole minutes for a snooze: "5 minutes", "ten" (minutes is the unit when none is said), "half an hour"; 1-60. */
    fun minutes(text: String): Int? {
        val t = words(text)
        val s = seconds(text) ?: when {
            // A number said without its unit: "five more minutes" tags only "five".
            t.size == 1 && t[0].toDoubleOrNull() != null -> seconds("${t[0]} minutes")
            t == listOf("a", "few") || t == listOf("few") -> 180L
            t == listOf("a", "couple") || t == listOf("couple") -> 120L
            else -> null
        } ?: return null
        if (s % 60 != 0L) return null
        return (s / 60).toInt().takeIf { it in 1..60 }
    }

    /** The list a list tool call names: "shopping", "grocery" → shopping; "to-do", "tasks", "jobs" → todo; any other list → null. */
    fun listName(text: String): String? {
        val key = Text.fold(text).replace(Regex("\\b(the|my|our|list)\\b"), "").replace(Regex("[^\\p{L}]"), "")
        return when {
            key in SHOPPING_LISTS -> ListBook.SHOPPING
            ListBook.listKey(key) == ListBook.TODO -> ListBook.TODO
            else -> null
        }
    }

    /**
     * True when a day as said is one the alarm and reminder tools can place (ClockWords.resolve):
     * "tomorrow", "tonight", "this afternoon", "tomorrow morning", "friday". Not "next week" or "in the morning".
     */
    fun isSpokenDay(text: String): Boolean {
        val t = ClockWords.normalize(text).split(' ')
        if (t.any { it in setOf("today", "tonight", "tomorrow", "this") }) return true
        val days = ClockWords.parseDays(text) ?: return false
        return days.size == 1 && t.none { it.startsWith("week") || it == "every" || it == "daily" }
    }

    const val DEFAULT_STEP = 25
    private val SHOPPING_LISTS = setOf("shopping", "grocery", "groceries", "shop", "shops", "food", "supermarket", "")
    private val FULL = setOf("full", "fully", "max", "maximum", "brightest", "highest", "top")
    private val LOW = setOf("low", "lowest", "minimum", "min", "dimmest", "bottom")
    private val SMALL = setOf("bit", "little", "slightly", "touch", "tad", "smidge", "fraction", "notch", "fair")
    private val LARGE = setOf("lot", "lots", "much", "way", "loads", "far", "heaps", "ton")
    private val TODAY = setOf("today", "tonight", "now", "this", "later", "currently", "outside")
    private val COMPARATIVE = mapOf("warmer" to "warm", "cooler" to "cool", "colder" to "cold", "candlelight" to "candle")
    private val UNITS = mapOf(
        "hour" to 3600, "hours" to 3600, "hr" to 3600, "hrs" to 3600, "h" to 3600,
        "minute" to 60, "minutes" to 60, "min" to 60, "mins" to 60, "m" to 60,
        "second" to 1, "seconds" to 1, "sec" to 1, "secs" to 1, "s" to 1,
    )
}
