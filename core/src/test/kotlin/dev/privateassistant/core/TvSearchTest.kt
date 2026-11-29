package dev.privateassistant.core

import dev.privateassistant.core.i18n.Say
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * `search_tv` and `tv_status` (docs/TV.md, "Search on the TV") against a fake TV: the arguments, which app is meant, how
 * each app is searched (the data in `tv/search.json`), and what is said. The fake stands for the TV driver: it records
 * the commands, brings an app to the front a moment after it is opened, and fails a search when no text field opens,
 * as TvController does.
 */
class TvSearchTest {
    private class Tv(
        on: Boolean? = true,
        app: String? = "Netflix",
        caps: Set<Capability> = setOf(Capability.ON_OFF, Capability.MEDIA_REMOTE, Capability.APP_LAUNCH, Capability.TEXT_INPUT),
        /** What the TV shows once a launch target is sent: target → the app's name. Missing: nothing happens. */
        private val opens: Map<String, String> = emptyMap(),
        /** False: the SEARCH key opens no text field, so the driver gives up. */
        private val fieldOpens: Boolean = true,
        state: DeviceState = DeviceState(on = on, currentApp = app),
    ) : DeviceDriver {
        override val id = "androidtv"
        override val devices = MutableStateFlow(listOf(Device("androidtv:main", "TV", DeviceKind.TV, caps, state)))
        override val status = MutableStateFlow(DriverStatus.CONNECTED)
        val sent = ArrayList<Command>()
        lateinit var scope: CoroutineScope

        override suspend fun execute(deviceId: String, command: Command) {
            sent += command
            when (command) {
                is Command.LaunchApp -> opens[command.app]?.let { name ->
                    // The household's box showed Netflix and YouTube about 2 s after a launch.
                    scope.launch {
                        delay(2_000)
                        devices.value = devices.value.map { it.copy(state = it.state.copy(currentApp = name)) }
                    }
                }
                is Command.SearchTv -> if (!fieldOpens) throw CommandException(Say.Driver.tvNoTextField())
                else -> {}
            }
        }
    }

    private val household = listOf(
        TvApp("com.netflix.ninja", "Netflix", 3),
        TvApp("com.google.android.youtube.tv", "YouTube", 2),
        TvApp("com.disney.disneyplus", "Disney+", 1),
    )

    private suspend fun TestScope.home(tv: Tv, apps: List<TvApp> = household): Home {
        tv.scope = backgroundScope
        val home = Home(backgroundScope, HomeConfig(tvApps = apps)).also { it.addDriver(tv) }
        home.devices.first { it.isNotEmpty() }
        return home
    }

    private suspend fun TestScope.search(tv: Tv, vararg args: Pair<String, String>, table: List<TvSearch.AppWay> = TvSearch.table): ToolResult {
        val home = home(tv)
        // Through the registry, as the assistant and the remote panel call it: a driver's failure becomes the reply.
        return ToolRegistry(listOf(SearchTvTool(home, table = { table }))).invoke(ToolCall(SearchTvTool.NAME, jsonArgs(*args)))
    }

    private val youtubeLink = "https://www.youtube.com/results?search_query=the+bear"

    // ---- the TV's own search

    @Test
    fun withoutAnAppTheTvsOwnSearchTypesTheWords() = runTest {
        val tv = Tv()
        val result = search(tv, "query" to "The Bear")
        assertEquals(ToolResult(true, "Searching the TV for The Bear."), result)
        assertEquals(listOf<Command>(Command.SearchTv("The Bear")), tv.sent)
    }

    @Test
    fun theWordsAreOneTidyLineOfAtMostAHundredCharacters() = runTest {
        val tv = Tv()
        search(tv, "query" to "  the\n bear\t ")
        assertEquals(listOf<Command>(Command.SearchTv("the bear")), tv.sent)
        val long = Tv()
        search(long, "query" to "x".repeat(300))
        assertEquals(TvSearch.MAX_QUERY_CHARS, (long.sent.single() as Command.SearchTv).query.length)
    }

    @Test
    fun noWordsAsksWhatToSearchForAndSendsNothing() = runTest {
        for (args in listOf(arrayOf<Pair<String, String>>(), arrayOf("query" to "  "), arrayOf("query" to "null"), arrayOf("app" to "Netflix"))) {
            val tv = Tv()
            assertEquals(ToolResult(false, "What should I search for on the TV?"), search(tv, *args))
            assertTrue(tv.sent.isEmpty())
        }
    }

