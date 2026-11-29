package dev.privateassistant.assistant

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SlotValuesTest {
    @Test
    fun percent() {
        assertEquals(40, SlotValues.percent("forty percent"))
        assertEquals(40, SlotValues.percent("40%"))
        assertEquals(25, SlotValues.percent("twenty five"))
        assertEquals(100, SlotValues.percent("a hundred percent"))
        assertEquals(100, SlotValues.percent("full brightness"))
        assertEquals(100, SlotValues.percent("max"))
        assertEquals(50, SlotValues.percent("half"))
        assertEquals(33, SlotValues.percent("a third"))
        assertEquals(25, SlotValues.percent("a quarter"))
        assertEquals(75, SlotValues.percent("three quarters"))
        assertEquals(10, SlotValues.percent("low"))
        assertEquals(1, SlotValues.percent("one . per cent !"))
        assertNull(SlotValues.percent("bright"))
        assertNull(SlotValues.percent("250"))
    }

    @Test
    fun steps() {
        assertEquals(25, SlotValues.step(null))
        assertEquals(10, SlotValues.step("a bit"))
        assertEquals(10, SlotValues.step("a little bit"))
        assertEquals(10, SlotValues.step("slightly"))
        assertEquals(40, SlotValues.step("a lot"))
        assertEquals(40, SlotValues.step("way"))
        assertEquals(20, SlotValues.step("by twenty percent"))
        assertEquals(25, SlotValues.step("some more"))
        assertEquals(5, SlotValues.count("by five"))
        assertEquals(3, SlotValues.count("three steps"))
        assertEquals(2, SlotValues.count("a bit"))
        assertNull(SlotValues.count("loudly"))
    }

    @Test
    fun durations() {
        assertEquals(300, SlotValues.seconds("5 minutes"))
        assertEquals(600, SlotValues.seconds("ten minute"))
        assertEquals(5400, SlotValues.seconds("an hour and a half"))
        assertEquals(1800, SlotValues.seconds("half an hour"))
        assertEquals(1800, SlotValues.seconds("a half hour"))
        assertEquals(900, SlotValues.seconds("a quarter of an hour"))
        assertEquals(9000, SlotValues.seconds("two and a half hours"))
        assertEquals(4500, SlotValues.seconds("1 hour 15 minutes"))
        assertEquals(5400, SlotValues.seconds("one hour and thirty minutes"))
        assertEquals(90, SlotValues.seconds("a minute and a half"))
        assertEquals(90, SlotValues.seconds("ninety seconds"))
        assertEquals(45, SlotValues.seconds("forty five secs"))
        assertEquals(150, SlotValues.seconds("2 minutes and 30 seconds"))
        assertEquals(120, SlotValues.seconds("a couple of minutes"))
        assertEquals(30, SlotValues.seconds("half a minute"))
        assertEquals(60, SlotValues.seconds("a minute"))
        assertEquals(7200, SlotValues.seconds("2 hrs"))
        assertNull(SlotValues.seconds("an hour 15"))
        assertNull(SlotValues.seconds("soon"))
    }

    @Test
    fun tonesColoursAndDays() {
        assertEquals("warm", SlotValues.whiteTone("warm white"))
        assertEquals("warm", SlotValues.whiteTone("warmer"))
        assertEquals("warm", SlotValues.whiteTone("candle"))
        assertEquals("warm", SlotValues.whiteTone("soft white"))
        assertEquals("neutral", SlotValues.whiteTone("neutral"))
        assertEquals("cool", SlotValues.whiteTone("a cooler white"))
        assertEquals("cool", SlotValues.whiteTone("cold"))
        assertEquals("daylight", SlotValues.whiteTone("daylight"))
        assertNull(SlotValues.whiteTone("cosy"))
        assertEquals("warm", SlotValues.whiteTone("candle white"))
        assertEquals("warm", SlotValues.whiteTone("candlelight"))
        assertEquals("warm", SlotValues.whiteTone("warm white light please"))
        assertEquals("neutral", SlotValues.whiteTone("neutral white"))
        assertEquals("cool", SlotValues.whiteTone("cold white"))
        assertEquals("daylight", SlotValues.whiteTone("daylight white"))
        assertNull(SlotValues.whiteTone("soft"))
        assertNull(SlotValues.whiteTone("white"))
        assertNull(SlotValues.whiteTone("the light"))
        assertEquals("blue", SlotValues.color("blue"))
        assertEquals("violet", SlotValues.color("the violet colour"))
        assertEquals("white", SlotValues.color("white"))
        assertNull(SlotValues.color("warm white"))
        assertNull(SlotValues.color("mauve"))
        assertEquals("tomorrow", SlotValues.day("tomorrow morning"))
        assertEquals("today", SlotValues.day("tonight"))
        assertNull(SlotValues.day("on monday"))
    }

    /** For the alarm and reminder intents being added: "seven thirty" → 07:30. */
    @Test
    fun clockTimes() {
        assertEquals("07:30", SlotValues.clockTime("seven thirty"))
        assertEquals("19:30", SlotValues.clockTime("7:30 pm"))
        assertEquals("06:30", SlotValues.clockTime("half past six"))
        assertEquals("07:45", SlotValues.clockTime("quarter to eight"))
        assertEquals("18:00", SlotValues.clockTime("six o'clock in the evening"))
        assertEquals("07:05", SlotValues.clockTime("seven oh five"))
        assertEquals("00:15", SlotValues.clockTime("12:15 am"))
        assertEquals("07:30", SlotValues.clockTime("730"))
        assertNull(SlotValues.clockTime("soon"))
        assertNull(SlotValues.clockTime("25:00"))
    }

    @Test
    fun snoozeMinutesListNamesAndDays() {
        assertEquals(5, SlotValues.minutes("five"))
        assertEquals(5, SlotValues.minutes("5 minutes"))
        assertEquals(10, SlotValues.minutes("ten mins"))
        assertEquals(30, SlotValues.minutes("half an hour"))
        assertNull(SlotValues.minutes("a bit"))
        assertNull(SlotValues.minutes("two hours"))
        assertNull(SlotValues.minutes("90 seconds"))
        assertEquals("shopping", SlotValues.listName("shopping"))
        assertEquals("shopping", SlotValues.listName("grocery"))
        assertEquals("todo", SlotValues.listName("to-do"))
        assertEquals("todo", SlotValues.listName("to do"))
        assertEquals("todo", SlotValues.listName("tasks"))
        assertEquals("todo", SlotValues.listName("jobs"))
        assertEquals("todo", SlotValues.listName("the chores list"))
        assertEquals("todo", SlotValues.listName("my task list"))
        assertEquals("shopping", SlotValues.listName("the list"))
        assertNull(SlotValues.listName("packing"))
        assertNull(SlotValues.listName("christmas"))
        assertTrue(SlotValues.isSpokenDay("tomorrow morning"))
        assertTrue(SlotValues.isSpokenDay("this afternoon"))
        assertTrue(SlotValues.isSpokenDay("tonight"))
        assertTrue(SlotValues.isSpokenDay("friday"))
        assertTrue(SlotValues.isSpokenDay("tomorrow's"))
        assertFalse(SlotValues.isSpokenDay("next week"))
        assertFalse(SlotValues.isSpokenDay("weekdays"))
        assertFalse(SlotValues.isSpokenDay("in the morning"))
    }
}
