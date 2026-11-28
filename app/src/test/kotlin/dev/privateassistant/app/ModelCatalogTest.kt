package dev.privateassistant.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import dev.privateassistant.app.models.ModelCatalog
import dev.privateassistant.app.models.VoiceSex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ModelCatalogTest {
    /** The app's own string resources (docs/I18N-PLAN.md, step 0.3), so the words below are the screen's. */
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    /** The language model download failed on a real tablet because its content server was not recognised. */
    @Test
    fun downloadsMayFollowTheirSitesToContentServersAndNowhereElse() {
        for (host in listOf("github.com", "release-assets.githubusercontent.com", "objects.githubusercontent.com", "huggingface.co", "us.aws.cdn.hf.co", "cas-bridge.xethub.hf.co", "CDN-LFS.HF.CO")) {
            assertTrue(host, ModelCatalog.isDownloadHost(host))
        }
        for (host in listOf(null, "", "example.com", "hf.co.evil.example", "nothuggingface.co", "evilgithub.com", "github.com.attacker.net")) {
            assertFalse(host.toString(), ModelCatalog.isDownloadHost(host))
        }
    }

    @Test
    fun everyCatalogAddressStartsOnAnAllowedSite() {
        for (spec in ModelCatalog.all.filter { it.hosted }) assertTrue(spec.url, ModelCatalog.isDownloadHost(java.net.URI(spec.url).host))
    }

    /**
     * The command tier (docs/MODEL-PLAN.md, "In the app") is our own FunctionGemma fine-tune: pinned to the v4 weights
     * converted with four prefill sizes (32/64/128/256, 0.37 s a command on the tablet against 0.95 s for one size),
     * listed with the other models, and not hosted anywhere, so it is installed from a file only.
     */
    @Test
    fun theCommandTierIsTheFourPrefillV4FileAndIsNotHosted() {
        val spec = ModelCatalog.COMMAND
        assertTrue(spec in ModelCatalog.all)
        assertFalse(spec.hosted)
        assertFalse(spec.required)
        assertTrue(spec.dirName.endsWith(".litertlm"))
        assertTrue(spec.sizeBytes == 300_822_656L)
        assertTrue(spec.sha256 == "bc604ded3f4f042ee679612ef9445749ef758607843d600d756379bb7c010826")
        assertTrue(spec.url.endsWith("functiongemma-home-v4-mp"))
        // Our two fine-tunes are the only files not hosted anywhere.
        assertEquals(setOf(ModelCatalog.COMMAND, ModelCatalog.TALKER), ModelCatalog.all.filter { !it.hosted }.toSet())
        assertTrue(ModelCatalog.all.map { it.dirName }.toSet().size == ModelCatalog.all.size)
    }

    /**
     * The talker (docs/TALKER.md, "The fine-tune, round 1") is our fine-tune of Qwen3-0.6B, `talker-v1.gguf`, in place
     * of Qwen's untrained file: not hosted anywhere (installed from a file only), still optional, still installed as
     * `talker.gguf`, and pinned so that Qwen's file (639,446,688 bytes, `9465e63a…`) is not taken for it.
     */
    @Test
    fun theTalkerIsTheRoundOneFineTuneAndIsNotHosted() {
        val spec = ModelCatalog.TALKER
        assertTrue(spec in ModelCatalog.all)
        assertFalse(spec.hosted)
        assertFalse(spec.required)
        assertFalse(spec.bundled)
        assertEquals(ModelCatalog.notHosted("talker-v1.gguf"), spec.url)
        assertEquals("talker.gguf", spec.dirName)
        assertEquals(639_446_976L, spec.sizeBytes)
        assertEquals("deec01cc6bf4bae2e30f8f5255a6a8af0a08817ce42ecfdd8a171e716391a2cd", spec.sha256)
        assertFalse(spec.sha256 == "9465e63a22add5354d9bb4b99e90117043c7124007664907259bd16d043bb031")
        assertEquals(R.string.models_talker_purpose, spec.purposeRes)
    }

    @Test
    fun everyModelIsPinnedAndTheBuildChecksTheSameHashes() {
        val build = java.io.File("build.gradle.kts").readText()
        for (spec in ModelCatalog.all) {
            assertTrue(spec.id, Regex("[0-9a-f]{64}").matches(spec.sha256))
            assertTrue(spec.id, spec.sizeBytes > 0 && kotlin.math.abs(spec.sizeBytes / 1_000_000 - spec.sizeMb) <= spec.sizeMb / 10 + 1)
            if (spec.bundled) assertTrue("${spec.id} hash in FetchSpeechModels", spec.sha256 in build)
        }
    }

    /**
     * The natural voices: the bundled Cori and a few official sherpa-onnx Piper voices, US and British, male and
     * female, each an optional download from k2-fsa's tts-models release, managed like every other model, with its
     * licence recorded. No voice whose recordings are licensed for non-commercial or research use only.
     */
    @Test
    fun naturalVoicesAreOfficialPiperVoicesWithFreeLicences() {
        val voices = ModelCatalog.naturalVoices
        assertTrue(voices.size in 4..6)
        assertTrue(voices.first().spec === ModelCatalog.TTS)
        assertTrue(voices.single { it.spec.bundled }.spec === ModelCatalog.TTS)
        for (v in voices) {
            assertTrue(v.spec.id, v.spec in ModelCatalog.all)
            assertFalse(v.spec.id, v.spec.required)
            assertTrue(v.spec.url, v.spec.url.startsWith("https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/vits-piper-en_"))
            assertTrue(v.spec.url, v.spec.url.endsWith("/${v.spec.dirName}.tar.bz2"))
            val licence = v.licence(context)
            assertTrue(v.spec.id, licence.isNotBlank())
            assertFalse(v.spec.id, "NC" in licence || "non-commercial" in licence.lowercase() || "research" in licence.lowercase())
        }
        val kinds = voices.map { it.locale to it.sex }.toSet()
        for (kind in listOf("en_US" to VoiceSex.MALE, "en_GB" to VoiceSex.FEMALE, "en_GB" to VoiceSex.MALE)) assertTrue("$kind", kind in kinds)
    }

    /**
     * The voice that comes with the app is public domain: Cori (British English, female, LibriVox recordings), in
     * place of Lessac, whose recordings (Blizzard 2013) are licensed for research only. Lessac is gone from the APK
     * and the catalog. Alba and Northern English stay as downloads, but they were fine-tuned from Lessac, so they
     * say so where they are listed.
     */
    @Test
    fun theBundledVoiceIsPublicDomainAndLessacIsGone() {
        val bundled = ModelCatalog.naturalVoices.single { it.spec.bundled }
        assertEquals("Cori", bundled.displayName)
        assertEquals("en_GB", bundled.locale)
        assertEquals("Public domain", bundled.licence(context))
        assertEquals(null, bundled.lineage(context))
        assertTrue(ModelCatalog.all.none { "lessac" in it.dirName || "lessac" in it.url })
        val build = java.io.File("build.gradle.kts").readText()
        assertFalse("the APK still packs Lessac", "lessac" in build)
        assertTrue("the APK packs ${bundled.spec.dirName}", "tts-models/${bundled.spec.dirName}.tar.bz2" in build)
        for (name in listOf("Alba", "Northern English")) {
            val v = ModelCatalog.naturalVoices.single { it.displayName == name }
            assertTrue(name, v.lineage(context).orEmpty().contains("Lessac"))
        }
        assertEquals(null, ModelCatalog.naturalVoices.single { it.displayName == "Norman" }.lineage(context))
        // A tablet that unpacked Lessac before has its 78 MB deleted at start, marker and any half download with it.
        for (f in listOf("vits-piper-en_US-lessac-medium", ".tts.ready", "tts.part", "tts.part.meta")) assertTrue(f, f in ModelCatalog.retiredFiles)
    }
}
