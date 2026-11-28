package dev.privateassistant.core

import dev.privateassistant.core.i18n.Say
import dev.privateassistant.core.i18n.Words
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit

/** A clock time as it was said: [hour] 0–23, or 1–12 with or without [pm]. */
data class ClockTime(val hour: Int, val minute: Int, val pm: Boolean? = null) {
    /** True when "7" could be 7:00 or 19:00. */
    val ambiguous: Boolean get() = pm == null && hour in 1..12
}

/**
 * Converts values a language model (or the touch UI) has already picked out of a request into
 * times and durations: "seven thirty pm" → 19:30, "in 20 minutes" → 1200 s, "weekdays" → Mon–Fri.
 * These functions never decide what a sentence means; they only convert one value.
 *
 * The words are the language pack's (`values.json`: `numbers`, `clock`, `durations`, `days`, through [Words]); the
 * code is the same for every language.
 */
object ClockWords {
    private val values get() = Words.current.values

    /** The number words, read in [normalize]. */
    private val units: Map<String, Int> get() = values.numbers.units

    /** A clock's minutes go to 59, so its tens stop at fifty: "sixty" is not read here (as it never was). */
    private val tens: Map<String, Int> get() = values.numbers.tens.filterValues { it <= 50 }

    private fun alt(words: Collection<String>) = Words.alternatives(words)

    /** Lowercase, punctuation to spaces, number words to digits ("twenty five" → "25", "six oh five" → "6 05"). */
    fun normalize(text: String): String {
        val clock = values.clock
        var t = Text.fold(text).replace(Regex("\\b([ap])\\.? ?m\\b\\.?"), "$1m")
        for (w in clock.oclock) t = t.replace(w, " ")
        t = t.replace(Regex("[^\\p{L}0-9 ]"), " ")
            .replace(Regex("(\\d)(${alt(clock.markers)})\\b"), "$1 $2")
        val units = units
        val tens = tens
        val out = ArrayList<String>()
        val tokens = t.split(' ').filter { it.isNotEmpty() }
        var i = 0
        while (i < tokens.size) {
            val w = tokens[i]
            val next = tokens.getOrNull(i + 1)
            when {
                w in tens -> {
                    var n = tens.getValue(w)
                    if (next != null && units[next] in 1..9) {
                        n += units.getValue(next)
                        i++
                    }
                    out += n.toString()
                }
                w in units -> out += units.getValue(w).toString()
                else -> out += w
            }
            i++
        }
        t = out.joinToString(" ")
        // "6 oh 5" → "6 05"
        t = t.replace(Regex("\\b(?:${alt(clock.zero)}) (\\d)\\b"), "0$1")
        return t.trim()
    }

    /**
     * Parses a clock time: "7", "7am", "6:30 pm", "18:45", "seven thirty", "half past six",
     * "quarter to eight", "noon", "midnight", "7 in the evening". Returns null for anything else.
     */
    fun parseTime(text: String): ClockTime? {
        var t = " ${normalize(text)} "
        var pm: Boolean? = null
        fun take(pattern: String, value: Boolean?) {
            val r = Regex(" (?:$pattern) ")
            if (r.containsMatchIn(t)) {
                t = r.replace(t, " ")
                if (value != null) pm = value
            }
        }
        val clock = values.clock
        take(alt(clock.am), false)
        take(alt(clock.pm), true)
        take(alt(clock.fillers), null)
        t = t.trim().replace(Regex("\\s+"), " ")
        when (t) {
            in clock.noon -> return ClockTime(12, 0, true)
            in clock.midnight -> return ClockTime(0, 0, false)
        }
        val time = Regex("(\\d{1,2})(?: (\\d{2}))?").matchEntire(t)?.let { m ->
            ClockTime(m.groupValues[1].toInt(), m.groupValues[2].toIntOrNull() ?: 0)
        } ?: Regex("(\\d{1,2})(\\d{2})").matchEntire(t)?.let { m ->
            ClockTime(m.groupValues[1].toInt(), m.groupValues[2].toInt())
        } ?: Regex(
            "(${alt(clock.half)}|${alt(clock.quarter)}|\\d{1,2})(?: (?:${alt(clock.minute)}))? (${alt(clock.past)}|${alt(clock.to)}) (\\d{1,2})",
        ).matchEntire(t)?.let { m ->
            val mins = when (m.groupValues[1]) {
                in clock.half -> 30
                in clock.quarter -> 15
                else -> m.groupValues[1].toInt()
            }
            val h = m.groupValues[3].toInt()
            if (m.groupValues[2] in clock.to) ClockTime(if (h == 0) 23 else h - 1, 60 - mins) else ClockTime(h, mins)
        } ?: return null
        if (time.hour > 23 || time.minute > 59) return null
        return when {
            pm == null -> time
            time.hour > 12 -> if (pm == true) time else null
            else -> time.copy(pm = pm)
        }
    }

