package dev.privateassistant.app

import android.Manifest
import android.provider.Settings
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureRoboImage
import dev.privateassistant.app.data.AppSettings
import dev.privateassistant.app.models.ModelCatalog
import dev.privateassistant.app.ui.AppRoot
import dev.privateassistant.core.ClockFormat
import dev.privateassistant.core.ClockStyle
import dev.privateassistant.core.ClockWords
import dev.privateassistant.core.NewsFeeds
import dev.privateassistant.app.voice.VoicePhase
import dev.privateassistant.app.voice.VoiceUiState
import org.junit.After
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

/**
 * Settings → Your home → Units and clock, its clock (24-hour, 12-hour or like the tablet, for every clock and every spoken time) and
 * Settings → Tablet & privacy → Advanced → News feed (a publisher from a list, or a custom address). Shots land in
 * `docs/ux/proposed` as 90-*.png.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w1280dp-h800dp-land-hdpi")
class ClockAndNewsSettingsTest {
    @get:Rule
    val compose = createComposeRule()

    private val app get() = ApplicationProvider.getApplicationContext<App>()
    private val graph get() = app.graph

    @After
    fun restore() {
        ClockFormat.current = ClockFormat()
    }

    private fun tabletClock(value: String) = Settings.System.putString(app.contentResolver, Settings.System.TIME_12_24, value)

    private fun show(settings: (AppSettings) -> AppSettings = { it }) {
        Shadows.shadowOf(app).grantPermissions(
            Manifest.permission.RECORD_AUDIO, Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.POST_NOTIFICATIONS,
        )
        for (spec in listOf(ModelCatalog.WAKE, ModelCatalog.VAD, ModelCatalog.STT)) graph.models.showReadyForPreview(spec)
        graph.settings.update { settings(it.copy(onboardingDone = true, lookupChoiceMade = true, voiceEnabled = true, theme = "midnight", roomTaps = 1, firstUseAtMillis = 1L)) }
        graph.voice.showForPreview(VoiceUiState(phase = VoicePhase.IDLE, micActive = true))
        compose.setContent { AppRoot(graph, onVoiceSettingChanged = {}, nightOverride = false) }
        compose.waitForIdle()
    }

    private fun shot(name: String) {
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("../docs/ux/proposed/$name.png")
    }

    // --- Clock -------------------------------------------------------------------------------------

    @Test
    fun likeTheTabletIsTheDefaultAndAsksAndroidEachTime() {
        assertEquals("tablet", AppSettings().clockFormat)
        tabletClock("12")
        assertFalse(graph.clockFormat.value.uses24Hour)
        assertEquals("7:30 PM", ClockFormat.current.time(19, 30))
        tabletClock("24")
        assertTrue(graph.clockFormat.value.uses24Hour)
        assertEquals("19:30", ClockFormat.current.time(19, 30))
    }

    @Test
    fun theClockChoiceSetsEveryClockAndTheSpokenTimes() {
        show()
        compose.onNodeWithText("Settings").performClick()
        compose.onAllNodesWithText("Your home")[0].performClick()
        compose.waitForIdle()
        // The row says what the clock comes to.
        compose.onNodeWithText("Metric · 24-hour").assertExists()
        compose.onNodeWithText("Units and clock").performClick()
        compose.waitForIdle()
        // The test tablet's own clock is 24-hour (TestApp), so "Like the tablet" says so.
        compose.onNodeWithText("Like the tablet (24-hour)").assertIsSelected()
        compose.onNodeWithText("12-hour").assertIsNotSelected()

        compose.onNodeWithText("12-hour").performClick()
        compose.waitForIdle()
        assertEquals("12", graph.settings.value.clockFormat)
        assertEquals(ClockStyle.H12, graph.clockFormat.value.style)
        // Core's sentences (alarms, reminders, "what time is it") follow at once.
        assertEquals("7:00 AM", ClockWords.hm(7, 0))
        compose.onNodeWithText("12-hour").assertIsSelected()
        compose.onNodeWithText("Half past seven in the evening shows and is said as 7:30 PM.", substring = true).assertExists()

        compose.onNodeWithText("24-hour").performClick()
        compose.waitForIdle()
        assertEquals("7:00", ClockWords.hm(7, 0))
    }

    @Test
    fun homeIn12Hour() {
        show { it.copy(clockFormat = "12") }
        compose.waitForIdle()
        val marker = java.time.LocalTime.now().format(java.time.format.DateTimeFormatter.ofPattern("a", java.util.Locale.ENGLISH))
        // The big clock is read as one time, its marker included.
        assertTrue(compose.onAllNodesWithContentDescription(marker, substring = true).fetchSemanticsNodes().isNotEmpty())
        shot("90-home-clock-12-hour")
    }

    // --- News feed ---------------------------------------------------------------------------------

    private fun openNews() {
        compose.onNodeWithText("Settings").performClick()
        compose.onAllNodesWithText("Tablet & privacy")[0].performClick()
        compose.onNodeWithText("Advanced").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Headlines are fetched from the feed only when you ask for the news.").performScrollTo()
    }

    @Test
    fun aFeedIsPickedFromTheListAndItsHostIsAllowed() {
        show()
        openNews()
        compose.onNodeWithText("BBC News").assertIsSelected()
        compose.onNodeWithText("Español (España)").assertExists()
        shot("90-settings-news-feed-midnight")

        compose.onNodeWithText("El País").performScrollTo().performClick()
        compose.waitForIdle()
        val elPais = NewsFeeds.ALL.single { it.name == "El País" }
        assertEquals(listOf(elPais.url), graph.settings.value.home.newsFeeds)
        assertTrue("feeds.elpais.com" in graph.allowedHosts)
        assertFalse("feeds.bbci.co.uk" in graph.allowedHosts)
        compose.onNodeWithText("El País").assertIsSelected()
        compose.onNodeWithText("BBC News").assertIsNotSelected()
    }

    @Test
    fun aStoredAddressNotInTheListShowsAsCustom() {
        show { it.copy(home = it.home.copy(newsFeeds = listOf("https://example.org/feed.xml"))) }
        openNews()
        compose.onNodeWithText("Custom address…").assertIsSelected()
        compose.onNodeWithText("https://example.org/feed.xml").assertExists()
        compose.onNodeWithText("BBC News").assertIsNotSelected()
        assertTrue("example.org" in graph.allowedHosts)
    }
}
