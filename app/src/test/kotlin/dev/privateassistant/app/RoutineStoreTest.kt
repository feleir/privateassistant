package dev.privateassistant.app

import dev.privateassistant.app.data.DurableFiles
import dev.privateassistant.app.drivers.SwitchPress
import dev.privateassistant.app.routines.PressClassifier
import dev.privateassistant.app.routines.RoutineStore
import dev.privateassistant.core.BuiltInRoutines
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
}
