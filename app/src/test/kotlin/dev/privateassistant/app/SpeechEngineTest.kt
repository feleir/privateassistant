package dev.privateassistant.app

import android.speech.SpeechRecognizer
import dev.privateassistant.app.data.AppSettings
import dev.privateassistant.app.data.SettingsStore
import dev.privateassistant.app.voice.AndroidSpeech
import dev.privateassistant.app.voice.AndroidSpeechResult
import dev.privateassistant.app.voice.OnDeviceSpeech
import dev.privateassistant.app.voice.SpeechEngine
import dev.privateassistant.app.voice.SpeechHints
import dev.privateassistant.app.voice.SpeechRouter
import dev.privateassistant.app.voice.SpeechScore
import dev.privateassistant.app.voice.Transcript
import kotlinx.coroutines.runBlocking
import dev.privateassistant.core.Capability
import dev.privateassistant.core.Device
import dev.privateassistant.core.DeviceKind
import dev.privateassistant.core.HomeConfig
import dev.privateassistant.core.TvApp
import dev.privateassistant.core.TvAppCatalog
import dev.privateassistant.core.i18n.Languages
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Locale

class SpeechEngineTest {
    @get:Rule val tmp = TemporaryFolder()

    // --- Which engine recognises an utterance

    @Test
    fun androidIsUsedOnlyWhenChosenAndReady() {
        assertEquals(SpeechEngine.ANDROID, SpeechEngine.pick(SpeechEngine.ANDROID, OnDeviceSpeech.READY))
        assertEquals(SpeechEngine.MOONSHINE, SpeechEngine.pick(SpeechEngine.MOONSHINE, OnDeviceSpeech.READY))
    }

    @Test
    fun moonshineStandsInWhileTheLanguagePackIsMissingOrTheServiceIsAbsent() {
        for (status in listOf(OnDeviceSpeech.CHECKING, OnDeviceSpeech.NOT_AVAILABLE, OnDeviceSpeech.NOT_SUPPORTED, OnDeviceSpeech.NEEDS_DOWNLOAD, OnDeviceSpeech.DOWNLOADING)) {
            assertEquals(status.name, SpeechEngine.MOONSHINE, SpeechEngine.pick(SpeechEngine.ANDROID, status))
        }
    }

    @Test
    fun aServiceThatCannotReportSupportIsStillTried() {
        // ERROR_CANNOT_CHECK_SUPPORT: try it; a failed utterance falls back to Moonshine.
        assertEquals(SpeechEngine.ANDROID, SpeechEngine.pick(SpeechEngine.ANDROID, OnDeviceSpeech.UNKNOWN))
    }

    @Test
    fun settingKeysRoundTripAndUnknownKeysGetTheDefault() {
        for (e in SpeechEngine.entries) assertEquals(e, SpeechEngine.fromKey(e.key))
        assertEquals(SpeechEngine.DEFAULT, SpeechEngine.fromKey("whisper"))
        assertEquals(SpeechEngine.DEFAULT.key, AppSettings().speechEngine)
    }

    @Test
    fun theChoiceIsSaved() {
        val f = File(tmp.root, "settings.json")
        SettingsStore(f).update { it.copy(speechEngine = SpeechEngine.MOONSHINE.key) }
        assertEquals(SpeechEngine.MOONSHINE.key, SettingsStore(f).value.speechEngine)
    }

    // --- Routing one utterance, with Moonshine behind Android

    private class Calls {
        var android = 0
        var moonshine = 0
        val failures = ArrayList<Int>()
    }

    private fun router(chosen: SpeechEngine, status: OnDeviceSpeech, android: AndroidSpeechResult, calls: Calls) = SpeechRouter(
        chosen = { chosen },
        status = { status },
        android = { calls.android++; android },
        moonshine = { calls.moonshine++; "moonshine text" },
        onAndroidFailed = { calls.failures += it },
    )

    @Test
    fun androidTextIsUsedAndMoonshineIsNotRun() = runBlocking {
        val calls = Calls()
        val t = router(SpeechEngine.ANDROID, OnDeviceSpeech.READY, AndroidSpeechResult.Text("open netflix"), calls).transcribe(FloatArray(10))
        assertEquals(Transcript("open netflix", SpeechEngine.ANDROID), t)
        assertEquals(0, calls.moonshine)
    }

