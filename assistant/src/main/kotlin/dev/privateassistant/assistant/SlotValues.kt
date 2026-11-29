package dev.privateassistant.assistant

import dev.privateassistant.core.ClockWords
import dev.privateassistant.core.Colors
import dev.privateassistant.core.ListBook
import dev.privateassistant.core.Text
import dev.privateassistant.core.i18n.Words

/**
 * Turns a value the model has already found in a sentence ("forty percent", "an hour and a
 * half", "warm white") into the number or keyword a tool takes. These functions never decide
 * what a sentence means; they only convert one extracted value, and return null when the value
 * is not something they can convert, so the request goes to the language model instead.
 *
 * The words are the language pack's (`values.json` `slots`, `numbers`, `durations` and `days`, through [Words]).
 */
object SlotValues {
    private val values get() = Words.current.values
    private val slots get() = values.slots

    private fun words(text: String): List<String> =
        Numbers.wordsToDigits(Text.fold(text).replace("%", " percent ").replace(Regex("[^\\p{L}0-9.: ]"), " ").replace(Regex("(?<![0-9])\\.|\\.(?![0-9])"), " ")
            .replace(Regex("\\s+"), " ").trim()).split(' ').filter { it.isNotEmpty() }

    private fun firstNumber(tokens: List<String>): Double? = tokens.firstNotNullOfOrNull { it.toDoubleOrNull() }

    /** Absolute brightness or volume, 0-100: "forty", "75 percent", "half", "full". */
    fun percent(text: String): Int? {
        val t = words(text)
        val slots = slots
        // Fractions first: "three quarters" is 75, not 3.
        val parts = firstNumber(t) ?: 1.0
        when {
            t.any { it in slots.quarters } -> return Math.round(25 * parts).toInt().takeIf { it in 0..100 }
            t.any { it in slots.thirds } -> return Math.round(100 * parts / 3).toInt().takeIf { it in 0..100 }
            t.any { it in slots.half } -> return 50
        }
        firstNumber(t)?.let { return Math.round(it).toInt().takeIf { n -> n in 0..100 } }
        val s = t.joinToString(" ")
        return when {
            t.any { it in slots.full } || slots.fullPhrases.any { it in s } -> 100
            t.any { it in slots.low } -> 10
            else -> null
        }
    }

    /** Size of a relative brightness change in percent: "a bit" 10, "a lot" 40, "20 percent" 20, otherwise 25. */
    fun step(text: String?): Int? {
        if (text.isNullOrBlank()) return DEFAULT_STEP
        val t = words(text)
        val slots = slots
        firstNumber(t)?.let { return Math.round(it).toInt().takeIf { n -> n in 1..100 } }
        return when {
            t.any { it in slots.small } -> 10
            t.any { it in slots.large } -> 40
            else -> DEFAULT_STEP
        }
    }

    /** A number of volume steps: "by five" 5, "a bit" 2, "a lot" 6. */
    fun count(text: String?): Int? {
        if (text.isNullOrBlank()) return null
        val t = words(text)
        val slots = slots
        firstNumber(t)?.let { return Math.round(it).toInt().takeIf { n -> n in 1..20 } }
        return when {
            t.any { it in slots.small } -> 2
            t.any { it in slots.large } -> 6
            else -> null
        }
    }

