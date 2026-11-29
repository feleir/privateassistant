package dev.privateassistant.app

import android.content.Intent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import dev.privateassistant.app.models.ModelCatalog
import dev.privateassistant.app.models.ModelState
import dev.privateassistant.app.testing.readyTablet
import dev.privateassistant.app.ui.AppRoot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

/**
 * Settings → Tablet & privacy → Downloads, the fast language model's row: the app fetches our FunctionGemma fine-tune
 * from Hugging Face, so the row carries the notice the Gemma Terms of Use require of a redistribution (section 3.1),
 * with links to the terms and the Prohibited Use Policy (docs/LICENSING.md, checklist item 14). No other row has it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1280dp-h800dp-land-hdpi")
class DownloadsNoticeTest {
    @get:Rule
    val compose = createComposeRule()

    private val app get() = ApplicationProvider.getApplicationContext<App>()
    private val graph get() = app.graph

    private val notice = "Gemma is provided under and subject to the Gemma Terms of Use found at gemma.ai/resources/terms."

    private fun openDownloads() {
        readyTablet(graph)
        compose.setContent { AppRoot(graph, onVoiceSettingChanged = {}, nightOverride = false) }
        compose.waitForIdle()
        compose.onNodeWithText("Settings").performClick()
        compose.waitForIdle()
        compose.onAllNodesWithText("Tablet & privacy")[0].performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Downloads").performClick()
        compose.waitForIdle()
    }

    private fun opened(): String? = Shadows.shadowOf(app).nextStartedActivity?.takeIf { it.action == Intent.ACTION_VIEW }?.dataString

    @Test
    fun theFastLanguageModelsRowShowsTheGemmaNoticeWithItsLinks() {
        openDownloads()
        compose.onNodeWithText(notice).performScrollTo().assertIsDisplayed()
        assertEquals("one notice on the page", 1, compose.onAllNodesWithText(notice).fetchSemanticsNodes().size)
        compose.onNodeWithText("Gemma Terms of Use").performScrollTo().performClick()
        assertEquals("https://gemma.ai/resources/terms/", opened())
        compose.onNodeWithText("Prohibited Use Policy").performScrollTo().performClick()
        assertEquals("https://gemma.ai/resources/prohibited-use/", opened())
    }

    /** The notice stays while the file downloads, is installed, or could not be fetched: it is about the file itself. */
    @Test
    fun theNoticeStaysWhateverTheDownloadsState() {
        graph.models.showStateForPreview(ModelCatalog.COMMAND_TIER, ModelState.Failed(app.getString(R.string.models_not_on_hugging_face)))
        openDownloads()
        compose.onNodeWithText(notice).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("The model isn't available from Hugging Face yet. Try again later, or install the file with From file.").performScrollTo().assertIsDisplayed()
        graph.models.showReadyForPreview(ModelCatalog.COMMAND_TIER)
        compose.waitForIdle()
        compose.onNodeWithText(notice).performScrollTo().assertIsDisplayed()
        assertTrue(compose.onAllNodesWithText("Gemma Terms of Use").fetchSemanticsNodes().isNotEmpty())
    }
}