    @Test
    fun anAndroidFailureFallsBackToMoonshineForThatUtterance() = runBlocking {
        for (error in listOf(SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_RECOGNIZER_BUSY, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE, AndroidSpeech.ERROR_TIMED_OUT)) {
            val calls = Calls()
            val t = router(SpeechEngine.ANDROID, OnDeviceSpeech.READY, AndroidSpeechResult.Failed(error), calls).transcribe(FloatArray(10))
            assertEquals(Transcript("moonshine text", SpeechEngine.MOONSHINE, androidError = error), t)
            assertEquals(listOf(error), calls.failures)
        }
    }

    @Test
    fun androidIsNotTriedWhileTheLanguagePackIsMissingOrWhenMoonshineIsChosen() = runBlocking {
        for ((chosen, status) in listOf(SpeechEngine.ANDROID to OnDeviceSpeech.NEEDS_DOWNLOAD, SpeechEngine.ANDROID to OnDeviceSpeech.CHECKING, SpeechEngine.MOONSHINE to OnDeviceSpeech.READY)) {
            val calls = Calls()
            router(chosen, status, AndroidSpeechResult.Text("x"), calls).transcribe(FloatArray(10))
            assertEquals(0, calls.android)
            assertEquals(1, calls.moonshine)
        }
    }

    @Test
    fun onlyLanguageErrorsCallForANewCheckOfTheLanguagePack() {
        assertTrue(SpeechRouter.languageProblem(SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE))
        assertTrue(SpeechRouter.languageProblem(SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED))
        assertFalse(SpeechRouter.languageProblem(SpeechRecognizer.ERROR_NO_MATCH))
    }

    // --- Language pack status

    @Test
    fun statusFromTheServicesLanguageLists() {
        assertEquals(OnDeviceSpeech.READY, OnDeviceSpeech.of("en-US", installed = listOf("en-US"), pending = emptyList(), supported = listOf("en-US", "de-DE")))
        assertEquals(OnDeviceSpeech.DOWNLOADING, OnDeviceSpeech.of("en-US", installed = emptyList(), pending = listOf("en-US"), supported = listOf("en-US")))
        assertEquals(OnDeviceSpeech.NEEDS_DOWNLOAD, OnDeviceSpeech.of("en-US", installed = listOf("de-DE"), pending = emptyList(), supported = listOf("en-US")))
        assertEquals(OnDeviceSpeech.NOT_SUPPORTED, OnDeviceSpeech.of("en-US", installed = emptyList(), pending = emptyList(), supported = listOf("de-DE")))
    }

    @Test
    fun languageTagsCompareLooselyAndEmptyListsMeanTheServiceDidNotSay() {
        assertEquals(OnDeviceSpeech.READY, OnDeviceSpeech.of("en-US", installed = listOf("en_us"), pending = emptyList(), supported = emptyList()))
        // Some services answer with nothing at all: unknown, not "unsupported".
        assertEquals(OnDeviceSpeech.UNKNOWN, OnDeviceSpeech.of("en-US", installed = emptyList(), pending = emptyList(), supported = emptyList()))
    }

    @Test
    fun recognitionLanguageFollowsAnEnglishTabletAndIsOtherwiseUsEnglish() {
        assertEquals("en-GB", SpeechEngine.language(Locale.UK))
        assertEquals("en-US", SpeechEngine.language(Locale.US))
        // The command model and the replies are English, whatever the tablet's language.
        assertEquals("en-US", SpeechEngine.language(Locale.GERMANY))
    }

    /** The recogniser's tag comes from the household's language pack; English gives exactly the tags above. */
    @Test
    fun recognitionLanguageComesFromThePack() {
        val english = Languages.of(HomeConfig().language)
        assertEquals("en-GB", SpeechEngine.language(Locale.UK, english))
        assertEquals("en-US", SpeechEngine.language(Locale.GERMANY, english))
        assertEquals(SpeechEngine.language(Locale.UK), SpeechEngine.language(Locale.UK, english))
    }

    // --- Biasing phrases

    private fun light(id: String, name: String, room: String?) = Device(id, name, DeviceKind.LIGHT, setOf(Capability.ON_OFF), room = room)

    private val devices = listOf(
        light("l1", "Kitchen Island", "Kitchen"),
        light("l2", "Floor Lamp", "Living Room"),
        light("l3", "Secret Lamp", "Attic"),
        Device("g1", "Downstairs", DeviceKind.LIGHT_GROUP, setOf(Capability.ON_OFF)),
        Device("s1", "Movie Night", DeviceKind.SCENE, setOf(Capability.ACTIVATE)),
        Device("tv", "TV", DeviceKind.TV, setOf(Capability.ON_OFF)),
    )

