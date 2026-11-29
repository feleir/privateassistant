package dev.privateassistant.core

import dev.privateassistant.core.i18n.Say
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * `search_tv` and `tv_status` (docs/TV.md, "Search on the TV") against a fake TV. Search is YouTube only (the owner's
 * decision, 29 November 2026): YouTube's results link, sent once and trusted, whatever the TV shows; any other app is
 * not searched and the reply says so. The fake stands for the TV driver: it records the commands and never reports a
 * new app in front, as the household's box does not when YouTube is already there.
 */
class TvSearchTest {
    private class Tv(
        on: Boolean? = true,
        app: String? = "Netflix",
        caps: Set<Capability> = setOf(Capability.ON_OFF, Capability.MEDIA_REMOTE, Capability.APP_LAUNCH, Capability.TEXT_INPUT),
        /** A driver's failure, as TvController throws it (the TV not answering). */
        private val fails: String? = null,
        state: DeviceState = DeviceState(on = on, currentApp = app),
    ) : DeviceDriver {
        override val id = "androidtv"
        override val devices = MutableStateFlow(listOf(Device("androidtv:main", "TV", DeviceKind.TV, caps, state)))
        override val status = MutableStateFlow(DriverStatus.CONNECTED)
        val sent = ArrayList<Command>()

        override suspend fun execute(deviceId: String, command: Command) {
            sent += command
            fails?.let { throw CommandException(it) }
        }
    }

    private val household = listOf(
        TvApp("com.netflix.ninja", "Netflix", 3),
        TvApp("com.google.android.youtube.tv", "YouTube", 2),
        TvApp("com.disney.disneyplus", "Disney+", 1),
    )

    private suspend fun TestScope.home(tv: Tv, apps: List<TvApp> = household): Home {
        val home = Home(backgroundScope, HomeConfig(tvApps = apps)).also { it.addDriver(tv) }
        home.devices.first { it.isNotEmpty() }
        return home
    }

    private suspend fun TestScope.search(tv: Tv, vararg args: Pair<String, String>, apps: List<TvApp> = household): ToolResult {
        val home = home(tv, apps)
        // Through the registry, as the assistant and the remote panel call it: a driver's failure becomes the reply.
        return ToolRegistry(listOf(SearchTvTool(home))).invoke(ToolCall(SearchTvTool.NAME, jsonArgs(*args)))
    }

    private fun youtube(encoded: String) = Command.LaunchApp("https://www.youtube.com/results?search_query=$encoded")

    private fun onlyYouTube(query: String) = ToolResult(false, "I can only search YouTube on the TV. Say \"search YouTube for $query\".")

    // ---- YouTube

    @Test
    fun withoutAnAppItSearchesYouTube() = runTest {
        val tv = Tv(app = "TV home")
        val result = search(tv, "query" to "The Bear")
        assertEquals(ToolResult(true, "Searching YouTube for The Bear."), result)
        // The link once, and nothing else: no SEARCH key, no typing.
        assertEquals(listOf<Command>(youtube("The+Bear")), tv.sent)
        assertEquals(0L, currentTime, "no wait for the TV")
    }

    @Test
    fun youTubeByNameGetsTheSameLink() = runTest {
        for (said in listOf("YouTube", "youtube", "you tube", "Youtube")) {
            val tv = Tv(app = "TV home")
            assertEquals(ToolResult(true, "Searching YouTube for the bear."), search(tv, "query" to "the bear", "app" to said), said)
            assertEquals(listOf<Command>(youtube("the+bear")), tv.sent, said)
        }
    }

    @Test
    fun theTvItselfAsTheAppMeansYouTube() = runTest {
        // "Leave it out to search the whole TV": a model that names the TV instead gets the same search.
        val tv = Tv()
        assertEquals(ToolResult(true, "Searching YouTube for the bear."), search(tv, "query" to "the bear", "app" to "the TV"))
        assertEquals(listOf<Command>(youtube("the+bear")), tv.sent)
    }

    @Test
    fun youTubeNotInTheHouseholdsListIsStillYouTube() = runTest {
        // The catalog knows it, as "open YouTube" does; a household with only YouTube Kids does not change that.
        val tv = Tv()
        val apps = listOf(TvApp("com.google.android.youtube.tvkids", "YouTube Kids", 1))
        assertEquals(ToolResult(true, "Searching YouTube for the bear."), search(tv, "query" to "the bear", "app" to "YouTube", apps = apps))
        assertEquals(listOf<Command>(youtube("the+bear")), tv.sent)
    }

