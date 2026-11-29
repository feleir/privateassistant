package dev.privateassistant.app

import dev.privateassistant.app.data.AppSettings
import dev.privateassistant.app.data.DurableFiles
import dev.privateassistant.app.data.FileKeyValueStore
import dev.privateassistant.app.data.SettingsStore
import dev.privateassistant.core.MeasurementSystem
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

    /** The weather's old "Fahrenheit" switch became the one Units choice: a tablet that had it on reads as US measures. */
    @Test
    fun theOldFahrenheitSwitchBecomesUsMeasures() {
        val f = file()
        f.writeText("""{"home": {"locationName": "Boston", "useFahrenheit": true}}""")
        val store = SettingsStore(f)
        assertNull(store.loadProblem)
        assertEquals(MeasurementSystem.US, store.value.home.measurement)
        store.update { it.copy(tvName = "Den") }
        assertFalse("useFahrenheit" in f.readText())
        assertEquals(MeasurementSystem.US, SettingsStore(f).value.home.measurement)
        f.writeText("""{"home": {"useFahrenheit": false}}""")
        assertEquals(MeasurementSystem.METRIC, SettingsStore(f).value.home.measurement)
        assertEquals("metric by default", MeasurementSystem.METRIC, AppSettings().home.measurement)
    }

    /**
     * The household's language (docs/I18N-PLAN.md, phase 0.2): settings saved before it existed load as English with
     * nothing else lost, and the next save writes it.
     */
    @Test
    fun settingsSavedBeforeTheLanguageSettingLoadAsEnglish() {
        val f = file()
        f.writeText("""{"tvName": "Living room", "home": {"defaultRoom": "Kitchen", "useFahrenheit": true}}""")
        val store = SettingsStore(f)
        assertNull(store.loadProblem)
        assertEquals("en", store.value.home.language)
        assertEquals("Kitchen", store.value.home.defaultRoom)
        assertEquals(MeasurementSystem.US, store.value.home.measurement)
        store.update { it.copy(tvName = "Den") }
        assertTrue("\"language\": \"en\"" in f.readText())
        assertEquals("en", SettingsStore(f).value.home.language)
    }

    /**
     * "Look things up online" tells "never chosen" from Off. A tablet set up before the wizard asked has
     * `"lookUpOnline": false` saved as a default, not as a choice, so it is asked once; one that had switched lookups
     * on in Settings chose already.
     */
    @Test
    fun aLookupChoiceIsPendingUntilMade() {
        val f = file()
        f.writeText("""{"onboardingDone": true, "lookUpOnline": false}""")
        val old = SettingsStore(f).value
        assertTrue(old.lookupChoicePending)
        assertFalse("never switched on silently", old.lookUpOnline)
        assertTrue("the step shows On chosen", old.lookupPreselected)
        f.writeText("""{"onboardingDone": true, "lookUpOnline": true}""")
        assertFalse(SettingsStore(f).value.lookupChoicePending)
        val store = SettingsStore(file().also { it.delete() })
        store.update { it.withLookupChoice(false) }
        assertFalse(store.value.lookupChoicePending)
        assertFalse(store.value.lookupPreselected)
        assertFalse(SettingsStore(file()).value.lookupChoicePending)
        assertFalse(SettingsStore(file()).value.lookUpOnline)
    }

    @Test
    fun damagedFileFallsBackToTheBackup() {
        val f = file()
        val store = SettingsStore(f)
        store.update { it.copy(casambiAddress = "AA:BB:CC:DD:EE:01", casambiName = "Home") }
        store.update { it.copy(tvName = "TV") }
        f.writeText("{\"casambiAddress\": \"AA:BB") // torn write
        val reloaded = SettingsStore(f, warn = {})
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
        val store = SettingsStore(f, warn = {})
        assertEquals(AppSettings(), store.value)
        assertEquals("not json", File(tmp.root, "settings.json.corrupt").readText())
        assertNotNull(store.loadProblem)
    }

    /**
     * A damaged file is logged once, at WARN, by the failure's type only: a decoding error's message quotes the file,
     * which holds addresses and names. What is shown is a fixed sentence.
     */
    @Test
    fun aDamagedFileIsLoggedByItsTypeNeverItsContents() {
        val f = file()
        f.writeText("{\"home\": {\"locationName\": \"Calle Secreta 12\"")
        val logged = ArrayList<String>()
        val store = SettingsStore(f, warn = { logged += it })
        assertEquals(logged.toString(), 1, logged.size)
        assertTrue(logged.single(), "kotlinx.serialization" in logged.single())
        assertFalse(logged.single(), "Calle Secreta" in logged.single())
        assertEquals("The settings file was damaged and has been kept as settings.json.corrupt; defaults are used.", store.loadProblem)
    }

    /** Both the file and its backup damaged: each failure is logged once, by its type, and neither's contents. */
    @Test
    fun aDamagedFileAndBackupAreEachLoggedOnce() {
        val f = file()
        f.writeText("{\"tvHost\": \"192.168.1.77\"")
        DurableFiles.backupOf(f).writeText("{\"tvName\": \"Grandma's TV\"")
        val logged = ArrayList<String>()
        SettingsStore(f, warn = { logged += it })
        assertEquals(logged.toString(), 2, logged.size)
        assertTrue(logged.toString(), logged.all { "kotlinx.serialization" in it })
        assertFalse(logged.toString(), logged.any { "192.168" in it || "Grandma" in it })
    }

    @Test
    fun aRestoredBackupShowsAFixedSentence() {
        val f = file()
        val store = SettingsStore(f)
        store.update { it.copy(tvName = "One") }
        store.update { it.copy(tvName = "Two") }
        f.writeText("{\"tvName\": \"Tw")
        val logged = ArrayList<String>()
        assertEquals("The settings file was damaged; the previous version was restored.", SettingsStore(f, warn = { logged += it }).loadProblem)
        assertEquals(logged.toString(), 1, logged.size)
    }

    /** A power cut between a write's two renames leaves only the backup: it is used, and that start is logged once. */
    @Test
    fun aMissingFileRestoredFromItsBackupIsLoggedOnce() {
        val f = file()
        val store = SettingsStore(f)
        store.update { it.copy(tvName = "One") }
        store.update { it.copy(tvName = "Two") }
        assertTrue(f.delete())
        val logged = ArrayList<String>()
        val restored = SettingsStore(f, warn = { logged += it })
        assertEquals("One", restored.value.tvName)
        assertEquals("Settings restored from the backup.", restored.loadProblem)
        assertEquals(logged.toString(), 1, logged.size)
        assertFalse(logged.single(), "One" in logged.single())
    }

    /**
     * A save that fails shows a fixed sentence, never the exception's message (it names the file's path), and logs the
     * failure's type once: a disk that keeps failing does not fill the log, but a failure after a good save is logged again.
     */
    @Test
    fun aFailedSaveShowsAFixedSentenceAndLogsItsTypeOnce() {
        val blocker = File(tmp.root, "blocker").apply { writeText("a file where the folder should be") }
        val logged = ArrayList<String>()
        val store = SettingsStore(File(blocker, "settings.json"), warn = { logged += it })
        assertNull(store.loadProblem)
        store.update { it.copy(tvName = "Living room") }
        assertEquals("Settings could not be saved.", store.loadProblem)
        assertEquals("kept in memory", "Living room", store.value.tvName)
        store.update { it.copy(tvName = "Den") }
        assertEquals(logged.toString(), 1, logged.size)
        assertTrue(logged.single(), "java.io." in logged.single())
        assertFalse(logged.single(), tmp.root.path in logged.single() || "blocker" in logged.single())

        blocker.delete()
        blocker.mkdirs()
        store.update { it.copy(tvName = "Kitchen") }
        assertEquals(1, logged.size)
        blocker.deleteRecursively()
        blocker.writeText("again")
        store.update { it.copy(tvName = "Hall") }
        assertEquals("logged again after a good save", 2, logged.size)
    }

    @Test
    fun missingFileAfterACutBetweenRenamesUsesTheBackup() {
        val f = file()
        SettingsStore(f).apply {
            update { it.copy(tvHost = "192.168.1.5") }
            update { it.copy(tvHost = "192.168.1.6") }
        }
        f.delete()
        assertEquals("192.168.1.5", SettingsStore(f, warn = {}).value.tvHost)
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
