package dev.privateassistant.app

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.text.TextLayoutResult
import dev.privateassistant.androidtv.playback.PlaybackLinkStatus
import dev.privateassistant.app.testing.readyTablet
import dev.privateassistant.app.ui.WHATS_PLAYING_STEPS
import dev.privateassistant.app.drivers.TvRules
import dev.privateassistant.samsungtv.FoundSamsungTv
import dev.privateassistant.samsungtv.SamsungTvInfo
import dev.privateassistant.app.ui.tvSoundStatus
import dev.privateassistant.app.drivers.SamsungLinkStatus
import dev.privateassistant.app.ui.whatsPlayingStatus
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureRoboImage
import dev.privateassistant.app.ui.AppRoot
import dev.privateassistant.app.voice.VoicePhase
import dev.privateassistant.app.voice.VoiceUiState
import dev.privateassistant.core.Capability
import dev.privateassistant.core.Command
import dev.privateassistant.core.Device
import dev.privateassistant.core.DeviceDriver
import dev.privateassistant.core.DeviceKind
import dev.privateassistant.core.DeviceState
import dev.privateassistant.core.DriverStatus
import dev.privateassistant.core.TvApp
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The remote's app buttons from the household's TV apps, and Settings → TV with the list of apps. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w1280dp-h800dp-land-hdpi")
class TvAppsScreenshotTest {
    @get:Rule
    val compose = createComposeRule()

    /** A string resource's English text (docs/I18N-PLAN.md, step 0.3), as the screen shows it. */
    private fun str(id: Int, vararg args: Any): String = ApplicationProvider.getApplicationContext<android.content.Context>().getString(id, *args)

    private val graph get() = ApplicationProvider.getApplicationContext<App>().graph

    private class FakeTv : DeviceDriver {
        override val id = "androidtv"
        override val devices = MutableStateFlow(
            listOf(Device("androidtv:main", "MiTV-AFKR0", DeviceKind.TV, setOf(Capability.MEDIA_REMOTE, Capability.APP_LAUNCH), DeviceState(on = true, currentApp = "HBO Max"))),
        )
        override val status = MutableStateFlow(DriverStatus.CONNECTED)
        val sent = ArrayList<Command>()
        override suspend fun execute(deviceId: String, command: Command) {
            sent += command
        }
    }

    private lateinit var tv: FakeTv
    private val day = 86_400_000L

    private fun populate(apps: List<TvApp>) {
        readyTablet(graph) {
            it.copy(
                voiceEnabled = true, theme = "midnight", roomTaps = 1, firstUseAtMillis = 1L,
                tvHost = "192.168.1.40", tvName = "MiTV-AFKR0", tvPaired = true,
                home = it.home.copy(tvApps = apps),
            )
        }
        tv = FakeTv()
        graph.home.addDriver(tv)
        graph.voice.showForPreview(VoiceUiState(phase = VoicePhase.IDLE, micActive = true))
        compose.setContent { AppRoot(graph, onVoiceSettingChanged = {}, nightOverride = false) }
        compose.waitForIdle()
    }

    private fun shot(name: String) {
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("build/screenshots/$name.png")
    }

    private fun learned(): List<TvApp> {
        val now = AppClock.millis()
        return listOf(
            TvApp("com.netflix.ninja", "Netflix", now - 2 * day),
            TvApp("com.wbd.stream", "HBO Max", now - 60_000),
            TvApp("com.a3.sgt", "ATRESplayer", now - 1 * day),
            TvApp("com.google.android.youtube.tv", "YouTube", now - 3 * day),
            TvApp("es.plus.yomvi", "Movistar Plus+", now - 6 * day),
            TvApp("com.example.cooking.tv", "Cooking Channel", now - 9 * day),
            TvApp("com.android.vending", "Play Store", now - 20 * day, hidden = true),
        )
    }

    @Test
    fun remoteWithTheHouseholdsApps() {
        populate(learned())
        compose.onNodeWithText("More").performClick()
        compose.onNodeWithText("Remote").performClick()
        shot("60-tv-remote-household-apps")
        // A button opens its app by package, the way the TV's own launcher does.
        compose.onNodeWithText("ATRESplayer").performClick()
        compose.waitForIdle()
        assertEquals(listOf(Command.LaunchApp("com.a3.sgt")), tv.sent)
        // Hidden apps are not on the remote.
        assertEquals(0, compose.onAllNodesWithText("Play Store").fetchSemanticsNodes().size)
    }

    @Test
    fun remoteBeforeAnyAppIsLearned() {
        populate(emptyList())
        compose.onNodeWithText("More").performClick()
        compose.onNodeWithText("Remote").performClick()
        for (name in listOf("Netflix", "YouTube", "Prime Video", "Disney+", "Spotify")) compose.onNodeWithText(name).assertExists()
    }

