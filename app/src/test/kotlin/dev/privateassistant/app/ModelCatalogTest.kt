package dev.privateassistant.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import dev.privateassistant.app.models.PackModels
import dev.privateassistant.app.models.ModelCatalog
import dev.privateassistant.app.models.VoiceSex
import dev.privateassistant.core.i18n.Languages
import dev.privateassistant.core.i18n.ModelRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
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
        // us.aws.cdn.hf.co is where Hugging Face's `resolve` sent public files on 29 November 2026 (Xet storage);
        // cas-bridge.xethub.hf.co and the cdn-lfs hosts are where it sent them before.
        for (host in listOf("github.com", "release-assets.githubusercontent.com", "objects.githubusercontent.com", "huggingface.co", "us.aws.cdn.hf.co", "cas-bridge.xethub.hf.co", "CDN-LFS.HF.CO", "cdn-lfs-us-1.hf.co")) {
            assertTrue(host, ModelCatalog.isDownloadHost(host))
        }
        for (host in listOf(null, "", "example.com", "hf.co.evil.example", "nothuggingface.co", "evilgithub.com", "github.com.attacker.net")) {
            assertFalse(host.toString(), ModelCatalog.isDownloadHost(host))
        }
    }

    /** Hugging Face's own hosts: a refusal from one of them means the file is not public there (yet). */
    @Test
    fun huggingFaceHostsAreKnownByTheirDomains() {
        for (host in listOf("huggingface.co", "us.aws.cdn.hf.co", "cas-bridge.xethub.hf.co", "cdn-lfs.huggingface.co")) assertTrue(host, ModelCatalog.isHuggingFaceHost(host))
        for (host in listOf(null, "github.com", "release-assets.githubusercontent.com", "nothuggingface.co", "hf.co.evil.example")) assertFalse(host.toString(), ModelCatalog.isHuggingFaceHost(host))
    }

    @Test
    fun everyCatalogAddressStartsOnAnAllowedSite() {
        for (spec in ModelCatalog.all.filter { it.hosted }) assertTrue(spec.url, ModelCatalog.isDownloadHost(java.net.URI(spec.url).host))
    }

    /** Every model in the catalog has a download now: none is left "not hosted". */
    @Test
    fun everyModelHasADownload() {
        assertEquals(emptyList<String>(), ModelCatalog.all.filter { !it.hosted }.map { it.id })
    }

    /**
     * The command tier (docs/MODEL-PLAN.md, "In the app") is our own FunctionGemma fine-tune: pinned to the v6 weights
     * converted int8 with four prefill sizes (32/64/128/256, 0.37 s a command on the tablet against 0.95 s for one size),
     * listed with the other models, and downloaded from our Hugging Face repository at the upload's commit
     * (docs/PUBLISHING-MODELS.md, "After the upload"), so a later push can never change what the app fetches. The v4
     * file has the same size (`bc604ded…0826`), so only the hash tells them apart. Its row carries the notice the Gemma
     * Terms of Use require of a redistribution (section 3.1), with links to the terms and the Prohibited Use Policy.
     */
    @Test
    fun theCommandTierIsTheFourPrefillV6FileFromHuggingFaceAtAPinnedCommit() {
        val spec = ModelCatalog.COMMAND_TIER
        assertTrue(spec in ModelCatalog.all)
        assertTrue(spec.hosted)
        assertFalse(spec.required)
        assertFalse(spec.bundled)
        assertTrue(spec.dirName.endsWith(".litertlm"))
        assertEquals(300_822_656L, spec.sizeBytes)
        assertEquals("3b6070a66ffc29e874968a55a71009bbb677895ee64e0b5cdd6bcd668c907e40", spec.sha256)
        assertEquals(
            "https://huggingface.co/Feleir/privateassistant-functiongemma-home/resolve/4dbc7949a4b143de6fc90381c3bc2644c77adbca/functiongemma-home_q8_ekv1024.litertlm",
            spec.url,
        )
        assertPinnedToACommit(spec.url)
        assertTrue(ModelCatalog.all.map { it.dirName }.toSet().size == ModelCatalog.all.size)

        val notice = spec.notice
        assertNotNull(notice)
        assertEquals("Gemma is provided under and subject to the Gemma Terms of Use found at gemma.ai/resources/terms.", context.getString(notice!!.textRes))
        assertEquals(
            listOf("Gemma Terms of Use" to "https://gemma.ai/resources/terms/", "Prohibited Use Policy" to "https://gemma.ai/resources/prohibited-use/"),
            notice.links.map { context.getString(it.labelRes) to it.url },
        )
        // No other model carries Gemma's notice: the talker is Apache-2.0, and nothing else is Gemma.
        assertEquals(listOf(ModelCatalog.COMMAND_TIER), ModelCatalog.all.filter { it.notice != null })
    }

    /**
     * The talker (docs/TALKER.md, "The fine-tune, round 2") is our fine-tune of Qwen3-0.6B, `talker-v2.gguf`, in place
     * of round 1's `talker-v1.gguf` and Qwen's untrained file: downloaded from our Hugging Face repository at the
     * upload's commit, still optional, still installed as `talker.gguf`, and pinned by its hash, since round 1's file has
     * the same size (639,446,976 bytes, `deec01cc…`) and Qwen's (639,446,688 bytes, `9465e63a…`) must not be taken for it
     * either.
     */
    @Test
    fun theTalkerIsTheRoundTwoFineTuneFromHuggingFaceAtAPinnedCommit() {
        val spec = ModelCatalog.TALKER
        assertTrue(spec in ModelCatalog.all)
        assertTrue(spec.hosted)
        assertFalse(spec.required)
        assertFalse(spec.bundled)
        assertEquals(
            "https://huggingface.co/Feleir/privateassistant-talker-qwen3-0.6b-gguf/resolve/a890e339439d7c1c2ae0fec568d778ff0390e913/talker-v2.gguf",
            spec.url,
        )
        assertPinnedToACommit(spec.url)
        assertEquals("talker.gguf", spec.dirName)
        assertEquals(639_446_976L, spec.sizeBytes)
        assertEquals("6ebaac3fa06bb6fe26d219d56a91d55e3eb9ab000a033474544f2cf28197920b", spec.sha256)
        assertFalse(spec.sha256 == "deec01cc6bf4bae2e30f8f5255a6a8af0a08817ce42ecfdd8a171e716391a2cd")
        assertFalse(spec.sha256 == "9465e63a22add5354d9bb4b99e90117043c7124007664907259bd16d043bb031")
        assertEquals(R.string.models_talker_purpose, spec.purposeRes)
    }

    /** A Hugging Face address names a 40-hex commit, never a branch such as `main`, which a later push would move. */
    private fun assertPinnedToACommit(url: String) {
        val uri = java.net.URI(url)
        assertEquals("https", uri.scheme)
        assertTrue(ModelCatalog.isDownloadHost(uri.host))
        assertTrue(ModelCatalog.isHuggingFaceHost(uri.host))
        assertTrue(url, Regex("""^/[^/]+/[^/]+/resolve/[0-9a-f]{40}/[^/]+$""").matches(uri.path))
    }

    /**
     * Phase 0.7 (docs/ADDING-A-LANGUAGE.md §2.4–2.6; decision 10 in docs/I18N-PLAN.md, one model set per language): every id a language pack names
     * (`models.<role>` in its pack.properties) is in the catalog and marked with that pack's language; every model in
     * the catalog is a pack's or shared by every language (voice detection only); and English's set is exactly the
     * models the app chose before the catalog was keyed by language, in the same order.
     */
    @Test
    fun everyModelAPackNamesIsInTheCatalogInThePacksLanguage() {
        val tags = Languages.all.map { it.tag }.toSet()
        for (pack in Languages.all) {
            assertEquals(pack.tag, ModelRole.entries.toSet(), pack.models.keys)
            for ((role, ids) in pack.models) for (id in ids) {
                val spec = ModelCatalog.byId(id)
                assertNotNull("${pack.tag}: models.${role.key} names $id, which ModelCatalog does not have", spec)
                assertEquals("${pack.tag}: $id's language", pack.tag, spec!!.language)
            }
            PackModels.of(pack) // resolves every role, and each voice to a natural voice
        }
        val named = Languages.all.flatMap { it.models.values.flatten() }.toSet()
        for (spec in ModelCatalog.all) {
            assertTrue("${spec.id}: \"${spec.language}\" is not a language pack", spec.language == ModelCatalog.ANY_LANGUAGE || spec.language in tags)
            if (spec.language != ModelCatalog.ANY_LANGUAGE) assertTrue("${spec.id} (${spec.language}) is in no pack's models", spec.id in named)
        }
        assertEquals(listOf(ModelCatalog.VAD), ModelCatalog.all.filter { it.language == ModelCatalog.ANY_LANGUAGE })

        val en = PackModels.of(Languages.DEFAULT)
        assertEquals(ModelCatalog.all, en.all)
        assertEquals(listOf(ModelCatalog.WAKE, ModelCatalog.VAD, ModelCatalog.STT), en.voiceModels)
        assertEquals(listOf(ModelCatalog.STT, ModelCatalog.STT_BETTER), en.speech.take(2))
        assertEquals(ModelCatalog.recognisers, en.recognisers)
        assertEquals(ModelCatalog.naturalVoices, en.voices)
        assertSame(ModelCatalog.TTS, en.defaultVoice.spec)
        assertSame(ModelCatalog.COMMAND_TIER, en.commandTier)
        assertSame(ModelCatalog.TALKER, en.talker)
        // The larger recogniser once it is installed, as before.
        assertSame(ModelCatalog.STT, en.recogniser { false }.spec)
        assertSame(ModelCatalog.STT_BETTER, en.recogniser { it === ModelCatalog.STT_BETTER }.spec)
        // An advanced recogniser is used only when chosen, and only once installed; a downloaded one is not used unasked.
        assertSame(ModelCatalog.STT, en.recogniser { it === ModelCatalog.STT_WHISPER_BASE }.spec)
        assertSame(ModelCatalog.STT_WHISPER_BASE, en.recogniser("stt-whisper-base") { true }.spec)
        assertSame(ModelCatalog.STT_BETTER, en.recogniser("stt-whisper-base") { it !== ModelCatalog.STT_WHISPER_BASE }.spec)
        assertSame(ModelCatalog.STT, en.recogniser("no-such-model") { it === ModelCatalog.STT }.spec)
        // Tiny can be chosen over an installed Base.
        assertSame(ModelCatalog.STT, en.recogniser("stt") { true }.spec)
        // Only the default language's speech models come with the app.
        assertTrue(en.voiceModels.all { it.bundled } && en.defaultVoice.spec.bundled)
        assertEquals("nlu/en", Languages.DEFAULT.nluAssets)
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

    /**
     * The offline recognisers (docs/SPEECH.md, "More recognisers, measured"): every one an official sherpa-onnx archive
     * from k2-fsa's asr-models release, optional except the bundled Tiny, with a licence an Apache-2.0 app may use and
     * pass on (no non-commercial or research-only weights), and only the files it runs unpacked.
     */
    @Test
    fun offlineRecognisersAreOfficialArchivesWithFreeLicences() {
        val all = ModelCatalog.recognisers
        assertEquals(all.map { it.spec }.toSet().size, all.size)
        assertSame(ModelCatalog.STT, all.single { it.spec.bundled }.spec)
        for (r in all) {
            assertTrue(r.spec.id, r.spec in ModelCatalog.all)
            assertTrue(r.spec.url, r.spec.url == "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/${r.spec.dirName}.tar.bz2")
            if (!r.spec.bundled) assertFalse(r.spec.id, r.spec.required)
            val licence = context.getString(r.licenceRes)
            assertTrue(r.spec.id, licence.isNotBlank())
            assertFalse(r.spec.id, "NC" in licence || "non-commercial" in licence.lowercase() || "research" in licence.lowercase())
        }
        for (r in all.filter { it.family == dev.privateassistant.app.models.RecogniserFamily.WHISPER }) {
            assertEquals(r.spec.id, listOf("${r.prefix}-encoder.int8.onnx", "${r.prefix}-decoder.int8.onnx", "${r.prefix}-tokens.txt"), r.spec.keep)
            assertEquals("MIT", context.getString(r.licenceRes))
            // Whisper's encoder gets some silence after the request, at most its 30 s window (3,000 frames).
            assertTrue(r.spec.id, r.whisperTail in 50..3000)
        }
        // tiny.en and base.en repeat short commands unless given their full window (docs/SPEECH.md).
        for (spec in listOf(ModelCatalog.STT_WHISPER_TINY, ModelCatalog.STT_WHISPER_BASE)) assertEquals(3000, all.single { it.spec === spec }.whisperTail)
        assertEquals(listOf(ModelCatalog.STT_ZIPFORMER), all.filter { it.hotwords }.map { it.spec })
        assertTrue("bpe.model" in ModelCatalog.STT_ZIPFORMER.keep)
        assertTrue("NVIDIA" in context.getString(all.single { it.spec === ModelCatalog.STT_PARAKEET }.licenceRes))
    }
}
