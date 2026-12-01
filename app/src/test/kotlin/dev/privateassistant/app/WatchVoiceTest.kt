package dev.privateassistant.app

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import dev.privateassistant.app.testing.readyTablet
import dev.privateassistant.app.ui.AppRoot
import dev.privateassistant.app.voice.VoiceDone
import dev.privateassistant.assistant.AssistantReply
import dev.privateassistant.core.Capability
import dev.privateassistant.core.Command
import dev.privateassistant.core.Device
import dev.privateassistant.core.DeviceDriver
import dev.privateassistant.core.DeviceKind
import dev.privateassistant.core.DeviceState
import dev.privateassistant.core.DriverStatus
import dev.privateassistant.core.HeaderHttp
import dev.privateassistant.core.HttpStatusException
import dev.privateassistant.core.SearchTvTool
import dev.privateassistant.core.ToolCall
import dev.privateassistant.core.TvApp
import dev.privateassistant.core.jsonArgs
import dev.privateassistant.core.watch.WatchChoiceState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * End-to-end voice layer for What to watch (docs/TV.md, "What to watch by voice"):
 * - `search_tv` (non-YouTube) with Watchmode enabled searches Watchmode, opens numbered cards and speaks a summary;
 * - "yes" / "play it" / number / service name resolves BEFORE the models run and launches the TV link;
 * - "no" / "cancel" closes the choices; unrelated commands dismiss the choices and fall through to the assistant;
 * - remote panel's `searchOnTv` still goes straight to YouTube.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1280dp-h800dp-land-hdpi")
class WatchVoiceTest {
    @get:Rule
    val compose = createComposeRule()

