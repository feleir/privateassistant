package dev.privateassistant.app

import dev.privateassistant.app.data.AppSettings
import dev.privateassistant.app.data.DurableFiles
import dev.privateassistant.app.data.FileKeyValueStore
import dev.privateassistant.app.data.SettingsStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SettingsStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun file() = File(tmp.root, "settings.json")

    @Test
    fun savesAndReloadsWithThePreviousVersionAsBackup() {
        val f = file()
        val store = SettingsStore(f)
        store.update { it.copy(casambiName = "Home") }
        store.update { it.copy(tvName = "Living room") }
        assertEquals("Living room", SettingsStore(f).value.tvName)
        assertTrue(DurableFiles.backupOf(f).readText().contains("\"Home\""))
        assertFalse(File(tmp.root, "settings.json.tmp").exists())
    }

    /**
     * Settings saved before Gemma 4 was removed hold its keys, switched on or not: they are ignored, the file is not
     * treated as damaged, everything else in it is kept, and the next save drops them.
     */
    @Test
    fun settingsSavedWithGemmasOldKeysStillLoad() {
        val f = file()
        f.writeText(
            """{"tvName": "Living room", "answerGeneralQuestions": true, "llmUseGpu": true, "llmNativeTools": true,
               |"llmUrl": "https://example.com/gemma.litertlm", "vetoUnnamedTargets": false}""".trimMargin(),
        )
        val store = SettingsStore(f)
        assertNull(store.loadProblem)
        assertEquals("Living room", store.value.tvName)
        assertFalse(store.value.vetoUnnamedTargets)
        assertFalse("lookups stay off: the old switch was for Gemma's own knowledge, not this", store.value.lookUpOnline)
        store.update { it.copy(tvName = "Den") }
        val saved = f.readText()
        for (key in listOf("answerGeneralQuestions", "llmUseGpu", "llmNativeTools", "llmUrl")) assertFalse(key, key in saved)
    }

    @Test
    fun damagedFileFallsBackToTheBackup() {
        val f = file()
        val store = SettingsStore(f)
        store.update { it.copy(casambiAddress = "AA:BB:CC:DD:EE:01", casambiName = "Home") }
        store.update { it.copy(tvName = "TV") }
        f.writeText("{\"casambiAddress\": \"AA:BB") // torn write
        val reloaded = SettingsStore(f)
        assertEquals("AA:BB:CC:DD:EE:01", reloaded.value.casambiAddress)
        assertNotNull(reloaded.loadProblem)
        assertTrue(File(tmp.root, "settings.json.corrupt").exists())
        // The main file is repaired from the backup.
        assertEquals("AA:BB:CC:DD:EE:01", SettingsStore(f).value.casambiAddress)
    }

    @Test
    fun bothDamagedKeepsTheFileAsideBeforeUsingDefaults() {
        val f = file()
        f.writeText("not json")
        DurableFiles.backupOf(f).writeText("also not json")
        val store = SettingsStore(f)
        assertEquals(AppSettings(), store.value)
        assertEquals("not json", File(tmp.root, "settings.json.corrupt").readText())
        assertNotNull(store.loadProblem)
    }

    @Test
    fun missingFileAfterACutBetweenRenamesUsesTheBackup() {
        val f = file()
        SettingsStore(f).apply {
            update { it.copy(tvHost = "192.168.1.5") }
            update { it.copy(tvHost = "192.168.1.6") }
        }
        f.delete()
        assertEquals("192.168.1.5", SettingsStore(f).value.tvHost)
    }

    @Test
    fun noFileMeansDefaultsWithoutAProblem() {
        val store = SettingsStore(file())
        assertEquals(AppSettings(), store.value)
        assertNull(store.loadProblem)
    }

    @Test
    fun keyValueStoreWritesAtomicallyAndDeletesBackups() {
        val store = FileKeyValueStore(File(tmp.root, "drivers"))
        store.put("casambi/abc/keys", "one")
        store.put("casambi/abc/keys", "two")
        assertEquals("two", store.get("casambi/abc/keys"))
        val file = File(tmp.root, "drivers/casambi_abc_keys")
        assertEquals("one", DurableFiles.backupOf(file).readText())
        file.delete() // a cut between the renames
        assertEquals("one", store.get("casambi/abc/keys"))
        store.put("casambi/abc/keys", null)
        assertNull(store.get("casambi/abc/keys"))
    }
}
