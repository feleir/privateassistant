package dev.privateassistant.core

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class TimeAndListsTest {
    private val zone = ZoneId.of("Europe/Madrid")

    /** Monday 23 November 2026, 10:00 in Madrid. */
    private val start = ZonedDateTime.of(2026, 11, 23, 10, 0, 0, 0, zone)

    private fun at(h: Int, m: Int = 0, plusDays: Long = 0) = start.toLocalDate().plusDays(plusDays).atTime(h, m).atZone(zone)

    @Test
    fun clockTimesAreParsed() {
        fun t(s: String) = ClockWords.parseTime(s)
        assertEquals(ClockTime(7, 0), t("7"))
        assertEquals(ClockTime(7, 0), t("seven"))
        assertEquals(ClockTime(7, 0), t("at 7 o'clock"))
        assertEquals(ClockTime(6, 30, false), t("6:30 am"))
        assertEquals(ClockTime(6, 30, false), t("6.30 a.m."))
        assertEquals(ClockTime(7, 30, true), t("seven thirty pm"))
        assertEquals(ClockTime(7, 0, false), t("7am"))
        assertEquals(ClockTime(18, 45), t("18:45"))
        assertEquals(ClockTime(6, 5), t("six oh five"))
        assertEquals(ClockTime(6, 30), t("half past six"))
        assertEquals(ClockTime(7, 45), t("quarter to eight"))
        assertEquals(ClockTime(12, 0, true), t("noon"))
        assertEquals(ClockTime(0, 0, false), t("midnight"))
        assertEquals(ClockTime(7, 0, true), t("7 in the evening"))
        assertEquals(ClockTime(7, 30), t("0730"))
        assertNull(t("later"))
        assertNull(t("25:00"))
        assertNull(t("19 am"))
    }

    @Test
    fun durationsAreParsed() {
        fun d(s: String) = ClockWords.parseDurationSeconds(s)
        assertEquals(1200, d("20 minutes"))
        assertEquals(1200, d("in twenty minutes"))
        assertEquals(5400, d("an hour and a half"))
        assertEquals(1800, d("half an hour"))
        assertEquals(4500, d("1 hour 15 minutes"))
        assertEquals(90, d("90 seconds"))
        assertEquals(9000, d("2 and a half hours"))
        assertEquals(600, d("10"))
        assertEquals(5400, d("1.5 hours"))
        assertNull(d("soon"))
    }

    @Test
    fun repeatDaysAreParsed() {
        assertEquals(DayOfWeek.entries.take(5).toSet(), ClockWords.parseDays("weekdays"))
        assertEquals(setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY), ClockWords.parseDays("at weekends"))
        assertEquals(7, ClockWords.parseDays("every day")?.size)
        assertEquals(setOf(DayOfWeek.MONDAY, DayOfWeek.THURSDAY), ClockWords.parseDays("Mondays, thursday"))
        assertNull(ClockWords.parseDays("once"))
        assertEquals("on weekdays", ClockWords.describeDays(DayOfWeek.entries.take(5).toSet()))
        assertEquals("on Mondays and Thursdays", ClockWords.describeDays(setOf(DayOfWeek.THURSDAY, DayOfWeek.MONDAY)))
    }

    @Test
    fun ambiguousHoursResolveSensibly() {
        fun r(time: String, day: String?, prefer: ClockWords.Prefer, now: ZonedDateTime = start) = ClockWords.resolve(ClockWords.parseTime(time)!!, day, now, prefer)
        // Alarms are mornings: "wake me at 7" said at 10:00 is 7:00 tomorrow.
        assertEquals(at(7, plusDays = 1), r("7", null, ClockWords.Prefer.MORNING))
        // Reminders are the next time the clock shows it: "at 5" said at 10:00 is 17:00 today.
        assertEquals(at(17), r("5", null, ClockWords.Prefer.NEXT))
        assertEquals(at(11), r("11", null, ClockWords.Prefer.NEXT))
        assertEquals(at(9, plusDays = 1), r("9", "tomorrow", ClockWords.Prefer.NEXT))
        assertEquals(at(17, plusDays = 1), r("5", "tomorrow", ClockWords.Prefer.NEXT))
        assertEquals(at(19), r("7", "tonight", ClockWords.Prefer.MORNING))
        assertEquals(at(8, plusDays = 1), r("8", "tomorrow morning", ClockWords.Prefer.NEXT))
        assertEquals(at(6, 30, plusDays = 4), r("6:30 am", "friday", ClockWords.Prefer.MORNING))
        // Monday at 9 said on Monday at 10:00 is next Monday.
        assertEquals(at(9, plusDays = 7), r("9 am", "monday", ClockWords.Prefer.MORNING))
        assertNull(r("8 am", "today", ClockWords.Prefer.NEXT))
        assertEquals(at(18, 30, plusDays = 10), r("18:30", "2026-12-03", ClockWords.Prefer.NEXT))
        assertEquals("tomorrow", ClockWords.dayPhrase(LocalDate.of(2026, 11, 24), start.toLocalDate()))
        assertEquals("on Friday", ClockWords.dayPhrase(LocalDate.of(2026, 11, 27), start.toLocalDate()))
        assertEquals("on 3 December", ClockWords.dayPhrase(LocalDate.of(2026, 12, 3), start.toLocalDate()))
    }

    private class World(val test: TestScope, val zone: ZoneId, val startMillis: Long) {
        val timerStore = MemoryTextStore()
        val agendaStore = MemoryTextStore()
        val clock = { startMillis + test.testScheduler.currentTime }
        fun agenda(): Agenda {
            val timers = TimerManager(test.backgroundScope, timerStore, clock)
            return Agenda(test.backgroundScope, timers, agendaStore, clock, { zone })
        }
    }

    @Test
    fun timersSurviveARestartAndRingLateOrAreReported() = runTest {
        val w = World(this, zone, start.toInstant().toEpochMilli())
        val first = w.agenda().also { it.start() }
        first.timers.start(60, "pasta")
        first.timers.start(3600, "bread")
        first.timers.start(7200)
        runCurrent()

        // The app dies; 30 minutes later it starts again.
        advanceTimeBy(1)
        var offset = 30 * 60_000L
        val clock = { w.clock() + offset }
        val second = Agenda(backgroundScope, TimerManager(backgroundScope, w.timerStore, clock), w.agendaStore, clock, { zone })
        val rang = ArrayList<Ringing>()
        backgroundScope.launch { second.started.collect { rang += it } }
        runCurrent()
        second.start()
        runCurrent()
        assertEquals(listOf("bread", null), second.timers.timers.value.map { it.label })
        assertEquals(listOf("Your pasta timer finished at 10:01."), second.notices.value.map { it.text })
        assertTrue(rang.isEmpty())

        // Restart 5 minutes after the bread timer ended: it still rings.
        offset = 65 * 60_000L
        val third = Agenda(backgroundScope, TimerManager(backgroundScope, w.timerStore, clock), w.agendaStore, clock, { zone })
        backgroundScope.launch { third.started.collect { rang += it } }
        runCurrent()
        third.start()
        runCurrent()
        assertEquals(listOf("Bread timer"), rang.map { it.title })
        assertEquals(listOf(RingKind.TIMER), third.ringing.value.map { it.kind })
        assertEquals(1, third.timers.timers.value.size)
        assertEquals("Your bread timer is done.", rang[0].spoken)
    }

    /**
     * The record found on the tablet on 27 November 2026: agenda.json still said a timer was ringing, two days after
     * it started (25 November, 21:46 in Madrid), though nothing was playing. The app had stopped while the timer rang;
     * every later start dropped the record from memory but never wrote the file again, so it stayed. A start must
     * clean it up without ringing, speaking or showing anything for it.
     */
    @Test
    fun aRingingRecordLeftFromDaysAgoIsClearedAtStartWithoutRinging() = runTest {
        val stale = """{"ringing":[{"kind":"TIMER","title":"Timer","atMillis":1795639583590,"startedAtMillis":1795639583624,"sourceId":1}]}"""
        val w = World(this, zone, ZonedDateTime.of(2026, 11, 27, 15, 0, 0, 0, zone).toInstant().toEpochMilli())
        w.agendaStore.text = stale
        val agenda = w.agenda()
        val rang = ArrayList<Ringing>()
        backgroundScope.launch { agenda.started.collect { rang += it } }
        runCurrent()
        agenda.start()
        runCurrent()
        assertTrue(rang.isEmpty())
        assertTrue(agenda.ringing.value.isEmpty())
        assertTrue(agenda.notices.value.isEmpty(), "a timer from two days ago is not worth a notice")
        assertFalse("ringing\":[{" in w.agendaStore.text.orEmpty(), "the stale record is still in the file: ${w.agendaStore.text}")
        // And the next start finds nothing to clean.
        val again = w.agenda().also { it.start() }
        runCurrent()
        assertTrue(again.ringing.value.isEmpty())
        assertTrue(again.notices.value.isEmpty())
    }

    /**
     * The app stops while a timer rings (Android killed it, or an update was installed) and starts again a minute later:
     * the timer does not ring again, the file no longer says it is ringing, and a notice says when it finished, as
     * when a timer rings out its limit with nobody there.
     */
    @Test
    fun aTimerRingingWhenTheAppStoppedIsClearedAndReportedNotRungAgain() = runTest {
        val w = World(this, zone, start.toInstant().toEpochMilli())
        val first = w.agenda().also { it.start() }
        first.timers.start(60, "pasta")
        advanceTimeBy(61_000)
        runCurrent()
        assertEquals(listOf("Pasta timer"), first.ringing.value.map { it.title })
        assertTrue("Pasta timer" in w.agendaStore.text.orEmpty())

        // The process dies here; a minute later the app starts again.
        val clock = { w.clock() + 60_000L }
        val second = Agenda(backgroundScope, TimerManager(backgroundScope, w.timerStore, clock), w.agendaStore, clock, { zone })
        val rang = ArrayList<Ringing>()
        backgroundScope.launch { second.started.collect { rang += it } }
        runCurrent()
        second.start()
        runCurrent()
        assertTrue(rang.isEmpty())
        assertTrue(second.ringing.value.isEmpty())
        assertEquals(listOf("Your pasta timer finished at 10:01."), second.notices.value.map { it.text })
        assertFalse("ringing\":[{" in w.agendaStore.text.orEmpty(), "still ringing in the file: ${w.agendaStore.text}")
    }

    /** Every way a ringing timer ends also ends it in the file: Stop, its ring limit, and "cancel the timer". */
    @Test
    fun aRingingTimerEndsInTheFileHoweverItIsStopped() = runTest {
        val w = World(this, zone, start.toInstant().toEpochMilli())
        val agenda = w.agenda().also { it.start() }
        fun stored() = w.agendaStore.text.orEmpty()

        // Nobody stops it: after the ring limit it is gone from memory and from the file.
        agenda.timers.start(30, "eggs")
        advanceTimeBy(31_000)
        runCurrent()
        assertEquals(1, agenda.ringing.value.size)
        advanceTimeBy(Agenda.RING_LIMIT_MILLIS + 2_000)
        runCurrent()
        assertTrue(agenda.ringing.value.isEmpty())
        assertFalse("Eggs timer" in stored().substringAfter("\"ringing\"", ""), stored())

        // Stopped on the screen or by "stop".
        agenda.timers.start(30, "rice")
        advanceTimeBy(31_000)
        runCurrent()
        assertTrue(agenda.stopRinging())
        assertFalse("\"ringing\"" in stored(), stored())

        // "Cancel the timer" while it rings stops it, rather than saying no timer is running and ringing on.
        agenda.timers.start(30, "bread")
        agenda.timers.start(600, "stew")
        advanceTimeBy(31_000)
        runCurrent()
        assertEquals(listOf("Bread timer"), agenda.ringing.value.map { it.title })
        val tool = TimerTool(agenda.timers, agenda)
        assertEquals("Timer stopped.", tool.invoke(jsonArgs("action" to "cancel")).message)
        assertTrue(agenda.ringing.value.isEmpty())
        assertFalse("\"ringing\"" in stored(), stored())
        // The stew timer still runs; a second "cancel" cancels it as before.
        assertEquals(listOf("stew"), agenda.timers.timers.value.map { it.label })
        assertEquals("Timer cancelled.", tool.invoke(jsonArgs("action" to "cancel")).message)
        assertEquals("There's no timer running.", tool.invoke(jsonArgs("action" to "cancel")).message)
    }

    @Test
    fun timerFiresOnWallClockWhenCheckedAfterSleep() = runTest {
        var wall = start.toInstant().toEpochMilli()
        val timers = TimerManager(backgroundScope) { wall }
        val fired = ArrayList<CountdownTimer>()
        backgroundScope.launch { timers.fired.collect { fired += it } }
        runCurrent()
        timers.start(600, "eggs")
        // The CPU slept: no coroutine time passed, but the wall clock moved on. The system alarm calls checkDue.
        wall += 601_000
        timers.checkDue()
        runCurrent()
        assertEquals(listOf("eggs"), fired.map { it.label })
        assertTrue(timers.timers.value.isEmpty())
    }

    @Test
    fun alarmsRingRepeatSnoozeAndStopThemselves() = runTest {
        val w = World(this, zone, start.toInstant().toEpochMilli())
        val agenda = w.agenda()
        val rang = ArrayList<Ringing>()
        backgroundScope.launch { agenda.started.collect { rang += it } }
        runCurrent()
        agenda.start()
        val tool = AlarmTool(agenda)
        assertEquals("Alarm set for 10:05 today.", tool.invoke(jsonArgs("action" to "set", "time" to "10:05")).message)
        assertEquals("Alarm set for 7:00 on weekdays.", tool.invoke(jsonArgs("action" to "set", "time" to "7", "repeat" to "weekdays")).message)
        assertEquals("You have 2 alarms: 10:05 today and 7:00 on weekdays.", tool.invoke(jsonArgs("action" to "list")).message)

        advanceTimeBy(5 * 60_000L + 1500)
        runCurrent()
        assertEquals(listOf(RingKind.ALARM), rang.map { it.kind })
        assertEquals("Snoozed until 10:15.", tool.invoke(jsonArgs("action" to "snooze")).message)
        assertTrue(agenda.ringing.value.isEmpty())
        assertEquals(2, agenda.alarms.value.size)

        advanceTimeBy(10 * 60_000L + 1500)
        runCurrent()
        assertEquals(2, rang.size)
        // Nobody stops it: it stops by itself.
        advanceTimeBy(Agenda.RING_LIMIT_MILLIS + 2000)
        runCurrent()
        assertTrue(agenda.ringing.value.isEmpty())
        assertEquals(listOf("7:00 on weekdays"), agenda.alarms.value.map { agenda.describe(it) })
        assertEquals(at(7, plusDays = 1).toInstant().toEpochMilli(), agenda.nextWakeMillis())

        assertEquals("Your alarm for 7:00 on weekdays is cancelled.", tool.invoke(jsonArgs("action" to "cancel", "time" to "7 am")).message)
        assertEquals("You have no alarms set.", tool.invoke(jsonArgs("action" to "list")).message)
        assertEquals("What time should the alarm be?", tool.invoke(jsonArgs("action" to "set")).message)
        assertEquals("Nothing is ringing.", tool.invoke(jsonArgs("action" to "stop")).message)
    }

    @Test
    fun alarmsPersistAndAMissedOneIsReported() = runTest {
        val w = World(this, zone, start.toInstant().toEpochMilli())
        val agenda = w.agenda().also { it.start() }
        AlarmTool(agenda).invoke(jsonArgs("action" to "set", "time" to "11", "label" to "gym"))
        AlarmTool(agenda).invoke(jsonArgs("action" to "set", "time" to "7", "day" to "friday"))
        // The tablet was off from 10:00 until 12:00.
        val clock = { w.clock() + 2 * 3600_000L }
        val again = Agenda(backgroundScope, TimerManager(backgroundScope, w.timerStore, clock), w.agendaStore, clock, { zone })
        again.start()
        runCurrent()
        assertEquals(listOf("Your 11:00 alarm went off while the tablet was not running."), again.notices.value.map { it.text })
        assertEquals(listOf("7:00 on Friday"), again.alarms.value.map { again.describe(it) })
        again.dismissNotice(again.notices.value[0].id)
        assertTrue(again.notices.value.isEmpty())
    }

    @Test
    fun aDeletedAlarmOrReminderCanBePutBack() = runTest {
        val w = World(this, zone, start.toInstant().toEpochMilli())
        val agenda = w.agenda()
        agenda.start()
        val weekdays = DayOfWeek.entries.take(5).toSet()
        val alarm = agenda.addAlarm(at(7), weekdays, "gym")
        val reminder = agenda.addReminder("call mum", at(17).toInstant().toEpochMilli())
        assertTrue(agenda.cancelAlarm(alarm.id))
        assertTrue(agenda.cancelReminder(reminder.id))
        agenda.restoreAlarm(alarm)
        agenda.restoreReminder(reminder)
        // The same alarm and reminder, not copies: same id, time, days and label.
        assertEquals(listOf(alarm), agenda.alarms.value)
        assertEquals(listOf(reminder), agenda.reminders.value)
        // Undo twice is harmless.
        agenda.restoreAlarm(alarm)
        assertEquals(1, agenda.alarms.value.size)
        // They survive a restart as well.
        val again = w.agenda().also { it.start() }
        assertEquals(listOf(alarm.id), again.alarms.value.map { it.id })
        assertEquals(listOf(reminder.id), again.reminders.value.map { it.id })
    }

    @Test
    fun remindersAreSetListedCancelledAndShown() = runTest {
        val w = World(this, zone, start.toInstant().toEpochMilli())
        val agenda = w.agenda()
        val rang = ArrayList<Ringing>()
        backgroundScope.launch { agenda.started.collect { rang += it } }
        runCurrent()
        agenda.start()
        val tool = ReminderTool(agenda)
        assertEquals("OK, I'll remind you at 17:00 to call your mum.", tool.invoke(jsonArgs("action" to "add", "time" to "5", "text" to "to call my mum")).message)
        assertEquals("OK, I'll remind you in 20 minutes to take the bread out.", tool.invoke(jsonArgs("action" to "add", "in" to "20 minutes", "text" to "take the bread out")).message)
        assertEquals("OK, I'll remind you tomorrow at 9:00 to book the dentist.", tool.invoke(jsonArgs("action" to "add", "time" to "9", "day" to "tomorrow", "text" to "book the dentist")).message)
        assertEquals("When should I remind you?", tool.invoke(jsonArgs("action" to "add", "text" to "x")).message)
        assertEquals(
            "You have 3 reminders: take the bread out at 10:20, call your mum at 17:00 and book the dentist tomorrow at 9:00.",
            tool.invoke(jsonArgs("action" to "list")).message,
        )
        assertEquals("Your reminder to call your mum is cancelled.", tool.invoke(jsonArgs("action" to "cancel", "about" to "mum")).message)
        assertFalse(tool.invoke(jsonArgs("action" to "cancel", "about" to "plumber")).ok)

        advanceTimeBy(20 * 60_000L + 1500)
        runCurrent()
        assertEquals("Reminder: take the bread out.", rang.single().spoken)
        // A reminder stays on screen until dismissed, long after timers would have stopped.
        advanceTimeBy(Agenda.RING_LIMIT_MILLIS * 3)
        runCurrent()
        assertEquals(listOf(RingKind.REMINDER), agenda.ringing.value.map { it.kind })
        assertEquals("Reminder dismissed.", tool.invoke(jsonArgs("action" to "cancel")).message)
        assertTrue(agenda.ringing.value.isEmpty())
    }

    @Test
    fun alarmsAndRemindersSayTheTimeAsTheClockShowsIt() = runTest {
        val saved = ClockFormat.current
        try {
            ClockFormat.current = ClockFormat(ClockStyle.H12)
            val w = World(this, zone, start.toInstant().toEpochMilli())
            val agenda = w.agenda().also { it.start() }
            val alarms = AlarmTool(agenda)
            assertEquals("Alarm set for 7:30 PM today.", alarms.invoke(jsonArgs("action" to "set", "time" to "19:30")).message)
            assertEquals("Alarm set for 6:00 AM on weekdays.", alarms.invoke(jsonArgs("action" to "set", "time" to "6 am", "repeat" to "weekdays")).message)
            assertEquals("You don't have an alarm at 9:00 AM.", alarms.invoke(jsonArgs("action" to "cancel", "time" to "9 am")).message)
            val reminders = ReminderTool(agenda)
            assertEquals("OK, I'll remind you at 5:00 PM to call your mum.", reminders.invoke(jsonArgs("action" to "add", "time" to "5", "text" to "to call my mum")).message)
            assertEquals("5:00 PM", agenda.at(at(17).toInstant().toEpochMilli()))
            ClockFormat.current = ClockFormat(ClockStyle.H24)
            assertEquals("You have 2 alarms: 19:30 today and 6:00 on weekdays.", alarms.invoke(jsonArgs("action" to "list")).message)
        } finally {
            ClockFormat.current = saved
        }
    }

    @Test
    fun listsAddRemoveReadClearAndPersist() = runTest {
        val store = MemoryTextStore()
        val book = ListBook(store)
        val tool = ListTool(book)
        suspend fun say(vararg a: Pair<String, Any?>) = tool.invoke(jsonArgs(*a)).message
        assertEquals("I've added milk to the shopping list.", say("action" to "add", "items" to "milk"))
        assertEquals("I've added eggs and bread to the shopping list.", say("action" to "add", "items" to "some eggs and bread"))
        assertEquals("I've added batteries to the shopping list. Milk is already on it.", say("action" to "add", "items" to "batteries, Milk"))
        assertEquals("On the shopping list: milk, eggs, bread and batteries.", say("action" to "read"))
        assertEquals("I've taken eggs off the shopping list.", say("action" to "remove", "items" to "egg"))
        assertEquals("Cheese isn't on the shopping list.", say("action" to "remove", "items" to "cheese"))
        assertEquals("I've added call the plumber and the electrician to the to-do list.", say("action" to "add", "list" to "to-do", "items" to "call the plumber and the electrician"))
        assertEquals(listOf("milk", "bread", "batteries"), ListBook(store).items(ListBook.SHOPPING).map { it.text })

        val (item, index) = assertNotNull(book.removeId(ListBook.SHOPPING, book.items(ListBook.SHOPPING)[1].id))
        assertEquals(listOf("milk", "batteries"), book.items(ListBook.SHOPPING).map { it.text })
        book.restore(ListBook.SHOPPING, item, index)
        assertEquals(listOf("milk", "bread", "batteries"), book.items(ListBook.SHOPPING).map { it.text })

        assertEquals("I've cleared the shopping list.", say("action" to "clear"))
        assertEquals("The shopping list is empty.", say("action" to "read", "list" to "shopping"))
        assertEquals("On the to-do list: call the plumber and the electrician.", say("action" to "read", "list" to "todo"))
        // No list named: an item only on the to-do list comes off that one.
        assertEquals("I've added fix the gate to the to-do list.", say("action" to "add", "list" to "todo", "items" to "fix the gate"))
        assertEquals("I've taken fix the gate off the to-do list.", say("action" to "remove", "items" to "fix the gate"))
        assertEquals("Fix the gate isn't on the shopping list.", say("action" to "remove", "items" to "fix the gate"))
        assertTrue(ListBook.same("Tomatoes", "a tomato"))
        assertTrue(ListBook.same("batteries", "Battery"))
    }
}