    private val graph get() = ApplicationProvider.getApplicationContext<App>().graph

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
        override suspend fun execute(deviceId: String, command: Command) { sent += command }
    }

    private fun fixture(name: String): String =
        sequenceOf(File("../core/src/test/resources/watchmode/$name"), File("core/src/test/resources/watchmode/$name")).first { it.isFile }.readText()

    private fun setup(): FakeTv {
        val tv = FakeTv()
        readyTablet(graph) {
            it.copy(
                watchOnline = true,
                watchCountry = "CH",
                home = it.home.copy(
                    tvApps = listOf(
                        TvApp("com.netflix.ninja", "Netflix", 3),
                        TvApp("com.google.android.youtube.tv", "YouTube", 2),
                        TvApp("com.disney.disneyplus", "Disney+", 1),
                    ),
                ),
            )
        }
        graph.home.addDriver(tv)
        runBlocking { graph.home.devices.first { list -> list.any { it.kind == DeviceKind.TV } } }
        graph.whatToWatch.online = { true }
        graph.whatToWatch.storeKey("0123456789abcdef0123456789abcdef01234567")
        graph.whatToWatch.http = HeaderHttp { url, _ ->
            when {
                "/autocomplete-search/" in url && "search_value=bear" in url -> fixture("autocomplete-the-bear.json")
                "/autocomplete-search/" in url -> fixture("autocomplete-the-bear.json")
                "/title/9000001/sources/" in url -> fixture("sources-the-bear-ch.json")
                "/list-titles/" in url -> fixture("list-titles-popular-ch.json")
                "/releases/" in url -> fixture("releases.json")
                else -> throw HttpStatusException(404, "api.watchmode.com")
            }
        }
        return tv
    }

    @After
    fun tearDown() {
        graph.watchVoice.dismiss()
        graph.whatToWatch.removeKey()
    }

    @Test
    fun singleExactMatchAsksToOpenAndPlayItLaunchesTitleOnTv() = runBlocking {
        val tv = setup()

        // FunctionGemma v7 produces search_tv(query="The Bear")
        val search = graph.tools.invoke(ToolCall(SearchTvTool.NAME, jsonArgs("query" to "The Bear")))
        assertTrue(search.ok)
        assertEquals("The Bear is on Disney+. Open it on the TV?", search.message)
        assertTrue(graph.watchVoice.session.value is WatchChoiceState.Options)
        assertTrue(tv.sent.isEmpty())

        // "play it" resolves in app code BEFORE FunctionGemma (which would send OK key instead).
        val reply = graph.watchVoice.tryHandle("play it")!!
        assertEquals("Opening The Bear on Disney+ on the TV.", reply.text)
        assertEquals(AssistantReply.Route.FAST_PATH, reply.route)
        assertEquals(VoiceDone.Kind.TV, VoiceDone.of(reply)?.kind)
        assertEquals(
            listOf<Command>(Command.LaunchApp("https://www.disneyplus.com/browse/entity-00000000-0000-4000-8000-000000000001")),
            tv.sent,
        )
        assertNull(graph.watchVoice.session.value)
    }

    @Test
    fun multipleMatchesShowNumberedTitlesAndVoicePickPlaysDirectlyWhenOneApp() = runBlocking {
        val tv = setup()

        // Partial query "bear" has no unique exact title match → shows numbered list 1..4.
        val search = graph.tools.invoke(ToolCall(SearchTvTool.NAME, jsonArgs("query" to "bear")))
        assertTrue(search.ok)
        assertTrue(search.message, search.message.startsWith("I found 4 matches: 1, The Bear from 2022;"))
        val titles = graph.watchVoice.session.value as WatchChoiceState.Titles
        assertEquals(4, titles.titles.size)

        // Pick "the first one" → single known TV app (Disney+) plays straight away without a second prompt.
        val played = graph.watchVoice.tryHandle("the first one")!!
        assertEquals("Opening The Bear on Disney+ on the TV.", played.text)
        assertEquals(AssistantReply.Outcome.DONE, played.outcome)
        assertEquals(VoiceDone.Kind.TV, VoiceDone.of(played)?.kind)
        assertEquals(1, tv.sent.size)
        assertNull(graph.watchVoice.session.value)
    }

    @Test
    fun pickingTitleWithMultipleTvAppsAsksWhichServiceThenPlays() = runBlocking {
        val tv = setup()
        val bothAppsJson = """
            [
              {"source_id":203,"name":"Netflix","type":"sub","region":"CH","web_url":"https://www.netflix.com/title/80057281","format":"HD"},
              {"source_id":372,"name":"Disney+","type":"sub","region":"CH","web_url":"https://www.disneyplus.com/browse/entity-00000000-0000-4000-8000-000000000001","format":"HD"}
            ]
        """.trimIndent()
        val prev = graph.whatToWatch.http
        graph.whatToWatch.http = HeaderHttp { url, headers ->
            if ("/title/9000001/sources/" in url) bothAppsJson else prev.get(url, headers)
        }

        graph.tools.invoke(ToolCall(SearchTvTool.NAME, jsonArgs("query" to "bear")))
        val picked = graph.watchVoice.tryHandle("the first one")!!
        assertEquals("The Bear is on Disney+ and Netflix. Say a number or the app.", picked.text)
        assertEquals(AssistantReply.Outcome.ASKED, picked.outcome)
        assertTrue(graph.watchVoice.session.value is WatchChoiceState.Options)
        assertTrue(tv.sent.isEmpty())

        val played = graph.watchVoice.tryHandle("Disney plus")!!
        assertEquals("Opening The Bear on Disney+ on the TV.", played.text)
        assertEquals(1, tv.sent.size)
        assertNull(graph.watchVoice.session.value)
    }

    @Test
    fun cancelClosesChoicesAndRemoteSearchStillUsesYouTube() = runBlocking {
        val tv = setup()

        // Remote panel / What-to-watch "Search YouTube" button always launches YouTube directly.
        val yt = graph.searchOnTv("The Bear")
        assertEquals("Searching YouTube for The Bear.", yt.message)
        assertEquals(listOf<Command>(Command.LaunchApp("https://www.youtube.com/results?search_query=The+Bear")), tv.sent)
        assertNull(graph.watchVoice.session.value)

        // Voice search + cancel.
        graph.tools.invoke(ToolCall(SearchTvTool.NAME, jsonArgs("query" to "The Bear")))
        val cancel = graph.watchVoice.tryHandle("never mind")!!
        assertEquals("Okay, I'll leave it.", cancel.text)
        assertEquals(AssistantReply.Outcome.REPLIED, cancel.outcome)
        assertNull(graph.watchVoice.session.value)
    }

    @Test
    fun voicePanelDisplaysNumberedCardsAndAllowsTouch() {
        setup()
        compose.setContent { AppRoot(graph, onVoiceSettingChanged = {}) }

        runBlocking {
            graph.tools.invoke(ToolCall(SearchTvTool.NAME, jsonArgs("query" to "bear")))
        }
        compose.waitForIdle()
        compose.onNodeWithText("Say a number or tap a title.").assertIsDisplayed()
        compose.onNodeWithText("The Bear").assertIsDisplayed()
        compose.onNodeWithText("Bear Witness").assertIsDisplayed()
        compose.onNodeWithText("1").assertIsDisplayed()
        compose.onNodeWithText("2").assertIsDisplayed()

        // Tap card 1 → opens options with numbered Play on TV row.
        compose.onNodeWithText("The Bear").performClick()
        compose.waitUntil(5_000) { graph.watchVoice.session.value is WatchChoiceState.Options }
        compose.waitForIdle()
        compose.onNodeWithText("Disney+").assertIsDisplayed()
        compose.onNodeWithText("Play on TV").assertIsDisplayed()
        compose.onNodeWithText("Data from Watchmode").assertExists()
    }

    @Test
    fun whatToWatchBrowseShowsPopularAndNewOnApp() = runBlocking {
        setup()
        val pop = graph.tools.invoke(ToolCall(dev.privateassistant.core.WhatToWatchTool.NAME, jsonArgs("show" to "popular")))
        assertTrue(pop.message, pop.ok)
        assertTrue(pop.message, pop.message.startsWith("Popular in "))
        assertTrue(graph.watchVoice.session.value is WatchChoiceState.Titles)

        val newNetflix = graph.tools.invoke(ToolCall(dev.privateassistant.core.WhatToWatchTool.NAME, jsonArgs("show" to "new", "app" to "Netflix")))
        assertTrue(newNetflix.message, newNetflix.ok)
        assertTrue(newNetflix.message, newNetflix.message.startsWith("New on Netflix:"))
        assertTrue(graph.watchVoice.session.value is WatchChoiceState.Titles)
    }

    @Test
    fun railNavigationClosesWatchVoicePanel() {
        setup()
        compose.setContent { AppRoot(graph, onVoiceSettingChanged = {}) }

        runBlocking {
            graph.tools.invoke(ToolCall(SearchTvTool.NAME, jsonArgs("query" to "bear")))
        }
        compose.waitForIdle()
        compose.onNodeWithText("Say a number or tap a title.").assertIsDisplayed()

        // Tapping another destination on the left rail dismisses the What to watch voice panel.
        compose.onNodeWithText("Apps").performClick()
        compose.waitForIdle()
        assertNull(graph.watchVoice.session.value)
    }
}