    @Test
    fun hintsHoldTheHomesNamesTvAppsListsAndCommandWords() {
        val home = HomeConfig(
            hiddenDeviceIds = setOf("l3"),
            aliases = mapOf("l2" to listOf("big lamp")),
            tvApps = listOf(TvApp("com.crunchyroll.crunchyroid", "Crunchyroll"), TvApp("com.example.cooking", "Cooking Channel")),
        )
        val hints = SpeechHints.build(devices, home, routines = listOf("Good morning"), lists = listOf("shopping list"))
        for (expected in listOf("Kitchen", "Living Room", "Kitchen Island", "Floor Lamp", "big lamp", "Downstairs", "Movie Night", "Good morning", "Crunchyroll", "Cooking Channel", "shopping list", "Netflix", "brighter", "dim", "timer")) {
            assertTrue("missing $expected in $hints", hints.any { it.equals(expected, ignoreCase = true) })
        }
        // Hidden devices and their rooms are left out everywhere.
        assertFalse(hints.any { it == "Secret Lamp" || it == "Attic" })
    }

    @Test
    fun hintsAreDistinctBoundedAndTheHomesOwnNamesComeFirst() {
        val many = (1..300).map { light("l$it", "Lamp number $it", "Room $it") }
        val hints = SpeechHints.build(many, HomeConfig(), routines = emptyList(), lists = emptyList())
        assertEquals(SpeechHints.MAX_HINTS, hints.size)
        assertEquals(hints.size, hints.map { it.lowercase() }.distinct().size)
        assertTrue(hints.all { it.length <= SpeechHints.MAX_LENGTH })
        // Rooms before lights; generic catalog names only if there is room left.
        assertEquals("Room 1", hints.first())
        assertFalse(hints.contains("Netflix"))
    }

    @Test
    fun aSmallHomeKeepsTheCatalogsTvAppsAndDropsOverlongOrBlankNames() {
        val odd = listOf(light("x", "  ", "Kitchen"), light("y", "A".repeat(SpeechHints.MAX_LENGTH + 1), "Kitchen"))
        val hints = SpeechHints.build(odd, HomeConfig(), routines = emptyList(), lists = emptyList())
        assertTrue(hints.containsAll(listOf("Kitchen", "Netflix", "Crunchyroll", "YouTube")))
        assertFalse(hints.any { it.isBlank() || it.length > SpeechHints.MAX_LENGTH })
        assertTrue(hints.size <= SpeechHints.MAX_HINTS)
        assertTrue(TvAppCatalog.entries.size < SpeechHints.MAX_HINTS)
    }

    // --- Scoring for the benchmark

    @Test
    fun wordErrorRateIgnoresCaseAndPunctuation() {
        assertEquals(0.0, SpeechScore.wordErrorRate("Open Netflix.", "open netflix"), 1e-9)
        // "up netflix" for "open netflix": one substitution in two words.
        assertEquals(0.5, SpeechScore.wordErrorRate("open netflix", "up netflix"), 1e-9)
        // Insertion and deletion both count.
        assertEquals(1.0 / 3, SpeechScore.wordErrorRate("turn off kitchen", "turn off the kitchen"), 1e-9)
        assertEquals(1.0 / 3, SpeechScore.wordErrorRate("turn off kitchen", "turn kitchen"), 1e-9)
        assertEquals(1.0, SpeechScore.wordErrorRate("pause", ""), 1e-9)
    }

    @Test
    fun exactMatchNormalisesNumbersHyphensAndPlus() {
        assertTrue(SpeechScore.exact("Set a timer for 10 minutes", "set a timer for ten minutes."))
        assertTrue(SpeechScore.exact("Put on Disney+", "put on disney plus"))
        assertTrue(SpeechScore.exact("Add milk to the to-do list", "add milk to the to do list"))
        assertFalse(SpeechScore.exact("open netflix", "up netflix"))
    }

    @Test
    fun corpusErrorRateWeighsByReferenceWords() {
        val pairs = listOf("open netflix" to "up netflix", "turn off the kitchen lights" to "turn off the kitchen lights")
        // One error over seven reference words.
        assertEquals(1.0 / 7, SpeechScore.corpusWordErrorRate(pairs), 1e-9)
    }
}
