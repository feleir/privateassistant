package dev.privateassistant.core

import dev.privateassistant.core.i18n.LanguagePack
import dev.privateassistant.core.i18n.Languages
import dev.privateassistant.core.i18n.Words
import java.text.DecimalFormatSymbols
import java.time.DayOfWeek
import java.time.LocalTime
import java.time.Month
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.time.temporal.TemporalAccessor
import java.util.Locale

/**
 * Settings → Your home → Units and clock: 24-hour or 12-hour, or whatever the tablet itself uses ([TABLET], the default). Stored by
 * [key] (`AppSettings.clockFormat`), so the keys never change.
 */
enum class ClockStyle(val key: String) {
    /** Follows Android's own 24-hour switch (`DateFormat.is24HourFormat`), asked each time a time is written. */
    TABLET("tablet"),
    H24("24"),
    H12("12"),
    ;

    companion object {
        val DEFAULT = TABLET
        fun fromKey(key: String?): ClockStyle = entries.firstOrNull { it.key == key } ?: DEFAULT
    }
}

/**
 * The one place a clock time, a date, a weekday or month name, or a decimal becomes text: every clock and date on
 * screen, the spoken time and date ([TimeTool]), the times and days in sentences about alarms, reminders, routines and
 * Do Not Disturb ([ClockWords.hm], [ClockWords.dayPhrase], [RoutineText]), and the decimals in replies (the kitchen's
 * amounts). Nothing else formats a time of day, a date or a decimal for a person to read or hear.
 *
 * Two forms of a time, the same in 12-hour: [clock] for a clock on screen ("07:05", "7:05 PM") and [time] for a time in
 * a sentence ("7:05", "7:05 PM"), which drops the 24-hour leading zero so a voice says "seven", not "oh seven".
 *
 * [tabletUses24Hour] answers for [ClockStyle.TABLET]: on the tablet it asks Android; on the JVM, where there is no
 * Android, it is whatever a test passes, and 24-hour by default. [pack] is the household's language
 * (docs/ADDING-A-LANGUAGE.md §2.1, the word tables): its [locale] writes the am/pm marker, the day and month names and the decimal separator,
 * and its `values.json` holds the date patterns ([dev.privateassistant.core.i18n.DatePatterns]). English writes
 * exactly what the app always wrote.
 */
class ClockFormat(
    val style: ClockStyle = ClockStyle.DEFAULT,
    private val tabletUses24Hour: () -> Boolean = { true },
    val pack: LanguagePack = Languages.current,
) {
    /** The pack's locale, for every name and number written here. */
    val locale: Locale get() = pack.locale

    /** True when times read 24-hour: the chosen style, or for [ClockStyle.TABLET] the tablet's switch right now. */
    val uses24Hour: Boolean
        get() = when (style) {
            ClockStyle.TABLET -> tabletUses24Hour()
            ClockStyle.H24 -> true
            ClockStyle.H12 -> false
        }

    private fun pattern(p: String) = DateTimeFormatter.ofPattern(p, locale)
    private val clock24 = pattern("HH:mm")
    private val time24 = pattern("H:mm")
    private val time12 = pattern("h:mm a")
    private val clock24s = pattern("HH:mm:ss")
    private val time12s = pattern("h:mm:ss a")
    private val digits12 = pattern("h:mm")
    private val marker = pattern("a")
    private val hour24 = pattern("HH")
    private val hour12 = pattern("h a")
    private val dates = Words.of(pack).values.dates
    private val weekday = pattern(dates.weekdayShort)
    private val weekdayDate = pattern(dates.weekdayDate)
    private val longDate = pattern(dates.long)
    private val shortDate = pattern(dates.short)
    private val monthDay = pattern(dates.monthDay)
    private val decimalSeparator = DecimalFormatSymbols.getInstance(locale).decimalSeparator

    /** A clock on screen: "07:05" or "7:05 PM". [at] is anything with an hour and a minute (a LocalDateTime, a ZonedDateTime …). */
    fun clock(at: TemporalAccessor): String = (if (uses24Hour) clock24 else time12).format(at)

    fun clock(hour: Int, minute: Int): String = clock(LocalTime.of(hour, minute))

    /** With seconds, for a log of events: "07:05:09" or "7:05:09 PM". */
    fun clockWithSeconds(at: TemporalAccessor): String = (if (uses24Hour) clock24s else time12s).format(at)

    /**
     * The big clocks: the digits and the am/pm marker apart, so the marker can be drawn smaller beside them.
     * ("19:05", null) in 24-hour, ("7:05", "PM") in 12-hour.
     */
    fun clockParts(at: TemporalAccessor): Pair<String, String?> =
        if (uses24Hour) clock24.format(at) to null else digits12.format(at) to marker.format(at)

    /** A time in a sentence, spoken or shown: "7:05", "18:30", or "7:05 AM", "6:30 PM". */
    fun time(at: TemporalAccessor): String = (if (uses24Hour) time24 else time12).format(at)

    fun time(hour: Int, minute: Int): String = time(LocalTime.of(hour, minute))

    /** A weekday and a clock time, as in "Next: Mon 07:00" ("Mon 7:00 AM"). */
    fun dayAndClock(at: TemporalAccessor): String = weekday.format(at) + " " + clock(at)

    /** A short date and a clock time, as in the list of what it heard: "Mon 23 Nov, 07:00" ("Mon 23 Nov, 7:00 AM"). */
    fun dateAndClock(at: TemporalAccessor): String = weekdayDate.format(at) + ", " + clock(at)

    /** The date on Home and the ambient screen: "Saturday 28 November". */
    fun longDate(at: TemporalAccessor): String = longDate.format(at)

    /** A recent day, short: "27 Nov". */
    fun shortDate(at: TemporalAccessor): String = shortDate.format(at)

    /** The month and the day, as said after the weekday: "November 28". */
    fun monthDay(at: TemporalAccessor): String = monthDay.format(at)

    /** A weekday's name: "Monday"; [short], "Mon" (the alarm's day chips). */
    fun weekday(day: DayOfWeek, short: Boolean = false): String = day.getDisplayName(if (short) TextStyle.SHORT else TextStyle.FULL, locale)

    /** A month's name: "December". */
    fun month(month: Month): String = month.getDisplayName(TextStyle.FULL, locale)

    /**
     * [plain], a number written with a point ("1.5", "0.87"), with the language's decimal separator instead ("1,5" in
     * Spanish). English keeps the point.
     */
    fun decimal(plain: String): String = if (decimalSeparator == '.') plain else plain.replace('.', decimalSeparator)

    /** An hour on its own, for the hour steppers: "07", "19", or "7 AM", "7 PM". [hour] is 0–23. */
    fun hour(hour: Int): String {
        val at = LocalTime.of(hour.coerceIn(0, 23), 0)
        return if (uses24Hour) hour24.format(at) else hour12.format(at)
    }

    companion object {
        /**
         * The household's choice, for everything that writes a time. The app sets it from Settings (AppGraph); a JVM
         * test that changes it puts it back. Starts as "Like the tablet" with no tablet to ask, so 24-hour.
         */
        @Volatile
        var current: ClockFormat = ClockFormat()
    }
}
