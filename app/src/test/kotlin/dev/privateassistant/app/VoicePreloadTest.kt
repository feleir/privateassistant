package dev.privateassistant.app

import dev.privateassistant.app.models.ModelCatalog
import dev.privateassistant.app.voice.SpeechRoute
import dev.privateassistant.app.voice.VoiceSlot
import dev.privateassistant.app.voice.keepVoiceLoaded
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The answering voice loaded at start, so the first answer does not wait for it (docs/SPEECH.md, "Voices"). */
class VoicePreloadTest {
    private val cori = File("/voices/tts-cori")
    private val norman = File("/voices/tts-norman")

    private class Model(val dir: String)

    private val loads = mutableListOf<String>()
    private val released = mutableListOf<String>()
    private val lines = mutableListOf<String>()
    private val slot = VoiceSlot(
        load = { dir -> loads += dir.name; Model(dir.path) },
        release = { m: Model -> released += File(m.dir).name },
        log = { lines += it },
        // Each reading of the clock 2.79 s after the last: a load takes 2790 ms.
        nanos = { clock += 2_790_000_000L; clock },
    )
    private var clock = 0L

    // ---- One voice held ----

    @Test
    fun aPreloadedVoiceIsNotLoadedAgainForTheAnswer() {
        val first = slot.get(cori, preload = true)
        val answer = slot.get(cori)
        assertSame(first, answer)
        assertEquals(listOf("tts-cori"), loads)
        assertEquals(listOf("Voice tts-cori preloaded in 2790 ms"), lines)
    }

    /** Without a preload the answer loads it, and the log says so the old way: the tablet log shows whether the preload worked. */
    @Test
    fun aLoadAtAnswerTimeIsLoggedAsLoaded() {
        slot.get(cori)
        assertEquals(listOf("Voice tts-cori loaded in 2790 ms"), lines)
    }

    /** A different voice chosen: the old one is released before the new one loads, so two are never held. */
    @Test
    fun aNewVoiceReleasesTheOldOneFirst() {
        slot.get(cori, preload = true)
        slot.get(norman, preload = true)
        assertEquals(listOf("tts-cori", "tts-norman"), loads)
        assertEquals(listOf("tts-cori"), released)
        assertEquals(norman.path, slot.dir)
    }

    @Test
    fun clearingReleasesTheVoiceOnce() {
        slot.get(cori)
        slot.clear()
        slot.clear()
        assertEquals(listOf("tts-cori"), released)
        assertNull(slot.dir)
    }

    /** A folder with no model: the voice held is still released (it was being replaced), and nothing is kept. */
    @Test
    fun aFolderWithoutAModelHoldsNothing() {
        val empty = VoiceSlot(load = { dir -> if (dir == cori) Model(dir.path) else null }, release = { m: Model -> released += File(m.dir).name })
        empty.get(cori)
        assertNull(empty.get(norman))
        assertEquals(listOf("tts-cori"), released)
        assertNull(empty.dir)
    }

    // ---- A voice borrowed for teaching (docs/MEMORY.md, S2) ----

    /** A tablet voice chosen: the bundled voice loaded for teaching's examples is released afterwards (110–150 MB). */
    @Test
    fun aVoiceBorrowedWhileATabletVoiceIsChosenIsReleased() {
        slot.get(cori)
        assertTrue(slot.releaseUnless(null))
        assertEquals(listOf("tts-cori"), released)
        assertNull(slot.dir)
    }

    /** The natural voice that answers is the one teaching used: it stays, so the next answer does not load it again. */
    @Test
    fun theAnsweringVoiceIsKeptAfterTeaching() {
        slot.get(cori)
        assertFalse(slot.releaseUnless(cori.path))
        assertEquals(emptyList<String>(), released)
        assertEquals(cori.path, slot.dir)
    }

    /** Another natural voice answers (the bundled one was borrowed as a fallback): the borrowed one goes. */
    @Test
    fun aBorrowedVoiceOtherThanTheAnsweringOneIsReleased() {
        slot.get(cori)
        assertTrue(slot.releaseUnless(norman.path))
        assertEquals(listOf("tts-cori"), released)
        assertFalse(slot.releaseUnless(null))
    }

