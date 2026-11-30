package dev.privateassistant.core.watch

import dev.privateassistant.core.Capability
import dev.privateassistant.core.Command
import dev.privateassistant.core.Device
import dev.privateassistant.core.DeviceDriver
import dev.privateassistant.core.DeviceKind
import dev.privateassistant.core.DeviceState
import dev.privateassistant.core.DriverStatus
import dev.privateassistant.core.Home
import dev.privateassistant.core.HomeConfig
import dev.privateassistant.core.SearchTvTool
import dev.privateassistant.core.ToolResult
import dev.privateassistant.core.TvApp
import dev.privateassistant.core.jsonArgs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WatchVoiceChoiceTest {
    private val theBear = WatchTitle(9000001, "The Bear", 2022, WatchKind.SERIES)
    private val bearWitness = WatchTitle(9000002, "Bear Witness", 2015, WatchKind.FILM)
    private val dune2021 = WatchTitle(1, "Dune", 2021, WatchKind.FILM)
    private val dune1984 = WatchTitle(2, "Dune", 1984, WatchKind.FILM)
    private val dunePartTwo = WatchTitle(3, "Dune: Part Two", 2024, WatchKind.FILM)

    private val disney = WatchOption("Disney+", Offer.SUB, appName = "Disney+", packageName = "com.disney.disneyplus", tvLink = "https://www.disneyplus.com/browse/entity-1", reach = WatchOption.Reach.ON_TV, packages = listOf("com.disney.disneyplus"))
    private val netflix = WatchOption("Netflix", Offer.SUB, appName = "Netflix", packageName = "com.netflix.ninja", tvLink = "https://www.netflix.com/title/1?source=30", reach = WatchOption.Reach.ON_TV, packages = listOf("com.netflix.ninja"))
    private val prime = WatchOption("Prime Video", Offer.RENT, appName = "Prime Video", packageName = "com.amazon.amazonvideo.livingroom", tvLink = "https://app.primevideo.com/detail?gti=amzn1.dv.gti.1", reach = WatchOption.Reach.ON_TV, packages = listOf("com.amazon.amazonvideo.livingroom"))
    private val appleTry = WatchOption("Apple TV", Offer.BUY, appName = "Apple TV", packageName = "com.apple.atve.androidtv.appletv", tvLink = "https://tv.apple.com/ch/show/1", reach = WatchOption.Reach.TRY, packages = listOf("com.apple.atve.androidtv.appletv"))
    private val elsewhere = WatchOption("Somewhere TV", Offer.FREE, reach = WatchOption.Reach.NONE)

    // ---- single title detection

    @Test
    fun singleTitleMatchesUniqueExactOrOnlyResult() {
        assertEquals(theBear, WatchVoiceChoice.singleTitle("bear", listOf(theBear)))
        assertEquals(theBear, WatchVoiceChoice.singleTitle("the bear", listOf(theBear, bearWitness)))
        // Two titles with the exact same name (remake): not single, user picks by year.
        assertNull(WatchVoiceChoice.singleTitle("Dune", listOf(dune2021, dune1984, dunePartTwo)))
        assertNull(WatchVoiceChoice.singleTitle("bear", listOf(theBear, bearWitness)))
        assertNull(WatchVoiceChoice.singleTitle("anything", emptyList()))
    }

    // ---- spoken summaries

    @Test
    fun describeTitlesReadsUpToThreeWithYears() {
        val summary = WatchVoiceChoice.describeTitles(listOf(dune2021, dunePartTwo, dune1984, bearWitness))
        assertEquals(
            "I found 4 matches: 1, Dune from 2021; 2, Dune: Part Two from 2024; 3, Dune from 1984. Say a number or tap one.",
            summary,
        )
    }

    @Test
    fun describeOptionsConfirmsSingleTvApp() {
        val (msg, suggested) = WatchVoiceChoice.describeOptions(theBear, WatchOptions(onTv = listOf(disney), elsewhere = listOf(elsewhere)), "Switzerland")
        assertEquals("The Bear is on Disney+. Open it on the TV?", msg)
        assertEquals(disney, suggested)
    }

    @Test
    fun describeOptionsAsksWhenMultipleTvApps() {
        val (msg, suggested) = WatchVoiceChoice.describeOptions(theBear, WatchOptions(onTv = listOf(disney, netflix, prime), elsewhere = emptyList()), "Switzerland")
        assertEquals("The Bear is on Disney+, Netflix and Prime Video. Say a number or the app.", msg)
        assertNull(suggested)
    }

    @Test
    fun describeOptionsHonoursWantedApp() {
        val (foundMsg, found) = WatchVoiceChoice.describeOptions(theBear, WatchOptions(onTv = listOf(disney, netflix), elsewhere = emptyList()), "Switzerland", wantedApp = "Netflix")
        assertEquals("The Bear is on Netflix. Open it on the TV?", foundMsg)
        assertEquals(netflix, found)

        val (missOneMsg, missOne) = WatchVoiceChoice.describeOptions(theBear, WatchOptions(onTv = listOf(disney), elsewhere = emptyList()), "Switzerland", wantedApp = "Netflix")
        assertEquals("The Bear isn't on Netflix, it's on Disney+. Open it on the TV?", missOneMsg)
        assertEquals(disney, missOne)

        val (missManyMsg, missMany) = WatchVoiceChoice.describeOptions(theBear, WatchOptions(onTv = listOf(disney, prime), elsewhere = emptyList()), "Switzerland", wantedApp = "Netflix")
        assertEquals("The Bear isn't on Netflix, it's on Disney+ and Prime Video. Say a number or the app.", missManyMsg)
        assertNull(missMany)
    }

    @Test
    fun describeOptionsHandlesTryOnlyAndElsewhereAndNowhere() {
        val (tryMsg, trySuggested) = WatchVoiceChoice.describeOptions(theBear, WatchOptions(onTv = emptyList(), elsewhere = emptyList(), toTry = listOf(appleTry)), "Switzerland")
        assertEquals("The Bear is on Apple TV, which your TV hasn't shown yet. Try it on the TV?", tryMsg)
        assertEquals(appleTry, trySuggested)

        val (elseMsg, elseSuggested) = WatchVoiceChoice.describeOptions(theBear, WatchOptions(onTv = emptyList(), elsewhere = listOf(elsewhere)), "Switzerland")
        assertEquals("The Bear isn't on your TV's apps in Switzerland; it's on Somewhere TV.", elseMsg)
        assertNull(elseSuggested)

        val (noneMsg, noneSuggested) = WatchVoiceChoice.describeOptions(theBear, WatchOptions(emptyList(), emptyList()), "Switzerland")
        assertEquals("Watchmode knows nowhere to watch The Bear in Switzerland.", noneMsg)
        assertNull(noneSuggested)
    }

    // ---- resolving spoken choices

    @Test
    fun numbersOrdinalsAndTitleNamesPickATitle() {
        val state = WatchChoiceState.Titles("dune", listOf(dune2021, dunePartTwo, dune1984))
        assertEquals(WatchChoice.PickTitle(dune2021), WatchVoiceChoice.resolve("1", state))
        assertEquals(WatchChoice.PickTitle(dune2021), WatchVoiceChoice.resolve("the first one", state))
        assertEquals(WatchChoice.PickTitle(dunePartTwo), WatchVoiceChoice.resolve("number two", state))
        assertEquals(WatchChoice.PickTitle(dunePartTwo), WatchVoiceChoice.resolve("play the second one", state))
        assertEquals(WatchChoice.PickTitle(dune1984), WatchVoiceChoice.resolve("3rd", state))
        assertEquals(WatchChoice.PickTitle(dunePartTwo), WatchVoiceChoice.resolve("Dune Part Two", state))
        assertEquals(WatchChoice.PickTitle(dune1984), WatchVoiceChoice.resolve("Dune 1984", state))
        assertEquals(WatchChoice.Cancel, WatchVoiceChoice.resolve("never mind", state))
        // Out of range and ambiguous "play it" stay in the voice choice flow.
        assertEquals(WatchChoice.Clarify("Say a number from 1 to 3, or tap one."), WatchVoiceChoice.resolve("number 5", state))
        assertEquals(WatchChoice.Clarify("Say a number from 1 to 3, or tap one."), WatchVoiceChoice.resolve("play it", state))
    }

    @Test
    fun yesPlayItServiceNameAndNumbersPickAnOption() {
        val single = WatchChoiceState.Options(theBear, WatchOptions(listOf(disney), emptyList()), "Switzerland", suggested = disney)
        for (phrase in listOf("yes", "play it", "open it", "play it on the TV", "1", "the first one", "Disney plus", "open Disney+")) {
            assertEquals(WatchChoice.PickOption(disney), WatchVoiceChoice.resolve(phrase, single), phrase)
        }
        assertEquals(WatchChoice.Cancel, WatchVoiceChoice.resolve("no thanks", single))

        val multi = WatchChoiceState.Options(theBear, WatchOptions(listOf(disney, netflix, prime), emptyList()), "Switzerland", suggested = null)
        assertEquals(WatchChoice.PickOption(netflix), WatchVoiceChoice.resolve("Netflix", multi))
        assertEquals(WatchChoice.PickOption(netflix), WatchVoiceChoice.resolve("play it on Netflix", multi))
        assertEquals(WatchChoice.PickOption(disney), WatchVoiceChoice.resolve("Disney plus", multi))
        assertEquals(WatchChoice.PickOption(prime), WatchVoiceChoice.resolve("Prime", multi))
        assertEquals(WatchChoice.PickOption(netflix), WatchVoiceChoice.resolve("the second one", multi))
        assertEquals(WatchChoice.Clarify("Which one: Disney+, Netflix or Prime Video?"), WatchVoiceChoice.resolve("play it", multi))
    }

    @Test
    fun unrelatedCommandsPassThroughToAssistant() {
        val state = WatchChoiceState.Titles("dune", listOf(dune2021, dunePartTwo))
        for (other in listOf("turn off the kitchen", "turn on bed light 1", "set a timer for 2 minutes", "what time is it", "dim the first lamp")) {
            assertNull(WatchVoiceChoice.resolve(other, state), other)
        }
    }

    // ---- SearchTvTool routing with catalogue hook

    @Test
    fun searchTvRoutesNonYouTubeToCatalogueWhenEnabledAndKeepsYouTubeDirect() = runTest {
        val sent = ArrayList<Command>()
        val tv = object : DeviceDriver {
            override val id = "androidtv"
            override val devices = MutableStateFlow(
                listOf(Device("androidtv:main", "TV", DeviceKind.TV, setOf(Capability.ON_OFF, Capability.APP_LAUNCH), DeviceState(on = true))),
            )
            override val status = MutableStateFlow(DriverStatus.CONNECTED)
            override suspend fun execute(deviceId: String, command: Command) { sent += command }
        }
        val home = Home(backgroundScope, HomeConfig(tvApps = listOf(TvApp("com.google.android.youtube.tv", "YouTube", 1)))).also { it.addDriver(tv) }
        home.devices.first { it.isNotEmpty() }

        val calls = ArrayList<Pair<String, String?>>()
        var enabled = true
        val tool = SearchTvTool(home) { q, app ->
            if (!enabled) null else {
                calls += q to app
                ToolResult(true, "Catalogue: $q ($app)")
            }
        }

        // Explicit YouTube always goes straight to YouTube, even while catalogue is enabled.
        assertEquals(ToolResult(true, "Searching YouTube for cat videos."), tool.invoke(jsonArgs("query" to "cat videos", "app" to "YouTube")))
        assertEquals(1, sent.size)
        assertTrue(calls.isEmpty())

        // No app, "the TV", or Netflix goes to catalogue while enabled.
        assertEquals(ToolResult(true, "Catalogue: The Bear (null)"), tool.invoke(jsonArgs("query" to "The Bear")))
        assertEquals(ToolResult(true, "Catalogue: The Bear (null)"), tool.invoke(jsonArgs("query" to "The Bear", "app" to "the TV")))
        assertEquals(ToolResult(true, "Catalogue: The Bear (Netflix)"), tool.invoke(jsonArgs("query" to "The Bear", "app" to "Netflix")))
        assertEquals(listOf("The Bear" to null, "The Bear" to null, "The Bear" to "Netflix"), calls)

        // When catalogue is disabled (returns null), original YouTube-only behaviour applies.
        enabled = false
        assertEquals(ToolResult(true, "Searching YouTube for The Bear."), tool.invoke(jsonArgs("query" to "The Bear")))
        assertEquals(ToolResult(false, "I can only search YouTube on the TV. Say \"search YouTube for The Bear\"."), tool.invoke(jsonArgs("query" to "The Bear", "app" to "Netflix")))
    }
}