    @Test
    fun noTextFieldSaysItCouldNotTypeOnTheTv() = runTest {
        val tv = Tv(fieldOpens = false)
        val result = search(tv, "query" to "the bear")
        assertFalse(result.ok)
        assertEquals("I couldn't type on the TV: no search box opened. Open one with the TV's remote, then try again.", result.message)
    }

    @Test
    fun aTvThatIsOffIsNotSearched() = runTest {
        val tv = Tv(on = false)
        assertEquals(ToolResult(false, "The TV is off. Turn it on, then ask again."), search(tv, "query" to "the bear"))
        assertTrue(tv.sent.isEmpty())
    }

    @Test
    fun aTvThatTakesNoTextSaysSo() = runTest {
        val tv = Tv(caps = setOf(Capability.ON_OFF, Capability.MEDIA_REMOTE))
        assertEquals(ToolResult(false, "The TV can't do that."), search(tv, "query" to "the bear"))
        assertTrue(tv.sent.isEmpty())
    }

    @Test
    fun noTvIsNotApplicable() = runTest {
        val home = Home(backgroundScope)
        val result = SearchTvTool(home).invoke(jsonArgs("query" to "the bear"))
        assertEquals(ToolResult(false, "No TV is set up yet.", notApplicable = true), result)
    }

    // ---- which app

    @Test
    fun anAppTheHouseholdDoesNotHaveIsNotGuessed() = runTest {
        val tv = Tv()
        val result = search(tv, "query" to "the bear", "app" to "Zattoo")
        assertEquals(ToolResult(false, "I don't see Zattoo on the TV. Say the app's name as it appears, or add it in Settings under TV."), result)
        assertTrue(tv.sent.isEmpty())
    }

    @Test
    fun appsAreResolvedAsOpenTvAppResolvesThem() = runTest {
        // A near miss of a household app, a catalog alias, the household's own name.
        val tv = Tv(app = "TV home", opens = mapOf("com.disney.disneyplus" to "Disney+"))
        val result = search(tv, "query" to "the bear", "app" to "disney")
        assertEquals("Opening Disney+ and searching for the bear.", result.message)
        assertEquals(listOf(Command.LaunchApp("com.disney.disneyplus"), Command.SearchTv("the bear")), tv.sent)
    }

    // ---- per app, from the table

    @Test
    fun aDocumentedSearchLinkOpensTheAppsResults() = runTest {
        val tv = Tv(app = "TV home", opens = mapOf(youtubeLink to "YouTube"))
        val result = search(tv, "query" to "the bear", "app" to "youtube")
        assertEquals(ToolResult(true, "Searching YouTube for the bear."), result)
        assertEquals(listOf<Command>(Command.LaunchApp(youtubeLink)), tv.sent)
    }

    @Test
    fun aLinkThatOpensNothingFallsBackToTheTvsSearch() = runTest {
        val tv = Tv(app = "TV home")
        val result = search(tv, "query" to "the bear", "app" to "YouTube")
        assertEquals(ToolResult(true, "YouTube didn't open, so I searched the whole TV for the bear."), result)
        assertEquals(listOf(Command.LaunchApp(youtubeLink), Command.SearchTv("the bear")), tv.sent)
        assertEquals(SearchTvTool.APP_WAIT_MILLIS, currentTime)
    }

    @Test
    fun anUnverifiedLinkIsNotSentTheAppIsOpenedAndSearched() = runTest {
        // Netflix's search link is in its manifest but has not been tried on a TV.
        assertEquals(TvSearch.LinkStatus.UNVERIFIED, TvSearch.wayFor("com.netflix.ninja")?.linkStatus)
        val tv = Tv(app = "TV home", opens = mapOf("com.netflix.ninja" to "Netflix"))
        val result = search(tv, "query" to "the bear", "app" to "Netflix")
        assertEquals(ToolResult(true, "Opening Netflix and searching for the bear."), result)
        assertEquals(listOf(Command.LaunchApp("com.netflix.ninja"), Command.SearchTv("the bear")), tv.sent)
    }

    @Test
    fun anAppAlreadyInFrontIsNotOpenedAgain() = runTest {
        val tv = Tv(app = "Netflix")
        assertEquals("Opening Netflix and searching for the bear.", search(tv, "query" to "the bear", "app" to "netflix").message)
        assertEquals(listOf<Command>(Command.SearchTv("the bear")), tv.sent)
    }

