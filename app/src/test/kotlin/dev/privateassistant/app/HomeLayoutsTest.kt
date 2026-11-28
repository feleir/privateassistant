package dev.privateassistant.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import dev.privateassistant.app.data.AppSettings
import dev.privateassistant.app.ui.HomeLayout
import dev.privateassistant.app.ui.PlayPause
import dev.privateassistant.app.ui.muteLabel
import dev.privateassistant.app.ui.playPause
import dev.privateassistant.core.Playback
import dev.privateassistant.core.TvKey
import dev.privateassistant.app.ui.StatusChip
import dev.privateassistant.app.ui.connectionChips
import dev.privateassistant.app.ui.roomRowState
import dev.privateassistant.app.ui.roomsOf
import dev.privateassistant.app.ui.weatherMissingText
import dev.privateassistant.core.Capability
import dev.privateassistant.core.Device
import dev.privateassistant.core.DeviceKind
import dev.privateassistant.core.DeviceState
import dev.privateassistant.core.DriverStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The choice of Home layout and the words of the quiet connection strip, without rendering anything. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HomeLayoutsTest {
    /** The app's own string resources (docs/I18N-PLAN.md, step 0.3), so the words below are the screen's. */
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private val dim = setOf(Capability.ON_OFF, Capability.DIM)

    private fun light(n: Int, room: String, on: Boolean, level: Float = 0.8f, online: Boolean = true) =
        Device("l$n", "Light $n", DeviceKind.LIGHT, dim, DeviceState(online = online, on = on, level = level), room = room)

    private fun tv(on: Boolean?, app: String? = "Netflix", playback: Playback? = null, muted: Boolean? = false) =
        Device("tv", "Living room TV", DeviceKind.TV, setOf(Capability.MEDIA_REMOTE), DeviceState(on = on, currentApp = app, playback = playback, muted = muted))

    private fun chips(
        lights: List<Device> = listOf(light(1, "Kitchen", true), light(2, "Kitchen", false)),
        lightsStatus: DriverStatus = DriverStatus.CONNECTED,
        tvDevice: Device? = tv(on = false),
        tvStatus: DriverStatus = DriverStatus.CONNECTED,
        voiceEnabled: Boolean = true,
        wakeWord: Boolean = true,
        micActive: Boolean = true,
    ): List<StatusChip> = connectionChips(context, lightsStatus, roomsOf(lights), tvDevice, tvStatus, voiceEnabled, wakeWord, micActive)

    private fun text(kind: StatusChip.Kind, list: List<StatusChip>) = list.single { it.kind == kind }.text

    @Test
    fun theLayoutIsReadFromItsKeyAndIsClockFirstUntilTheOwnerChooses() {
        assertEquals(HomeLayout.CLASSIC, HomeLayout.fromKey("classic"))
        assertEquals(HomeLayout.CLOCK_FIRST, HomeLayout.fromKey("clock_first"))
        assertEquals(HomeLayout.BANDS, HomeLayout.fromKey("bands"))
        assertEquals(HomeLayout.DEFAULT, HomeLayout.fromKey("something else"))
        assertEquals(HomeLayout.DEFAULT, HomeLayout.fromKey(null))
        assertEquals(HomeLayout.CLOCK_FIRST, HomeLayout.DEFAULT)
        assertEquals("clock_first", AppSettings().homeLayout)
        assertEquals(listOf("classic", "clock_first", "bands"), HomeLayout.entries.map { it.key })
    }

    @Test
    fun theStripSaysTheNormalStateOfEachConnectionInWords() {
        val all = chips(lights = listOf(light(1, "Kitchen", true), light(2, "Hall", true), light(3, "Hall", true), light(4, "Bedroom", false)))
        assertEquals(listOf(StatusChip.Kind.LIGHTS, StatusChip.Kind.TV, StatusChip.Kind.VOICE), all.map { it.kind })
        assertEquals("Lights · 3 on", text(StatusChip.Kind.LIGHTS, all))
        assertEquals("TV · off", text(StatusChip.Kind.TV, all))
        assertEquals("Listening", text(StatusChip.Kind.VOICE, all))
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
    fun theTvLineSaysWhetherItPlaysAndIsMuted() {
        assertEquals("TV · Netflix · paused", text(StatusChip.Kind.TV, chips(tvDevice = tv(on = true, playback = Playback.PAUSED))))
        assertEquals("TV · Netflix · playing", text(StatusChip.Kind.TV, chips(tvDevice = tv(on = true, playback = Playback.PLAYING))))
        assertEquals("TV · Netflix · loading", text(StatusChip.Kind.TV, chips(tvDevice = tv(on = true, playback = Playback.BUFFERING))))
        // Stopped: the app is open and nothing plays.
        assertEquals("TV · Netflix", text(StatusChip.Kind.TV, chips(tvDevice = tv(on = true, playback = Playback.STOPPED))))
        assertEquals("TV · Netflix · muted", text(StatusChip.Kind.TV, chips(tvDevice = tv(on = true, muted = true))))
        assertEquals("TV · Netflix · paused · muted", text(StatusChip.Kind.TV, chips(tvDevice = tv(on = true, playback = Playback.PAUSED, muted = true))))
        assertEquals("TV · off", text(StatusChip.Kind.TV, chips(tvDevice = tv(on = false, playback = null, muted = true))))
    }

    @Test
    fun thePlayButtonFollowsThePlaybackState() {
        // The owner's rule: playing (or about to) shows Pause; paused, stopped or nothing playing shows Play; only an unknown
        // state shows the combined button, which sends the toggle.
        for (p in listOf(Playback.PLAYING, Playback.BUFFERING)) assertEquals(PlayPause("Pause", TvKey.PAUSE, PlayPause.Look.PAUSE, after = Playback.PAUSED), playPause(context, p))
        for (p in listOf(Playback.PAUSED, Playback.STOPPED)) assertEquals(PlayPause("Play", TvKey.PLAY, PlayPause.Look.PLAY, after = Playback.PLAYING), playPause(context, p))
        assertEquals(PlayPause("Play/pause", TvKey.PLAY_PAUSE, PlayPause.Look.BOTH, after = null), playPause(context, null))
        assertEquals("Unmute", muteLabel(context, true))
        assertEquals("Mute", muteLabel(context, false))
        assertEquals("Mute", muteLabel(context, null))
    }

    @Test
    fun voiceSaysWhetherItIsListening() {
        assertEquals("Listening", text(StatusChip.Kind.VOICE, chips()))
        assertEquals("Mic on", text(StatusChip.Kind.VOICE, chips(wakeWord = false)))
        assertEquals("Mic off", text(StatusChip.Kind.VOICE, chips(micActive = false)))
        assertEquals("Voice · off", text(StatusChip.Kind.VOICE, chips(voiceEnabled = false)))
    }

    @Test
    fun theStripLeavesTheWeatherToTheLineUnderTheDate() {
        assertEquals(listOf(StatusChip.Kind.LIGHTS, StatusChip.Kind.TV, StatusChip.Kind.VOICE), chips().map { it.kind })
        assertEquals("Weather unavailable", weatherMissingText(context, hasLocation = true))
        assertEquals("Weather · not set up", weatherMissingText(context, hasLocation = false))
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
        assertEquals("On 80%", roomRowState(context, rooms.getValue("Kitchen"), settled, linkDown = false, connecting = false))
        assertEquals("2 of 3 on", roomRowState(context, rooms.getValue("Living Room"), settled, linkDown = false, connecting = false))
        assertEquals("Off", roomRowState(context, rooms.getValue("Hall"), settled, linkDown = false, connecting = false))
        assertEquals("Unavailable", roomRowState(context, rooms.getValue("Garage"), settled, linkDown = false, connecting = false))
        assertEquals("Unavailable", roomRowState(context, rooms.getValue("Hall"), settled, linkDown = true, connecting = false))
        assertEquals("Connecting…", roomRowState(context, rooms.getValue("Hall"), settled, linkDown = true, connecting = true))
        assertEquals("Turning on…", roomRowState(context, rooms.getValue("Hall"), dev.privateassistant.app.LightActivity.Pending(true), linkDown = false, connecting = false))
    }
}