    /** "20 minutes", "an hour and a half", "half an hour", "90 seconds", "1 hour 15 minutes"; a bare number is minutes. */
    fun parseDurationSeconds(text: String): Long? {
        // normalize() turns punctuation into spaces; a decimal point ("1.5 hours") is kept.
        var t = " ${normalize(text.replace(Regex("(\\d)\\.(\\d)"), "$1point$2")).replace(Regex("(\\d)point(\\d)"), "$1.$2")} "
        val durations = values.durations
        // The language's phrases into numbers and units ("half an hour" is "0.5 hour"), in order.
        for ((pattern, replacement) in durations.rewrites) t = t.replace(Regex(pattern), replacement)
        t = t.trim()
        Regex("\\d+").matchEntire(t)?.let { return it.value.toLong() * 60 }
        var total = 0.0
        var found = false
        val unitWords = alt(durations.units.keys.sortedByDescending { it.length })
        for (m in Regex("(\\d+(?:\\.\\d+)?) ?($unitWords)\\b").findAll(t)) {
            val n = m.groupValues[1].toDouble()
            total += n * durations.units.getValue(m.groupValues[2])
            found = true
        }
        return if (found && total > 0) Math.round(total) else null
    }

    /** Every word for a day ("monday", "mondays", "mon", "weds"). */
    private val dayNames: Map<String, DayOfWeek> get() = values.days.byWord

