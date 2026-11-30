package dev.privateassistant.app

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureRoboImage
import androidx.compose.ui.test.performTextClearance
import dev.privateassistant.app.data.ApiKeyVault
import dev.privateassistant.app.data.StoredKey
import dev.privateassistant.app.testing.readyTablet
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
import dev.privateassistant.core.HeaderHttp
import dev.privateassistant.core.HttpStatusException
import dev.privateassistant.core.TvApp
import dev.privateassistant.core.i18n.Say
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLog
import java.io.File

/**
 * What to watch (docs/TV.md) on the tablet's screen: the remote's button, the set-up card while it is off, a search,
 * a title's ways to watch with "Play on TV", the Settings page with the key shown only as its last four characters, and
 * the Privacy page's line. Watchmode is a fake answering with the documented shapes (the core tests' fixtures) and
 * the TV is a fake driver: nothing is reached, no real key exists, no light is sent anything.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w1280dp-h800dp-land-hdpi")
class WhatToWatchScreenshotTest {
    @get:Rule
    val compose = createComposeRule()

    private val graph get() = ApplicationProvider.getApplicationContext<App>().graph

    /** A TV that opens app links, as TvController's does; it records what it is sent. */
    private class FakeTv : DeviceDriver {
        override val id = "androidtv"
        override val devices = MutableStateFlow(
            listOf(
                Device(
                    "androidtv:main", "Living room TV", DeviceKind.TV,
                    setOf(Capability.ON_OFF, Capability.MEDIA_REMOTE, Capability.APP_LAUNCH), DeviceState(on = true, currentApp = "Netflix"),
                ),
            ),
        )
        override val status = MutableStateFlow(DriverStatus.CONNECTED)
        val sent = ArrayList<Command>()
        override suspend fun execute(deviceId: String, command: Command) {
            sent += command
        }
    }

    /** Watchmode as the tests play it: the documented answers, every request kept with its headers. */
    private class FakeWatchmode(private val answer: (String) -> Any) : HeaderHttp {
        val requests = ArrayList<Pair<String, Map<String, String>>>()
        override suspend fun get(url: String, headers: Map<String, String>): String {
            requests += url to headers
            return when (val a = answer(url)) {
                is Int -> throw HttpStatusException(a, "api.watchmode.com")
                else -> a.toString()
            }
        }
    }

    private fun fixture(name: String): String =
        sequenceOf(File("../core/src/test/resources/watchmode/$name"), File("core/src/test/resources/watchmode/$name")).first { it.isFile }.readText()

    private fun documented(url: String): Any = when {
        "/autocomplete-search/" in url && "search_value=zzz" in url -> """{"results": []}"""
        "/autocomplete-search/" in url -> fixture("autocomplete-the-bear.json")
        "/title/9000001/sources/" in url -> fixture("sources-the-bear-ch.json")
        else -> 404
    }

    private val tv = FakeTv()

    private val household = listOf(
        TvApp("com.netflix.ninja", "Netflix", 4),
        TvApp("com.disney.disneyplus", "Disney+", 3),
        TvApp("com.apple.atve.androidtv.appletv", "Apple TV", 2),
        TvApp("com.amazon.amazonvideo.livingroom", "Prime Video", 1),
    )

    @After
    fun forgetTheKey() = graph.whatToWatch.removeKey()

    /** The tablet set up with the TV; [on] with a key and a fake Watchmode, online; then the remote's What to watch. */
    private fun open(on: Boolean, watchmode: FakeWatchmode? = null, online: Boolean = true, before: () -> Unit = {}) {
        readyTablet(graph) {
            it.copy(voiceEnabled = true, theme = "midnight", roomTaps = 1, firstUseAtMillis = 1L, home = it.home.copy(tvApps = household))
        }
        graph.home.updateConfig { it.copy(tvApps = household) }
        graph.home.addDriver(tv)
        graph.voice.showForPreview(VoiceUiState(phase = VoicePhase.IDLE, micActive = true))
        val watch = graph.whatToWatch
        if (on) {
            assertTrue(watch.storeKey(KEY))
            watch.setOn(true)
        }
        watchmode?.let { watch.http = it }
        watch.online = { online }
        before()
        compose.setContent { AppRoot(graph, onVoiceSettingChanged = {}, nightOverride = false) }
        compose.waitForIdle()
        compose.onNodeWithText("More").performClick()
        compose.onNodeWithText("Remote").performClick()
        compose.waitForIdle()
        compose.onNode(hasText("What to watch") and hasClickAction()).performScrollTo().performClick()
        compose.waitForIdle()
    }

    private fun find(words: String) {
        compose.onNode(hasSetTextAction()).performTextInput(words)
        compose.onNode(hasContentDescription("Find this film or series on Watchmode") and hasClickAction()).performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Looking…").fetchSemanticsNodes().isEmpty() }
        compose.waitForIdle()
    }

    private fun shot(name: String) = compose.onRoot().captureRoboImage("build/screenshots/$name.png")

    @Test
    fun offItExplainsAndOpensItsSettings() {
        val watchmode = FakeWatchmode(::documented)
        open(on = false, watchmode = watchmode)
        compose.onNodeWithText("Find something to watch").assertIsDisplayed()
        shot("61-watch-set-up")
        compose.onNodeWithText("Set up in Settings").performClick()
        compose.waitForIdle()
        // Settings → Your home → TV → What to watch, its switch off.
        compose.onNodeWithText("Find what to watch online").assertExists()
        compose.onNodeWithText("No key yet").assertExists()
        assertTrue(watchmode.requests.isEmpty())
    }

    @Test
    fun aSearchAndATitleOnTheTv() {
        val watchmode = FakeWatchmode(::documented)
        open(on = true, watchmode = watchmode)
        compose.onNodeWithText("Type a film or series and press Find.").assertExists()
        compose.onNode(hasText("Find") and hasClickAction()).assertIsNotEnabled()
        find("the bear")
        // Text cards, no posters: name, then what it is and its year.
        compose.onNodeWithText("The Bear").assertIsDisplayed()
        compose.onNodeWithText("Series · 2022").assertExists()
        compose.onNodeWithText("Film · 2015").assertExists()
        compose.onNodeWithText("TV special · 2024").assertExists()
        assertTrue(compose.onAllNodesWithText("Jeremy Example").fetchSemanticsNodes().isEmpty())
        compose.onNodeWithText("Data from Watchmode").assertExists()
        shot("62-watch-results")
        // Only the words went out, the key in its header.
        val (url, headers) = watchmode.requests.single()
        assertEquals("https://api.watchmode.com/v1/autocomplete-search/?search_value=the+bear&search_type=2", url)
        assertEquals(KEY, headers["X-API-Key"])

        compose.onNode(hasText("The Bear") and hasClickAction()).performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("On your TV in Switzerland").fetchSemanticsNodes().isNotEmpty() }
        assertEquals("https://api.watchmode.com/v1/title/9000001/sources/?regions=CH", watchmode.requests.last().first)
        // The TV's apps, subscription first; untested links say so; the others apart, without a button.
        compose.onNodeWithText("Subscription · 4K, HD · 3 seasons").assertExists()
        assertEquals(3, compose.onAllNodesWithText("Play on TV (untested)").fetchSemanticsNodes().size)
        compose.onNodeWithText("Not on your TV").assertExists()
        compose.onNodeWithText("Rakuten TV").assertExists()
        compose.onNodeWithText("Somewhere Else TV").assertExists()
        shot("63-watch-title")

        compose.onNode(hasContentDescription("Open The Bear in Disney+ on the TV · Play on TV (untested)")).performClick()
        val sent = Say.Watch.openingUntested("The Bear", "Disney+")
        compose.waitUntil(5_000) { compose.onAllNodesWithText(sent).fetchSemanticsNodes().isNotEmpty() }
        // The link once; no OK (the switch is off by default).
        assertEquals(listOf<Command>(Command.LaunchApp("https://www.disneyplus.com/browse/entity-00000000-0000-4000-8000-000000000001")), tv.sent)

        // The panel scrolls to what is below its fold.
        compose.onNodeWithText("Rakuten TV").performScrollTo().assertIsDisplayed()

        // Back: the results again, without asking Watchmode again.
        compose.onNode(hasText("Results") and hasClickAction()).performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Bear Witness").assertExists()
        assertEquals(2, watchmode.requests.size)
    }

    @Test
    fun theFixedSentences() {
        val watchmode = FakeWatchmode { url -> if ("search_value=busy" in url) 429 else documented(url) }
        open(on = true, watchmode = watchmode)
        find("zzz")
        compose.onNodeWithText("Nothing found for “zzz”.").assertExists()
        compose.onNode(hasSetTextAction()).performTextClearance()
        find("busy")
        compose.onNodeWithText(Say.Watch.quota()).assertExists()
        shot("64-watch-quota")
    }

    @Test
    fun offlineNothingIsSent() {
        val watchmode = FakeWatchmode(::documented)
        open(on = true, watchmode = watchmode, online = false)
        find("the bear")
        compose.onNodeWithText(Say.Watch.offline()).assertExists()
        assertTrue(watchmode.requests.isEmpty())
    }

    @Test
    fun theSettingsPageShowsOnlyTheLastFour() {
        open(on = true, watchmode = FakeWatchmode(::documented)) {
            // A paired TV: the TV page then shows its extras, What to watch among them.
            graph.settings.update { it.copy(tvPaired = true, tvHost = "192.168.1.20", tvName = "Living room TV") }
        }
        compose.onNodeWithText("Done").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Settings").performClick()
        compose.onAllNodesWithText("Your home")[0].performClick()
        compose.onNodeWithText("TV").performClick()
        compose.waitForIdle()
        compose.onNode(hasText("What to watch") and hasClickAction()).performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("•••• dddd").assertExists()
        compose.onNodeWithText("Replace").assertExists()
        assertTrue(compose.onAllNodesWithText(KEY, substring = true).fetchSemanticsNodes().isEmpty())
        compose.onNodeWithText("Switzerland").assertExists()
        compose.onNodeWithText("Spain").assertExists()
        shot("65-settings-watch")
        compose.onNodeWithText("Data from Watchmode").performScrollTo().assertExists()
        // Spain chosen: the setting, and the panel's sources are asked for ES.
        compose.onNodeWithText("Spain").performClick()
        assertEquals("ES", graph.settings.value.watchCountry)
        // Back from the page goes to the TV page that opened it.
        assertEquals(dev.privateassistant.app.ui.SettingsSection.TV, dev.privateassistant.app.ui.SettingsSection.WATCH.back)
        // The key is in neither settings.json nor anything else the settings store writes.
        val settingsFile = File(ApplicationProvider.getApplicationContext<App>().filesDir, "settings.json")
        assertFalse(settingsFile.readText().contains(KEY))
        assertFalse(settingsFile.readText().contains("dddd"))
    }

    @Test
    fun aDamagedKeyFileSaysSoAndAsksForTheKeyAgain() {
        val watchmode = FakeWatchmode(::documented)
        open(on = false, watchmode = watchmode) {
            graph.whatToWatch.setOn(true)
            // What a restored or damaged file, or a reset Keystore, leaves: bytes that do not open.
            val context = ApplicationProvider.getApplicationContext<App>()
            ApiKeyVault.watchmodeFile(context.noBackupFilesDir).apply { parentFile?.mkdirs() }.writeBytes(byteArrayOf(1, 2, 3, 4, 5))
            graph.whatToWatch.vault.refresh()
        }
        assertEquals(StoredKey.Unreadable, graph.whatToWatch.vault.state.value)
        compose.onNodeWithText(Say.Watch.keyUnreadable()).assertIsDisplayed()
        compose.onNodeWithText("Set up in Settings").performClick()
        compose.waitForIdle()
        // The same fixed sentence on the Settings page, with the field to enter the key again.
        compose.onNodeWithText(Say.Watch.keyUnreadable()).assertExists()
        compose.onNodeWithText("Watchmode API key").assertExists()
        shot("66-settings-watch-key-unreadable")
        assertTrue(watchmode.requests.isEmpty())
    }

    @Test
    fun privacyListsWatchmodeAndTheKeyNeverReachesTheLog() {
        ShadowLog.clear()
        val watchmode = FakeWatchmode(::documented)
        open(on = true, watchmode = watchmode)
        find("the bear")
        val lines = ShadowLog.getLogs().filter { it.tag == "WhatToWatch" }.map { it.msg }
        assertEquals(listOf("api.watchmode.com: HTTP 200"), lines)
        for (log in ShadowLog.getLogs()) {
            assertFalse(log.msg.orEmpty().contains(KEY))
            assertFalse(log.msg.orEmpty().contains("search_value"))
        }
        compose.onNodeWithText("Done").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Settings").performClick()
        compose.onAllNodesWithText("Tablet & privacy")[0].performClick()
        compose.onNodeWithText("Privacy").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("api.watchmode.com").performScrollTo().assertExists()
        compose.onNodeWithText("What to watch (on)", substring = true).assertExists()
    }

    companion object {
        /** Made up: no real key is anywhere in the repository. */
        const val KEY = "TESTKEY0000aaaa1111bbbb2222cccc3333dddd"
    }
}
