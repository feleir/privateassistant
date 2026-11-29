package dev.privateassistant.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import dev.privateassistant.app.ui.HealthItem
import dev.privateassistant.app.ui.MIN_LEVEL
import dev.privateassistant.app.ui.RoomSwitchState
import dev.privateassistant.app.ui.SendToLights
import dev.privateassistant.app.ui.Palettes
import dev.privateassistant.app.ui.SettingsSection
import dev.privateassistant.app.ui.WeatherIcons
import dev.privateassistant.app.ui.homeFault
import dev.privateassistant.app.ui.levelAfterDrag
import dev.privateassistant.app.ui.lightsDown
import dev.privateassistant.app.ui.lightsHealth
import dev.privateassistant.app.ui.outsideSettings
import dev.privateassistant.app.ui.levelAfterTap
import dev.privateassistant.app.ui.onLine
import dev.privateassistant.app.ui.roomSwitchState
import dev.privateassistant.app.ui.roomsOf
import dev.privateassistant.app.ui.tvStripShown
import dev.privateassistant.app.ui.weatherAsOf
import dev.privateassistant.app.ui.weatherHealth
import dev.privateassistant.app.ui.weatherLine
import dev.privateassistant.app.data.Forecast
import dev.privateassistant.core.Capability
import dev.privateassistant.core.Command
import dev.privateassistant.core.Device
import dev.privateassistant.core.DeviceKind
import dev.privateassistant.core.DeviceState
import dev.privateassistant.core.DriverStatus
import dev.privateassistant.core.WeatherDay
import dev.privateassistant.core.WeatherNow
import dev.privateassistant.core.WeatherReport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/** The rules behind the minimal Home and idle screens, without rendering anything. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HomeLogicTest {
    /** The app's own string resources (docs/I18N-PLAN.md, step 0.3), so the words below are the screen's. */
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private val dim = setOf(Capability.ON_OFF, Capability.DIM)
    private fun light(n: Int, room: String, on: Boolean, level: Float = 0.8f, online: Boolean = true) =
        Device("l$n", "Light $n", DeviceKind.LIGHT, dim, DeviceState(online = online, on = on, level = level), room = room)
    private fun tv(on: Boolean?) = Device("tv", "Living room TV", DeviceKind.TV, setOf(Capability.MEDIA_REMOTE), DeviceState(on = on, currentApp = "Netflix"))

    @Test
    fun dragMovesTheLevelByHowFarTheFingerTravelsNotToWhereItLands() {
        // A finger landing at 10% of a bar set to 50% and moving right by a fifth of its width: 70%, not 10% or 30%.
        assertEquals(0.7f, levelAfterDrag(0.5f, 80f, 400f), 0.001f)
        assertEquals(0.3f, levelAfterDrag(0.5f, -80f, 400f), 0.001f)
        assertEquals(1f, levelAfterDrag(0.9f, 400f, 400f), 0f)
        assertEquals(0f, levelAfterDrag(0.1f, -400f, 400f), 0f)
        // A bar not yet measured never divides by zero.
        assertEquals(1f, levelAfterDrag(0.5f, 10f, 0f), 0f)
    }

    @Test
    fun aTapOnTheBarStepsTenPercentTowardsTheTap() {
        // A tap never jumps to where it lands: it steps by the same 10% as − and +.
        assertEquals(0.6f, levelAfterTap(0.5f, 0.95f), 0.001f)
        assertEquals(0.4f, levelAfterTap(0.5f, 0.05f), 0.001f)
        assertEquals(1f, levelAfterTap(0.95f, 1f), 0.001f)
        // Never below the lowest level a light stays on at.
        assertEquals(0.05f, levelAfterTap(0.1f, 0f), 0.001f)
        // A tap on the handle itself changes nothing.
        assertEquals(0.5f, levelAfterTap(0.5f, 0.52f), 0f)
    }

    @Test
    fun dimmingAPartlyLitRoomChangesOnlyTheLitLights() {
        val group = Device("g", "Living", DeviceKind.LIGHT_GROUP, dim, room = "Living", memberIds = listOf("l3", "l4", "l5"))
        val partly = roomsOf(listOf(light(3, "Living", true), light(4, "Living", false), light(5, "Living", true, 0.4f), group)).single()
        // The off light stays off: brightness goes to the lit lights one by one, never to the group.
        assertEquals(listOf("l3", "l5"), partly.levelTargets)
        // Switching the room still switches every light in it.
        assertEquals(listOf("g"), partly.targets)
        // With every light lit, the group is used as before.
        val allLit = roomsOf(listOf(light(3, "Living", true), light(4, "Living", true), light(5, "Living", true), group)).single()
        assertEquals(listOf("g"), allLit.levelTargets)
        // A room with nothing lit has no bar; if a level is sent anyway it goes to the whole room.
        val dark = roomsOf(listOf(light(3, "Living", false), light(4, "Living", false), light(5, "Living", false), group)).single()
        assertEquals(listOf("g"), dark.levelTargets)
    }

    /** A room sends through the function it is handed (the graph's sendToLights in the app), so this needs no graph. */
    @Test
    fun aRoomSendsThroughWhatItIsGiven() {
        val group = Device("g", "Living", DeviceKind.LIGHT_GROUP, dim, room = "Living", memberIds = listOf("l3", "l4", "l5"))
        val partly = roomsOf(listOf(light(3, "Living", true), light(4, "Living", false), light(5, "Living", true, 0.4f), group)).single()
        val sent = mutableListOf<List<Any>>()
        val send: SendToLights = { target, command, lights, label -> sent += listOf(target, command, lights.toSet(), label) }
        partly.send(Command.SetPower(false), send)
        assertEquals(listOf(listOf("g", Command.SetPower(false), setOf("l3", "l4", "l5"), "Living")), sent)
        sent.clear()
        // Brightness to the lit lights one by one, and never below the lowest level a light stays on at.
        partly.sendLevel(0f, send)
        assertEquals(
            listOf(listOf("l3", Command.SetLevel(MIN_LEVEL), setOf("l3"), "Living"), listOf("l5", Command.SetLevel(MIN_LEVEL), setOf("l5"), "Living")),
            sent,
        )
    }

    /** One rule for every layout: what can be switched, what shows lit, and when a failure is shown. */
    @Test
    fun aRoomSwitchesAndShowsAFailureByTheSameRuleInEveryLayout() {
        val rooms = roomsOf(listOf(light(1, "Kitchen", true), light(2, "Hall", false), light(3, "Shed", true, online = false))).associateBy { it.name }
        val failed = LightActivity.Failed(listOf(LightFailure(1, "l1", Command.SetPower(false), setOf("l1"), "Kitchen")))
        assertEquals(RoomSwitchState(switchable = true, on = true, failed = null), roomSwitchState(rooms.getValue("Kitchen"), LightActivity.Settled, linkDown = false))
        assertEquals(RoomSwitchState(switchable = true, on = true, failed = failed), roomSwitchState(rooms.getValue("Kitchen"), failed, linkDown = false))
        assertEquals(RoomSwitchState(switchable = true, on = false, failed = null), roomSwitchState(rooms.getValue("Hall"), LightActivity.Settled, linkDown = false))
        // A room whose lights don't answer can't be switched, shows unlit (its last "on" doesn't count) and no failure.
        assertEquals(RoomSwitchState(switchable = false, on = false, failed = null), roomSwitchState(rooms.getValue("Shed"), failed, linkDown = false))
        // With the link down nothing can be switched, lit or not.
        assertEquals(RoomSwitchState(switchable = false, on = false, failed = null), roomSwitchState(rooms.getValue("Kitchen"), failed, linkDown = true))
    }

    @Test
    fun roomStatusIsAlwaysInWords() {
        val rooms = roomsOf(
            listOf(
                light(1, "Kitchen", true, 0.8f), light(2, "Kitchen", true, 0.8f),
                light(3, "Living", true), light(4, "Living", false),
                light(5, "Hall", false),
                light(6, "Shed", false, online = false),
            ),
        ).associateBy { it.name }
        assertEquals("On 80%", rooms["Kitchen"]!!.summary(context))
        assertTrue(rooms["Kitchen"]!!.statusShowsLevel)
        assertEquals("1 of 2 on", rooms["Living"]!!.summary(context))
        assertFalse(rooms["Living"]!!.statusShowsLevel)
        assertEquals("Off", rooms["Hall"]!!.summary(context))
        assertEquals("No signal", rooms["Shed"]!!.summary(context))
    }

    @Test
    fun tvStripOnlyWhileTheTvIsOnOrNotKnownYet() {
        assertTrue(tvStripShown(tv(true), DriverStatus.CONNECTED))
        assertFalse(tvStripShown(tv(false), DriverStatus.CONNECTED))
        assertTrue(tvStripShown(tv(null), DriverStatus.CONNECTED))
        assertTrue(tvStripShown(tv(false), DriverStatus.CONNECTING))
        // A TV in standby drops off the network: that is "off", not something to show.
        assertFalse(tvStripShown(tv(false), DriverStatus.DISCONNECTED))
        assertFalse(tvStripShown(tv(true), DriverStatus.NOT_CONFIGURED))
        assertFalse(tvStripShown(null, DriverStatus.CONNECTED))
    }

    @Test
    fun weatherIsOneLineWithTheRainChanceFirst() {
        val today = LocalDate.of(2026, 11, 23)
        val report = WeatherReport("Madrid", "°C", WeatherNow(12.0, 10.0, 2, 9.0), listOf(WeatherDay(today, 7.0, 14.0, 2, 30)))
        assertEquals("12° Partly cloudy · Rain 30% · 7–14°", weatherLine(report))
        val dry = report.copy(days = listOf(WeatherDay(today, 7.0, 14.0, 2, 5)))
        assertEquals("12° Partly cloudy · 7–14°", weatherLine(dry))
    }

    @Test
    fun everyKindOfWeatherHasItsOwnGlyph() {
        // Sun, cloud, fog, rain, snow and storms each read differently from across the room.
        val kinds = listOf(0, 3, 45, 63, 73, 95).map { WeatherIcons.forCode(it) }
        assertEquals(kinds.size, kinds.toSet().size)
        assertEquals(WeatherIcons.forCode(61), WeatherIcons.forCode(81))
        assertEquals(WeatherIcons.forCode(71), WeatherIcons.forCode(85))
    }

    @Test
    fun aRoomWithOneSilentLightIsDescribedByTheLightsThatAnswer() {
        // A light that doesn't report (wall switch off, out of range) is a Settings matter, not Home's:
        // the card describes the lights that answer, and a stale "on" from the silent one doesn't count.
        val rooms = roomsOf(
            listOf(
                light(1, "Bedroom", true, 0.6f), light(2, "Bedroom", true, online = false),
                light(3, "Study", false), light(4, "Study", false, online = false),
            ),
        ).associateBy { it.name }
        assertEquals("On 60%", rooms["Bedroom"]!!.summary(context))
        assertTrue(rooms["Bedroom"]!!.statusShowsLevel)
        assertEquals("Off", rooms["Study"]!!.summary(context))
    }

    @Test
    fun silentLightsAreReportedInSettingsButNeverAsAHomeFault() {
        val silent = HealthItem("Lights", HealthItem.State.PROBLEM, "No signal from Wardrobe. Check the wall switch.", SettingsSection.LIGHTS, "Details", showOnHome = false)
        assertTrue(silent.isProblem)
        assertNull(homeFault(context, listOf(silent), lightsUnreachable = false))
        val mic = HealthItem("Voice", HealthItem.State.PROBLEM, "This app is not allowed to use the microphone.", SettingsSection.VOICE, "Fix")
        val fault = homeFault(context, listOf(silent, mic), lightsUnreachable = false)!!
        // Only the fault Home shows is counted: no "And 1 more" pointing at the silent light.
        assertEquals("This app is not allowed to use the microphone.", fault.text)
        assertEquals(SettingsSection.VOICE, fault.section)
    }

    @Test
    fun whenNoLightAnswersAtAllTheCardsSayUnavailable() {
        // Bluetooth to the lights keeps dropping while the driver still says "connected": every light is
        // silent. The cards say "Unavailable" in plain words (no warning; that is for Settings).
        val rooms = roomsOf(listOf(light(1, "Bedroom", false, online = false), light(2, "Hall", false, online = false)))
        assertTrue(lightsDown(rooms))
        // One room still answering: not an outage.
        assertFalse(lightsDown(roomsOf(listOf(light(1, "Bedroom", false, online = false), light(2, "Hall", false)))))
        assertFalse(lightsDown(emptyList()))
    }

    @Test
    fun lightsThatDontAnswerAreASettingsMatterHoweverManyThereAre() {
        // Lights not answering can be normal (wall switches off, a lamp unplugged): never a warning on Home
        // or the idle clock, only in Settings, whether it is one light, all of them or the link to them.
        val units = listOf(light(1, "Bedroom", false, online = false), light(2, "Hall", false))
        val allSilent = units.map { it.copy(state = it.state.copy(online = false)) }
        for (item in listOf(
            lightsHealth(context, DriverStatus.CONNECTED, units, hasPermission = true, bluetoothOn = true, error = null),
            lightsHealth(context, DriverStatus.CONNECTED, allSilent, hasPermission = true, bluetoothOn = true, error = null),
            lightsHealth(context, DriverStatus.DISCONNECTED, allSilent, hasPermission = true, bluetoothOn = true, error = null),
        )) {
            assertTrue(item.detail, item.isProblem)
            assertFalse(item.detail, item.showOnHome)
            assertTrue(outsideSettings(listOf(item)).isEmpty())
        }
        // Problems only the household can fix on the tablet itself are still shown.
        assertTrue(lightsHealth(context, DriverStatus.DISCONNECTED, allSilent, hasPermission = true, bluetoothOn = false, error = null).showOnHome)
        assertTrue(lightsHealth(context, DriverStatus.DISCONNECTED, allSilent, hasPermission = false, bluetoothOn = true, error = null).showOnHome)
        assertEquals(HealthItem.State.WORKING, lightsHealth(context, DriverStatus.CONNECTED, units.map { it.copy(state = it.state.copy(online = true)) }, true, true, null).state)
    }

    @Test
    fun aFaultIsOneLineAndAWholeOutageCollapsesToLightsUnreachable() {
        val ok = HealthItem("TV", HealthItem.State.WORKING, "Connected.", SettingsSection.TV, "Open")
        val bluetooth = HealthItem("Lights", HealthItem.State.PROBLEM, "Bluetooth is turned off on this tablet.", SettingsSection.LIGHTS, "Fix")
        assertNull(homeFault(context, listOf(ok), lightsUnreachable = false))
        val down = homeFault(context, listOf(bluetooth, ok), lightsUnreachable = true)!!
        assertEquals("Lights unreachable. Bluetooth is turned off on this tablet.", down.text)
        assertEquals("Fix", down.action)
        assertEquals(SettingsSection.LIGHTS, down.section)
        val homeScreen = HealthItem("Home screen", HealthItem.State.PROBLEM, "Another app is the tablet's home screen.", SettingsSection.TABLET, "Change")
        val mic = HealthItem("Voice", HealthItem.State.PROBLEM, "This app is not allowed to use the microphone.", SettingsSection.VOICE, "Fix")
        val two = homeFault(context, listOf(homeScreen, mic), lightsUnreachable = false)!!
        assertEquals("Another app is the tablet's home screen. And 1 more.", two.text)
        assertEquals("Details", two.action)
        assertEquals(SettingsSection.STATUS, two.section)
    }

    @Test
    fun idleSaysWhatIsStillOn() {
        assertNull(onLine(listOf(light(1, "Hall", false), tv(false))))
        assertEquals("On: Living room, TV", onLine(listOf(light(1, "Living room", true), light(2, "Hall", false), tv(true))))
        assertEquals("On: TV", onLine(listOf(tv(true))))
    }

    @Test
    fun nightHomeKeepsTextReadableWithoutBrightAmber() {
        val n = Palettes.Night
        fun check(what: String, a: Long, b: Long, min: Double) {
            val ratio = Palettes.contrast(a, b)
            assertTrue("Night: $what is %.2f:1, needs $min:1".format(ratio), ratio >= min)
        }
        assertTrue(n.night)
        for (surface in listOf(n.background, n.card, n.raised)) {
            check("text", n.text, surface, 7.0)
            check("secondary text", n.textSecondary, surface, 4.5)
            check("timer text", n.timer, surface, 4.5)
            check("assistant text", n.assistant, surface, 4.5)
            check("alert text", n.alert, surface, 4.5)
        }
        check("text on a lit room", n.onLight, n.lightOn, 7.0)
        check("warm edge of a lit room against the page", Palettes.NIGHT_LIT_EDGE, n.background, 3.0)
        check("warm edge of a lit room against an off card", Palettes.NIGHT_LIT_EDGE, n.card, 3.0)
        check("text on a lit room's buttons", n.onLight, 0xFF4A361A, 4.5)
        check("brightness fill against its track", Palettes.NIGHT_LIT_EDGE, n.lightOn, 3.0)
        check("a partly lit room's level on the fill", 0xFF000000, Palettes.NIGHT_LIT_EDGE, 4.5)
        check("the outline of an off control", n.outline, n.card, 3.0)
        check("the night Stop slab", 0xFF1A1206, Palettes.NIGHT_STOP, 4.5)
        // No bright amber: the lit fill stays dark.
        assertTrue(Palettes.contrast(n.lightOn, 0xFF000000) < 2.0)
    }

    private val utc = ZoneId.of("UTC")
    private fun millis(h: Int, m: Int, day: Int = 25) = LocalDateTime.of(2026, 11, day, h, m).atZone(utc).toInstant().toEpochMilli()
    private val report = WeatherReport("Madrid", "°C", WeatherNow(12.0, 10.0, 2, 9.0), listOf(WeatherDay(LocalDate.of(2026, 11, 25), 7.0, 14.0, 2, 30)))

    @Test
    fun theWeatherIsASettingsMatterInEveryState() {
        // Wi-Fi not back yet after a restart or a wake is normal: never a warning on Home or the screen saver.
        val now = millis(15, 0)
        val cached = Forecast(report, millis(9, 5))
        for (item in listOf(
            weatherHealth(context, hasLocation = false, placeName = null, forecast = null, failed = false, nowMillis = now, zone = utc),
            weatherHealth(context, true, "Madrid", forecast = null, failed = false, nowMillis = now, zone = utc),
            weatherHealth(context, true, "Madrid", forecast = null, failed = true, nowMillis = now, zone = utc),
            weatherHealth(context, true, "Madrid", forecast = cached, failed = true, nowMillis = now, zone = utc),
            weatherHealth(context, true, "Madrid", forecast = cached, failed = false, nowMillis = now, zone = utc),
        )) {
            assertFalse(item.detail, item.showOnHome)
            assertTrue(outsideSettings(listOf(item)).isEmpty())
            assertNull(homeFault(context, listOf(item), lightsUnreachable = false))
        }
        // Settings → Status still says what is wrong, and how old the forecast on show is.
        val failing = weatherHealth(context, true, "Madrid", forecast = null, failed = true, nowMillis = now, zone = utc)
        assertTrue(failing.isProblem)
        assertTrue(failing.detail, failing.detail.contains("Can't reach the weather service"))
        val stale = weatherHealth(context, true, "Madrid", forecast = cached, failed = true, nowMillis = now, zone = utc)
        assertTrue(stale.detail, stale.detail.contains("Last forecast at 09:05"))
        val ok = weatherHealth(context, true, "Madrid", forecast = Forecast(report, millis(14, 40)), failed = false, nowMillis = now, zone = utc)
        assertTrue(ok.ok)
        assertTrue(ok.detail, ok.detail.contains("Madrid"))
        assertTrue(ok.detail, ok.detail.contains("Last forecast at 14:40"))
        assertEquals(HealthItem.State.NOT_SET_UP, weatherHealth(context, false, null, null, false, now, utc).state)
    }

    @Test
    fun anOldForecastSaysWhenItIsFrom() {
        val now = millis(15, 0)
        // Up to about three hours old it is simply the weather.
        assertNull(weatherAsOf(millis(12, 30), now, utc))
        assertNull(weatherAsOf(null, now, utc))
        assertEquals("as of 11:55", weatherAsOf(millis(11, 55), now, utc))
        assertEquals("as of yesterday 22:10", weatherAsOf(millis(22, 10, day = 24), now, utc))
        assertEquals("as of 20 Nov 08:00", weatherAsOf(millis(8, 0, day = 20), now, utc))
    }
}