    @Test
    fun youTubeAlreadyInFrontGetsTheLinkOnceAndAnAnswerAtOnce() = runTest {
        // The household's box sends no new "app in front" report then (29 November 2026): the launch is trusted, not
        // waited for, and nothing else is pressed.
        val tv = Tv(app = "YouTube")
        val result = search(tv, "query" to "cat videos", "app" to "YouTube")
        assertEquals(ToolResult(true, "Searching YouTube for cat videos."), result)
        assertEquals(listOf<Command>(youtube("cat+videos")), tv.sent)
        assertEquals(0L, currentTime, "no wait for the TV")
    }

    @Test
    fun theWordsAreUrlEncoded() = runTest {
        val cases = listOf(
            "the bear & co?" to "the+bear+%26+co%3F",
            "Amélie" to "Am%C3%A9lie",
            "50/50 #1 = 100%" to "50%2F50+%231+%3D+100%25",
            "\"quotes\" + plus" to "%22quotes%22+%2B+plus",
        )
        for ((query, encoded) in cases) {
            val tv = Tv()
            search(tv, "query" to query)
            assertEquals(listOf<Command>(youtube(encoded)), tv.sent, query)
        }
    }

    @Test
    fun theWordsAreOneTidyLineOfAtMostAHundredCharacters() = runTest {
        val tv = Tv()
        assertEquals("Searching YouTube for the bear.", search(tv, "query" to "  the\n bear\t ").message)
        assertEquals(listOf<Command>(youtube("the+bear")), tv.sent)
        val long = Tv()
        search(long, "query" to "x".repeat(300))
        assertEquals(listOf<Command>(youtube("x".repeat(TvSearch.MAX_QUERY_CHARS))), long.sent)
    }

    // ---- not searched

    @Test
    fun anotherAppIsNotSearchedAndTheReplySaysYouTubeOnly() = runTest {
        // Netflix has no search link (tried on the household's box), and the SEARCH key opens only the Assistant.
        for (app in listOf("Netflix", "netflix", "Disney+", "disney", "Prime Video", "HBO Max", "YouTube Kids", "YouTube Music")) {
            val tv = Tv(app = "Netflix")
            assertEquals(onlyYouTube("the bear"), search(tv, "query" to "the bear", "app" to app), app)
            assertTrue(tv.sent.isEmpty(), "$app: sent ${tv.sent}")
        }
    }

    @Test
    fun anAppNobodyKnowsIsNotSearchedEither() = runTest {
        val tv = Tv()
        assertEquals(onlyYouTube("the bear"), search(tv, "query" to "the bear", "app" to "Zattoo"))
        assertTrue(tv.sent.isEmpty())
    }

    @Test
    fun noWordsAsksWhatToSearchForAndSendsNothing() = runTest {
        for (args in listOf(arrayOf<Pair<String, String>>(), arrayOf("query" to "  "), arrayOf("query" to "null"), arrayOf("app" to "YouTube"))) {
            val tv = Tv()
            assertEquals(ToolResult(false, "What should I search for on the TV?"), search(tv, *args))
            assertTrue(tv.sent.isEmpty())
        }
    }

    @Test
    fun aTvThatIsOffIsNotSearched() = runTest {
        for (args in listOf(arrayOf("query" to "the bear"), arrayOf("query" to "the bear", "app" to "YouTube"))) {
            val tv = Tv(on = false)
            assertEquals(ToolResult(false, "The TV is off. Turn it on, then ask again."), search(tv, *args))
            assertTrue(tv.sent.isEmpty())
        }
    }

    @Test
    fun aTvThatCannotOpenLinksSaysSo() = runTest {
        val tv = Tv(caps = setOf(Capability.ON_OFF, Capability.MEDIA_REMOTE, Capability.TEXT_INPUT))
        assertEquals(ToolResult(false, "The TV can't do that."), search(tv, "query" to "the bear"))
        assertTrue(tv.sent.isEmpty())
    }

    @Test
    fun aTvThatDoesNotAnswerSaysSo() = runTest {
        val tv = Tv(fails = Say.Driver.tvUnreachable())
        assertEquals(ToolResult(false, "The TV isn't reachable."), search(tv, "query" to "the bear"))
        assertEquals(listOf<Command>(youtube("the+bear")), tv.sent)
    }

    @Test
    fun noTvIsNotApplicable() = runTest {
        val home = Home(backgroundScope)
        val result = SearchTvTool(home).invoke(jsonArgs("query" to "the bear"))
        assertEquals(ToolResult(false, "No TV is set up yet.", notApplicable = true), result)
    }

    // ---- tv_status

    private suspend fun TestScope.status(tv: Tv): ToolResult = TvStatusTool(home(tv)).invoke(JsonObject(emptyMap()))