    // ---- Following voice on and the chosen voice ----

    private val coriRoute = SpeechRoute.Natural(ModelCatalog.TTS, cori)
    private val normanRoute = SpeechRoute.Natural(ModelCatalog.naturalVoices.single { it.displayName == "Norman" }.spec, norman)

    private val events = mutableListOf<String>()
    private suspend fun preload(route: SpeechRoute) {
        events += when (route) {
            is SpeechRoute.Natural -> "preload ${route.dir.name}"
            is SpeechRoute.Tablet -> "tablet ${route.name}"
        }
    }
    private suspend fun release() { events += "release" }

    @Test
    fun voiceOnPreloadsOnceAfterTheStartHasSettled() = runTest {
        val wanted = MutableStateFlow<SpeechRoute?>(coriRoute)
        val job = launch { keepVoiceLoaded(wanted, SETTLE, ::preload, ::release) }
        advanceTimeBy(SETTLE - 1)
        runCurrent()
        assertEquals(emptyList<String>(), events)
        advanceTimeBy(2)
        runCurrent()
        assertEquals(listOf("preload tts-cori"), events)
        // The same route again (a model finishing elsewhere re-reads it): not loaded again.
        wanted.value = SpeechRoute.Natural(ModelCatalog.TTS, cori)
        advanceTimeBy(SETTLE * 2)
        runCurrent()
        assertEquals(listOf("preload tts-cori"), events)
        job.cancel()
    }

    @Test
    fun choosingAnotherVoicePreloadsIt() = runTest {
        val wanted = MutableStateFlow<SpeechRoute?>(coriRoute)
        val job = launch { keepVoiceLoaded(wanted, SETTLE, ::preload, ::release) }
        advanceTimeBy(SETTLE + 1)
        wanted.value = normanRoute
        advanceTimeBy(SETTLE + 1)
        runCurrent()
        assertEquals(listOf("preload tts-cori", "preload tts-norman"), events)
        job.cancel()
    }

    /** Going through the list quickly: only the voice it settles on is loaded. */
    @Test
    fun quickChangesLoadOnlyTheLastVoice() = runTest {
        val wanted = MutableStateFlow<SpeechRoute?>(coriRoute)
        val job = launch { keepVoiceLoaded(wanted, SETTLE, ::preload, ::release) }
        runCurrent()
        wanted.value = normanRoute
        runCurrent()
        wanted.value = SpeechRoute.Tablet("en-gb-x-gba-local")
        advanceTimeBy(SETTLE + 1)
        runCurrent()
        assertEquals(listOf("tablet en-gb-x-gba-local"), events)
        job.cancel()
    }

    @Test
    fun voiceOffReleasesAtOnce() = runTest {
        val wanted = MutableStateFlow<SpeechRoute?>(coriRoute)
        val job = launch { keepVoiceLoaded(wanted, SETTLE, ::preload, ::release) }
        advanceTimeBy(SETTLE + 1)
        wanted.value = null
        runCurrent()
        assertEquals(listOf("preload tts-cori", "release"), events)
        // On again: loaded again.
        wanted.value = coriRoute
        advanceTimeBy(SETTLE + 1)
        runCurrent()
        assertEquals(listOf("preload tts-cori", "release", "preload tts-cori"), events)
        job.cancel()
    }

    /** A preload that fails is logged by type and does not stop the next one. */
    @Test
    fun aFailedPreloadIsLoggedAndTheNextStillRuns() = runTest {
        val wanted = MutableStateFlow<SpeechRoute?>(coriRoute)
        val logged = mutableListOf<String>()
        var fail = true
        val job = launch {
            keepVoiceLoaded(wanted, SETTLE, { route -> if (fail) throw IllegalStateException("no model") else preload(route) }, ::release, log = { logged += it })
        }
        advanceTimeBy(SETTLE + 1)
        runCurrent()
        assertEquals(listOf("Preloading the voice failed (IllegalStateException)"), logged)
        fail = false
        wanted.value = normanRoute
        advanceTimeBy(SETTLE + 1)
        runCurrent()
        assertEquals(listOf("preload tts-norman"), events)
        job.cancel()
    }

    private companion object {
        const val SETTLE = 3_000L
    }
}
