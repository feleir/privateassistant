package dev.privateassistant.core

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * "On good night the tablet goes into Do Not Disturb, turns on some bedroom lights and slowly turns
 * off the rest": fades from the current level, "all lights except" targets, the Do Not Disturb step
 * and the new built-in Goodnight.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class GoodnightTest {
    private val caps = setOf(Capability.ON_OFF, Capability.DIM, Capability.COLOR_TEMP)

    private fun light(n: Int, name: String, room: String, level: Float?) =
        Device("c:unit:$n", name, DeviceKind.LIGHT, caps, DeviceState(on = level != null, level = level), room = room)

    private val bedroomGroup = Device("c:group:1", "Bedroom", DeviceKind.LIGHT_GROUP, caps, room = "Bedroom", memberIds = listOf("c:unit:1", "c:unit:2"))

    /** Bedroom: two lamps, off. Living Room: one at 60 %, one at 30 %. Kitchen: off. */
    private fun evening() = listOf(
        light(1, "Bedside Lamp", "Bedroom", null), light(2, "Bedroom Ceiling", "Bedroom", null),
        light(3, "Floor Lamp", "Living Room", 0.6f), light(4, "Sofa Light", "Living Room", 0.3f),
        light(5, "Kitchen Island", "Kitchen", null), bedroomGroup,
    )

    /** A driver that applies commands to its own state, like the lights reporting back. */
    private class SimDriver(list: List<Device>) : DeviceDriver {
        override val id = "c"
        override val devices = MutableStateFlow(list)
        override val status = MutableStateFlow(DriverStatus.CONNECTED)
        val log = ArrayList<Pair<String, Command>>()

        override suspend fun execute(deviceId: String, command: Command) {
            log += deviceId to command
            // A group command reaches its members, as on the real lights.
            val members = devices.value.firstOrNull { it.id == deviceId }?.memberIds.orEmpty()
            devices.update { all ->
                all.map { d ->
                    if (d.id != deviceId && d.id !in members) d else when (command) {
                        is Command.SetPower -> d.copy(state = d.state.copy(on = command.on))
                        is Command.SetLevel -> d.copy(state = d.state.copy(on = command.level > 0f, level = command.level.takeIf { it > 0f } ?: d.state.level))
                        else -> d
                    }
                }
            }
        }

        fun switchOffByHand(id: String) = devices.update { all -> all.map { if (it.id == id) it.copy(state = it.state.copy(on = false)) else it } }
        fun level(id: String) = devices.value.first { it.id == id }.state.let { if (it.on == true) Math.round((it.level ?: 1f) * 100) else 0 }
        fun on(id: String) = devices.value.first { it.id == id }.state.on == true
    }

    private class World(scope: TestScope, list: List<Device>, dnd: DoNotDisturbControl? = null) {
        val driver = SimDriver(list)
        val home = Home(scope.backgroundScope).also { it.addDriver(driver) }
        val tools = ToolRegistry(listOf(LightsTool(home), TvTool(home)))
        val engine = RoutineEngine(scope.backgroundScope, lightLevels = HomeLightLevels(home), doNotDisturb = dnd) { tools.invoke(it) }
    }

    private suspend fun World.ready() = home.devices.first { it.isNotEmpty() }

    /** Fades run in the background scope, which advanceUntilIdle does not wait for: let the clock run past any fade here. */
    private fun TestScope.finish() {
        advanceTimeBy(30 * 60_000L)
        runCurrent()
    }

    // --- "All lights except" -------------------------------------------------------------------

    @Test
    fun allLightsExceptLeavesOutRoomsGroupsAndLights() {
        val r = EntityResolver()
        val all = evening()
        fun ids(target: String?, vararg except: String) = r.resolveLights(target, all, except.toList())?.devices?.map { it.id }
        assertEquals(listOf("c:unit:3", "c:unit:4", "c:unit:5"), ids("all", "Bedroom"), "the Bedroom group's members are left out")
        assertEquals(listOf("c:unit:4", "c:unit:5"), ids("all", "Bedroom", "Floor Lamp"))
        assertEquals(listOf("c:unit:1", "c:unit:2", "c:unit:3", "c:unit:4", "c:unit:5"), ids("all", "Garage"), "an unknown name leaves nothing out")
        assertEquals(listOf("c:unit:3"), ids("Living Room", "Sofa Light"))
        assertEquals("all lights except Bedroom", r.resolveLights("all", all, listOf("Bedroom"))!!.label)
        // A room without a group of the same name is left out as a room.
        assertEquals(listOf("c:unit:1", "c:unit:2", "c:unit:5"), ids("all", "Living Room"))
        // A routine fades light by light, by id.
        assertEquals(listOf("c:unit:3"), ids("c:unit:3"))
    }

    @Test
    fun theLightsStepCanSwitchEverythingButTheBedroom() = runTest {
        val w = World(this, evening().map { if (it.kind == DeviceKind.LIGHT) it.copy(state = DeviceState(on = true, level = 0.5f)) else it })
        w.ready()
        val step = RoutineSteps.lights("all", on = false, except = listOf("Bedroom"))
        val result = w.tools.invoke(step.toCall())
        assertTrue(result.ok, result.message)
        assertEquals("All lights except Bedroom off.", result.message)
        assertTrue(w.driver.on("c:unit:1") && w.driver.on("c:unit:2"))
        assertFalse(w.driver.on("c:unit:3") || w.driver.on("c:unit:4") || w.driver.on("c:unit:5"))
        assertEquals("All lights except Bedroom off", RoutineText.step(step))
    }

    // --- Fading from the current level -----------------------------------------------------------

    @Test
    fun aFadeFromTheCurrentLevelNeverJumpsAndEndsWithTheLightsOff() = runTest {
        val w = World(this, evening())
        w.ready()
        val fade = RoutineStep.Fade("all", fromPercent = null, toPercent = 0, minutes = 5, except = listOf("Bedroom"))
        val run = w.engine.run(Routine("f", "Fade", steps = listOf(fade)))
        assertTrue(run.ok, run.summary)
        assertEquals("All lights except Bedroom fading off over 5 minutes.", run.summary)
        assertTrue(w.driver.log.isEmpty(), "nothing is set straight away: no jump to a starting level")

        advanceTimeBy(60_000)
        runCurrent()
        val floor = w.driver.level("c:unit:3")
        val sofa = w.driver.level("c:unit:4")
        assertTrue(floor in 40..55, "Floor Lamp a fifth of the way down from 60: $floor")
        assertTrue(sofa in 20..28, "Sofa Light a fifth of the way down from 30: $sofa")
        val levels = w.driver.log.filter { it.first == "c:unit:3" }.mapNotNull { (it.second as? Command.SetLevel)?.level }
        assertTrue(levels.zipWithNext().all { (a, b) -> b <= a }, "only ever down: $levels")

        advanceTimeBy(5 * 60_000L)
        finish()
        assertFalse(w.driver.on("c:unit:3"), "faded to 0 means off")
        assertFalse(w.driver.on("c:unit:4"))
        assertEquals(Command.SetPower(false), w.driver.log.last { it.first == "c:unit:3" }.second, "the last command switches it off")
        // Lights that were off were never touched, and the bedroom was left out.
        assertTrue(w.driver.log.none { it.first in setOf("c:unit:1", "c:unit:2", "c:unit:5", "c:group:1") }, "${w.driver.log}")
        assertEquals(0, w.engine.activeFades.value)
    }

    @Test
    fun aLightSwitchedOffByHandDuringTheFadeStaysOff() = runTest {
        val w = World(this, evening())
        w.ready()
        w.engine.run(Routine("f", "Fade", steps = listOf(RoutineStep.Fade("all", null, 0, 5))))
        advanceTimeBy(60_000)
        runCurrent()
        w.driver.switchOffByHand("c:unit:3")
        val before = w.driver.log.size
        finish()
        assertTrue(w.driver.log.drop(before).none { it.first == "c:unit:3" }, "left alone once switched off by hand")
        assertFalse(w.driver.on("c:unit:3"))
        assertFalse(w.driver.on("c:unit:4"), "the others still faded off")
    }

    @Test
    fun aLightThatOnlySwitchesIsSwitchedOffAtTheEnd() = runTest {
        val plain = Device("c:unit:9", "Porch", DeviceKind.LIGHT, setOf(Capability.ON_OFF), DeviceState(on = true), room = "Porch")
        val w = World(this, evening() + plain)
        w.ready()
        w.engine.run(Routine("f", "Fade", steps = listOf(RoutineStep.Fade("all", null, 0, 5, except = listOf("Bedroom")))))
        advanceTimeBy(2 * 60_000L)
        runCurrent()
        assertTrue(w.driver.on("c:unit:9"), "no level to step down, so it stays on during the fade")
        finish()
        assertFalse(w.driver.on("c:unit:9"), "and goes off with the others at the end")
        assertFalse(w.driver.on("c:unit:3"))
    }

    @Test
    fun aFadeFromTheCurrentLevelWithEverythingOffDoesNothing() = runTest {
        val w = World(this, evening().map { if (it.kind == DeviceKind.LIGHT) it.copy(state = DeviceState(on = false, level = 0.4f)) else it })
        w.ready()
        val run = w.engine.run(Routine("f", "Fade", steps = listOf(RoutineStep.Fade("all", null, 0, 5))))
        assertTrue(run.ok)
        assertEquals("All lights already off.", run.summary)
        finish()
        assertTrue(w.driver.log.isEmpty(), "a light that is off is never turned on to fade it out")
    }

    @Test
    fun aFixedStartFadeStillSetsItsFirstLevelAndHonoursExcept() = runTest {
        val w = World(this, evening())
        w.ready()
        w.engine.run(Routine("f", "Fade", steps = listOf(RoutineStep.Fade("all", fromPercent = 50, toPercent = 0, minutes = 1, except = listOf("Living Room", "Kitchen")))))
        runCurrent()
        assertEquals(50, w.driver.level("c:unit:1"), "an explicit start level is set at once, as before")
        assertEquals(60, w.driver.level("c:unit:3"), "the living room was left out")
        finish()
        assertFalse(w.driver.on("c:unit:1"), "to 0 ends off")
        assertEquals(Command.SetPower(false), w.driver.log.last { it.first == "c:unit:1" }.second)
    }

    @Test
    fun oldFadesAndStepsStillLoad() {
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val old = """{"type":"fade","target":"Bedroom","fromPercent":1,"toPercent":80,"minutes":15}"""
        assertEquals(RoutineStep.Fade("Bedroom", 1, 80, 15), json.decodeFromString(RoutineStep.serializer(), old))
        val dnd = RoutineSteps.doNotDisturb(6, 30)
        assertEquals(dnd, json.decodeFromString(RoutineStep.serializer(), json.encodeToString(RoutineStep.serializer(), dnd)))
        assertTrue("\"type\":\"dnd\"" in json.encodeToString(RoutineStep.serializer(), dnd))
    }

    // --- Do Not Disturb --------------------------------------------------------------------------

    private class FakeDnd(var granted: Boolean = true, var filter: DndFilter = DndFilter.ALL) : DndSystem {
        val sets = ArrayList<DndFilter>()
        override val accessGranted get() = granted
        override fun current() = filter
        override fun set(filter: DndFilter) {
            if (!granted) throw SecurityException("no access")
            sets += filter
            this.filter = filter
        }
    }

    private val madrid = ZoneId.of("Europe/Madrid")
    private fun at(time: String, date: String = "2026-11-25") = ZonedDateTime.of(LocalDateTime.parse("${date}T$time"), madrid)

    private class Keeper(val system: FakeDnd, val store: MemoryTextStore = MemoryTextStore(), start: ZonedDateTime) {
        var now: ZonedDateTime = start
        var alarm: Instant? = null
        val keeper = DoNotDisturbKeeper(system, store, schedule = { alarm = it }, now = { now })
    }

    @Test
    fun doNotDisturbGoesOnUntilTheMorningAndOffAtThatTime() {
        val k = Keeper(FakeDnd(), start = at("23:10"))
        val r = k.keeper.turnOn(7, 0)
        assertTrue(r.ok)
        assertEquals("Do Not Disturb until 7:00.", r.message)
        assertEquals(DndFilter.ALARMS, k.system.filter, "alarms and timers still ring")
        assertEquals(at("07:00", "2026-11-26").toInstant(), k.alarm, "the end is set as a system alarm")
        assertTrue(k.keeper.holding)

        k.now = at("07:00", "2026-11-26")
        k.keeper.onEndAlarm()
        assertEquals(DndFilter.ALL, k.system.filter)
        assertFalse(k.keeper.holding)
        assertNull(k.alarm)
    }

    @Test
    fun withoutAccessTheStepSaysWhatToDo() {
        val k = Keeper(FakeDnd(granted = false), start = at("23:10"))
        val r = k.keeper.turnOn(7, 0)
        assertFalse(r.ok)
        assertTrue("Do Not Disturb access" in r.message && "Status" in r.message, r.message)
        assertTrue(k.system.sets.isEmpty())
        assertNull(k.alarm)
        assertFalse(k.keeper.accessGranted)
    }

    @Test
    fun anAlarmRingingOrGoodMorningEndsItEarly() = runTest {
        val k = Keeper(FakeDnd(), start = at("23:10"))
        k.keeper.turnOn(7, 0)
        k.now = at("06:30", "2026-11-26")
        k.keeper.onAlarmRang()
        assertEquals(DndFilter.ALL, k.system.filter, "the household's 06:30 alarm ends the night")
        assertNull(k.alarm)

        // Good morning carries a "Turn off Do Not Disturb" step.
        k.keeper.turnOn(7, 0)
        assertEquals(DndFilter.ALARMS, k.system.filter)
        val engine = RoutineEngine(backgroundScope, doNotDisturb = k.keeper) { ToolResult(true, "Kitchen at 60 percent.") }
        val morning = BuiltInRoutines.defaults().first { it.id == BuiltInRoutines.GOOD_MORNING }
        assertTrue(morning.steps.contains(RoutineSteps.doNotDisturbOff()), "Good morning ends Do Not Disturb by default")
        val run = engine.run(morning)
        assertTrue(run.ok, run.summary)
        assertEquals(DndFilter.ALL, k.system.filter)
        assertEquals("Good morning: kitchen at 60 percent, Do Not Disturb off.", run.summary)
    }

    @Test
    fun aChangeMadeByHandIsNeverUndone() {
        val k = Keeper(FakeDnd(), start = at("23:10"))
        k.keeper.turnOn(7, 0)
        k.system.filter = DndFilter.PRIORITY // changed in the tablet's quick settings
        k.now = at("07:00", "2026-11-26")
        k.keeper.onEndAlarm()
        assertEquals(DndFilter.PRIORITY, k.system.filter, "left as the household set it")
        assertFalse(k.keeper.holding)

        // Already on by hand before Goodnight: not taken over, so the morning does not switch it off.
        val own = Keeper(FakeDnd(filter = DndFilter.PRIORITY), start = at("23:10"))
        assertTrue(own.keeper.turnOn(7, 0).ok)
        assertEquals(DndFilter.PRIORITY, own.system.filter)
        assertFalse(own.keeper.holding)
        assertEquals("Do Not Disturb was turned on by hand, so it stays on.", own.keeper.turnOff().message)
        assertEquals(DndFilter.PRIORITY, own.system.filter)
    }

    @Test
    fun aRestartRearmsTheEndOrEndsAnOverdueNight() {
        val store = MemoryTextStore()
        val first = Keeper(FakeDnd(), store, at("23:10"))
        first.keeper.turnOn(7, 0)

        // The tablet restarts at 02:00: a new process, the same file; the boot receiver reschedules.
        val after = Keeper(first.system, store, at("02:00", "2026-11-26"))
        assertNull(after.alarm)
        after.keeper.reschedule()
        assertEquals(at("07:00", "2026-11-26").toInstant(), after.alarm)
        assertTrue(after.keeper.holding)

        // Off all night and back at 08:15: the night is over, so it ends at once.
        val late = Keeper(first.system, store, at("08:15", "2026-11-26"))
        late.keeper.reschedule()
        assertEquals(DndFilter.ALL, first.system.filter)
        assertFalse(late.keeper.holding)
        assertNull(late.alarm)
    }

    @Test
    fun saidTwiceItKeepsOneEnd() {
        val k = Keeper(FakeDnd(), start = at("23:10"))
        k.keeper.turnOn(7, 0)
        k.now = at("23:40")
        assertTrue(k.keeper.turnOn(6, 30).ok)
        assertEquals(at("06:30", "2026-11-26").toInstant(), k.alarm)
        assertEquals(listOf(DndFilter.ALARMS), k.system.sets, "set once")
        assertTrue(k.keeper.holding)
    }

    // --- The built-in Goodnight ------------------------------------------------------------------

    @Test
    fun goodnightIsDoNotDisturbBedroomLightsAndTheRestFadingOff() {
        val r = BuiltInRoutines.forRooms(listOf("Living Room", "Main Bedroom", "Kitchen")).first()
        assertEquals(BuiltInRoutines.GOODNIGHT, r.id)
        assertEquals(
            listOf(
                RoutineSteps.doNotDisturb(7, 0),
                RoutineSteps.lights("Main Bedroom", on = true, brightness = 20, white = "warm"),
                RoutineStep.Fade("all", fromPercent = null, toPercent = 0, minutes = 5, except = listOf("Main Bedroom")),
                RoutineSteps.tvOff(),
            ),
            r.steps,
        )
        assertEquals(
            listOf("Do Not Disturb until 07:00", "Main Bedroom on, 20%, warm", "Fade all lights except Main Bedroom from current level to off over 5 min", "TV off"),
            r.steps.map(RoutineText::step),
        )
        // A home without a bedroom: everything fades.
        val none = BuiltInRoutines.forRooms(listOf("Kitchen")).first()
        assertEquals(listOf(RoutineSteps.doNotDisturb(7, 0), RoutineStep.Fade("all", null, 0, 5), RoutineSteps.tvOff()), none.steps)
    }

    @Test
    fun goodnightSaysWhatItDidInOneSentence() = runTest {
        val k = Keeper(FakeDnd(), start = at("23:10"))
        val w = World(this, evening(), dnd = k.keeper)
        w.home.addDriver(object : DeviceDriver {
            override val id = "tv"
            override val devices = MutableStateFlow(listOf(Device("tv:1", "TV", DeviceKind.TV, setOf(Capability.MEDIA_REMOTE), DeviceState(on = true))))
            override val status = MutableStateFlow(DriverStatus.CONNECTED)
            override suspend fun execute(deviceId: String, command: Command) {}
        })
        w.ready()
        val goodnight = BuiltInRoutines.forRooms(listOf("Bedroom", "Living Room", "Kitchen")).first()
        val run = w.engine.run(goodnight)
        assertEquals("Goodnight: Do Not Disturb until 7:00, bedroom at 20 percent, other lights fading off over 5 minutes, TV off.", run.summary)
        assertTrue(w.driver.on("c:unit:1") && w.driver.on("c:unit:2"), "bedroom lamps on")
        finish()
        assertTrue(w.driver.on("c:unit:1") && w.driver.on("c:unit:2"), "and still on after the fade")
        assertFalse(w.driver.on("c:unit:3") || w.driver.on("c:unit:4"))

        // Without Do Not Disturb access the rest still runs and the summary says what to do.
        k.system.granted = false
        k.system.filter = DndFilter.ALL
        k.store.text = null
        val denied = w.engine.run(goodnight)
        assertFalse(denied.ok)
        assertTrue(denied.summary.startsWith("Goodnight done, except: "), denied.summary)
        assertTrue("Do Not Disturb access" in denied.summary, denied.summary)
    }

    @Test
    fun anUntouchedOldGoodnightIsUpgradedAndAnEditedOneIsNot() {
        val old = BuiltInRoutines.v1Goodnight()
        assertEquals(BuiltInRoutines.defaults().first(), BuiltInRoutines.upgradeV1(old))
        val off = old.copy(enabled = false)
        assertEquals(BuiltInRoutines.defaults().first().copy(enabled = false), BuiltInRoutines.upgradeV1(off), "switching it off is not an edit of what it does")
        val edited = old.copy(phrases = listOf("night night"))
        assertEquals(edited, BuiltInRoutines.upgradeV1(edited))
        val moreSteps = old.copy(steps = old.steps + RoutineSteps.scene("Night"))
        assertEquals(moreSteps, BuiltInRoutines.upgradeV1(moreSteps))

        val morning = BuiltInRoutines.v1GoodMorning("Kitchen Area")
        val upgraded = BuiltInRoutines.upgradeV1(morning)
        assertEquals(listOf(RoutineSteps.lights("Kitchen Area", on = true, brightness = 60, white = "neutral"), RoutineSteps.doNotDisturbOff()), upgraded.steps)
        val custom = Routine("mine", "Goodnight", steps = listOf(RoutineSteps.allLightsOff()))
        assertEquals(custom, BuiltInRoutines.upgradeV1(custom))
    }

    @Test
    fun doNotDisturbStepsReadPlainly() {
        assertEquals("Do Not Disturb until 06:30", RoutineText.step(RoutineSteps.doNotDisturb(6, 30)))
        assertEquals("Turn off Do Not Disturb", RoutineText.step(RoutineSteps.doNotDisturbOff()))
        assertEquals("Fade Living Room from current level to 20% over 10 min", RoutineText.step(RoutineStep.Fade("Living Room", null, 20, 10)))
    }

    @Test
    fun withoutAKeeperTheStepIsSkippedSilently() = runTest {
        val engine = RoutineEngine(backgroundScope) { ToolResult(true, "TV off.") }
        val run = engine.run(Routine("g", "Goodnight", steps = listOf(RoutineSteps.doNotDisturb(7, 0), RoutineSteps.tvOff())))
        assertEquals("TV off.", run.summary)
        assertNotNull(run.results.first().second.takeIf { it.notApplicable })
    }
}
