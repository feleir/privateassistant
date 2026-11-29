package dev.privateassistant.core

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class RoutinesTest {
    private val madrid = ZoneId.of("Europe/Madrid")

    private fun at(date: String, time: String, zone: ZoneId = madrid) = ZonedDateTime.of(LocalDateTime.parse("${date}T$time"), zone)

    private val noSun: (LocalDate) -> SunTimes? = { null }

    @Test
    fun routineNamesSurviveTheToolDescriptionEvenWithACommaOrABackslash() {
        val names = listOf("Goodnight", "Lights, then music", "Back\\slash", "Trailing,", "Mr. T.")
        val description = "Run one of the household's routines." + RunRoutineTool.describe(names)
        assertEquals(names, RunRoutineTool.namesIn(description))
        // A name with neither is written as it is, so the description of an ordinary home is the same as before.
        assertEquals(" Routines: Goodnight, Good morning.", RunRoutineTool.describe(listOf("Goodnight", "Good morning")))
        assertEquals(" Routines: Lights\\, then music.", RunRoutineTool.describe(listOf("Lights, then music")))
        assertEquals("", RunRoutineTool.describe(emptyList()))
        assertEquals(emptyList(), RunRoutineTool.namesIn("Run one of the household's routines, a saved list of actions such as Goodnight."))
    }

    /** The registry's specs are read when asked, so the routines tool's description names the routines as they are now. */
    @Test
    fun theRegistryNamesTheRoutinesAsTheyAreNow() = runTest {
        var routines = listOf(Routine("a", "Goodnight"))
        val engine = RoutineEngine(backgroundScope) { ToolResult(true, "") }
        val tools = ToolRegistry(listOf(RunRoutineTool(engine) { routines }))
        fun names() = RunRoutineTool.namesIn(tools.specs.single { it.name == RunRoutineTool.NAME }.description)
        assertEquals(listOf("Goodnight"), names())
        routines = listOf(Routine("a", "Lights out"), Routine("b", "Film night"))
        assertEquals(listOf("Lights out", "Film night"), names())
        routines = emptyList()
        assertEquals(emptyList(), names())
    }

    @Test
    fun routinesSurviveAJsonRoundTrip() {
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val all = BuiltInRoutines.defaults() + Routine(
            "x", "Movie time", listOf("movie time"), listOf(RoutineSteps.scene("Movie Night")),
            listOf(RoutineTrigger.WallSwitch(12, "Hall switch", 2, RoutineTrigger.LONG_PRESS)),
        )
        val text = json.encodeToString(kotlinx.serialization.builtins.ListSerializer(Routine.serializer()), all)
        assertEquals(all, json.decodeFromString(kotlinx.serialization.builtins.ListSerializer(Routine.serializer()), text))
        assertTrue("\"type\":\"fade\"" in text && "\"type\":\"switch\"" in text)
    }

    @Test
    fun builtInsAreGoodnightOnAndTheRestOff() {
        val r = BuiltInRoutines.forRooms(listOf("Living Room", "Main Bedroom", "Kitchen"))
        assertEquals(listOf("Goodnight", "Good morning", "Lights at sunset", "Wake-up light"), r.map { it.name })
        assertEquals(listOf(true, false, false, false), r.map { it.enabled })
        assertEquals("Main Bedroom", (r[3].steps.single() as RoutineStep.Fade).target)
        assertEquals("Kitchen", r[1].steps.first().let { (it as RoutineStep.Tool).args.str("target") })
        assertEquals(15, r[3].leadMinutes)
        assertEquals("Weekdays at 07:00 (starts 06:45)", RoutineText.triggers(r[3]))
        assertEquals("At sunset", RoutineText.triggers(r[2]))
        assertEquals("Voice only", RoutineText.triggers(r[0]))
        assertEquals(
            listOf("Do Not Disturb until 07:00", "Main Bedroom on, 20%, warm", "Fade all lights except Main Bedroom from current level to off over 5 min", "TV off"),
            r[0].steps.map(RoutineText::step),
        )
        assertEquals(listOf("Kitchen on, 60%, neutral", "Turn off Do Not Disturb"), r[1].steps.map(RoutineText::step))
        assertEquals("This room on", RoutineText.step(r[2].steps.single()))
    }

    @Test
    fun phraseLookupIsExactAndOnlyForEnabledRoutines() {
        val routines = BuiltInRoutines.defaults()
        assertEquals("Goodnight", RoutineDirectory.callForPhrase("Good night!", routines)?.args?.str("name"))
        assertEquals("Goodnight", RoutineDirectory.callForPhrase("  goodnight. ", routines)?.args?.str("name"))
        assertNull(RoutineDirectory.callForPhrase("goodnight everyone", routines), "only the exact phrase")
        assertNull(RoutineDirectory.callForPhrase("good morning", routines), "Good morning is off by default")
        val on = routines.map { if (it.builtIn == BuiltInRoutines.GOOD_MORNING) it.copy(enabled = true) else it }
        assertEquals("Good morning", RoutineDirectory.callForPhrase("Good morning.", on)?.args?.str("name"))
        assertEquals("Wake-up light", RoutineDirectory.find("the wake up light routine", routines)?.name)
        assertEquals("Goodnight", RoutineDirectory.find("good night", routines)?.name)
        assertEquals("Wake-up light", RoutineDirectory.find("the wake up routine", routines)?.name)
        assertEquals("Lights at sunset", RoutineDirectory.find("sunset", routines)?.name)
        assertEquals("Lights at sunset", RoutineDirectory.find("sunset lights", routines)?.name)
        assertEquals("Good morning", RoutineDirectory.find("the morning routine", routines)?.name)
        assertNull(RoutineDirectory.find("party", routines))
    }

    private class Recorder {
        val calls = ArrayList<ToolCall>()
        var failTv = false
        suspend fun invoke(call: ToolCall): ToolResult {
            calls += call
            return when {
                call.name == TvTool.NAME && failTv -> ToolResult(false, "No TV is set up yet.")
                call.name == TvTool.NAME -> ToolResult(true, "TV off.")
                call.name == LightsTool.NAME && call.args.str("brightness") != null -> ToolResult(true, "${call.args.str("target")} at ${call.args.str("brightness")} percent.")
                else -> ToolResult(true, "All lights off.")
            }
        }
    }

    @Test
    fun stepsForDevicesTheHomeDoesNotHaveAreSkippedSilently() {
        val goodnight = Routine("g", "Goodnight", steps = listOf(RoutineStep.Tool("control_lights"), RoutineStep.Tool("control_tv")))
        val lightsOff = RoutineStep.Tool("control_lights") to ToolResult(true, "All lights off.")
        val noTv = RoutineStep.Tool("control_tv") to ToolResult(false, "No TV is set up yet.", notApplicable = true)
        assertEquals("All lights off.", RoutineEngine.summarize(goodnight, listOf(lightsOff, noTv)))
        assertEquals("Goodnight done.", RoutineEngine.summarize(goodnight, listOf(noTv)))
    }

    @Test
    fun runningReportsOneSummaryAndAFailingStepDoesNotStopTheRest() = runTest {
        val rec = Recorder()
        val engine = RoutineEngine(backgroundScope) { rec.invoke(it) }
        val goodnight = BuiltInRoutines.v1Goodnight()
        assertEquals("Goodnight: all lights off, TV off.", engine.run(goodnight).summary)

        rec.failTv = true
        val failing = goodnight.copy(steps = listOf(RoutineSteps.tvOff(), RoutineSteps.allLightsOff()))
        val run = engine.run(failing)
        assertEquals(listOf(TvTool.NAME, LightsTool.NAME), rec.calls.takeLast(2).map { it.name }, "the step after the failure still ran")
        assertEquals("Goodnight done, except: No TV is set up yet.", run.summary)
        assertFalse(run.ok)
        assertTrue(run.anyOk)

        val long = goodnight.copy(steps = List(5) { RoutineSteps.allLightsOff() })
        assertEquals("Goodnight done.", engine.run(long).summary)
        val loop = goodnight.copy(steps = listOf(RoutineStep.Tool(RunRoutineTool.NAME, jsonArgs("name" to "Goodnight"))))
        assertEquals("Goodnight didn't work. A routine can't start another routine.", engine.run(loop).summary)
    }

    @Test
    fun aFadeStepsTheBrightnessOverTimeAndStopsWhenSwitchedOff() = runTest {
        val rec = Recorder()
        var off = false
        val engine = RoutineEngine(backgroundScope, isOff = { off }) { rec.invoke(it) }
        val wake = BuiltInRoutines.defaults().last()
        val run = engine.run(wake)
        assertEquals("Bedroom fading up to 80 percent over 15 minutes.", run.summary)
        assertEquals("1", rec.calls.single().args.str("brightness"), "the first level is set straight away")
        runCurrent()
        assertEquals(1, engine.activeFades.value)
        advanceTimeBy(Duration.ofMinutes(15).toMillis() + 1)
        val levels = rec.calls.map { it.args.int("brightness")!! }
        assertEquals(80, levels.last())
        assertEquals(61, levels.size, "60 steps of 15 s after the first level")
        assertTrue(levels.zipWithNext().all { (a, b) -> b >= a })
        runCurrent()
        assertEquals(0, engine.activeFades.value)

        rec.calls.clear()
        engine.run(wake)
        advanceTimeBy(60_000)
        off = true
        advanceUntilIdle()
        assertTrue(rec.calls.size in 3..6, "stopped once the lights were switched off: ${rec.calls.size}")
    }

    @Test
    fun fadePlanArithmetic() {
        assertEquals(listOf(0L to 50), FadePlan.of(10, 50, 0, 15_000))
        assertEquals(emptyList(), FadePlan.of(30, 30, 5, 15_000))
        val down = FadePlan.of(80, 20, 1, 15_000)
        assertEquals(4, down.size)
        assertEquals(listOf(65, 50, 35, 20), down.map { it.second })
        assertEquals(15_000L, down.first().first)
        // Short spans step one percent at a time rather than faster than needed.
        assertEquals(5, FadePlan.of(1, 6, 10, 15_000).size)
    }

    @Test
    fun timeTriggersHonourDaysAndTheFadeLead() {
        val wake = BuiltInRoutines.defaults().last().copy(enabled = true)
        val trigger = wake.triggers.single()
        // Monday 23 November 2026, 06:00: today, 06:45 so the fade ends at 07:00.
        assertEquals(at("2026-11-23", "06:45"), RoutineSchedule.nextFire(wake, trigger, at("2026-11-23", "06:00"), noSun))
        // Just after the start: tomorrow.
        assertEquals(at("2026-11-24", "06:45"), RoutineSchedule.nextFire(wake, trigger, at("2026-11-23", "06:45:30"), noSun))
        // Friday evening: Monday, the weekend is skipped.
        assertEquals(at("2026-11-30", "06:45"), RoutineSchedule.nextFire(wake, trigger, at("2026-11-27", "20:00"), noSun))
        // A lead that crosses midnight starts the previous evening.
        val early = wake.copy(triggers = listOf(RoutineTrigger.AtTime(0, 5, RoutineTrigger.EVERY_DAY)))
        assertEquals(at("2026-11-23", "23:50"), RoutineSchedule.nextFire(early, early.triggers.single(), at("2026-11-23", "12:00"), noSun))
        assertNull(RoutineSchedule.nextFire(wake, RoutineTrigger.AtTime(7, 0, emptySet()), at("2026-11-23", "06:00"), noSun))
    }

    @Test
    fun timeTriggersAcrossADaylightSavingChange() {
        val r = Routine("r", "R", triggers = listOf(RoutineTrigger.AtTime(2, 30)))
        // 29 March 2026: clocks in Madrid jump from 02:00 to 03:00, so 02:30 does not exist and becomes 03:30.
        val next = RoutineSchedule.nextFire(r, r.triggers.single(), at("2026-03-29", "01:00"), noSun)!!
        assertEquals(LocalDateTime.parse("2026-03-29T03:30"), next.toLocalDateTime())
    }

    @Test
    fun sunTriggersUseTheForecastOrTheCalculation() {
        val sunset = Routine("s", "Sunset", triggers = listOf(RoutineTrigger.Sun(SunEvent.SUNSET, -30)))
        val forecast = listOf(WeatherDay(LocalDate.of(2026, 11, 23), 5.0, 12.0, 0, 0, LocalDateTime.parse("2026-11-23T08:10"), LocalDateTime.parse("2026-11-23T17:52")))
        val sun = { d: LocalDate -> RoutineSchedule.sunTimes(d, forecast, 40.4168, -3.7038, madrid) }
        val today = RoutineSchedule.nextFire(sunset, sunset.triggers.single(), at("2026-11-23", "12:00"), sun)
        assertEquals(at("2026-11-23", "17:22"), today)
        // Tomorrow is not in the forecast: calculated for Madrid, about 17:51.
        val tomorrow = RoutineSchedule.nextFire(sunset, sunset.triggers.single(), at("2026-11-23", "18:00"), sun)!!
        assertEquals(LocalDate.of(2026, 11, 24), tomorrow.toLocalDate())
        assertTrue(abs(Duration.between(at("2026-11-24", "17:21"), tomorrow).toMinutes()) <= 3, "$tomorrow")
        // Without a forecast or a location, a sun trigger cannot be scheduled.
        assertNull(RoutineSchedule.nextFire(sunset, sunset.triggers.single(), at("2026-11-23", "12:00")) { d -> RoutineSchedule.sunTimes(d, emptyList(), null, null, madrid) })
    }

    @Test
    fun sunCalculatorMatchesPublishedTimes() {
        // London, 21 June 2024: sunrise 04:43, sunset 21:21 (BST).
        val london = SunCalculator.sunTimes(LocalDate.of(2024, 6, 21), 51.5074, -0.1278, ZoneId.of("Europe/London"))
        assertTrue(abs(Duration.between(LocalDateTime.parse("2024-06-21T04:43"), london.sunrise).toMinutes()) <= 2, "${london.sunrise}")
        assertTrue(abs(Duration.between(LocalDateTime.parse("2024-06-21T21:21"), london.sunset).toMinutes()) <= 2, "${london.sunset}")
        // Tromsø in December: the sun does not rise.
        assertNull(SunCalculator.sunTimes(LocalDate.of(2024, 12, 21), 69.65, 18.96, ZoneId.of("Europe/Oslo")).sunrise)
    }

    @Test
    fun theNextAlarmGroupsRoutinesDueTogetherAndSkipsDisabledOnes() {
        val a = Routine("a", "A", triggers = listOf(RoutineTrigger.AtTime(7, 0)))
        val b = Routine("b", "B", triggers = listOf(RoutineTrigger.AtTime(7, 0), RoutineTrigger.AtTime(22, 0)))
        val c = Routine("c", "C", triggers = listOf(RoutineTrigger.AtTime(6, 0)), enabled = false)
        val d = Routine("d", "D", triggers = listOf(RoutineTrigger.WallSwitch(1, "S", 1)))
        val alarm = RoutineSchedule.next(listOf(a, b, c, d), at("2026-11-23", "05:00"), noSun)
        assertNotNull(alarm)
        assertEquals(at("2026-11-23", "07:00").toInstant(), alarm.at)
        assertEquals(listOf("a", "b"), alarm.routineIds)
        assertNull(RoutineSchedule.next(listOf(c, d), at("2026-11-23", "05:00"), noSun))
    }

    @Test
    fun staleAlarmsAreNotRun() {
        val due = Instant.parse("2026-11-23T06:45:00Z")
        assertTrue(RoutineSchedule.isFresh(due, due.plusSeconds(30)))
        assertTrue(RoutineSchedule.isFresh(due, due.plusSeconds(9 * 60)))
        assertFalse(RoutineSchedule.isFresh(due, due.plus(Duration.ofHours(3))), "the tablet was off: skip")
        assertFalse(RoutineSchedule.isFresh(due, due.minus(Duration.ofMinutes(30))), "far too early")
    }

    @Test
    fun wallSwitchTriggersMatchUnitButtonAndAction() {
        val t = RoutineTrigger.WallSwitch(7, "Hall", 2)
        assertTrue(t.matches(7, 2, "release"))
        assertFalse(t.matches(7, 2, "hold"))
        assertFalse(t.matches(7, 1, "release"))
        assertEquals("Hall, button 2, short press", RoutineText.trigger(t))
    }
}