    @Test
    fun tvStatusSaysWhatTheTvIsDoingAndSendsNothing() = runTest {
        fun tv(state: DeviceState) = Tv(state = state)
        val cases = listOf(
            DeviceState(on = false, currentApp = "Netflix") to "The TV is off.",
            DeviceState(on = null) to "The TV isn't reachable.",
            DeviceState(on = true) to "The TV is on.",
            DeviceState(on = true, currentApp = "Netflix") to "The TV is on, showing Netflix.",
            // With the "What's playing" link: the title, and playing or paused.
            DeviceState(on = true, currentApp = "Netflix", playback = Playback.PLAYING, mediaTitle = "The Crown", mediaApp = "Netflix") to "The TV is playing The Crown on Netflix.",
            DeviceState(on = true, currentApp = "Netflix", playback = Playback.PAUSED, mediaTitle = "The Crown", mediaApp = "Netflix") to "The Crown is paused on Netflix.",
            DeviceState(on = true, currentApp = "YouTube", playback = Playback.PAUSED, mediaApp = "YouTube") to "YouTube is paused on the TV.",
            DeviceState(on = true, currentApp = "Netflix", playback = Playback.STOPPED, mediaApp = "Netflix") to "The TV is on, showing Netflix. Nothing is playing.",
            DeviceState(on = true, currentApp = "Netflix", playback = Playback.PLAYING, mediaApp = "Netflix", muted = true) to "Netflix is playing on the TV. It's muted.",
        )
        for ((state, said) in cases) {
            val tv = tv(state)
            assertEquals(ToolResult(true, said), status(tv), said)
            assertTrue(tv.sent.isEmpty(), "tv_status sent ${tv.sent}")
        }
    }

    @Test
    fun tvStatusWithoutATv() = runTest {
        assertEquals(ToolResult(false, "No TV is set up.", notApplicable = true), TvStatusTool(Home(backgroundScope)).invoke(JsonObject(emptyMap())))
    }

    @Test
    fun tvStatusSaysWhatHomeStatusSaysAboutTheTv() = runTest {
        val tv = Tv(state = DeviceState(on = true, currentApp = "Netflix", playback = Playback.PAUSED, mediaTitle = "The Crown", mediaApp = "Netflix"))
        val home = home(tv)
        assertEquals(StatusTool(home).invoke(jsonArgs("target" to "TV")).message, TvStatusTool(home).invoke(JsonObject(emptyMap())).message)
    }

    // ---- who may call them

    @Test
    fun theNewToolsAreForCommandModelsTrainedOnDataV7Only() = runTest {
        val home = Home(backgroundScope)
        val search = SearchTvTool(home).spec
        val status = TvStatusTool(home).spec
        assertEquals(7, search.firstCommandData)
        assertEquals(7, status.firstCommandData)
        // A title from an app's media session is outside text; the words searched for are the user's own.
        assertTrue(status.untrustedOutput)
        assertFalse(search.untrustedOutput)
        val older = listOf(LightsTool(home), SceneTool(home), TvTool(home), TvAppTool(home), StatusTool(home))
        assertTrue(older.all { it.spec.firstCommandData == 0 })
        val registry = ToolRegistry(older + SearchTvTool(home) + TvStatusTool(home))
        assertEquals(older.map { it.spec.name }, registry.specsFor(6).map { it.name })
        assertEquals(older.map { it.spec.name } + listOf("search_tv", "tv_status"), registry.specsFor(7).map { it.name })
        // The touch UI calls them all the same.
        assertTrue(registry.has(SearchTvTool.NAME) && registry.has(TvStatusTool.NAME))
    }

    /** FunctionGemma v7 was trained on these bytes: the YouTube-only behaviour changed none of them (PromptsGoldenTest). */
    @Test
    fun theSchemasAreAsDesigned() = runTest {
        val home = Home(backgroundScope)
        assertEquals(
            """{"name":"search_tv","description":"Search on the TV for a film, series, person or topic, in one TV app or across the whole TV.","parameters":{"type":"object","properties":{"query":{"type":"string","description":"What to search for, in the user's words: a title, a name or a topic."},"app":{"type":"string","description":"A TV app to search in, as in the list of TV apps. Leave it out to search the whole TV."}},"required":["query"]}}""",
            SearchTvTool(home).spec.toJson().toString(),
        )
        assertEquals(
            """{"name":"tv_status","description":"Say what the TV is doing: whether it is on, which app is showing and what is playing. Only when the user asks, never before acting.","parameters":{"type":"object","properties":{},"required":[]}}""",
            TvStatusTool(home).spec.toJson().toString(),
        )
    }
}
