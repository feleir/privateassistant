package dev.privateassistant.app

import dev.privateassistant.app.models.ModelCatalog
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelCatalogTest {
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
     * The command tier (docs/MODEL-PLAN.md, "In the app") is our own FunctionGemma fine-tune: pinned to the v2 weights
     * converted with four prefill sizes (32/64/128/256, 0.37 s a command on the tablet against 0.95 s), listed with the
     * other models, and not hosted anywhere, so it is installed from a file only.
     */
    @Test
    fun theCommandTierIsTheFourPrefillV2FileAndIsNotHosted() {
        val spec = ModelCatalog.COMMAND
        assertTrue(spec in ModelCatalog.all)
        assertFalse(spec.hosted)
        assertFalse(spec.required)
        assertTrue(spec.dirName.endsWith(".litertlm"))
        assertTrue(spec.sizeBytes == 300_822_656L)
        assertTrue(spec.sha256 == "b38ce0bf6d4d9e013ec6fba2a77b396a77454ec700f6b6979d63a7f533e7d3f8")
        assertTrue(ModelCatalog.all.filter { it !== spec }.all { it.hosted })
        assertTrue(ModelCatalog.all.map { it.dirName }.toSet().size == ModelCatalog.all.size)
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
}
