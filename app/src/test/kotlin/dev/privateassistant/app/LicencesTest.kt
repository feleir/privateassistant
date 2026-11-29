package dev.privateassistant.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import dev.privateassistant.app.ui.LicenceDoc
import dev.privateassistant.app.ui.licencePages
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The Open-source licences page reads what the build put in `assets/licenses/` (app/build.gradle.kts, `licenceAssets`):
 * every text it lists is there, in full, and the ones the licences require say what they should.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LicencesTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private fun read(doc: LicenceDoc): String = context.assets.open(doc.assetPath).bufferedReader().use { it.readText() }

    @Test
    fun everyListedTextIsInTheApk() {
        for (doc in LicenceDoc.entries) assertTrue("${doc.file} is empty", read(doc).isNotBlank())
        assertEquals("one file per entry", LicenceDoc.entries.size, LicenceDoc.entries.map { it.file }.toSet().size)
    }

    @Test
    fun theTextsAreTheOnesTheLicencesAskFor() {
        assertTrue(read(LicenceDoc.GPL).contains("GNU GENERAL PUBLIC LICENSE") && read(LicenceDoc.GPL).contains("Version 3, 29 June 2007"))
        assertTrue(read(LicenceDoc.APACHE).contains("Apache License") && read(LicenceDoc.APACHE).contains("Version 2.0, January 2004"))
        val notices = read(LicenceDoc.THIRD_PARTY)
        for (must in listOf("eSpeak NG", "GPL-3.0-or-later", "Apache Commons Compress", "Weather data by Open-Meteo.com", "GigaSpeech", "Silero", "Useful Sensors", "not affiliated")) {
            assertTrue("the notices name $must", must in notices)
        }
        // LiteRT-LM's notice file comes unchanged from its AAR: about 2.2 MB.
        assertTrue(read(LicenceDoc.LITERT_LM).length > 2_000_000)
        assertTrue("Microsoft" in read(LicenceDoc.ONNX_RUNTIME_LICENCE))
    }

    @Test
    fun longTextsArePagedAndWindowsLineEndsMadePlain() {
        assertEquals(listOf("a\nb", "c"), licencePages("a\r\nb\r\nc\r\n", linesPerPage = 2))
        assertEquals(listOf(""), licencePages(""))
        val pages = licencePages(read(LicenceDoc.LITERT_LM))
        assertTrue(pages.size > 100)
        assertTrue(pages.none { '\r' in it })
    }
}
