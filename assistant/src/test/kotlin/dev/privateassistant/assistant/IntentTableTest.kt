package dev.privateassistant.assistant

import dev.privateassistant.core.DeviceKind
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class IntentTableTest {
    /** Every language's `nlu/assets/nlu/<tag>/intents.json`, found above the working directory. */
    private fun shippedTables(): List<File> {
        var dir: File? = File(System.getProperty("user.dir")).absoluteFile
        while (dir != null && !File(dir, "nlu/assets/nlu").isDirectory) dir = dir.parentFile
        val root = File(checkNotNull(dir) { "nlu/assets/nlu not found" }, "nlu/assets/nlu")
        return root.listFiles().orEmpty().map { File(it, "intents.json") }.filter { it.isFile }.sortedBy { it.path }
    }

    @Test
    fun everyShippedTableParsesWithItsSpecialsTargetsAndKinds() {
        val tables = shippedTables()
        assertTrue(tables.isNotEmpty(), "no intents.json shipped")
        for (file in tables) {
            val table = IntentTable.parse(file.readText())
            assertTrue(table.intents.isNotEmpty(), "$file has no intents")
            // The typed fields were read, not left at their defaults.
            assertTrue(table.intents.values.any { it.special != null }, "$file has no special rows")
            assertTrue(table.intents.values.any { it.target == IntentTable.TargetKind.LIGHTS }, "$file has no lights rows")
            assertTrue(table.intents.values.any { it.needs == DeviceKind.TV }, "$file has no rows that need the TV")
        }
    }

    @Test
    fun aValueTheAppDoesNotKnowFailsTheTableButAnUnknownKeyDoesNot() {
        val row = """{"threshold": 0.5, "intents": {"x": %s}}"""
        assertEquals(IntentTable.Special.CORRECT_LESS, IntentTable.parse(row.format("""{"special": "correct_less"}""")).intents.getValue("x").special)
        assertEquals("set_timer",IntentTable.parse(row.format("""{"tool": "set_timer", "later": true}""")).intents.getValue("x").tool)
        assertFailsWith<IllegalArgumentException> { IntentTable.parse(row.format("""{"special": "teleport"}""")) }
        assertFailsWith<IllegalArgumentException> { IntentTable.parse(row.format("""{"target": "fans"}""")) }
        assertFailsWith<IllegalArgumentException> { IntentTable.parse(row.format("""{"needs": "FRIDGE"}""")) }
    }
}
