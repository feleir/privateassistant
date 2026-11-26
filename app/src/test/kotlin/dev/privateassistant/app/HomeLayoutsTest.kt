package dev.privateassistant.app

import dev.privateassistant.app.data.AppSettings
import dev.privateassistant.app.ui.HomeLayout
import dev.privateassistant.app.ui.StatusChip
import dev.privateassistant.app.ui.connectionChips
import dev.privateassistant.app.ui.roomRowState
import dev.privateassistant.app.ui.roomsOf
import dev.privateassistant.core.Capability
import dev.privateassistant.core.Device
import dev.privateassistant.core.DeviceKind
import dev.privateassistant.core.DeviceState
import dev.privateassistant.core.DriverStatus
import dev.privateassistant.core.WeatherDay
import dev.privateassistant.core.WeatherNow
import dev.privateassistant.core.WeatherReport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/** The choice of Home layout and the words of the quiet connection strip, without rendering anything. */
class HomeLayoutsTest {
    private val zone = ZoneId.of("Europe/Madrid")
    private val now = LocalDateTime.of(2026, 11, 26, 20, 16).atZone(zone).toInstant().toEpochMilli()
    private val dim = setOf(Capability.ON_OFF, Capability.DIM)

    private fun light(n: Int, room: String, on: Boolean, level: Float = 0.8f, online: Boolean = true) =
        Device("l$n", "Light $n", DeviceKind.LIGHT, dim, DeviceState(online = online, on = on, level = level), room = room)

    private fun tv(on: Boolean?, app: String? = "Netflix") =
        Device("tv", "Living room TV", DeviceKind.TV, setOf(Capability.MEDIA_REMOTE), DeviceState(on = on, currentApp = app))

    private val weather = WeatherReport(
        "Madrid", "°C", WeatherNow(12.0, 10.0, 2, 9.0),
        listOf(WeatherDay(LocalDate.of(2026, 11, 26), 7.0, 14.0, 2, 30)),
    )

    private fun chips(
        lights: List<Device> = listOf(light(1, "Kitchen", true), light(2, "Kitchen", false)),
        lightsStatus: DriverStatus = DriverStatus.CONNECTED,
        tvDevice: Device? = tv(on = false),
        tvStatus: DriverStatus = DriverStatus.CONNECTED,
        voiceEnabled: Boolean = true,
        wakeWord: Boolean = true,
        micActive: Boolean = true,
        report: WeatherReport? = weather,
        fetchedAt: Long? = now - 10 * 60_000L,
        hasLocation: Boolean = true,
    ): List<StatusChip> = connectionChips(
        lightsStatus, roomsOf(lights), tvDevice, tvStatus, voiceEnabled, wakeWord, micActive, report, fetchedAt, hasLocation, now, zone,
    )

    private fun text(kind: StatusChip.Kind, list: List<StatusChip>) = list.single { it.kind == kind }.text

    @Test
    fun theLayoutIsReadFromItsKeyAndStaysClassicUntilTheOwnerChooses() {
        assertEquals(HomeLayout.CLASSIC, HomeLayout.fromKey("classic"))
        assertEquals(HomeLayout.CLOCK_FIRST, HomeLayout.fromKey("clock_first"))
        assertEquals(HomeLayout.BANDS, HomeLayout.fromKey("bands"))
        assertEquals(HomeLayout.DEFAULT, HomeLayout.fromKey("something else"))
        assertEquals(HomeLayout.DEFAULT, HomeLayout.fromKey(null))
        assertEquals(HomeLayout.CLASSIC, HomeLayout.DEFAULT)
        assertEquals("classic", AppSettings().homeLayout)
        assertEquals(listOf("classic", "clock_first", "bands"), HomeLayout.entries.map { it.key })
    }

    @Test
    fun theStripSaysTheNormalStateOfEachConnectionInWords() {
        val all = chips(lights = listOf(light(1, "Kitchen", true), light(2, "Hall", true), light(3, "Hall", true), light(4, "Bedroom", false)))
        assertEquals(listOf(StatusChip.Kind.LIGHTS, StatusChip.Kind.TV, StatusChip.Kind.VOICE, StatusChip.Kind.WEATHER), all.map { it.kind })
        assertEquals("Lights · 3 on", text(StatusChip.Kind.LIGHTS, all))
        assertEquals("TV · off", text(StatusChip.Kind.TV, all))
        assertEquals("Listening", text(StatusChip.Kind.VOICE, all))
        assertEquals("12° Partly cloudy", text(StatusChip.Kind.WEATHER, all))
        assertEquals("Lights · off", text(StatusChip.Kind.LIGHTS, chips(lights = listOf(light(1, "Kitchen", false)))))
    }