    /**
     * Days an alarm repeats on: "daily", "every day", "weekdays", "weekends", or day names such as
     * "monday, wednesday". Null when nothing is recognised.
     */
    fun parseDays(text: String?): Set<DayOfWeek>? {
        val t = normalize(text ?: return null)
        val days = values.days
        if (t.isEmpty() || t in days.none) return null
        if (Regex("\\b(${alt(days.everyDay)})\\b").containsMatchIn(t)) return DayOfWeek.entries.toSet()
        val out = HashSet<DayOfWeek>()
        if (Regex(days.weekdaysPattern).containsMatchIn(t)) out += DayOfWeek.entries.take(5)
        if (Regex("\\b(${alt(days.weekends)})\\b").containsMatchIn(t)) out += setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY)
        val dayNames = dayNames
        for (w in t.split(' ')) dayNames[w]?.let { out += it }
        return out.takeIf { it.isNotEmpty() }
    }

    /** How to read an hour that could be morning or evening. */
    enum class Prefer {
        /** Alarms: "wake me at 7" is 7:00. */
        MORNING,

        /** Reminders: "remind me at 5" is the next 5 o'clock, so 17:00 when said at 10:00. */
        NEXT,
    }

    /**
     * The moment [time] next happens. [day] is "today", "tonight", "tomorrow", a day name ("monday"),
     * or a date ("2026-12-03"); null means the next time the clock shows it. Returns null when the
     * time cannot be understood or has already passed on the day asked for.
     */
    fun resolve(time: ClockTime, day: String?, now: ZonedDateTime, prefer: Prefer): ZonedDateTime? {
        val dayText = day?.let { normalize(it) }?.takeIf { it.isNotEmpty() && it != "null" }
        val days = values.days
        var t = time
        // "tomorrow morning", "tonight": the day word settles am or pm when the time did not.
        if (t.ambiguous && dayText != null) {
            if (Regex("\\b(${alt(days.morning)})\\b").containsMatchIn(dayText)) t = t.copy(pm = false)
            if (Regex("\\b(${alt(days.evening)})\\b").containsMatchIn(dayText)) t = t.copy(pm = true)
        }
        val candidates: List<LocalTime> = when {
            t.pm == true -> listOf(LocalTime.of(if (t.hour == 12) 12 else t.hour % 12 + 12, t.minute))
            t.pm == false -> listOf(LocalTime.of(if (t.hour == 12) 0 else t.hour, t.minute))
            !t.ambiguous -> listOf(LocalTime.of(t.hour, t.minute))
            prefer == Prefer.MORNING -> listOf(LocalTime.of(t.hour, t.minute))
            else -> listOf(LocalTime.of(t.hour % 12, t.minute), LocalTime.of(t.hour % 12 + 12, t.minute)).let { if (t.hour == 12) it.reversed() else it }
        }
        val today = now.toLocalDate()
        val date: LocalDate? = when {
            dayText == null -> null
            Regex("\\b(${alt(days.today)})\\b").containsMatchIn(dayText) -> today
            Regex("\\b(${alt(days.tomorrow)})\\b").containsMatchIn(dayText) -> today.plusDays(1)
            else -> {
                Regex("(\\d{4}) (\\d{1,2}) (\\d{1,2})").find(dayText)?.let { m ->
                    runCatching { LocalDate.of(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt()) }.getOrNull()
                } ?: dayText.split(' ').firstNotNullOfOrNull { dayNames[it] }?.let { dow ->
                    val ahead = (dow.value - today.dayOfWeek.value + 7) % 7
                    val first = today.plusDays(ahead.toLong())
                    // "on Monday" said on a Monday means today only if the time is still to come.
                    if (ahead == 0 && candidates.none { first.atTime(it).atZone(now.zone).isAfter(now) }) first.plusDays(7) else first
                } ?: return null
            }
        }
        if (date == null) {
            // The earliest candidate still to come, today or else tomorrow.
            val options = candidates.flatMap { c -> listOf(today.atTime(c), today.plusDays(1).atTime(c)) }
                .map { it.atZone(now.zone) }.filter { it.isAfter(now) }
            return options.minOrNull()
        }
        val pick = if (date == today || candidates.size == 1) {
            candidates.map { date.atTime(it).atZone(now.zone) }.filter { it.isAfter(now) }.minOrNull()
        } else {
            // A later day with an ambiguous hour: 7–11 is morning, 12 is noon, 1–6 afternoon or evening.
            val h = t.hour
            date.atTime(LocalTime.of(if (h in 1..6) h + 12 else h % 12 + if (h == 12) 12 else 0, t.minute)).atZone(now.zone)
        }
        return pick?.takeIf { it.isAfter(now) }
    }

    /** The first time after [after] that [hour]:[minute] falls on one of [days] (any day when empty). */
    fun nextOccurrence(hour: Int, minute: Int, days: Set<DayOfWeek>, after: ZonedDateTime): ZonedDateTime {
        var date = after.toLocalDate()
        repeat(8) {
            val at = date.atTime(hour, minute).atZone(after.zone)
            if (at.isAfter(after) && (days.isEmpty() || date.dayOfWeek in days)) return at
            date = date.plusDays(1)
        }
        return date.atTime(hour, minute).atZone(after.zone)
    }

    /** A time in a sentence, spoken and shown: "7:00", "18:30", or "7:00 AM" in 12-hour ([ClockFormat.time]). */
    fun hm(hour: Int, minute: Int): String = ClockFormat.current.time(hour, minute)

    fun hm(at: ZonedDateTime): String = hm(at.hour, at.minute)

    /** Whether [day], as said for an alarm or a reminder, was today: for "That time has already passed today." */
    fun saysToday(day: String?): Boolean = day != null && values.days.saidToday.any { it in day.lowercase() }

    /** "today", "tomorrow", "on Monday" (within a week), else "on 3 December". */
    fun dayPhrase(date: LocalDate, today: LocalDate): String {
        val ahead = ChronoUnit.DAYS.between(today, date)
        return when {
            ahead == 0L -> Say.Days.today()
            ahead == 1L -> Say.Days.tomorrow()
            ahead in 2..6 -> Say.Days.weekday(ClockFormat.current.weekday(date.dayOfWeek))
            else -> Say.Days.date(date.dayOfMonth, ClockFormat.current.month(date.month))
        }
    }

    /** "every day", "on weekdays", "at weekends", "on Mondays and Thursdays". */
    fun describeDays(days: Set<DayOfWeek>): String = when {
        days.size == 7 -> Say.Days.everyDay()
        days == DayOfWeek.entries.take(5).toSet() -> Say.Days.weekdays()
        days == setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY) -> Say.Days.weekends()
        else -> Say.Days.some(joinWords(days.sorted().map { Say.Days.plural(ClockFormat.current.weekday(it)) }))
    }

    /** "milk", "milk and eggs", "milk, eggs and bread". */
    fun joinWords(items: List<String>): String = when (items.size) {
        0 -> ""
        1 -> items[0]
        else -> Say.Lists.and(items.dropLast(1).joinToString(", "), items.last())
    }

    /** "Bedroom and Hall", "Bedroom and Hall and Kitchen": [items] joined by the word "and" alone, without commas. */
    fun joinAnd(items: List<String>): String = items.reduce { all, next -> Say.Lists.and(all, next) }

    /** "Floor Lamp or Bedside Lamp", "Kitchen, Hall or Bedroom". */
    fun joinOr(items: List<String>): String = when (items.size) {
        0 -> ""
        1 -> items[0]
        else -> Say.Lists.or(items.dropLast(1).joinToString(", "), items.last())
    }
}
