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
        for (spec in ModelCatalog.all) assertTrue(spec.url, ModelCatalog.isDownloadHost(java.net.URI(spec.url).host))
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
