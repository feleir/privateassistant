package dev.privateassistant.core

import kotlinx.coroutines.test.runTest
import java.time.LocalDateTime
import java.time.LocalTime
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Settings → Your home → Units and clock: one formatter for every clock on screen and every time the tablet says. */
class ClockFormatTest {
    private val h24 = ClockFormat(ClockStyle.H24)
    private val h12 = ClockFormat(ClockStyle.H12)
    private val saved = ClockFormat.current

    @AfterTest
    fun restore() {
        ClockFormat.current = saved
    }

    @Test
    fun keysAreStableAndLikeTheTabletIsTheDefault() {
        assertEquals(listOf("tablet", "24", "12"), ClockStyle.entries.map { it.key })
        assertEquals(ClockStyle.TABLET, ClockStyle.DEFAULT)
        assertEquals(ClockStyle.H12, ClockStyle.fromKey("12"))
        assertEquals(ClockStyle.TABLET, ClockStyle.fromKey(null))
        assertEquals(ClockStyle.TABLET, ClockStyle.fromKey("nonsense"))
    }

    @Test
    fun aClockOnScreenIs24HourWithALeadingZeroOr12HourWithAMarker() {
        assertEquals("07:05", h24.clock(LocalTime.of(7, 5)))
        assertEquals("19:05", h24.clock(LocalTime.of(19, 5)))
        assertEquals("00:00", h24.clock(LocalTime.MIDNIGHT))
        assertEquals("7:05 PM", h12.clock(LocalTime.of(19, 5)))
        assertEquals("12:00 AM", h12.clock(LocalTime.MIDNIGHT))
        assertEquals("12:30 PM", h12.clock(LocalTime.of(12, 30)))
        assertEquals("07:00", h24.clock(7, 0))
        assertEquals("07:05:09", h24.clockWithSeconds(LocalTime.of(7, 5, 9)))
        assertEquals("7:05:09 PM", h12.clockWithSeconds(LocalTime.of(19, 5, 9)))
    }

    @Test
    fun theBigClocksGetTheirMarkerApart() {
        assertEquals("19:05" to null, h24.clockParts(LocalTime.of(19, 5)))
        assertEquals("7:05" to "PM", h12.clockParts(LocalTime.of(19, 5)))
        assertEquals("12:00" to "AM", h12.clockParts(LocalTime.MIDNIGHT))
    }

    @Test
    fun aTimeInASentenceHasNoLeadingZero() {
        assertEquals("7:00", h24.time(7, 0))
        assertEquals("18:30", h24.time(18, 30))
        assertEquals("7:00 AM", h12.time(7, 0))
        assertEquals("6:30 PM", h12.time(18, 30))
        assertEquals("12:00 PM", h12.time(12, 0))
        assertEquals("12:15 AM", h12.time(0, 15))
    }

    @Test
    fun daysWithTimesAndHoursOnTheirOwn() {
        val at = LocalDateTime.of(2026, 11, 23, 7, 0)
        assertEquals("Mon 07:00", h24.dayAndClock(at))
        assertEquals("Mon 7:00 AM", h12.dayAndClock(at))
        assertEquals("Mon 23 Nov, 07:00", h24.dateAndClock(at))
        assertEquals("Mon 23 Nov, 7:00 AM", h12.dateAndClock(at))
        assertEquals("07", h24.hour(7))
        assertEquals("19", h24.hour(19))
        assertEquals("7 AM", h12.hour(7))
        assertEquals("12 PM", h12.hour(12))
        assertEquals("12 AM", h12.hour(0))
    }

    @Test
    fun likeTheTabletAsksTheTabletEachTime() {
        var tablet24 = true
        val format = ClockFormat(ClockStyle.TABLET, tabletUses24Hour = { tablet24 })
        assertTrue(format.uses24Hour)
        assertEquals("19:05", format.time(19, 5))
        tablet24 = false
        assertFalse(format.uses24Hour)
        assertEquals("7:05 PM", format.time(19, 5))
        // The chosen styles ignore the tablet.
        assertTrue(ClockFormat(ClockStyle.H24, tabletUses24Hour = { false }).uses24Hour)
        assertFalse(ClockFormat(ClockStyle.H12, tabletUses24Hour = { true }).uses24Hour)
    }

    @Test
    fun withoutATabletTheDefaultIs24Hour() {
        // On the JVM there is no Android to ask: the default formatter reads as 24-hour, as the app always did.
        assertTrue(ClockFormat().uses24Hour)
        assertNull(ClockFormat().clockParts(LocalTime.NOON).second)
    }

    @Test
    fun theSpokenTimeFollowsTheChoice() = runTest {
        val at = { LocalDateTime.of(2026, 11, 23, 19, 5) }
        assertEquals("It's 19:05.", TimeTool({ h24 }, at).invoke(jsonArgs()).message)
        assertEquals("It's 7:05 PM.", TimeTool({ h12 }, at).invoke(jsonArgs()).message)
        assertEquals("It's 7:05 PM.", TimeTool({ ClockFormat(ClockStyle.TABLET, tabletUses24Hour = { false }) }, at).invoke(jsonArgs()).message)
        // By default it reads the app's current choice.
        ClockFormat.current = h12
        assertEquals("It's 7:05 PM.", TimeTool(now = at).invoke(jsonArgs()).message)
        ClockFormat.current = h24
        assertEquals("It's 19:05.", TimeTool(now = at).invoke(jsonArgs()).message)
    }

    @Test
    fun sentencesAndRoutineTextFollowTheCurrentChoice() {
        ClockFormat.current = h12
        assertEquals("7:00 AM", ClockWords.hm(7, 0))
        assertEquals("Do Not Disturb until 6:30 AM", RoutineText.step(RoutineSteps.doNotDisturb(6, 30)))
        assertEquals("Weekdays at 7:00 AM", RoutineText.trigger(RoutineTrigger.AtTime(7, 0, RoutineTrigger.WEEKDAYS)))
        ClockFormat.current = h24
        assertEquals("7:00", ClockWords.hm(7, 0))
        assertEquals("Do Not Disturb until 06:30", RoutineText.step(RoutineSteps.doNotDisturb(6, 30)))
        assertEquals("Weekdays at 07:00", RoutineText.trigger(RoutineTrigger.AtTime(7, 0, RoutineTrigger.WEEKDAYS)))
    }
}
