package dev.privateassistant.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import dev.privateassistant.app.data.AppSettings
import dev.privateassistant.app.data.SettingsStore
import dev.privateassistant.app.models.ModelCatalog
import dev.privateassistant.app.models.ModelSpec
import dev.privateassistant.app.voice.SpeakingSpeed
import dev.privateassistant.app.voice.SpeechRoute
import dev.privateassistant.app.voice.TabletVoice
import dev.privateassistant.app.voice.TabletVoices
import dev.privateassistant.app.voice.VoiceChoice
import dev.privateassistant.app.voice.LEVEL_PEAK
import dev.privateassistant.app.voice.englishAccent
import dev.privateassistant.app.voice.levelled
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
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.Locale

/** Choosing the voice that speaks answers (Settings → Voice → Speech → Spoken answers). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SpokenVoiceTest {
    /** The app's own string resources (docs/I18N-PLAN.md, step 0.3), so the words below are the screen's. */
    private val context: Context get() = ApplicationProvider.getApplicationContext()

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

    /** Before the list there was one switch: on meant the bundled voice, off the tablet's own. */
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

    /**
     * Lessac (model id "tts") was the bundled voice until 27 November 2026; Cori replaced it. A tablet on the old
     * default, by the old switch or by choosing Lessac in the list, now speaks with Cori and the list shows Cori
     * chosen. A voice chosen in the list stays chosen.
     */
    @Test
    fun aTabletOnLessacMovesToCoriAndOtherChoicesStay() {
        val cori = VoiceChoice.Natural(ModelCatalog.TTS.id)
        assertEquals("tts-cori", ModelCatalog.TTS.id)
        assertEquals(cori, VoiceChoice.BUNDLED)
        assertEquals(cori, AppSettings().voiceChoice)
        assertEquals(cori, AppSettings(neuralVoice = true, spokenVoice = "natural:tts").voiceChoice)
        assertEquals(cori, VoiceChoice.fromKey("natural:tts"))
        assertEquals(VoiceChoice.Natural("tts-norman"), AppSettings(spokenVoice = "natural:tts-norman").voiceChoice)
        assertEquals(VoiceChoice.Natural("tts-alba"), AppSettings(spokenVoice = "natural:tts-alba").voiceChoice)
        assertEquals(VoiceChoice.Natural("tts-cori"), AppSettings(spokenVoice = "natural:tts-cori").voiceChoice)
        assertEquals(VoiceChoice.Tablet("en-gb-x-gba-local"), AppSettings(spokenVoice = "tablet:en-gb-x-gba-local").voiceChoice)
        assertEquals(VoiceChoice.Tablet(null), AppSettings(neuralVoice = false).voiceChoice)
        // From a settings file as an older app left it.
        val f = File(tmp.root, "old.json")
        f.writeText("""{"neuralVoice": true, "spokenVoice": "natural:tts"}""")
        assertEquals(cori, SettingsStore(f).value.voiceChoice)
        assertEquals(
            SpeechRoute.Natural(ModelCatalog.TTS, path(ModelCatalog.TTS)),
            speechRoute(SettingsStore(f).value.voiceChoice, { it == ModelCatalog.TTS }, ::path),
        )
    }

    /**
     * Piper voices come out at different levels: Cori peaks around 0.15–0.35 where Lessac reached 0.7, which is
     * 6 dB or more quieter in a kitchen at the same volume. Natural speech is brought to one peak level before it is
     * played, never amplified more than four times, and silence stays silence.
     */
    @Test
    fun naturalSpeechIsBroughtToOneLevel() {
        fun peak(x: FloatArray) = x.maxOf { kotlin.math.abs(it) }
        val quiet = FloatArray(1000) { i -> 0.2f * kotlin.math.sin(i / 10.0).toFloat() }
        assertEquals(LEVEL_PEAK, peak(levelled(quiet)), 0.001f)
        val loud = FloatArray(1000) { i -> 0.95f * kotlin.math.sin(i / 10.0).toFloat() }
        assertEquals(LEVEL_PEAK, peak(levelled(loud)), 0.001f)
        val faint = FloatArray(1000) { i -> 0.01f * kotlin.math.sin(i / 10.0).toFloat() }
        assertEquals(0.04f, peak(levelled(faint)), 0.001f)
        assertTrue(levelled(FloatArray(1000)).all { it == 0f })
        // The shape is kept: only the scale changes.
        val l = levelled(quiet)
        assertEquals(quiet[17] / quiet[3], l[17] / l[3], 0.0001f)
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
        val norman = ModelCatalog.naturalVoices.single { it.displayName == "Norman" }.spec
        val route = speechRoute(VoiceChoice.Natural(norman.id), isReady = { true }, path = ::path)
        assertEquals(SpeechRoute.Natural(norman, path(norman)), route)
    }

    /** A voice that was removed, failed its download or never finished: the bundled voice answers instead. */
    @Test
    fun aMissingNaturalVoiceFallsBackToTheBundledOne() {
        val norman = ModelCatalog.naturalVoices.single { it.displayName == "Norman" }.spec
        val route = speechRoute(VoiceChoice.Natural(norman.id), isReady = { it == ModelCatalog.TTS }, path = ::path)
        assertEquals(SpeechRoute.Natural(ModelCatalog.TTS, path(ModelCatalog.TTS)), route)
        // A voice no longer in the catalog too.
        assertEquals(SpeechRoute.Natural(ModelCatalog.TTS, path(ModelCatalog.TTS)), speechRoute(VoiceChoice.Natural("tts-gone"), { true }, ::path))
        // And without the bundled one, the tablet's own voice.
        assertEquals(SpeechRoute.Tablet(null), speechRoute(VoiceChoice.Natural(norman.id), isReady = { false }, path = ::path))
    }

    @Test
    fun aTabletVoiceIsPassedOnByName() {
        assertEquals(SpeechRoute.Tablet("en-gb-x-gba-local"), speechRoute(VoiceChoice.Tablet("en-gb-x-gba-local"), { true }, ::path))
        assertEquals(SpeechRoute.Tablet(null), speechRoute(VoiceChoice.Tablet(null), { true }, ::path))
    }

    // ---- The natural voices on offer ----

    @Test
    fun naturalVoicesHavePlainNamesFromTheirOwnPiperNames() {
        val titles = ModelCatalog.naturalVoices.map { it.title(context) }
        assertEquals(
            listOf(
                "Cori · British English, female",
                "Norman · American English, male",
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
        assertEquals("American English", englishAccent(context, Locale.US))
        assertEquals("British English", englishAccent(context, Locale.UK))
        assertEquals("Australian English", englishAccent(context, Locale.forLanguageTag("en-AU")))
        assertEquals("Indian English", englishAccent(context, Locale.forLanguageTag("en-IN")))
        assertEquals("English", englishAccent(context, Locale.ENGLISH))
        assertEquals("English (Jamaica)", englishAccent(context, Locale.forLanguageTag("en-JM")))
    }

    // ---- Android's own voices ----

    private fun voice(name: String, tag: String, quality: Int = 400, network: Boolean = false, installed: Boolean = true) =
        TabletVoice(name, Locale.forLanguageTag(tag), quality, needsNetwork = network, installed = installed)

    /** A voice that needs the internet would send every answer off the tablet: it is never offered. */
    @Test
    fun onlyEnglishVoicesThatStayOnTheTabletAreOffered() {
        val list = TabletVoices.of(
            context,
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
        assertEquals("British English · GBA", voice("en-gb-x-gba-local", "en-GB").title(context))
        assertEquals("American English · standard", voice("en-US-language", "en-US").title(context))
        assertEquals("British English · Daniel", voice("Daniel", "en-GB").title(context))
        assertEquals("Very high quality", voice("a", "en-US", 500).qualityWords(context))
        assertEquals("High quality", voice("a", "en-US", 400).qualityWords(context))
        assertEquals("Normal quality", voice("a", "en-US", 300).qualityWords(context))
        assertEquals("Low quality", voice("a", "en-US", 100).qualityWords(context))
    }

    /** The voice is kept by name; when it disappears (engine updated or uninstalled), the engine's default speaks. */
    @Test
    fun aChosenTabletVoiceThatDisappearedFallsBackToTheDefault() {
        val gba = voice("en-gb-x-gba-local", "en-GB", 400)
        val sfg = voice("en-us-x-sfg-local", "en-US", 500)
        val list = TabletVoices.of(context, listOf(gba, sfg), defaultName = "en-gb-x-gba-local")
        assertEquals(sfg, list.pick("en-us-x-sfg-local"))
        assertEquals(gba, list.pick("en-gb-x-old-local"))
        assertEquals(gba, list.pick(null))
        // A default that needs the internet is not used either: the best voice on the tablet is.
        val online = TabletVoices.of(context, listOf(gba, sfg, voice("en-us-x-net-network", "en-US", 500, network = true)), defaultName = "en-us-x-net-network")
        assertEquals(sfg, online.pick(null))
        assertEquals(sfg, online.pick("en-us-x-net-network"))
        assertNull(TabletVoices.of(context, listOf(voice("en-us-x-net-network", "en-US", network = true)), null).pick(null))
    }

    /** Seven steps from 0.8 to 1.5, Normal in the middle; both voices take the same number (1.0 normal). */
    @Test
    fun speakingSpeedHasSevenSteps() {
        assertEquals(listOf(0.8f, 0.9f, 1.0f, 1.1f, 1.2f, 1.35f, 1.5f), SpeakingSpeed.entries.map { it.rate })
        assertEquals(SpeakingSpeed.NORMAL, SpeakingSpeed.of(1.0f))
        assertEquals("Normal", context.getString(SpeakingSpeed.NORMAL.labelRes))
        assertEquals("1.35×", context.getString(SpeakingSpeed.of(1.35f).labelRes))
        assertEquals(1.0f, AppSettings().speechRate)
        // Each step says in words how it compares with normal.
        assertEquals(SpeakingSpeed.entries.size, SpeakingSpeed.entries.map { context.getString(it.wordsRes) }.toSet().size)
    }

    /**
     * The old steps (0.85 Slower, 1.15 Faster) are still saved on tablets: they keep speaking at exactly that rate
     * until another step is chosen, and the chip nearest to it, on the side of normal, is the one shown chosen.
     */
    @Test
    fun oldSavedSpeedsStillWork() {
        assertEquals(SpeakingSpeed.SLOWER, SpeakingSpeed.of(0.85f))
        assertEquals(SpeakingSpeed.FASTER, SpeakingSpeed.of(1.15f))
        assertEquals(SpeakingSpeed.FASTEST, SpeakingSpeed.of(3f))
        assertEquals(SpeakingSpeed.SLOWEST, SpeakingSpeed.of(0.1f))
        // Nothing is rewritten: the rate spoken is the one saved.
        assertEquals(0.85f, SpeakingSpeed.spoken(0.85f))
        // A value no build ever wrote (hand-edited, or a corrupt file) is kept inside the range both engines take.
        assertEquals(1.5f, SpeakingSpeed.spoken(9f))
        assertEquals(0.8f, SpeakingSpeed.spoken(0f))
        assertEquals(1.0f, SpeakingSpeed.spoken(Float.NaN))
    }
}
