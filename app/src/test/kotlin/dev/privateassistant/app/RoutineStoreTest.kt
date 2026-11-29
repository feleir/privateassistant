package dev.privateassistant.app

import dev.privateassistant.app.data.DurableFiles
import dev.privateassistant.app.drivers.SwitchPress
import dev.privateassistant.app.routines.PressClassifier
import dev.privateassistant.app.routines.RoutineStore
import dev.privateassistant.core.BuiltInRoutines
import dev.privateassistant.core.RoutineStep
import dev.privateassistant.core.RoutineSteps
import dev.privateassistant.core.RoutineTrigger
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RoutineStoreTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun builtInsAreCreatedOnceAndChangesPersist() {
        val f = File(tmp.root, "routines.json")
        val store = RoutineStore(f) { BuiltInRoutines.defaults() }
        assertEquals(4, store.value.size)
        assertTrue(f.isFile)
        store.remove(BuiltInRoutines.SUNSET)
        store.put(store.value.first().copy(phrases = listOf("night night")))
        val again = RoutineStore(f) { error("must not seed twice") }
        assertEquals(3, again.value.size)
        assertEquals(listOf("night night"), again.value.first().phrases)
        assertNull(again.problem)
    }

    @Test
    fun aDamagedFileFallsBackToTheBackup() {
        val f = File(tmp.root, "routines.json")
        val store = RoutineStore(f) { BuiltInRoutines.defaults() }
        store.remove(BuiltInRoutines.WAKE_UP) // the full set is now the backup
        f.writeText("{ not json")
        val again = RoutineStore(f) { error("must not seed") }
        assertEquals(4, again.value.size)
        assertTrue(again.problem!!.contains("backup"))
        DurableFiles.backupOf(f).delete()
        f.writeText("{ not json")
        val seeded = RoutineStore(f) { BuiltInRoutines.defaults().take(1) }
        assertEquals(1, seeded.value.size)
        assertTrue(File(tmp.root, "routines.json.corrupt").isFile)
    }

    /** routines.json exactly as version 1 wrote it: the old Goodnight, Good morning fitted to "Kitchen Area", a fade of the household's own. */
    private fun v1File(goodnightPhrases: String = "\"goodnight\", \"good night\"") = """
        {
            "version": 1,
            "routines": [
                {
                    "id": "goodnight", "name": "Goodnight", "phrases": [$goodnightPhrases],
                    "steps": [
                        { "type": "tool", "tool": "control_lights", "args": { "target": "all", "action": "off" } },
                        { "type": "tool", "tool": "control_tv", "args": { "action": "off" } }
                    ],
                    "triggers": [], "enabled": true, "fadeEndsAtTrigger": false, "builtIn": "goodnight"
                },
                {
                    "id": "good-morning", "name": "Good morning", "phrases": ["good morning"],
                    "steps": [ { "type": "tool", "tool": "control_lights", "args": { "target": "Kitchen Area", "action": "on", "brightness": 60, "white": "neutral" } } ],
                    "triggers": [], "enabled": true, "fadeEndsAtTrigger": false, "builtIn": "good-morning"
                },
                {
                    "id": "r-1", "name": "Reading", "phrases": [],
                    "steps": [ { "type": "fade", "target": "Living Room", "fromPercent": 70, "toPercent": 20, "minutes": 10 } ],
                    "triggers": [ { "type": "time", "hour": 21, "minute": 30, "days": [1, 2, 3] } ],
                    "enabled": true, "fadeEndsAtTrigger": false, "builtIn": null
                }
            ]
        }
    """.trimIndent()

    @Test
    fun aVersionOneFileLoadsAndItsUntouchedGoodnightIsUpgraded() {
        val f = File(tmp.root, "routines.json")
        f.writeText(v1File())
        val store = RoutineStore(f) { error("must not seed") }
        assertNull(store.problem)
        val goodnight = store.value.first { it.id == BuiltInRoutines.GOODNIGHT }
        assertEquals(BuiltInRoutines.defaults().first(), goodnight, "the new Goodnight, still naming the plain Bedroom until the lights are known")
        assertTrue(goodnight.steps.first() is RoutineStep.DoNotDisturb)
        val morning = store.value.first { it.id == BuiltInRoutines.GOOD_MORNING }
        assertTrue(morning.enabled, "switched on by the household: kept")
        assertEquals(listOf(RoutineSteps.lights("Kitchen Area", on = true, brightness = 60, white = "neutral"), RoutineSteps.doNotDisturbOff()), morning.steps)
        val reading = store.value.first { it.id == "r-1" }
        assertEquals(listOf(RoutineStep.Fade("Living Room", 70, 20, 10)), reading.steps, "an old fade keeps its starting level")
        assertEquals(listOf(RoutineTrigger.AtTime(21, 30, setOf(1, 2, 3))), reading.triggers)
        assertTrue("\"version\": 2" in f.readText(), "written back as version 2")

        // Upgraded once: putting Goodnight back to "all lights off" afterwards is the household's choice.
        store.put(goodnight.copy(steps = BuiltInRoutines.v1Goodnight().steps))
        val again = RoutineStore(f) { error("must not seed") }
        assertEquals(BuiltInRoutines.v1Goodnight().steps, again.value.first { it.id == BuiltInRoutines.GOODNIGHT }.steps)
    }

    @Test
    fun anEditedVersionOneGoodnightIsLeftAlone() {
        val f = File(tmp.root, "routines.json")
        f.writeText(v1File(goodnightPhrases = "\"goodnight\", \"night night\""))
        val store = RoutineStore(f) { error("must not seed") }
        val goodnight = store.value.first { it.id == BuiltInRoutines.GOODNIGHT }
        assertEquals(BuiltInRoutines.v1Goodnight().copy(phrases = listOf("goodnight", "night night")), goodnight)
        assertTrue("\"version\": 2" in f.readText())
    }

    @Test
    fun aShortPressAndAHoldAreToldApart() {
        fun p(action: String, button: Int = 2) = SwitchPress(12, "Hall switch", button, action, 0)
        assertEquals(RoutineTrigger.SHORT_PRESS, PressClassifier.triggerOf(listOf(p("press"), p("release")))!!.action)
        assertEquals(RoutineTrigger.LONG_PRESS, PressClassifier.triggerOf(listOf(p("press"), p("hold"), p("release_after_hold")))!!.action)
        // Another button pressed meanwhile does not count.
        assertEquals(RoutineTrigger.SHORT_PRESS, PressClassifier.triggerOf(listOf(p("press"), p("hold", button = 3), p("release")))!!.action)
        assertEquals("input", PressClassifier.triggerOf(listOf(p("input")))!!.action)
        assertEquals("Hall switch", PressClassifier.triggerOf(listOf(p("press")))!!.unitName)
    }

    /**
     * A save that fails shows a fixed sentence, as Settings does, never the exception's message (it names the file's
     * path), and logs only the exception's type.
     */
    @Test
    fun aFailedSaveShowsAFixedSentenceAndLogsOnlyItsType() {
        val blocker = File(tmp.root, "blocker").apply { writeText("a file where the folder should be") }
        val logged = ArrayList<String>()
        val store = RoutineStore(File(blocker, "routines.json"), warn = { logged += it }) { BuiltInRoutines.defaults() }
        assertEquals("Routines could not be saved.", store.problem)
        assertEquals(4, store.value.size, "kept in memory")
        assertTrue(logged.isNotEmpty())
        for (line in logged) {
            assertTrue("java.io." in line, line)
            assertTrue(tmp.root.path !in line && "blocker" !in line, line)
        }
        blocker.delete()
        blocker.mkdirs()
        store.remove(BuiltInRoutines.SUNSET)
        assertNull(store.problem)
    }
}
