package dev.privateassistant.app

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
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
import dev.privateassistant.app.voice.DictationSource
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
 * What to watch (docs/TV.md) on the tablet's screen: the remote's button, the set-up card while it is off, the top
 * picks when it opens, a search (typed or said with the field's microphone), a title's ways to watch with "Play on TV"
 * and "Try on TV", the Settings page with the key shown only as its last four characters, and the Privacy page's line.
 * Watchmode is a fake answering with the documented shapes (the core tests' fixtures), the TV a fake driver and the
 * microphone a fake [DictationSource]: nothing is reached, no real key exists, no light is sent anything.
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
        "/list-titles/" in url -> fixture("list-titles-popular-ch.json")
        "/releases/" in url -> fixture("releases.json")
        else -> 404
    }

    /** The searches among what was sent (the top picks go first, when the panel opens). */
    private fun FakeWatchmode.searches() = requests.filter { "/autocomplete-search/" in it.first }

    /**
     * The microphone as the tests play it: [begin] succeeds, the take waits for [finish] (or ends at once with
     * [heardAtOnce]), and recognising it gives [text]. Every step is kept in [steps].
     */
    private class FakeMic(private val text: String?, private val heardAtOnce: Boolean = true) : DictationSource {
        val steps = ArrayList<String>()
        private val take = kotlinx.coroutines.CompletableDeferred<FloatArray?>()

        override fun begin(): Boolean {
            steps += "begin"
            return true
        }

        override suspend fun record(): FloatArray? {
            steps += "record"
            if (heardAtOnce) return FloatArray(1600)
            return take.await()
        }

        override fun finish() {
            steps += "finish"
            take.complete(FloatArray(1600))
        }

        override fun cancel() {
            steps += "cancel"
            take.complete(null)
        }

        override suspend fun recognise(audio: FloatArray): String? {
            steps += "recognise"
            return text
        }

        override fun end() {
            steps += "end"
        }

        override val problem: String? = null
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

    /** The tablet set up with the TV; [on] with a key and a fake Watchmode, online; then What to watch from Home's TV strip. */
    private fun open(on: Boolean, watchmode: FakeWatchmode? = null, online: Boolean = true, apps: List<TvApp> = household, before: () -> Unit = {}) {
        readyTablet(graph) {
            it.copy(voiceEnabled = true, theme = "midnight", roomTaps = 1, firstUseAtMillis = 1L, home = it.home.copy(tvApps = apps))
        }
        graph.home.updateConfig { it.copy(tvApps = apps) }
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
        openFromHome()
    }

    /** The TV strip's What to watch, on Home with no panel open (with the remote open, its own button is there too). */
    private fun openFromHome() {
        compose.onNode(hasText("What to watch") and hasClickAction()).performClick()
        compose.waitForIdle()
    }

    /** Within the side panel titled [title] (a pane to TalkBack). */
    private fun inPane(title: String) = hasAnyAncestor(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, title))

    @Test
    fun theRemotesButtonStillOpensIt() {
        open(on = false, watchmode = FakeWatchmode(::documented))
        compose.onNodeWithText("Done").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("More").performClick()
        compose.onNodeWithText("Remote").performClick()
        compose.waitForIdle()
        compose.onNode(hasText("What to watch") and hasClickAction() and inPane("Living room TV")).performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Find something to watch").assertIsDisplayed()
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
        compose.onNodeWithText("Type a film or series and press Find, or tap the microphone and say it.").assertExists()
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
        val (url, headers) = watchmode.searches().single()
        assertEquals("https://api.watchmode.com/v1/autocomplete-search/?search_value=the+bear&search_type=2", url)
        assertEquals(KEY, headers["X-API-Key"])

        compose.onNode(hasText("The Bear") and hasClickAction()).performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("On your TV in Switzerland").fetchSemanticsNodes().isNotEmpty() }
        assertEquals("https://api.watchmode.com/v1/title/9000001/sources/?regions=CH", watchmode.requests.last().first)
        // The TV's apps, subscription first, each "Play on TV" (no "untested" wording); Rakuten TV's app, which the box
        // has not shown, to try; a service with no TV app apart, without a button.
        compose.onNodeWithText("Subscription · 4K, HD · 3 seasons").assertExists()
        assertEquals(3, compose.onAllNodesWithText("Play on TV").fetchSemanticsNodes().size)
        assertTrue(compose.onAllNodesWithText("untested", substring = true, ignoreCase = true).fetchSemanticsNodes().isEmpty())
        compose.onNodeWithText("Apps the TV hasn’t shown yet").assertExists()
        assertEquals(1, compose.onAllNodesWithText("Try on TV").fetchSemanticsNodes().size)
        compose.onNodeWithText("Rakuten TV").assertExists()
        compose.onNodeWithText("Not on your TV").assertExists()
        compose.onNodeWithText("Somewhere Else TV").assertExists()
        shot("63-watch-title")

        compose.onNode(hasContentDescription("Open The Bear in Disney+ on the TV · Play on TV")).performClick()
        val sent = Say.Watch.opening("The Bear", "Disney+")
        compose.waitUntil(5_000) { compose.onAllNodesWithText(sent).fetchSemanticsNodes().isNotEmpty() }
        // The link once; no OK (the switch is off by default).
        assertEquals(listOf<Command>(Command.LaunchApp("https://www.disneyplus.com/browse/entity-00000000-0000-4000-8000-000000000001")), tv.sent)

        // The panel scrolls to what is below its fold.
        compose.onNodeWithText("Somewhere Else TV").performScrollTo().assertIsDisplayed()

        // Back: the results again, without asking Watchmode again.
        compose.onNode(hasText("Results") and hasClickAction()).performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Bear Witness").assertExists()
        assertEquals(1, watchmode.searches().size)
        assertEquals(1, watchmode.requests.count { "/sources/" in it.first })
    }

    @Test
    fun topPicksWhenItOpensAndNoCreditTheSecondTime() {
        val watchmode = FakeWatchmode(::documented)
        open(on = true, watchmode = watchmode)
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Popular in Switzerland").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Glass House").assertIsDisplayed()
        compose.onNodeWithText("New on streaming").assertExists()
        // A release on the household's TV apps says so in words, and with its service.
        compose.onNodeWithText("Series · Season 2 · Netflix").assertExists()
        compose.onAllNodesWithText("On your TV")[0].assertExists()
        shot("67-watch-top-picks")
        compose.onNodeWithText("Updated", substring = true).performScrollTo().assertExists()
        shot("67-watch-top-picks-new")
        // By country and dates only: never the household's services.
        assertEquals(2, watchmode.requests.size)
        for ((url, _) in watchmode.requests) assertFalse(url, "source_ids" in url || "source_types" in url)
        // A card opens the title, and Back returns to the top picks.
        compose.onNode(hasText("Glass House") and hasClickAction()).performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNode(hasText("Top picks") and hasClickAction()).performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Popular in Switzerland").assertExists()
        // Closed and opened again: the kept lists, nothing sent.
        val before = watchmode.requests.size
        compose.onNodeWithText("Done").performClick()
        compose.waitForIdle()
        openFromHome()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Popular in Switzerland").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(before, watchmode.requests.size)
    }

    @Test
    fun topPicksKeptAreShownOffline() {
        val watchmode = FakeWatchmode(::documented)
        open(on = true, watchmode = watchmode)
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Popular in Switzerland").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Done").performClick()
        compose.waitForIdle()
        // Half a day later and offline: the last lists, with when they were fetched; nothing sent.
        val sent = watchmode.requests.size
        AppClock.fixed = java.time.Clock.offset(java.time.Clock.systemDefaultZone(), java.time.Duration.ofHours(13))
        try {
            graph.whatToWatch.online = { false }
            openFromHome()
            compose.waitUntil(5_000) { compose.onAllNodesWithText("Popular in Switzerland").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Updated", substring = true).performScrollTo().assertExists()
            assertEquals(sent, watchmode.requests.size)
        } finally {
            AppClock.fixed = null
        }
    }

    @Test
    fun tryOnTvAddsTheAppOnceTheBoxShowsIt() {
        val watchmode = FakeWatchmode(::documented)
        val inFront = MutableStateFlow<String?>("com.netflix.ninja")
        // Disney+ is installed on the box but was not opened since the tablet was paired: not among the TV apps.
        val learned = household.filterNot { it.packageName == "com.disney.disneyplus" }
        open(on = true, watchmode = watchmode, apps = learned) { graph.whatToWatch.inFront = { inFront } }
        find("the bear")
        compose.onNode(hasText("The Bear") and hasClickAction()).performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Apps the TV hasn’t shown yet").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(2, compose.onAllNodesWithText("Try on TV").fetchSemanticsNodes().size)
        shot("68-watch-try-on-tv")
        compose.onNode(hasContentDescription("Open The Bear in Disney+ on the TV · Try on TV")).performScrollTo().performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText(Say.Watch.trying("The Bear", "Disney+")).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(listOf<Command>(Command.LaunchApp("https://www.disneyplus.com/browse/entity-00000000-0000-4000-8000-000000000001")), tv.sent)
        // The box reports Disney+ in front: it is one of the household's TV apps now.
        inFront.value = "com.disney.disneyplus"
        compose.waitUntil(5_000) { compose.onAllNodesWithText(Say.Watch.triedOpened("Disney+")).fetchSemanticsNodes().isNotEmpty() }
        assertTrue(graph.settings.value.home.tvApps.any { it.packageName == "com.disney.disneyplus" && it.name == "Disney+" })
        // It moves to "On your TV" with Play on TV; only Rakuten TV is left to try. The sources are not asked for again.
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Try on TV").fetchSemanticsNodes().size == 1 }
        assertEquals(3, compose.onAllNodesWithText("Play on TV").fetchSemanticsNodes().size)
        assertEquals(1, watchmode.requests.count { "/sources/" in it.first })
        compose.onNodeWithText(Say.Watch.triedOpened("Disney+")).performScrollTo()
        shot("68-watch-try-on-tv-added")
        // Nothing else was sent: no OK, no second link.
        assertEquals(1, tv.sent.size)
    }

    @Test
    fun tryOnTvThatNeverComesSaysItMayNotBeInstalled() {
        val watchmode = FakeWatchmode(::documented)
        val inFront = MutableStateFlow<String?>("com.spocky.projengmenu")
        val learned = household.filterNot { it.packageName == "com.disney.disneyplus" }
        open(on = true, watchmode = watchmode, apps = learned) {
            graph.whatToWatch.inFront = { inFront }
            graph.whatToWatch.arrivalMillis = 300
        }
        find("the bear")
        compose.onNode(hasText("The Bear") and hasClickAction()).performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Apps the TV hasn’t shown yet").fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasContentDescription("Open The Bear in Disney+ on the TV · Try on TV")).performScrollTo().performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText(Say.Watch.triedMissing("Disney+")).fetchSemanticsNodes().isNotEmpty() }
        assertFalse(graph.settings.value.home.tvApps.any { it.packageName == "com.disney.disneyplus" })
        // The launcher in front is never learned as an app.
        assertFalse(graph.settings.value.home.tvApps.any { it.packageName == "com.spocky.projengmenu" })
    }

    @Test
    fun theMicFillsTheFieldAndSearchesWithoutTheAssistant() {
        val watchmode = FakeWatchmode(::documented)
        val mic = FakeMic("The Bear.", heardAtOnce = false)
        open(on = true, watchmode = watchmode) { graph.dictation.source = mic }
        val voiceBefore = graph.voice.state.value
        compose.onNode(hasContentDescription("Say a film or series") and hasClickAction()).performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Listening… say the title").fetchSemanticsNodes().isNotEmpty() }
        // Listening shows in the field; the mic is now the way to stop.
        compose.onNode(hasContentDescription("Stop listening") and hasClickAction()).assertExists()
        shot("69-watch-mic-listening")
        compose.onNode(hasContentDescription("Stop listening") and hasClickAction()).performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Bear Witness").fetchSemanticsNodes().isNotEmpty() }
        // What was said fills the field, without the recogniser's full stop, and is looked up at once.
        compose.onNode(hasSetTextAction() and hasText("The Bear")).assertExists()
        assertEquals("https://api.watchmode.com/v1/autocomplete-search/?search_value=The+Bear&search_type=2", watchmode.searches().single().first)
        assertEquals(listOf("begin", "record", "finish", "recognise", "end"), mic.steps)
        shot("69-watch-mic-results")
        // Never a request: the assistant heard nothing, answered nothing, and the TV and lights were sent nothing.
        val voice = graph.voice.state.value
        assertEquals(voiceBefore.phase, voice.phase)
        assertEquals("", voice.heard)
        assertEquals("", voice.reply)
        assertTrue(tv.sent.isEmpty())
    }

    @Test
    fun theMicSaysSoWhenNothingWasHeard() {
        val mic = FakeMic(text = "  ")
        open(on = true, watchmode = FakeWatchmode(::documented)) { graph.dictation.source = mic }
        compose.onNode(hasContentDescription("Say a film or series") and hasClickAction()).performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText(Say.Watch.dictationNothing()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasSetTextAction() and hasText("")).assertExists()
    }

    @Test
    fun withVoiceOffThereIsNoMic() {
        open(on = true, watchmode = FakeWatchmode(::documented)) { graph.settings.update { it.copy(voiceEnabled = false) } }
        assertTrue(compose.onAllNodes(hasContentDescription("Say a film or series")).fetchSemanticsNodes().isEmpty())
        compose.onNodeWithText("Type a film or series and press Find.").assertExists()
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
        // The two top-pick lists, then the search.
        assertEquals(listOf("api.watchmode.com: HTTP 200", "api.watchmode.com: HTTP 200", "api.watchmode.com: HTTP 200"), lines)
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
