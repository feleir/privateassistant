package dev.privateassistant.core.watch

import dev.privateassistant.core.Capability
import dev.privateassistant.core.Command
import dev.privateassistant.core.CommandException
import dev.privateassistant.core.Device
import dev.privateassistant.core.DeviceDriver
import dev.privateassistant.core.DeviceKind
import dev.privateassistant.core.DeviceState
import dev.privateassistant.core.DriverStatus
import dev.privateassistant.core.Home
import dev.privateassistant.core.HomeConfig
import dev.privateassistant.core.ToolResult
import dev.privateassistant.core.TvKey
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * "Play on TV" against a fake TV (the TV driver's place): the title's link once as an app link, the app itself when
 * there is no link, and the OK key only when asked and only after the delay. "Try on TV" the same way, then the app in
 * front is watched, read only. Nothing else is sent; no light is touched.
 */
class WatchOnTvTest {
    private class Tv(
        on: Boolean? = true,
        caps: Set<Capability> = setOf(Capability.ON_OFF, Capability.MEDIA_REMOTE, Capability.APP_LAUNCH),
        private val fails: String? = null,
    ) : DeviceDriver {
        override val id = "androidtv"
        override val devices = MutableStateFlow(listOf(Device("androidtv:main", "TV", DeviceKind.TV, caps, DeviceState(on = on))))
        override val status = MutableStateFlow(DriverStatus.CONNECTED)
        val sent = ArrayList<Command>()

        override suspend fun execute(deviceId: String, command: Command) {
            sent += command
            fails?.let { throw CommandException(it) }
        }
    }

    private val netflix = WatchOption(
        "Netflix", Offer.SUB, appName = "Netflix", packageName = "com.netflix.ninja",
        tvLink = "https://www.netflix.com/title/80000001?source=30", verified = true,
    )
    private val disney = WatchOption(
        "Disney+", Offer.SUB, appName = "Disney Plus", packageName = "com.disney.disneyplus",
        tvLink = "https://www.disneyplus.com/browse/entity-1",
    )
    private val primeRent = WatchOption("Prime Video", Offer.RENT, appName = "Prime Video", packageName = "com.amazon.amazonvideo.livingroom")

    /** Disney+ installed on the box but not reported since the tablet was paired: the catalog's package, to try. */
    private val disneyToTry = WatchOption(
        "Disney+", Offer.SUB, appName = "Disney+", packageName = "com.disney.disneyplus",
        tvLink = "https://www.disneyplus.com/browse/entity-1", reach = WatchOption.Reach.TRY, packages = listOf("com.disney.disneyplus"),
    )

    private suspend fun TestScope.player(tv: Tv): WatchOnTv {
        val home = Home(backgroundScope, HomeConfig()).also { it.addDriver(tv) }
        home.devices.first { it.isNotEmpty() }
        return WatchOnTv(home, backgroundScope)
    }

    @Test
    fun theLinkGoesOnceAndTheReplyIsAtOnce() = runTest {
        val tv = Tv()
        assertEquals(ToolResult(true, "Opening Glass House on Netflix on the TV."), player(tv).play(netflix, "Glass House", pressOk = false))
        advanceTimeBy(60_000)
        runCurrent()
        assertEquals(listOf<Command>(Command.LaunchApp("https://www.netflix.com/title/80000001?source=30")), tv.sent)
    }

    @Test
    fun okFollowsAfterTheDelayWhenAsked() = runTest {
        val tv = Tv()
        player(tv).play(netflix, "Glass House", pressOk = true)
        advanceTimeBy(WatchOnTv.PROFILE_OK_DELAY_MILLIS - 1)
        runCurrent()
        assertEquals(1, tv.sent.size, "not yet")
        advanceTimeBy(2)
        runCurrent()
        assertEquals(listOf(Command.LaunchApp("https://www.netflix.com/title/80000001?source=30"), Command.PressKey(TvKey.OK)), tv.sent)
    }

    @Test
    fun aLinkNotYetTriedOnTheBoxSaysTheSame() = runTest {
        // Whether a service's link was opened on the household's box is data only: no "untested" wording.
        val tv = Tv()
        val result = player(tv).play(disney.copy(verified = false), "The Bear", pressOk = false)
        assertEquals(ToolResult(true, "Opening The Bear on Disney Plus on the TV."), result)
        assertEquals(listOf<Command>(Command.LaunchApp("https://www.disneyplus.com/browse/entity-1")), tv.sent)
    }

    @Test
    fun tryOnTvSendsTheLinkOnceAndNoOk() = runTest {
        val tv = Tv()
        val result = player(tv).play(disneyToTry, "The Bear", pressOk = true)
        assertEquals(ToolResult(true, "Sent The Bear to Disney+ on the TV. Checking that Disney+ opens…"), result)
        advanceTimeBy(60_000)
        runCurrent()
        // No OK: whatever is in front may not be the app.
        assertEquals(listOf<Command>(Command.LaunchApp("https://www.disneyplus.com/browse/entity-1")), tv.sent)
    }

    @Test
    fun theAppTriedIsSeenWhenTheBoxReportsIt() = runTest {
        val inFront = MutableStateFlow<String?>("com.spocky.projengmenu")
        val waiting = async { WatchOnTv.arrival(disneyToTry, inFront) }
        advanceTimeBy(3_000)
        inFront.value = "com.netflix.ninja"
        runCurrent()
        assertTrue(waiting.isActive, "another app is not it")
        inFront.value = "com.disney.disneyplus"
        assertEquals("com.disney.disneyplus", waiting.await())
        assertEquals("Disney+ opened on the TV, so it's one of your TV apps now.", WatchOnTv.arrived("Disney+", came = true))
    }

    @Test
    fun theAppTriedThatNeverComesMayNotBeInstalled() = runTest {
        val inFront = MutableStateFlow<String?>("com.spocky.projengmenu")
        val waiting = async { WatchOnTv.arrival(disneyToTry, inFront) }
        advanceTimeBy(WatchOnTv.ARRIVAL_MILLIS - 1)
        runCurrent()
        assertTrue(waiting.isActive, "still within the time")
        advanceTimeBy(2)
        assertNull(waiting.await())
        assertEquals("Disney+ didn't open on the TV. The app may not be installed there.", WatchOnTv.arrived("Disney+", came = false))
    }

    @Test
    fun withoutALinkTheAppOpensAndNoOkIsPressed() = runTest {
        val tv = Tv()
        val result = player(tv).play(primeRent, "A Film", pressOk = true)
        assertEquals(ToolResult(true, "Opened Prime Video on the TV. Look for A Film there."), result)
        advanceTimeBy(60_000)
        runCurrent()
        assertEquals(listOf<Command>(Command.LaunchApp("com.amazon.amazonvideo.livingroom")), tv.sent)
    }

    @Test
    fun aTvThatIsOffOrCannotOpenLinksIsSentNothing() = runTest {
        val off = Tv(on = false)
        assertEquals(ToolResult(false, "The TV is off. Turn it on, then try again."), player(off).play(netflix, "Glass House", pressOk = true))
        assertTrue(off.sent.isEmpty())
        val plain = Tv(caps = setOf(Capability.MEDIA_REMOTE))
        assertEquals(ToolResult(false, "The TV can't do that."), player(plain).play(netflix, "Glass House", pressOk = true))
        assertTrue(plain.sent.isEmpty())
    }

    @Test
    fun theDriversFailureIsTheReplyAndNoOkFollows() = runTest {
        val tv = Tv(fails = "The TV isn't reachable.")
        assertEquals(ToolResult(false, "The TV isn't reachable."), player(tv).play(netflix, "Glass House", pressOk = true))
        advanceTimeBy(60_000)
        runCurrent()
        assertEquals(1, tv.sent.size)
    }

    @Test
    fun aHomeWithoutATvSaysSo() = runTest {
        val home = Home(backgroundScope, HomeConfig())
        assertEquals(ToolResult(false, "No TV is set up yet.", notApplicable = true), WatchOnTv(home, backgroundScope).play(netflix, "X", pressOk = false))
    }

    @Test
    fun everyProblemHasItsSentence() {
        for (p in WatchProblem.entries) assertTrue(p.said().isNotBlank(), p.name)
        assertEquals("Watchmode didn't accept the key. Check it in Settings, under What to watch.", WatchProblem.BAD_KEY.said())
    }
}
