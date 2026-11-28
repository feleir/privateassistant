package dev.privateassistant.app.voice

import dev.privateassistant.assistant.eval.SampleHome
import dev.privateassistant.core.Device
import dev.privateassistant.core.DeviceKind
import dev.privateassistant.core.HomeConfig
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * "Record a speech test" (docs/TESTING.md, "Recording the owner's speech test"): the prompts built from the home's own
 * names, and the recordings kept on the tablet for SpeechBenchmark.
 */
class SpeechTestTest {
    @get:Rule val tmp = TemporaryFolder()

    private val sample = SpeechTestPrompts.build(SampleHome.devices, HomeConfig(), routines = listOf("Good morning"), lists = listOf("shopping list"))

    @Test
    fun thePromptsAreKitchenCommandsWithTheHomesOwnNames() {
        assertTrue("${sample.size}", sample.size in 20..SpeechTestPrompts.MAX)
        assertEquals(sample.size, sample.toSet().size)
        assertTrue(sample.none { '{' in it || '}' in it || it.isBlank() })
        for (name in listOf("Kitchen", "Living Room", "Floor Lamp", "Downstairs", "Movie Night", "Good morning", "Netflix", "shopping list")) {
            assertTrue(name, sample.any { name in it })
        }
        // The owner's own failing case is asked for ("opening Netflix" was heard as "up Netflix").
        assertTrue(sample.contains("Opening Netflix"))
        // The same home gives the same prompts, so takes recorded on different days line up.
        assertEquals(sample, SpeechTestPrompts.build(SampleHome.devices, HomeConfig(), listOf("Good morning"), listOf("shopping list")))
    }

    @Test
    fun anEmptyHomeStillGetsTwentyCommands() {
        val prompts = SpeechTestPrompts.build(emptyList(), HomeConfig(), emptyList(), emptyList())
        assertTrue("${prompts.size}", prompts.size in 20..SpeechTestPrompts.MAX)
        assertEquals(prompts.size, prompts.toSet().size)
        // TV apps from the catalog, said as people say them.
        assertTrue(prompts.contains("Open Netflix"))
        assertTrue(prompts.none { '+' in it })
        assertTrue(prompts.any { "shopping list" in it })
    }

    @Test
    fun hiddenLightsAreNotAskedFor() {
        val devices = listOf(Device("l:1", "Secret Lamp", DeviceKind.LIGHT, emptySet(), room = "Attic"))
        val shown = SpeechTestPrompts.build(devices, HomeConfig(), emptyList(), emptyList())
        assertTrue(shown.any { "Secret Lamp" in it })
        val hidden = SpeechTestPrompts.build(devices, HomeConfig(hiddenDeviceIds = setOf("l:1")), emptyList(), emptyList())
        assertFalse(hidden.any { "Secret Lamp" in it || "Attic" in it })
    }

    @Test
    fun recordingsAreKeptAsWavWithTheirPromptAndReadBack() {
        val store = SpeechTestStore(File(tmp.root, "speech-test"))
        assertEquals(0, store.count)
        val audio = FloatArray(16_000) { kotlin.math.sin(it / 10f) * 0.5f }
        store.save(0, "Turn on the kitchen", audio)
        store.save(1, "Open Netflix", FloatArray(800))
        assertEquals(2, store.count)
        val all = store.recordings()
        assertEquals(listOf("Turn on the kitchen", "Open Netflix"), all.map { it.prompt })
        // 16 kHz mono 16-bit PCM, readable by any tool: a 44-byte header, then two bytes a sample.
        val wav = all[0].wav
        assertEquals(44L + 2 * 16_000, wav.length())
        assertEquals("RIFF", String(wav.readBytes(), 0, 4))
        val back = SpeechTestStore.read(wav)
        assertEquals(audio.size, back.size)
        for (i in audio.indices step 997) assertEquals(audio[i], back[i], 1f / 16_000)
        // The prompt is beside it as plain text.
        assertEquals("Turn on the kitchen", File(wav.parentFile, wav.nameWithoutExtension + ".txt").readText())
    }

    @Test
    fun aTakeSaidAgainReplacesTheOldOneAndDeletingRemovesEverything() {
        val store = SpeechTestStore(File(tmp.root, "speech-test"))
        store.save(3, "Pause the TV", FloatArray(100))
        store.save(3, "Pause the TV", FloatArray(200) { 0.25f })
        assertEquals(1, store.count)
        assertArrayEquals(FloatArray(200) { 0.25f }, SpeechTestStore.read(store.recordings().single().wav), 1f / 16_000)
        // A take whose prompt file is missing (a crash between the two writes) is not counted.
        File(tmp.root, "speech-test/07.wav").writeBytes(ByteArray(44))
        assertEquals(1, store.recordings().size)
        store.deleteAll()
        assertEquals(0, store.count)
        assertFalse(File(tmp.root, "speech-test").exists())
    }

    @Test
    fun theRecordingsNeverLeaveTheNoBackupFolder() {
        // The app puts them in Android's no-backup folder (AppGraph); the store writes nowhere else.
        val dir = File(tmp.root, "no_backup/speech-test")
        val store = SpeechTestStore(dir)
        store.save(0, "Play", FloatArray(10))
        assertEquals(setOf(dir.canonicalFile), tmp.root.walk().filter { it.isFile }.map { it.parentFile.canonicalFile }.toSet())
    }
}
