package dev.privateassistant.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The English results of the spoken words the language pack holds for core's matching (values.json: `slots.todo_lists`,
 * `item_joins`, `item_articles`, `item_plurals`, `colors`, `whites`; `names.routine_*`, `tv_app_filler`;
 * `reminders.generic_alarm_labels`). Written before those words moved out of the code, so the move is checked to
 * change nothing.
 */
class SpokenWordsTest {
    @Test
    fun listNamesAreToDoOrShopping() {
        for (name in listOf("to-do", "todo list", "To Do", "tasks", "task list", "jobs", "chores", "To-do list")) {
            assertEquals(ListBook.TODO, ListBook.listKey(name), name)
        }
        for (name in listOf(null, "", "shopping", "groceries", "packing", "the to-do", "job", "chore", "my tasks")) {
            assertEquals(ListBook.SHOPPING, ListBook.listKey(name), "$name")
        }
    }

    @Test
    fun shoppingItemsAreSplitAndCleaned() {
        assertEquals(listOf("eggs", "bread", "milk"), ListBook.splitItems("eggs, bread and milk", ListBook.SHOPPING))
        assertEquals(listOf("milk", "eggs", "butter", "jam"), ListBook.splitItems("some milk; an eggs plus the butter & more jam", ListBook.SHOPPING))
        assertEquals(listOf("apples", "Bananas"), ListBook.splitItems("  An   apples and The Bananas ", ListBook.SHOPPING))
        // Only one leading article goes; "and" inside a word does not split it.
        assertEquals(listOf("the eggs", "candy", "brandy"), ListBook.splitItems("also the eggs, candy, brandy", ListBook.SHOPPING))
        assertEquals(listOf("anchovies"), ListBook.splitItems("a anchovies", ListBook.SHOPPING))
        assertEquals(listOf("call the plumber and the electrician"), ListBook.splitItems("call the plumber and the electrician", ListBook.TODO))
        assertEquals(listOf("plumber and electrician"), ListBook.splitItems("the plumber and electrician", ListBook.TODO))
        assertEquals(emptyList(), ListBook.splitItems(" , and ", ListBook.SHOPPING))
    }

    @Test
    fun sameItemIgnoresCaseArticlesAndAPlural() {
        assertTrue(ListBook.same("Eggs", "an egg"))
        assertTrue(ListBook.same("Tomatoes", "a tomato"))
        assertTrue(ListBook.same("batteries", "Battery"))
        assertTrue(ListBook.same("ties", "tie"))
        assertTrue(ListBook.same("Crème fraîche", "creme fraiche"))
        assertTrue(ListBook.same("green beans", "the green bean"))
        assertTrue(ListBook.same("bus", "bu"))
        assertFalse(ListBook.same("glass", "glas"))
        assertFalse(ListBook.same("pies", "py"))
        assertTrue(ListBook.same("toes", "to"))
        assertFalse(ListBook.same("toes", "toe"))
        assertFalse(ListBook.same("milk", "more milk tea"))
        assertTrue(ListBook.same("more milk", "milk"))
        assertFalse(ListBook.same("as", "a"))
    }

    private val routines = BuiltInRoutines.defaults() + Routine("movie", "Movie", phrases = listOf("movie time")) +
        Routine("my-evening", "My evening")

    private fun find(spoken: String) = RoutineDirectory.find(spoken, routines)?.name

    @Test
    fun routinesAreFoundByNameWithoutTheirFiller() {
        assertEquals("Movie", find("the movie routine"))
        assertEquals("Movie", find("movie"))
        assertEquals("Movie", find("  The Movie Routine "))
        assertEquals("Movie", find("movie time"))
        assertEquals("Movie", find("our movie routine"))
        assertEquals("Wake-up light", find("the wake up routine"))
        assertEquals("Good morning", find("the morning routine"))
        assertEquals("Good morning", find("my morning routine"))
        assertEquals("My evening", find("my evening"))
        assertEquals("My evening", find("the evening routine"))
        assertEquals("Goodnight", find("goodnight routine"))
        assertNull(find("routine"))
        assertNull(find("the routine"))
        assertNull(find("the"))
        assertNull(find("party"))
    }

