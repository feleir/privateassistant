package dev.privateassistant.core.i18n

import dev.privateassistant.core.HomeConfig
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The registry, the English pack's identity and the household's language setting (docs/I18N-PLAN.md, phase 0.2). */
class LanguagesTest {
    private val english get() = Languages.DEFAULT

    @Test
    fun englishIsTheOnlyPackAndTheDefault() {
        assertEquals(listOf("en"), Languages.all.map { it.tag })
        assertEquals("en", Languages.DEFAULT_TAG)
        assertEquals("en", english.tag)
        assertEquals("English", english.name)
        assertEquals("lang/en", english.folder)
    }

    /** Phase 0.5 formats dates and numbers with the pack's locale: English's must be exactly what the app uses today. */
    @Test
    fun englishFormatsAsTheAppDoesToday() {
        assertEquals(Locale.ENGLISH, english.locale)
    }

    @Test
    fun aTagFindsItsPackByTagThenByLanguage() {
        assertSame(english, Languages.of("en"))
        assertSame(english, Languages.of("EN"))
        assertSame(english, Languages.of("en-GB"))
        assertSame(english, Languages.of("en_US"))
        assertSame(english, Languages.find(" en-AU "))
    }

    /** A tag with no pack (a later version's language, a hand-edited file) is English, never a failure. */
    @Test
    fun anUnknownTagIsEnglish() {
        for (tag in listOf(null, "", "  ", "es-ES", "es", "xx", "not a tag")) {
            assertNull(Languages.find(tag), "$tag")
            assertSame(english, Languages.of(tag), "$tag")
        }
    }

    /** As [dev.privateassistant.app.voice.SpeechEngine.language] did before packs: the tablet's English, else US English. */
    @Test
    fun theRecogniserFollowsTheTabletsEnglishAndIsOtherwiseUsEnglish() {
        assertEquals("en-GB", english.recognizerTag(Locale.UK))
        assertEquals("en-US", english.recognizerTag(Locale.US))
        assertEquals("en-AU", english.recognizerTag(Locale.forLanguageTag("en-AU")))
        assertEquals("en-US", english.recognizerTag(Locale.ENGLISH))
        assertEquals("en-US", english.recognizerTag(Locale.GERMANY))
        assertEquals("en-US", english.recognizerTag(Locale.forLanguageTag("es-ES")))
    }

    @Test
    fun aPackIsReadFromItsProperties() {
        val pack = LanguagePack.parse(
            "es-ES",
            mapOf("tag" to "es-ES", "name" to "Español", "recognizer" to "es-ES", "models.voice" to "tts-davefx, tts-sharvard", "nlu" to "nlu/es"),
        ) { null }
        assertEquals(Locale.forLanguageTag("es-ES"), pack.locale)
        assertEquals("Español", pack.name)
        assertEquals("lang/es-ES", pack.folder)
        assertEquals(mapOf(ModelRole.VOICE to listOf("tts-davefx", "tts-sharvard")), pack.models)
        assertEquals("nlu/es", pack.nluAssets)
        assertEquals("es-MX", pack.recognizerTag(Locale.forLanguageTag("es-MX")))
        assertEquals("es-ES", pack.recognizerTag(Locale.UK))
        assertNull(pack.text(PackFile.REPLIES))
    }

    @Test
    fun aBrokenPackIsRefused() {
        val good = mapOf("tag" to "en", "name" to "English", "recognizer" to "en-US")
        fun parse(p: Map<String, String>) = LanguagePack.parse("en", p) { null }
        parse(good)
        assertFailsWith<IllegalArgumentException>("tag differs from the folder") { parse(good + ("tag" to "en-GB")) }
        assertFailsWith<IllegalArgumentException>("no name") { parse(good - "name") }
        assertFailsWith<IllegalArgumentException>("blank name") { parse(good + ("name" to " ")) }
        assertFailsWith<IllegalArgumentException>("no recogniser") { parse(good - "recognizer") }
        assertFailsWith<IllegalArgumentException>("recogniser in another language") { parse(good + ("recognizer" to "de-DE")) }
        assertFailsWith<IllegalArgumentException>("unknown key") { parse(good + ("nmae" to "English")) }
        assertFailsWith<IllegalArgumentException>("unknown model role") { parse(good + ("models.wakeword" to "wake")) }
        assertFailsWith<IllegalArgumentException>("empty model list") { parse(good + ("models.wake" to " , ")) }
        assertFailsWith<IllegalArgumentException>("not a BCP 47 tag") { LanguagePack.parse("en_GB", good + ("tag" to "en_GB")) { null } }
    }

    // --- HomeConfig.language

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    @Test
    fun theHouseholdLanguageIsEnglishByDefault() {
        assertEquals("en", HomeConfig().language)
        assertSame(english, Languages.of(HomeConfig().language))
    }

    /** Settings saved before the language setting existed load as English, with everything else kept. */
    @Test
    fun settingsSavedWithoutALanguageStillLoad() {
        val old = json.decodeFromString(HomeConfig.serializer(), """{"defaultRoom": "Kitchen", "useFahrenheit": true}""")
        assertEquals("en", old.language)
        assertEquals("Kitchen", old.defaultRoom)
        assertTrue(old.usMeasures)
    }

    /** A tag with no pack here (saved by a later version) is kept as it is, and the assistant speaks English meanwhile. */
    @Test
    fun aLanguageWithNoPackIsKeptAndReadAsEnglish() {
        val later = json.decodeFromString(HomeConfig.serializer(), """{"language": "es-ES"}""")
        assertEquals("es-ES", later.language)
        assertSame(english, Languages.of(later.language))
        val saved = json.parseToJsonElement(json.encodeToString(HomeConfig.serializer(), later)).jsonObject
        assertEquals("es-ES", saved["language"]?.jsonPrimitive?.content)
    }
}
