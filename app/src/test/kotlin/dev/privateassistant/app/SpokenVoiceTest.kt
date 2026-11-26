package dev.privateassistant.app

import dev.privateassistant.app.data.AppSettings
import dev.privateassistant.app.data.SettingsStore
import dev.privateassistant.app.models.ModelCatalog
import dev.privateassistant.app.models.ModelSpec
import dev.privateassistant.app.voice.SpeakingSpeed
import dev.privateassistant.app.voice.SpeechRoute
import dev.privateassistant.app.voice.TabletVoice
import dev.privateassistant.app.voice.TabletVoices
import dev.privateassistant.app.voice.VoiceChoice
import dev.privateassistant.app.voice.englishAccent
import dev.privateassistant.app.voice.speechRoute
import dev.privateassistant.app.voice.voiceChoice
import dev.privateassistant.app.voice.withVoice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Locale

/** Choosing the voice that speaks answers (Settings → Voice → Speech → Spoken answers). */
class SpokenVoiceTest {
    @get:Rule val tmp = TemporaryFolder()

    // ---- The choice, and the old "Natural voice" switch ----

    @Test
    fun aChoiceIsKeptAsAKeyAndReadBack() {
        for (choice in listOf(VoiceChoice.Natural("tts-cori"), VoiceChoice.Tablet("en-gb-x-gba-local"), VoiceChoice.Tablet(null))) {
            assertEquals(choice, VoiceChoice.fromKey(choice.key))
        }
        assertEquals("tablet", VoiceChoice.Tablet(null).key)
        assertNull(VoiceChoice.fromKey(null))
        assertNull(VoiceChoice.fromKey("something else"))
        assertNull(VoiceChoice.fromKey("natural:"))
    }

    /** Before the list there was one switch: on meant the bundled Lessac voice, off the tablet's own. */
    @Test
    fun theOldNaturalVoiceSwitchBecomesAChoice() {
        assertEquals(VoiceChoice.Natural(ModelCatalog.TTS.id), AppSettings().voiceChoice)
        assertEquals(VoiceChoice.Natural(ModelCatalog.TTS.id), AppSettings(neuralVoice = true).voiceChoice)
        assertEquals(VoiceChoice.Tablet(null), AppSettings(neuralVoice = false).voiceChoice)
        // A choice made in the list wins over the old switch.
        assertEquals(VoiceChoice.Natural("tts-cori"), AppSettings(neuralVoice = false, spokenVoice = "natural:tts-cori").voiceChoice)
        // An unreadable key falls back to what the switch said.
        assertEquals(VoiceChoice.Tablet(null), AppSettings(neuralVoice = false, spokenVoice = "??").voiceChoice)
    }

    @Test
    fun aSettingsFileFromBeforeTheListKeepsItsVoice() {
        val f = File(tmp.root, "settings.json")
        f.writeText("""{"tvName": "Living room", "neuralVoice": false}""")
        val store = SettingsStore(f)
        assertEquals(VoiceChoice.Tablet(null), store.value.voiceChoice)
        store.update { it.withVoice(VoiceChoice.Natural("tts-cori")) }
        assertEquals(VoiceChoice.Natural("tts-cori"), SettingsStore(f).value.voiceChoice)
        // The old switch follows, so a downgrade to an older app still speaks naturally.
        assertTrue(SettingsStore(f).value.neuralVoice)
        store.update { it.withVoice(VoiceChoice.Tablet("en-gb-x-gba-local")) }
        assertFalse(SettingsStore(f).value.neuralVoice)
        assertEquals(VoiceChoice.Tablet("en-gb-x-gba-local"), SettingsStore(f).value.voiceChoice)
    }

    // ---- Which voice actually speaks ----

    private val root = File("/models")
    private fun path(spec: ModelSpec) = File(root, spec.dirName)

    @Test
    fun aDownloadedNaturalVoiceSpeaks() {
        val cori = ModelCatalog.naturalVoices.single { it.displayName == "Cori" }.spec
        val route = speechRoute(VoiceChoice.Natural(cori.id), isReady = { true }, path = ::path)
        assertEquals(SpeechRoute.Natural(cori, path(cori)), route)
    }

    /** A voice that was removed, failed its download or never finished: the bundled voice answers instead. */
    @Test
    fun aMissingNaturalVoiceFallsBackToTheBundledOne() {
        val cori = ModelCatalog.naturalVoices.single { it.displayName == "Cori" }.spec
        val route = speechRoute(VoiceChoice.Natural(cori.id), isReady = { it == ModelCatalog.TTS }, path = ::path)
        assertEquals(SpeechRoute.Natural(ModelCatalog.TTS, path(ModelCatalog.TTS)), route)
        // A voice no longer in the catalog too.
        assertEquals(SpeechRoute.Natural(ModelCatalog.TTS, path(ModelCatalog.TTS)), speechRoute(VoiceChoice.Natural("tts-gone"), { true }, ::path))
        // And without the bundled one, the tablet's own voice.
        assertEquals(SpeechRoute.Tablet(null), speechRoute(VoiceChoice.Natural(cori.id), isReady = { false }, path = ::path))
    }

