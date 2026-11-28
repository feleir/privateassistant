package dev.privateassistant.core

import dev.privateassistant.core.i18n.Say
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime
import java.time.format.TextStyle
import java.time.temporal.ChronoUnit
import java.util.Locale

/** A clock time as it was said: [hour] 0–23, or 1–12 with or without [pm]. */
data class ClockTime(val hour: Int, val minute: Int, val pm: Boolean? = null) {
    /** True when "7" could be 7:00 or 19:00. */
    val ambiguous: Boolean get() = pm == null && hour in 1..12
}

/**
 * Converts values a language model (or the touch UI) has already picked out of a request into
 * times and durations: "seven thirty pm" → 19:30, "in 20 minutes" → 1200 s, "weekdays" → Mon–Fri.
 * These functions never decide what a sentence means; they only convert one value.
 */
object ClockWords {
    private val units = mapOf(
        "zero" to 0, "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5, "six" to 6, "seven" to 7,
        "eight" to 8, "nine" to 9, "ten" to 10, "eleven" to 11, "twelve" to 12, "thirteen" to 13, "fourteen" to 14,
        "fifteen" to 15, "sixteen" to 16, "seventeen" to 17, "eighteen" to 18, "nineteen" to 19,
    )
    private val tens = mapOf("twenty" to 20, "thirty" to 30, "forty" to 40, "fifty" to 50)

    /** Lowercase, punctuation to spaces, number words to digits ("twenty five" → "25", "six oh five" → "6 05"). */
    fun normalize(text: String): String {
        var t = Text.fold(text)
            .replace(Regex("\\b([ap])\\.? ?m\\b\\.?"), "$1m")
            .replace("o'clock", " ").replace("oclock", " ").replace("o clock", " ")
            .replace(Regex("[^\\p{L}0-9 ]"), " ")
            .replace(Regex("(\\d)(am|pm)\\b"), "$1 $2")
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
        t = t.replace(Regex("\\b(?:oh|o) (\\d)\\b"), "0$1")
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
        take("am|in the morning|this morning|morning", false)
        take("pm|in the afternoon|this afternoon|afternoon|in the evening|this evening|evening|tonight|at night|night", true)
        take("at|for|around|about|by", null)
        t = t.trim().replace(Regex("\\s+"), " ")
        when (t) {
            "noon", "midday", "12 noon" -> return ClockTime(12, 0, true)
            "midnight", "12 midnight" -> return ClockTime(0, 0, false)
        }
        val time = Regex("(\\d{1,2})(?: (\\d{2}))?").matchEntire(t)?.let { m ->
            ClockTime(m.groupValues[1].toInt(), m.groupValues[2].toIntOrNull() ?: 0)
        } ?: Regex("(\\d{1,2})(\\d{2})").matchEntire(t)?.let { m ->
            ClockTime(m.groupValues[1].toInt(), m.groupValues[2].toInt())
        } ?: Regex("(half|quarter|\\d{1,2})(?: minutes?)? (past|after|to) (\\d{1,2})").matchEntire(t)?.let { m ->
            val mins = when (m.groupValues[1]) {
                "half" -> 30
                "quarter" -> 15
                else -> m.groupValues[1].toInt()
            }
            val h = m.groupValues[3].toInt()
            if (m.groupValues[2] == "to") ClockTime(if (h == 0) 23 else h - 1, 60 - mins) else ClockTime(h, mins)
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
        t = t.replace(" in ", " ")
            .replace(Regex(" half an? (hour|minute)"), " 0.5 $1")
            .replace(Regex(" (?:a )?quarter of an hour"), " 15 minutes")
            .replace(Regex(" an? (hour|minute|second)"), " 1 $1")
            .replace(Regex(" (\\d+) and a half (hour|minute)s?"), " $1.5 $2")
            .replace(Regex(" (\\d+) (hour|minute)s? and a half"), " $1.5 $2")
        t = t.trim()
        Regex("\\d+").matchEntire(t)?.let { return it.value.toLong() * 60 }
        var total = 0.0
        var found = false
        for (m in Regex("(\\d+(?:\\.\\d+)?) ?(hours?|hrs?|h|minutes?|mins?|m|seconds?|secs?|s)\\b").findAll(t)) {
            val n = m.groupValues[1].toDouble()
            total += n * when (m.groupValues[2].first()) {
                'h' -> 3600
                'm' -> 60
                else -> 1
            }
            found = true
        }
        return if (found && total > 0) Math.round(total) else null
    }

    private val dayNames: Map<String, DayOfWeek> = DayOfWeek.entries.flatMap { d ->
        val full = d.getDisplayName(TextStyle.FULL, Locale.ENGLISH).lowercase()
        listOf(full to d, full + "s" to d, full.take(3) to d)
    }.toMap() + mapOf("tues" to DayOfWeek.TUESDAY, "weds" to DayOfWeek.WEDNESDAY, "thur" to DayOfWeek.THURSDAY, "thurs" to DayOfWeek.THURSDAY)

    /**
     * Days an alarm repeats on: "daily", "every day", "weekdays", "weekends", or day names such as
     * "monday, wednesday". Null when nothing is recognised.
     */
    fun parseDays(text: String?): Set<DayOfWeek>? {
        val t = normalize(text ?: return null)
        if (t.isEmpty() || t in setOf("no", "none", "once", "never", "false")) return null
        if (Regex("\\b(daily|every day|everyday|each day|all days|every morning)\\b").containsMatchIn(t)) return DayOfWeek.entries.toSet()
        val out = HashSet<DayOfWeek>()
        if (Regex("\\bweekdays?\\b|\\bworkdays?\\b|monday to friday|mon to fri").containsMatchIn(t)) out += DayOfWeek.entries.take(5)
        if (Regex("\\bweekends?\\b").containsMatchIn(t)) out += setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY)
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
        var t = time
        // "tomorrow morning", "tonight": the day word settles am or pm when the time did not.
        if (t.ambiguous && dayText != null) {
            if (Regex("\\b(morning)\\b").containsMatchIn(dayText)) t = t.copy(pm = false)
            if (Regex("\\b(tonight|evening|night|afternoon)\\b").containsMatchIn(dayText)) t = t.copy(pm = true)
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
            Regex("\\b(today|tonight|this)\\b").containsMatchIn(dayText) -> today
            Regex("\\btomorrow\\b").containsMatchIn(dayText) -> today.plusDays(1)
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

    /** "today", "tomorrow", "on Monday" (within a week), else "on 3 December". */
    fun dayPhrase(date: LocalDate, today: LocalDate): String {
        val ahead = ChronoUnit.DAYS.between(today, date)
        return when {
            ahead == 0L -> Say.Days.today()
            ahead == 1L -> Say.Days.tomorrow()
            ahead in 2..6 -> Say.Days.weekday(date.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.ENGLISH))
            else -> Say.Days.date(date.dayOfMonth, date.month.getDisplayName(TextStyle.FULL, Locale.ENGLISH))
        }
    }

    /** "every day", "on weekdays", "at weekends", "on Mondays and Thursdays". */
    fun describeDays(days: Set<DayOfWeek>): String = when {
        days.size == 7 -> Say.Days.everyDay()
        days == DayOfWeek.entries.take(5).toSet() -> Say.Days.weekdays()
        days == setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY) -> Say.Days.weekends()
        else -> Say.Days.some(joinWords(days.sorted().map { Say.Days.plural(it.getDisplayName(TextStyle.FULL, Locale.ENGLISH)) }))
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