    @Test
    fun settingsTvApps() {
        populate(learned())
        compose.onNodeWithText("Settings").performClick()
        compose.onAllNodesWithText("Your home")[0].performClick()
        compose.onNodeWithText("TV apps").performClick()
        shot("61-settings-tv-apps")
        compose.onNodeWithText("Name or package, e.g. Filmin or com.filmin.filmin").performScrollTo().performTextInput("fil")
        // The catalog's apps that match what is typed, as one-tap choices.
        compose.onNodeWithText("Filmin").performScrollTo()
        shot("62-settings-tv-add-app")
        compose.onNodeWithText("Filmin").performClick()
        compose.waitForIdle()
        assertEquals("com.filmin.filmin", graph.settings.value.home.tvApps.last().packageName)
    }

    /**
     * "Add an app the TV has": an app installed on the box but not opened since the tablet was paired is picked from the
     * catalog (every app it knows that is not on the list, never a launcher), and is then one of the TV apps.
     */
    @Test
    fun settingsAddAnAppTheTvHas() {
        populate(learned())
        compose.onNodeWithText("Settings").performClick()
        compose.onAllNodesWithText("Your home")[0].performClick()
        compose.onNodeWithText("TV apps").performClick()
        compose.onNodeWithText("Add an app the TV has").performScrollTo().assertExists()
        // The catalog's apps not on the list yet: Disney+ and RSI Play are; Netflix (learned) and launchers are not.
        compose.onNodeWithText("RSI Play").performScrollTo().assertExists()
        assertTrue(compose.onAllNodesWithText("Projectivy Launcher").fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodesWithText("Google TV Home").fetchSemanticsNodes().isEmpty())
        assertEquals(1, compose.onAllNodesWithText("Netflix").fetchSemanticsNodes().size)
        compose.onNodeWithText("Disney+").performScrollTo()
        shot("61-settings-tv-apps-add-from-catalog")
        compose.onNodeWithText("Disney+").performClick()
        compose.waitForIdle()
        val added = graph.settings.value.home.tvApps.last()
        assertEquals("com.disney.disneyplus" to "Disney+", added.packageName to added.name)
        // On the list now; no longer offered.
        compose.onNodeWithText("com.disney.disneyplus", substring = true).performScrollTo().assertExists()
        assertEquals(1, compose.onAllNodesWithText("Disney+").fetchSemanticsNodes().size)
    }

    /** Fails if [node]'s text is clipped or ends in "…". */
    private fun assertNotCut(node: SemanticsNodeInteraction, what: String) {
        val layouts = mutableListOf<TextLayoutResult>()
        node.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
        val text = layouts.single()
        val last = text.lineCount - 1
        val shown = text.getLineEnd(last, visibleEnd = true)
        assertFalse(
            "$what is cut short: shows ${text.layoutInput.text.take(shown)}",
            shown < text.layoutInput.text.length || text.isLineEllipsized(last) || text.getLineRight(last) > text.size.width + 1,
        )
    }

    private fun openTvSettings() {
        compose.onNodeWithText("Settings").performClick()
        compose.onAllNodesWithText("Your home")[0].performClick()
        compose.onNodeWithText("TV").performClick()
        compose.waitForIdle()
    }