    @Test
    fun tvAppsAreMatchedWithoutFiller() {
        assertEquals("netflix", TvApps.key("the Netflix app"))
        assertEquals("disneyplus", TvApps.key("my Disney+ application please"))
        assertEquals(listOf("you", "tube"), TvApps.words("a You Tube app"))
        assertEquals("com.netflix.ninja", TvAppCatalog.byName("the Netflix app")?.packageName)
        assertEquals("com.netflix.ninja", TvApps.resolve("the Netflix app", emptyList())?.packageName)
        assertEquals("com.google.android.youtube.tv", TvApps.resolve("an youtube application", emptyList())?.packageName)
        val apps = listOf(TvApp("com.example.cooking", "Cooking Channel"))
        assertEquals("com.example.cooking", TvApps.resolve("the cooking app", apps)?.packageName)
        assertNull(TvApps.resolve("the app", apps))
        assertNull(TvAppCatalog.byName("please"))
    }

    @Test
    fun aGenericAlarmLabelIsDropped() = runTest {
        val zone = ZoneId.of("Europe/Madrid")
        val start = ZonedDateTime.of(2026, 11, 23, 10, 0, 0, 0, zone).toInstant().toEpochMilli()
        val clock = { start + testScheduler.currentTime }
        val agenda = Agenda(backgroundScope, TimerManager(backgroundScope, MemoryTextStore(), clock), MemoryTextStore(), clock, { zone })
        val tool = AlarmTool(agenda)
        for ((i, label) in listOf("wake up", "Alarm", "WAKE-UP", "gym", "wake up call", "alarms").withIndex()) {
            tool.invoke(jsonArgs("action" to "set", "time" to "${i + 1}:00", "label" to label))
        }
        assertEquals(listOf(null, null, null, "gym", "wake up call", "alarms"), agenda.alarms.value.sortedBy { it.atMillis }.map { it.label })
    }

    private class ColourLight : DeviceDriver {
        override val id = "test"
        override val devices = MutableStateFlow(
            listOf(Device("test:l", "Desk", DeviceKind.LIGHT, setOf(Capability.ON_OFF, Capability.DIM, Capability.COLOR, Capability.COLOR_TEMP), DeviceState(on = true), room = "Kitchen")),
        )
        override val status = MutableStateFlow(DriverStatus.CONNECTED)
        val sent = ArrayList<Command>()
        override suspend fun execute(deviceId: String, command: Command) {
            sent += command
        }
    }

    private suspend fun TestScope.send(args: JsonObject): Pair<List<Command>, String> {
        val light = ColourLight()
        val home = Home(backgroundScope).also { it.addDriver(light) }
        home.devices.first { it.isNotEmpty() }
        val message = LightsTool(home).invoke(args).message
        return light.sent to message
    }

    @Test
    fun spokenColoursAndWhitesSetTheLight() = runTest {
        val colours = mapOf(
            "red" to 0xFF0000, "Green" to 0x00FF00, "blue" to 0x0000FF, "yellow" to 0xFFD000, "orange" to 0xFF7000,
            "purple" to 0x8000FF, "violet" to 0x8000FF, "pink" to 0xFF40A0, "magenta" to 0xFF00FF, "cyan" to 0x00FFFF,
            "turquoise" to 0x00D0C0, "teal" to 0x00A0A0, "white" to 0xFFFFFF, "amber" to 0xFFA000, "lime" to 0x80FF00, "gold" to 0xFFC000,
        )
        for ((word, rgb) in colours) {
            val (sent, message) = send(jsonArgs("target" to "desk", "color" to word))
            assertEquals(listOf<Command>(Command.SetColor(rgb)), sent, word)
            assertEquals("Desk set to $word.", message)
        }
        val whites = mapOf(
            "candle" to 2200, "warm" to 2700, "warm white" to 2700, "soft white" to 3000, "neutral" to 4000,
            "neutral white" to 4000, "cool" to 5000, "cool white" to 5000, "cold" to 5500, "cold white" to 5500, "Daylight" to 6000,
        )
        for ((word, kelvin) in whites) {
            assertEquals(listOf<Command>(Command.SetColorTemp(kelvin)), send(jsonArgs("target" to "desk", "white" to word)).first, word)
            // A white tone given as the colour.
            assertEquals(listOf<Command>(Command.SetColorTemp(kelvin)), send(jsonArgs("target" to "desk", "color" to word)).first, word)
        }
        for (word in listOf("mauve", "soft", "candlelight", "violet white")) {
            assertEquals("I'm not sure what to do with Desk.", send(jsonArgs("target" to "desk", "color" to word)).second, word)
        }
    }
}