    @Test
    fun anAppThatDoesNotOpenIsSearchedOnTheWholeTv() = runTest {
        val tv = Tv(app = "TV home")
        val result = search(tv, "query" to "the bear", "app" to "Disney+")
        assertEquals("Disney+ didn't open, so I searched the whole TV for the bear.", result.message)
        assertEquals(listOf(Command.LaunchApp("com.disney.disneyplus"), Command.SearchTv("the bear")), tv.sent)
    }

    @Test
    fun probeResultsInTheTableChangeTheWayWithoutCode() = runTest {
        fun table(vararg ways: TvSearch.AppWay) = ways.toList()
        val netflix = TvSearch.AppWay("com.netflix.ninja", "Netflix", "https://www.netflix.com/search?q={query}", TvSearch.LinkStatus.VERIFIED)

        // Verified: the link is used.
        val verified = Tv(app = "TV home", opens = mapOf("https://www.netflix.com/search?q=the+bear" to "Netflix"))
        assertEquals("Searching Netflix for the bear.", search(verified, "query" to "the bear", "app" to "Netflix", table = table(netflix)).message)
        assertEquals(listOf<Command>(Command.LaunchApp("https://www.netflix.com/search?q=the+bear")), verified.sent)

        // Probed and failed: not sent again.
        val failed = Tv(app = "Netflix")
        search(failed, "query" to "the bear", "app" to "Netflix", table = table(netflix.copy(linkStatus = TvSearch.LinkStatus.FAILS)))
        assertEquals(listOf<Command>(Command.SearchTv("the bear")), failed.sent)

        // The SEARCH key opens the app's own search: said so.
        val own = Tv(app = "Netflix")
        val ownWay = netflix.copy(link = null, linkStatus = TvSearch.LinkStatus.NONE, searchKey = TvSearch.SearchKey.APP)
        assertEquals("Searching Netflix for the bear.", search(own, "query" to "the bear", "app" to "Netflix", table = table(ownWay)).message)

        // The SEARCH key opens the TV's search anyway: the app is not opened first.
        val global = Tv(app = "TV home")
        val globalWay = ownWay.copy(searchKey = TvSearch.SearchKey.GLOBAL)
        assertEquals(
            "Netflix has no search I can open, so I searched the whole TV for the bear.",
            search(global, "query" to "the bear", "app" to "Netflix", table = table(globalWay)).message,
        )
        assertEquals(listOf<Command>(Command.SearchTv("the bear")), global.sent)
    }

    @Test
    fun theShippedTableIsWellFormed() {
        val table = TvSearch.table
        assertTrue(table.isNotEmpty())
        assertEquals(table.size, table.map { it.packageName }.toSet().size, "one row per package")
        for (way in table) {
            // Every app in it is one the catalog knows, so "search Netflix" names an app the household can have.
            assertNotNull(TvAppCatalog.byPackage(way.packageName), way.packageName)
            val link = way.link
            if (link == null) {
                assertEquals(TvSearch.LinkStatus.NONE, way.linkStatus, way.name)
            } else {
                assertTrue(link.startsWith("https://"), link)
                assertEquals(1, link.split(TvSearch.QUERY).size - 1, "$link holds {query} once")
                assertTrue(way.linkStatus != TvSearch.LinkStatus.NONE, way.name)
            }
            if (way.linkStatus == TvSearch.LinkStatus.VERIFIED) assertNotNull(way.checked, "a verified link has the date of its probe")
        }
        // As the owner set it out (29 November 2026): YouTube's documented link is used, Netflix's is not until probed.
        assertEquals("https://www.youtube.com/results?search_query={query}", TvSearch.wayFor("com.google.android.youtube.tv")?.usableLink)
        assertNull(TvSearch.wayFor("com.netflix.ninja")?.usableLink)
    }

    @Test
    fun linksCarryTheWordsUrlEncoded() {
        assertEquals("https://x.example/s?q=the+bear+%26+co%3F", TvSearch.fill("https://x.example/s?q={query}", "the bear & co?"))
        assertEquals("https://x.example/s?q=Am%C3%A9lie", TvSearch.fill("https://x.example/s?q={query}", "Amélie"))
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