    /**
     * Settings → TV → TV sound: the Samsung TVs found, the address as the fallback, Connect until paired, then the
     * TV's name and Forget. No TV is reached, and nothing is searched: Robolectric has no Wi-Fi address.
     */
    @Test
    fun settingsTvSound() {
        populate(learned())
        openTvSettings()
        compose.onNodeWithText(str(R.string.tvsound_hint)).performScrollTo()
        assertNotCut(compose.onNodeWithText(str(R.string.tvsound_hint)), "The hint")
        assertNotCut(compose.onNodeWithText(str(tvSoundStatus(SamsungLinkStatus.NOT_SET_UP))), "The status")
        // Nothing found: the address is the way, and there is nothing to connect to until one is typed.
        assertNotCut(compose.onNodeWithText(str(R.string.tvsound_none_found)).performScrollTo(), "Nothing found")
        compose.onNodeWithText(str(R.string.tvsound_look_again)).performScrollTo()
        compose.onNodeWithText(str(R.string.tvsound_connect)).performScrollTo().assertIsNotEnabled()

        // A Samsung on the network: listed by name and model, with the address behind "Enter its address".
        graph.tv.sound.showFoundForPreview(
            listOf(FoundSamsungTv("192.168.1.54", SamsungTvInfo("[TV] Samsung Q60AA 85", "QE85Q60AAUXXN", tokenAuth = true, powerState = "on", id = "uuid:00000000-0000-0000-0000-000000000000"))),
        )
        compose.waitForIdle()
        val label = "Samsung Q60AA 85 · QE85Q60AAUXXN"
        compose.onNodeWithText(label).performScrollTo()
        assertNotCut(compose.onNodeWithText(label, useUnmergedTree = true), "The TV found")
        assertTrue(compose.onAllNodesWithText(str(R.string.tvsound_connect)).fetchSemanticsNodes().isEmpty())
        compose.onNodeWithText(str(R.string.tvsound_enter_address)).performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText(str(R.string.tvsound_connect)).performScrollTo().assertIsNotEnabled()
        // A typed address must be on the home network.
        compose.onNodeWithText(str(R.string.tvsound_address_label)).performTextInput("tv.example.com")
        compose.onNodeWithText(str(R.string.tvsound_connect)).performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText(TvRules.samsungAddressProblem("tv.example.com")!!).performScrollTo()

        graph.settings.update { it.copy(samsungHost = "192.168.1.54", samsungName = "Samsung Q60AA 85", samsungPaired = true) }
        compose.waitForIdle()
        compose.onNodeWithText("Forget the Samsung TV").performScrollTo()
        assertNotCut(compose.onNodeWithText("Samsung Q60AA 85"), "The TV's name")
        assertTrue(compose.onAllNodesWithText(str(R.string.tvsound_connect)).fetchSemanticsNodes().isEmpty())
        compose.onNodeWithText("Forget the Samsung TV").performClick()
        compose.waitForIdle()
        assertFalse(graph.settings.value.samsungPaired)
        assertEquals("192.168.1.54", graph.settings.value.samsungHost)
    }

    /** Settings → TV → What's playing: off until set up; then the steps on the TV, the status, Connect and Disconnect. */
    @Test
    fun settingsWhatsPlaying() {
        populate(learned())
        openTvSettings()
        compose.onNodeWithText("Show what's playing").performScrollTo()
        shot("63-settings-tv-whats-playing-off")
        // Off: nothing more than the switch.
        assertTrue(compose.onAllNodesWithText("Connect").fetchSemanticsNodes().isEmpty())

        compose.onNodeWithText("Show what's playing").performClick()
        compose.waitForIdle()
        assertTrue(graph.settings.value.tvPlaybackLink)
        graph.tv.showLinkForPreview(PlaybackLinkStatus.NEEDS_CONNECT)
        compose.onNodeWithText("Connect").performScrollTo()
        shot("63-settings-tv-whats-playing-steps")
        for (step in WHATS_PLAYING_STEPS.map { str(it) }) assertNotCut(compose.onNodeWithText(step, substring = true), "Step: ${step.take(30)}")
        assertNotCut(compose.onNodeWithText(str(whatsPlayingStatus(PlaybackLinkStatus.NEEDS_CONNECT))), "The status")

        for (status in listOf(PlaybackLinkStatus.WAITING_FOR_APPROVAL, PlaybackLinkStatus.NOT_AVAILABLE)) {
            graph.tv.showLinkForPreview(status)
            compose.waitForIdle()
            assertNotCut(compose.onNodeWithText(str(whatsPlayingStatus(status))), "The status $status")
        }
        assertEquals("Waiting for you to allow it on the TV", str(whatsPlayingStatus(PlaybackLinkStatus.WAITING_FOR_APPROVAL)))
        assertEquals("Not available: turn on network debugging on the TV", str(whatsPlayingStatus(PlaybackLinkStatus.NOT_AVAILABLE)))
        compose.onNodeWithText(str(whatsPlayingStatus(PlaybackLinkStatus.NOT_AVAILABLE))).performScrollTo()
        shot("63-settings-tv-whats-playing-not-available")

        graph.settings.update { it.copy(tvPlaybackLinkApproved = true) }
        graph.tv.showLinkForPreview(PlaybackLinkStatus.CONNECTED)
        compose.waitForIdle()
        compose.onNodeWithText("Connected — reading what's playing").performScrollTo()
        shot("63-settings-tv-whats-playing-connected")
        // Connected: the steps and Connect go; the way out stays.
        assertTrue(compose.onAllNodesWithText("Connect").fetchSemanticsNodes().isEmpty())
        compose.onNodeWithText("Disconnect and forget the key").performScrollTo().performClick()
        compose.waitForIdle()
        assertFalse(graph.settings.value.tvPlaybackLink)
        assertFalse(graph.settings.value.tvPlaybackLinkApproved)
    }
}