    @Test
    fun lightsThatDontAnswerAreNeverAProblemInTheStrip() {
        val problemWords = listOf("signal", "answer", "unavailable", "unreachable", "problem", "check", "fault", "error", "!")
        val cases = listOf(
            // One light silent: counted out, not flagged.
            chips(lights = listOf(light(1, "Kitchen", true), light(2, "Kitchen", true, online = false))),
            // Several silent.
            chips(lights = listOf(light(1, "Kitchen", false, online = false), light(2, "Hall", true), light(3, "Hall", false, online = false))),
            // All silent while the driver says connected.
            chips(lights = listOf(light(1, "Kitchen", false, online = false), light(2, "Hall", false, online = false))),
            // All silent and the link itself lost.
            chips(lights = listOf(light(1, "Kitchen", false, online = false), light(2, "Hall", false, online = false)), lightsStatus = DriverStatus.DISCONNECTED),
        )
        for (strip in cases) {
            val words = text(StatusChip.Kind.LIGHTS, strip)
            for (bad in problemWords) assertFalse("\"$words\" sounds like a problem", words.lowercase().contains(bad))
        }
        assertEquals("Lights · 1 on", text(StatusChip.Kind.LIGHTS, cases[0]))
        assertEquals("Lights · 1 on", text(StatusChip.Kind.LIGHTS, cases[1]))
        // With nothing answering there is no count to give, so the chip names the lights and says nothing more.
        assertEquals("Lights", text(StatusChip.Kind.LIGHTS, cases[2]))
        assertEquals("Lights", text(StatusChip.Kind.LIGHTS, cases[3]))
        assertEquals("Lights · connecting…", text(StatusChip.Kind.LIGHTS, chips(lights = listOf(light(1, "Kitchen", false, online = false)), lightsStatus = DriverStatus.CONNECTING)))
        assertEquals("Lights · not set up", text(StatusChip.Kind.LIGHTS, chips(lights = emptyList(), lightsStatus = DriverStatus.NOT_CONFIGURED)))
    }

    @Test
    fun aTvInStandbyIsSimplyOff() {
        assertEquals("TV · Netflix", text(StatusChip.Kind.TV, chips(tvDevice = tv(on = true))))
        assertEquals("TV · on", text(StatusChip.Kind.TV, chips(tvDevice = tv(on = true, app = null))))
        // A box in standby leaves the network: that is "off", not a fault.
        assertEquals("TV · off", text(StatusChip.Kind.TV, chips(tvDevice = tv(on = null), tvStatus = DriverStatus.DISCONNECTED)))
        assertEquals("TV · connecting…", text(StatusChip.Kind.TV, chips(tvStatus = DriverStatus.CONNECTING)))
        assertEquals("TV · not paired", text(StatusChip.Kind.TV, chips(tvDevice = null, tvStatus = DriverStatus.NOT_CONFIGURED)))
    }

    @Test
    fun voiceSaysWhetherItIsListening() {
        assertEquals("Listening", text(StatusChip.Kind.VOICE, chips()))
        assertEquals("Mic on", text(StatusChip.Kind.VOICE, chips(wakeWord = false)))
        assertEquals("Mic off", text(StatusChip.Kind.VOICE, chips(micActive = false)))
        assertEquals("Voice · off", text(StatusChip.Kind.VOICE, chips(voiceEnabled = false)))
    }

    @Test
    fun anOldForecastSaysWhenItIsFromInsteadOfTheSky() {
        assertEquals("12° Partly cloudy", text(StatusChip.Kind.WEATHER, chips()))
        val earlier = LocalDateTime.of(2026, 11, 26, 7, 40).atZone(zone).toInstant().toEpochMilli()
        assertEquals("Weather · 07:40", text(StatusChip.Kind.WEATHER, chips(fetchedAt = earlier)))
        assertEquals("Weather unavailable", text(StatusChip.Kind.WEATHER, chips(report = null, fetchedAt = null)))
        assertEquals("Weather · not set up", text(StatusChip.Kind.WEATHER, chips(report = null, fetchedAt = null, hasLocation = false)))
    }

    @Test
    fun aRoomRowSaysItsStateShortly() {
        val rooms = roomsOf(
            listOf(
                light(1, "Kitchen", true), light(2, "Kitchen", true),
                light(3, "Living Room", true), light(4, "Living Room", true), light(5, "Living Room", false),
                light(6, "Hall", false),
                light(7, "Garage", false, online = false),
            ),
        ).associateBy { it.name }
        val settled = dev.privateassistant.app.LightActivity.Settled
        assertEquals("On 80%", roomRowState(rooms.getValue("Kitchen"), settled, linkDown = false, connecting = false))
        assertEquals("2 of 3 on", roomRowState(rooms.getValue("Living Room"), settled, linkDown = false, connecting = false))
        assertEquals("Off", roomRowState(rooms.getValue("Hall"), settled, linkDown = false, connecting = false))
        assertEquals("Unavailable", roomRowState(rooms.getValue("Garage"), settled, linkDown = false, connecting = false))
        assertEquals("Unavailable", roomRowState(rooms.getValue("Hall"), settled, linkDown = true, connecting = false))
        assertEquals("Connecting…", roomRowState(rooms.getValue("Hall"), settled, linkDown = true, connecting = true))
        assertEquals("Turning on…", roomRowState(rooms.getValue("Hall"), dev.privateassistant.app.LightActivity.Pending(true), linkDown = false, connecting = false))
    }
}