    @Test
    fun aTabletVoiceIsPassedOnByName() {
        assertEquals(SpeechRoute.Tablet("en-gb-x-gba-local"), speechRoute(VoiceChoice.Tablet("en-gb-x-gba-local"), { true }, ::path))
        assertEquals(SpeechRoute.Tablet(null), speechRoute(VoiceChoice.Tablet(null), { true }, ::path))
    }

    // ---- The natural voices on offer ----

    @Test
    fun naturalVoicesHavePlainNamesFromTheirOwnPiperNames() {
        val titles = ModelCatalog.naturalVoices.map { it.title }
        assertEquals(
            listOf(
                "Lessac · American English, female",
                "Norman · American English, male",
                "Cori · British English, female",
                "Alba · Scottish English, female",
                "Northern English · British English, male",
            ),
            titles,
        )
        // The name and the region come from the voice's own name, e.g. vits-piper-en_GB-cori-medium.
        val cori = ModelCatalog.naturalVoices.single { it.displayName == "Cori" }
        assertEquals("en_GB", cori.locale)
    }

    @Test
    fun englishRegionsInPlainWords() {
        assertEquals("American English", englishAccent(Locale.US))
        assertEquals("British English", englishAccent(Locale.UK))
        assertEquals("Australian English", englishAccent(Locale.forLanguageTag("en-AU")))
        assertEquals("Indian English", englishAccent(Locale.forLanguageTag("en-IN")))
        assertEquals("English", englishAccent(Locale.ENGLISH))
        assertEquals("English (Jamaica)", englishAccent(Locale.forLanguageTag("en-JM")))
    }

    // ---- Android's own voices ----

    private fun voice(name: String, tag: String, quality: Int = 400, network: Boolean = false, installed: Boolean = true) =
        TabletVoice(name, Locale.forLanguageTag(tag), quality, needsNetwork = network, installed = installed)

    /** A voice that needs the internet would send every answer off the tablet: it is never offered. */
    @Test
    fun onlyEnglishVoicesThatStayOnTheTabletAreOffered() {
        val list = TabletVoices.of(
            listOf(
                voice("en-us-x-iol-network", "en-US", 500, network = true),
                voice("en-gb-x-gba-local", "en-GB", 400),
                voice("en-us-x-sfg-local", "en-US", 500),
                voice("en-au-x-aua-local", "en-AU", 300, installed = false),
                voice("de-de-x-deb-local", "de-DE", 500),
                voice("en-gb-x-rjs-network", "en-GB", 400, network = true),
            ),
            defaultName = "en-us-x-sfg-local",
        )
        assertEquals(listOf("en-us-x-sfg-local", "en-gb-x-gba-local"), list.offered.map { it.name })
        assertEquals(2, list.online)
        assertEquals(1, list.notInstalled)
    }

    @Test
    fun tabletVoicesAreNamedReadably() {
        assertEquals("British English · GBA", voice("en-gb-x-gba-local", "en-GB").title)
        assertEquals("American English · standard", voice("en-US-language", "en-US").title)
        assertEquals("British English · Daniel", voice("Daniel", "en-GB").title)
        assertEquals("Very high quality", voice("a", "en-US", 500).qualityWords)
        assertEquals("High quality", voice("a", "en-US", 400).qualityWords)
        assertEquals("Normal quality", voice("a", "en-US", 300).qualityWords)
        assertEquals("Low quality", voice("a", "en-US", 100).qualityWords)
    }

    /** The voice is kept by name; when it disappears (engine updated or uninstalled), the engine's default speaks. */
    @Test
    fun aChosenTabletVoiceThatDisappearedFallsBackToTheDefault() {
        val gba = voice("en-gb-x-gba-local", "en-GB", 400)
        val sfg = voice("en-us-x-sfg-local", "en-US", 500)
        val list = TabletVoices.of(listOf(gba, sfg), defaultName = "en-gb-x-gba-local")
        assertEquals(sfg, list.pick("en-us-x-sfg-local"))
        assertEquals(gba, list.pick("en-gb-x-old-local"))
        assertEquals(gba, list.pick(null))
        // A default that needs the internet is not used either: the best voice on the tablet is.
        val online = TabletVoices.of(listOf(gba, sfg, voice("en-us-x-net-network", "en-US", 500, network = true)), defaultName = "en-us-x-net-network")
        assertEquals(sfg, online.pick(null))
        assertEquals(sfg, online.pick("en-us-x-net-network"))
        assertNull(TabletVoices.of(listOf(voice("en-us-x-net-network", "en-US", network = true)), null).pick(null))
    }

    @Test
    fun speakingSpeedHasThreeSteps() {
        assertEquals(SpeakingSpeed.NORMAL, SpeakingSpeed.of(1.0f))
        assertEquals(SpeakingSpeed.SLOWER, SpeakingSpeed.of(SpeakingSpeed.SLOWER.rate))
        assertEquals(SpeakingSpeed.FASTER, SpeakingSpeed.of(1.3f))
        assertEquals(1.0f, AppSettings().speechRate)
    }
}