    /** Duration in seconds: "ten minutes", "an hour and a half", "1 hour 15 minutes", "half a minute". */
    fun seconds(text: String): Long? {
        val values = values
        val slots = values.slots
        val one = values.numbers.one
        val and = values.numbers.and
        val units = values.durations.units
        val t = words(text).map { if (it in one) "1" else it }
        var total = 0.0
        var pending: Double? = null
        var fraction = false
        var lastUnit = 0
        var i = 0
        while (i < t.size) {
            val w = t[i]
            val n = w.toDoubleOrNull()
            val unit = units[w]
            val count = slots.counts[w]
            when {
                // The "an" of "half an hour" or "a quarter of an hour" is not another one.
                n != null -> if (!(fraction && n == 1.0)) {
                    if (t.getOrNull(i + 1) in and && t.getOrNull(i + 2) == "1" && t.getOrNull(i + 3) in slots.half) {
                        pending = n + 0.5
                        i += 3
                    } else {
                        pending = n
                    }
                }
                // "an hour and a half": half of the unit just said.
                w in slots.half && lastUnit > 0 && t.getOrNull(i - 1) == "1" && t.getOrNull(i - 2) in and -> {
                    total += lastUnit / 2.0
                    pending = null
                }
                w in slots.half -> {
                    pending = 0.5 * (pending ?: 1.0)
                    fraction = true
                }
                w in slots.quarter -> {
                    pending = 0.25 * (pending ?: 1.0)
                    fraction = true
                }
                count != null -> pending = count.toDouble()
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
        val slots = slots
        val t = words(text).filterNot { it in slots.whiteFillers }
            .map { slots.comparatives[it] ?: it }
        if (t.isEmpty()) return null
        val key = t.joinToString(" ")
        // A tone may be said with the pack's word for white ("candle white"), which its own words may lack.
        val kelvin = Colors.kelvinOf(key) ?: Colors.kelvinOf(t.filterNot { it in slots.white }.joinToString(" ")) ?: return null
        return when {
            kelvin <= 3200 -> "warm"
            kelvin <= 4400 -> "neutral"
            kelvin <= 5700 -> "cool"
            else -> "daylight"
        }
    }

    /** A colour the lights tool knows, or null. */
    fun color(text: String): String? {
        val fillers = slots.colorFillers
        return words(text).filterNot { it in fillers }.joinToString(" ").takeIf { Colors.rgbOf(it) != null }
    }

    /** "today" or "tomorrow"; null for any other day, which the weather tool cannot give. */
    fun day(text: String): String? {
        val t = words(text)
        return when {
            t.any { it in values.days.tomorrow } -> "tomorrow"
            t.any { it in slots.weatherToday } -> "today"
            else -> null
        }
    }

    /**
     * A clock time as 24-hour "HH:MM": "seven thirty", "7:30 pm", "half past six", "quarter to
     * eight", "six o'clock in the evening". Without am or pm the hour is kept as said.
     */
    fun clockTime(text: String): String? {
        val slots = slots
        var raw = text.lowercase()
        for ((from, to) in slots.clockRewrites) raw = raw.replace(from, to)
        val pm = Regex("\\b(${Words.alternatives(slots.clockPm)})\\b").containsMatchIn(raw)
        val am = Regex("\\b(${Words.alternatives(slots.clockAm)})\\b").containsMatchIn(raw)
        val t = words(raw.replace(":", " : ")).filterNot { it in slots.clockFillers }
        var hour: Int
        var minute = 0
        val nums = t.mapNotNull { it.toIntOrNull() }
        fun relative(w: String) = w in slots.clockPast || w in slots.clockTo
        when {
            t.any(::relative) -> {
                val rel = t.indexOfFirst(::relative)
                val before = t.subList(0, rel)
                val m = when {
                    before.any { it in slots.half } -> 30
                    before.any { it in slots.quarter } -> 15
                    else -> before.mapNotNull { it.toIntOrNull() }.firstOrNull() ?: return null
                }
                hour = t.subList(rel + 1, t.size).mapNotNull { it.toIntOrNull() }.firstOrNull() ?: return null
                if (t[rel] in slots.clockPast) minute = m else {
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
        val slots = slots
        // A rough count on its own, "a few" or "few": that many minutes.
        val rough = when {
            t.size == 1 -> slots.counts[t[0]]
            t.size == 2 && t[0] in slots.countArticle -> slots.counts[t[1]]
            else -> null
        }
        val s = seconds(text) ?: when {
            // A number said without its unit: "five more minutes" tags only "five".
            t.size == 1 && t[0].toDoubleOrNull() != null -> seconds("${t[0]} minutes")
            rough != null -> rough * 60L
            else -> null
        } ?: return null
        if (s % 60 != 0L) return null
        return (s / 60).toInt().takeIf { it in 1..60 }
    }

    /** The list a list tool call names: "shopping", "grocery" → shopping; "to-do", "tasks", "jobs" → todo; any other list → null. */
    fun listName(text: String): String? {
        val slots = slots
        val key = Text.fold(text).replace(Regex("\\b(${Words.alternatives(slots.listFillers)})\\b"), "").replace(Regex("[^\\p{L}]"), "")
        return when {
            // "the list" on its own is the shopping list.
            key.isEmpty() || key in slots.shoppingLists -> ListBook.SHOPPING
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
        val days = values.days
        if (t.any { it in days.today || it in days.tomorrow }) return true
        val parsed = ClockWords.parseDays(text) ?: return false
        val slots = slots
        return parsed.size == 1 && t.none { w -> slots.repeatingPrefixes.any { w.startsWith(it) } || w in slots.repeating }
    }

    const val DEFAULT_STEP = 25
}
