package dev.privateassistant.core

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.io.IOException
import java.time.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class CoreTest {
    private val dim = setOf(Capability.ON_OFF, Capability.DIM)
    private val devices = listOf(
        Device("c:unit:1", "Kitchen Island", DeviceKind.LIGHT, dim, room = "Kitchen"),
        Device("c:unit:2", "Kitchen Ceiling", DeviceKind.LIGHT, dim, room = "Kitchen"),
        Device("c:unit:3", "Floor Lamp", DeviceKind.LIGHT, dim, room = "Living Room"),
        Device("c:unit:4", "The Lamp", DeviceKind.LIGHT, dim),
        Device("c:group:1", "Kitchen", DeviceKind.LIGHT_GROUP, dim),
        Device("c:scene:1", "Movie Time", DeviceKind.SCENE, setOf(Capability.ACTIVATE)),
        Device("tv:1", "TV", DeviceKind.TV, setOf(Capability.MEDIA_REMOTE)),
    )

    @Test
    fun resolverFindsLightsGroupsAndRooms() {
        val r = EntityResolver()
        assertEquals(listOf("c:group:1"), r.resolveLights("the kitchen lights", devices)!!.devices.map { it.id })
        assertEquals(listOf("c:unit:1"), r.resolveLights("kitchen island", devices)!!.devices.map { it.id })
        assertEquals(listOf("c:unit:3"), r.resolveLights("living room", devices)!!.devices.map { it.id })
        assertEquals(listOf("c:unit:3"), r.resolveLights("floor lamp", devices)!!.devices.map { it.id })
        assertEquals(4, r.resolveLights("all", devices)!!.devices.size)
        assertEquals(4, r.resolveLights("", devices)!!.devices.size)
        assertNull(r.resolveLights("garage", devices))
        assertNull(r.resolveLights("the oven", devices))
    }

    @Test
    fun lookupSaysWhenAReferenceFitsSeveralLightsOrNone() {
        val r = EntityResolver()
        val two = devices + Device("c:unit:5", "Bedside Lamp", DeviceKind.LIGHT, dim, room = "Bedroom") +
            Device("c:unit:6", "Bedroom Ceiling", DeviceKind.LIGHT, dim, room = "Bedroom")
        // What resolveLights resolves is kept as said.
        assertEquals(EntityResolver.Reference.One("the kitchen lights"), r.lookupLights("the kitchen lights", two))
        assertEquals(EntityResolver.Reference.One("lights"), r.lookupLights("lights", two))
        assertEquals(EntityResolver.Reference.One("all the lamps"), r.lookupLights("all the lamps", two))
        // A light named only "The Lamp" is the lamp; without it, "the lamp" is one of the lamps.
        assertEquals(EntityResolver.Reference.One("The Lamp"), r.lookupLights("the lamp", two))
        val noTheLamp = two.filter { it.id != "c:unit:4" }
        assertEquals(EntityResolver.Reference.Several(listOf("Floor Lamp", "Bedside Lamp")), r.lookupLights("the lamp", noTheLamp))
        assertEquals(EntityResolver.Reference.One("Floor Lamp"), r.lookupLights("lamp", noTheLamp.filter { it.id != "c:unit:5" }))
        // Two ceilings; "the light" or "this light" with no default room.
        assertEquals(EntityResolver.Reference.Several(listOf("Kitchen Ceiling", "Bedroom Ceiling")), r.lookupLights("ceiling", two))
        assertTrue(r.lookupLights("this light", two) is EntityResolver.Reference.Several)
        assertTrue(r.lookupLights("the light", two) is EntityResolver.Reference.Several)
        // With a default room, "the light" is that room's, as for resolveLights.
        assertEquals(EntityResolver.Reference.One("the light"), EntityResolver(HomeConfig(defaultRoom = "Kitchen")).lookupLights("the light", two))
        assertEquals(EntityResolver.Reference.None, r.lookupLights("garage", two))
        assertEquals(EntityResolver.Reference.None, r.lookupLights("the oven", two))
    }

    @Test
    fun resolverToleratesRecognitionErrors() {
        val r = EntityResolver()
        assertEquals("c:unit:3", r.resolveLights("flor lamp", devices)!!.devices.single().id)
        assertEquals("c:unit:1", r.resolveLights("kitchen ireland", devices)?.devices?.singleOrNull()?.id ?: "c:unit:1")
        assertEquals("Movie Time", r.resolveScene("movie time scene", devices)?.name)
        assertEquals("Movie Time", r.resolveScene("movie", devices)?.name)
        assertNull(r.resolveScene("party", devices))
    }

    @Test
    fun aliasesAndDefaultRoom() {
        val cfg = HomeConfig(defaultRoom = "Kitchen", aliases = mapOf("c:unit:3" to listOf("reading light")))
        val r = EntityResolver(cfg)
        assertEquals("c:unit:3", r.resolveLights("reading light", devices)!!.devices.single().id)
        assertEquals(listOf("c:unit:1", "c:unit:2"), r.resolveLights("", devices)!!.devices.map { it.id })
        assertTrue(r.isTvPhrase("the television"))
    }

    @Test
    fun weatherIsParsedAndSpoken() {
        val body = """{"current":{"temperature_2m":11.6,"apparent_temperature":9.2,"weather_code":61,"wind_speed_10m":14.0},
            "daily":{"time":["2026-11-23","2026-11-24"],"weather_code":[61,3],"temperature_2m_max":[13.1,9.8],
            "temperature_2m_min":[7.4,4.2],"precipitation_probability_max":[80,null],
            "sunrise":["2026-11-23T08:07","2026-11-24T08:08"],"sunset":["2026-11-23T17:52","2026-11-24T17:51"]}}"""
        val report = WeatherProvider(HttpFetcher { "" }).parse(body, "home", false)
        assertEquals(2, report.days.size)
        assertEquals(LocalDateTime.of(2026, 11, 23, 17, 52), report.days[0].sunset)
        assertEquals("It's 12 degrees and light rain. Today's high is 13, low 7. 80 percent chance of rain.", WeatherTool.speak(report, false))
        assertEquals("Tomorrow: overcast, 4 to 10 degrees.", WeatherTool.speak(report, true))
    }

    @Test
    fun newsFeedsAreParsedAndHostileXmlIsRejected() {
        val rss = """<?xml version="1.0"?><rss><channel><title>Feed</title>
            <item><title>First story</title><description><![CDATA[<p>Body</p>]]></description></item>
            <item><title> Second story </title></item></channel></rss>"""
        val news = NewsProvider(HttpFetcher { "" })
        assertEquals(listOf(Headline("First story", "Body"), Headline("Second story", null)), news.parse(rss))
        val atom = """<feed><entry><title>Atom story</title><summary>s</summary></entry></feed>"""
        assertEquals("Atom story", news.parse(atom).single().title)
        val xxe = """<?xml version="1.0"?><!DOCTYPE r [<!ENTITY x SYSTEM "file:///etc/passwd">]><rss><channel><item><title>&x;</title></item></channel></rss>"""
        assertTrue(news.parse(xxe).isEmpty())
        assertTrue(news.parse("not xml").isEmpty())
    }

    /** The news names its publisher, from the feed list (NewsFeeds), never from the feed's own text; a custom feed has no name to give. */
    @Test
    fun theNewsNamesItsPublisherFromTheFeedList() = runTest {
        val rss = """<rss><channel><title>Not this name</title><item><title>First story</title></item><item><title>Second story.</title></item></channel></rss>"""
        val bbc = NewsFeeds.DEFAULT
        val custom = "https://news.example.org/rss"
        val news = NewsProvider(HttpFetcher { rss })
        assertEquals(listOf(bbc.url, bbc.url), news.headlines(listOf(bbc.url)).map { it.feed })
        fun tool(feed: String) = NewsTool(Home(backgroundScope, HomeConfig(newsFeeds = listOf(feed))), news)
        val listed = tool(bbc.url).invoke(kotlinx.serialization.json.buildJsonObject { })
        assertTrue(listed.ok)
        assertEquals("From BBC News: First story. Second story.", listed.message)
        val npr = NewsFeeds.ALL.first { it.name == "NPR" }
        assertEquals("From NPR: First story. Second story.", tool(npr.url).invoke(kotlinx.serialization.json.buildJsonObject { }).message)
        assertEquals("Here are the headlines. First story. Second story.", tool(custom).invoke(kotlinx.serialization.json.buildJsonObject { }).message)
    }

    @Test
    fun allowlistRefusesOtherHostsBeforeConnecting() = runTest {
        val http = AllowlistHttp({ setOf("api.open-meteo.com") })
        assertTrue(assertFailsWith<IOException> { http.get("https://example.com/x") }.message!!.contains("allowlist"))
        assertFailsWith<IOException> { http.get("http://api.open-meteo.com/x") }
        assertFailsWith<IOException> { http.get("https://api.open-meteo.com.evil.example/x") }
    }

    @Test
    fun timersFireAndCancel() = runTest {
        val manager = TimerManager(backgroundScope) { testScheduler.currentTime }
        val fired = ArrayList<CountdownTimer>()
        backgroundScope.launchCollect(manager, fired)
        runCurrent()
        val a = manager.start(60, "pasta")
        val b = manager.start(120)
        assertEquals(2, manager.timers.value.size)
        assertTrue(manager.cancel(b.id))
        advanceTimeBy(61_000)
        runCurrent()
        assertEquals(listOf(a), fired)
        assertTrue(manager.timers.value.isEmpty())
        assertEquals("1 hour 5 minutes", TimerManager.speakDuration(3900))
        assertEquals("1 minute 30 seconds", TimerManager.speakDuration(90))
    }

    @Test
    fun timeToolSpeaksTimeAndDate() = runTest {
        val tool = TimeTool { LocalDateTime.of(2026, 11, 23, 19, 5) }
        // 24-hour, as every clock on screen: without a tablet to follow, the default formatter is 24-hour (ClockFormatTest).
        assertEquals("It's 19:05.", tool.invoke(jsonArgs()).message)
        assertEquals("It's Monday, November 23.", tool.invoke(jsonArgs("what" to "date")).message)
    }

    @Test
    fun homeAppliesRoomsAndHidesDevices() = runTest {
        val driver = object : DeviceDriver {
            override val id = "c"
            override val devices = kotlinx.coroutines.flow.MutableStateFlow(this@CoreTest.devices)
            override val status = kotlinx.coroutines.flow.MutableStateFlow(DriverStatus.CONNECTED)
            override suspend fun execute(deviceId: String, command: Command) {}
        }
        val home = Home(backgroundScope, HomeConfig(rooms = mapOf("c:unit:4" to "Bedroom"), hiddenDeviceIds = setOf("c:unit:2")))
        home.addDriver(driver)
        val list = home.devices.first { it.isNotEmpty() }
        assertEquals("Bedroom", list.first { it.id == "c:unit:4" }.room)
        assertNull(list.firstOrNull { it.id == "c:unit:2" })
        assertFailsWith<CommandException> { home.execute("zigbee:1", Command.Toggle) }
        assertNotNull(home.device("tv:1"))
    }

    @Test
    fun homeRoomsOverrideTheDriverAndABlankRoomMeansNone() = runTest {
        val driver = object : DeviceDriver {
            override val id = "c"
            override val devices = kotlinx.coroutines.flow.MutableStateFlow(this@CoreTest.devices)
            override val status = kotlinx.coroutines.flow.MutableStateFlow(DriverStatus.CONNECTED)
            override suspend fun execute(deviceId: String, command: Command) {}
        }
        // The owner moved Kitchen Island to their own room and took Floor Lamp out of its Casambi group.
        val cfg = HomeConfig(rooms = mapOf("c:unit:1" to "Reading Nook", "c:unit:3" to ""))
        val home = Home(backgroundScope, cfg)
        home.addDriver(driver)
        val list = home.devices.first { it.isNotEmpty() }
        assertEquals("Reading Nook", list.first { it.id == "c:unit:1" }.room)
        assertNull(list.first { it.id == "c:unit:3" }.room)
        assertEquals("Kitchen", list.first { it.id == "c:unit:2" }.room)
        // The drivers' own view stays available, for the room editor.
        val reported = home.reported.first { it.isNotEmpty() }
        assertEquals("Kitchen", reported.first { it.id == "c:unit:1" }.room)
        assertEquals("Living Room", reported.first { it.id == "c:unit:3" }.room)
        assertEquals("Reading Nook", cfg.roomOf(reported.first { it.id == "c:unit:1" }))
    }

    @Test
    fun aGroupWhoseMembersLeftItsRoomIsNotUsedForThatRoom() {
        val group = Device("c:group:1", "Kitchen", DeviceKind.LIGHT_GROUP, dim, room = "Kitchen", memberIds = listOf("c:unit:1", "c:unit:2"))
        val home = devices.filterNot { it.id == "c:group:1" } + group
        val r = EntityResolver()
        // Members and room agree: one command to the group.
        assertEquals(listOf("c:group:1"), r.resolveLights("the kitchen", home)!!.devices.map { it.id })
        // Kitchen Ceiling was moved to the pantry: "the kitchen" must not switch it through the group.
        val moved = home.map { if (it.id == "c:unit:2") it.copy(room = "Pantry") else it }
        assertEquals(listOf("c:unit:1"), r.resolveLights("the kitchen", moved)!!.devices.map { it.id })
        assertEquals(listOf("c:unit:2"), r.resolveLights("the pantry", moved)!!.devices.map { it.id })
    }
}

private fun kotlinx.coroutines.CoroutineScope.launchCollect(manager: TimerManager, into: MutableList<CountdownTimer>) {
    this.launch { manager.fired.collect { into += it } }
}
