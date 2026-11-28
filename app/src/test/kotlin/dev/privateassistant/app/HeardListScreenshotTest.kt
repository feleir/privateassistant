package dev.privateassistant.app

import android.Manifest
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureRoboImage
import dev.privateassistant.app.models.ModelCatalog
import dev.privateassistant.app.voice.HeardEntry
import dev.privateassistant.app.voice.VoicePhase
import dev.privateassistant.app.voice.VoiceUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Settings → Voice → "Keep a list of what I heard (on this tablet only)" and its page.
 * Images: docs/ux/proposed/89-settings-voice-heard-*.png.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w1280dp-h800dp-land-hdpi")
class HeardListScreenshotTest {
    @get:Rule
    val compose = createComposeRule()

    private val app get() = ApplicationProvider.getApplicationContext<App>()
    private val graph get() = app.graph

    private fun at(hour: Int, minute: Int) = LocalDateTime.of(2026, 11, 27, hour, minute).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    private fun populate(theme: String) {
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        for (spec in listOf(ModelCatalog.WAKE, ModelCatalog.VAD, ModelCatalog.STT)) graph.models.showReadyForPreview(spec)
        graph.settings.update { it.copy(onboardingDone = true, lookupChoiceMade = true, voiceEnabled = true, theme = theme, roomTaps = 1, firstUseAtMillis = 1L) }
        graph.voice.showForPreview(VoiceUiState(phase = VoicePhase.IDLE, micActive = true))
    }

    private fun fill() {
        val log = graph.heardLog
        log.add(HeardEntry(at(19, 2), listOf("Turn on the kitchen"), listOf(null), 0, "Android", false, "command model, done, control_lights"))
        log.add(HeardEntry(at(19, 4), listOf("Blake", "play", "Blake."), listOf(0.52f, 0.41f, 0.07f), 1, "Android", false, "command model, done, control_tv"))
        log.add(HeardEntry(at(19, 4), listOf("Pause the TV"), listOf(null), 0, "Android", true, "command model, done, control_tv"))
        log.add(HeardEntry(at(19, 9), listOf("Open Netflix"), listOf(null), 0, "Moonshine (Android: no match, error 7)", false, "command model, done, open_tv_app"))
        log.add(HeardEntry(at(19, 10), listOf("Thanks"), listOf(null), 0, "Android", true, "command model, declined, no action; not a request, conversation ended"))
    }

    private fun show() {
        compose.setContent { dev.privateassistant.app.ui.AppRoot(graph, onVoiceSettingChanged = {}, nightOverride = false) }
        compose.waitForIdle()
        compose.onNodeWithText("Settings").performClick()
        compose.waitForIdle()
        compose.onAllNodesWithText("Voice")[0].performClick()
        compose.waitForIdle()
    }

    private fun shot(name: String) {
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("../docs/ux/proposed/$name.png")
    }

    @Test
    fun offByDefaultThenAPageOfWhatItHeard() {
        populate("midnight")
        show()
        compose.onNodeWithText(app.getString(R.string.heardlist_log_title)).performScrollTo().assertIsOff()
        assertTrue(compose.onAllNodesWithText("What I heard").fetchSemanticsNodes().isEmpty())
        compose.onNodeWithText(app.getString(R.string.heardlist_log_title)).performClick()
        compose.waitForIdle()
        assertTrue(graph.settings.value.keepHeardLog)
        compose.onNodeWithText(app.getString(R.string.heardlist_log_title)).assertIsOn()
        fill()
        compose.onNodeWithText("What I heard").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("5 requests").assertIsDisplayed()
        shot("89-settings-voice-heard-on")
        compose.onNodeWithText("What I heard").performClick()
        compose.waitForIdle()
        // The choice and what it was chosen over, the follow-up, and Moonshine standing in for Android.
        compose.onNodeWithText("“play” (0.41)").assertIsDisplayed()
        compose.onNodeWithText("Chosen over: “Blake” (0.52), “Blake.” (0.07)").assertIsDisplayed()
        compose.onAllNodesWithText("follow-up", substring = true)[0].assertIsDisplayed()
        compose.onNodeWithText("Moonshine (Android: no match, error 7)", substring = true).assertIsDisplayed()
        shot("89-settings-voice-heard-list")
    }

    @Test
    fun clearingEmptiesItAndSwitchingOffDeletesIt() {
        populate("paper")
        graph.settings.update { it.copy(keepHeardLog = true) }
        fill()
        show()
        compose.onNodeWithText("What I heard").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Clear the list").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Delete").performClick()
        compose.waitForIdle()
        assertEquals(0, graph.heardLog.entries.value.size)
        compose.onNodeWithText("Nothing yet. Say the wake phrase and a request.").assertIsDisplayed()
        shot("89-settings-voice-heard-empty-paper")
        graph.heardLog.add(HeardEntry(at(20, 0), listOf("play"), listOf(null), 0, "Android", false, "command model, done, control_tv"))
        assertTrue(graph.heardLog.file.exists())
        graph.settings.update { it.copy(keepHeardLog = false) }
        compose.waitForIdle()
        // AppGraph deletes the list when the setting goes off.
        compose.waitUntil(5_000) { graph.heardLog.entries.value.isEmpty() }
        assertFalse(graph.heardLog.file.exists())
    }
}
