package dev.privateassistant.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The TV tool against what the TV can tell (docs/TV.md): the remote protocol reports power, the current app and the
 * volume with its mute flag; the debugging link, when it is set up, adds whether something plays. The mute key only
 * flips the sound, so muting and unmuting are decided from the reported flag; play, pause and stop are checked against
 * the playback state when it is known, and sent as before when it is not.
 */
class TvToolTest {
    private class TvDriver(
        muted: Boolean? = false,
        on: Boolean? = true,
        playback: Playback? = null,
        app: String? = "Netflix",
        title: String? = null,
        /** Whether the app offers stop at all (YouTube and Netflix only pause); null when not known. */
        canStop: Boolean? = null,
        /** Whether the app obeys play, pause and stop. */
        private val obeys: Boolean = true,
    ) : DeviceDriver {
        override val id = "tv"
        override val devices = MutableStateFlow(
            listOf(
                Device(
                    "tv:1", "TV", DeviceKind.TV, setOf(Capability.MEDIA_REMOTE, Capability.VOLUME),
                    DeviceState(on = on, muted = muted, currentApp = app, playback = playback, mediaTitle = title, mediaApp = app.takeIf { playback != null }, mediaCanStop = canStop),
                ),
            ),
        )
        override val status = MutableStateFlow(DriverStatus.CONNECTED)
        val sent = ArrayList<Command>()
        /** Where the TV's reaction happens, after the key has gone. */
        var scope: CoroutineScope? = null

        override suspend fun execute(deviceId: String, command: Command) {
            sent += command
            // The mute key flips the sound, as on the real box.
            if (command == Command.PressKey(TvKey.MUTE)) set { it.copy(muted = it.muted?.not()) }
            if (!obeys) return
            val next = when (command) {
                Command.PressKey(TvKey.PLAY) -> Playback.PLAYING
                Command.PressKey(TvKey.PAUSE) -> Playback.PAUSED
                Command.PressKey(TvKey.STOP) -> Playback.STOPPED
                else -> return
            }
            // On the household's box the new state shows about a second after the key.
            scope!!.launch {
                delay(1_200)
                set { it.copy(playback = next) }
            }
        }

        private fun set(change: (DeviceState) -> DeviceState) {
            devices.value = devices.value.map { it.copy(state = change(it.state)) }
        }
    }

    private suspend fun TestScope.tool(driver: TvDriver, args: JsonObject, make: (Home) -> Tool): ToolResult {
        driver.scope = backgroundScope
        val home = Home(backgroundScope).also { it.addDriver(driver) }
        home.devices.first { it.isNotEmpty() }
        return make(home).invoke(args)
    }

    private suspend fun TestScope.run(driver: TvDriver, action: String): ToolResult =
        tool(driver, buildJsonObject { put("action", action) }) { TvTool(it) }

    private suspend fun TestScope.status(driver: TvDriver, target: String? = null): String =
        tool(driver, buildJsonObject { if (target != null) put("target", target) }) { StatusTool(it) }.message

    @Test
    fun muteMutesOnlyASoundingTv() = runTest {
        val sounding = TvDriver(muted = false)
        assertEquals("TV muted.", run(sounding, "mute").message)
        assertEquals(listOf<Command>(Command.PressKey(TvKey.MUTE)), sounding.sent)

        // Already muted: the key would turn the sound back on, so nothing is sent.
        val silent = TvDriver(muted = true)
        assertEquals("The TV is already muted.", run(silent, "mute").message)
        assertTrue(silent.sent.isEmpty())
    }

    @Test
    fun unmuteUnmutesOnlyAMutedTv() = runTest {
        val silent = TvDriver(muted = true)
        assertEquals("TV unmuted.", run(silent, "unmute").message)
        assertEquals(listOf<Command>(Command.PressKey(TvKey.MUTE)), silent.sent)

        val sounding = TvDriver(muted = false)
        assertEquals("The TV isn't muted.", run(sounding, "unmute").message)
        assertTrue(sounding.sent.isEmpty())
    }

    @Test
    fun withoutAReportedMuteFlagTheKeyIsSentAndTheReplySaysSoHonestly() = runTest {
        // A TV that has not reported its volume yet: the key is the only way, and the reply doesn't claim the result.
        val unknown = TvDriver(muted = null)
        assertEquals("I've pressed mute on the TV.", run(unknown, "mute").message)
        assertEquals(listOf<Command>(Command.PressKey(TvKey.MUTE)), unknown.sent)
        val unknown2 = TvDriver(muted = null)
        assertEquals("I've pressed mute on the TV.", run(unknown2, "unmute").message)
    }

    @Test
    fun unmuteIsAnActionTheModelCanChoose() {
        val home = Home(kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined))
        val schema = TvTool(home).spec.toString()
        assertTrue("unmute" in schema, schema)
    }

    // ---- play, pause and stop with the playback state known ----------------------------------

    @Test
    fun pausingAPausedTvSendsNothing() = runTest {
        val paused = TvDriver(playback = Playback.PAUSED)
        assertEquals(ToolResult(true, "It's already paused."), run(paused, "pause"))
        assertTrue(paused.sent.isEmpty())
        val playing = TvDriver(playback = Playback.PLAYING)
        assertEquals(ToolResult(true, "It's already playing."), run(playing, "play"))
        assertTrue(playing.sent.isEmpty())
        val stopped = TvDriver(playback = Playback.STOPPED)
        assertEquals("Nothing is playing on the TV.", run(stopped, "pause").message)
        assertEquals("Nothing is playing on the TV.", run(stopped, "stop").message)
        assertTrue(stopped.sent.isEmpty())
    }

    @Test
    fun aKeyIsConfirmedByTheStateItLeadsTo() = runTest {
        val playing = TvDriver(playback = Playback.PLAYING)
        val start = currentTime
        assertEquals(ToolResult(true, "Paused."), run(playing, "pause"))
        assertEquals(listOf<Command>(Command.PressKey(TvKey.PAUSE)), playing.sent)
        assertTrue(currentTime - start < TvTool.CONFIRM_MILLIS, "the reply comes as soon as the TV has paused")

        val paused = TvDriver(playback = Playback.PAUSED)
        assertEquals(ToolResult(true, "Playing."), run(paused, "play"))
        assertEquals(listOf<Command>(Command.PressKey(TvKey.PLAY)), paused.sent)

        // A stopped app can be played again.
        val stopped = TvDriver(playback = Playback.STOPPED)
        assertEquals(ToolResult(true, "Playing."), run(stopped, "play"))

        val stopping = TvDriver(playback = Playback.PLAYING)
        assertEquals(ToolResult(true, "Stopped."), run(stopping, "stop"))
        assertEquals(listOf<Command>(Command.PressKey(TvKey.STOP)), stopping.sent)
    }

    @Test
    fun theToggleBecomesTheKeyThatIsNeeded() = runTest {
        val playing = TvDriver(playback = Playback.PLAYING)
        assertEquals("Paused.", run(playing, "play_pause").message)
        assertEquals(listOf<Command>(Command.PressKey(TvKey.PAUSE)), playing.sent)
        val paused = TvDriver(playback = Playback.PAUSED)
        assertEquals("Playing.", run(paused, "play_pause").message)
        assertEquals(listOf<Command>(Command.PressKey(TvKey.PLAY)), paused.sent)
    }

    @Test
    fun aTvThatIgnoresTheKeyIsSaidPlainly() = runTest {
        val deaf = TvDriver(playback = Playback.PLAYING, obeys = false)
        val start = currentTime
        assertEquals(ToolResult(false, "I pressed pause, but the TV is still playing."), run(deaf, "pause"))
        assertEquals(TvTool.CONFIRM_MILLIS, currentTime - start, "waits no longer than the confirmation")
        assertEquals(listOf<Command>(Command.PressKey(TvKey.PAUSE)), deaf.sent)
        val stuck = TvDriver(playback = Playback.PAUSED, obeys = false)
        assertEquals(ToolResult(false, "I pressed play, but the TV is still paused."), run(stuck, "play"))
        val still = TvDriver(playback = Playback.PLAYING, obeys = false)
        assertEquals(ToolResult(false, "I pressed stop, but the TV is still playing."), run(still, "stop"))
    }

    @Test
    fun withoutAPlaybackStateTheKeyIsSentAsBefore() = runTest {
        val unknown = TvDriver(playback = null)
        assertEquals("Paused.", run(unknown, "pause").message)
        assertEquals(listOf<Command>(Command.PressKey(TvKey.PAUSE)), unknown.sent)
        val unknown2 = TvDriver(playback = null)
        assertEquals("Okay.", run(unknown2, "play_pause").message)
        assertEquals(listOf<Command>(Command.PressKey(TvKey.PLAY_PAUSE)), unknown2.sent)
    }

    @Test
    fun statusSaysWhatIsPlaying() = runTest {
        assertEquals("Netflix is paused on the TV.", status(TvDriver(playback = Playback.PAUSED), "tv"))
        assertEquals("The TV is playing The Crown on Netflix.", status(TvDriver(playback = Playback.PLAYING, title = "The Crown"), "tv"))
        assertEquals("Netflix is playing on the TV.", status(TvDriver(playback = Playback.PLAYING), "tv"))
        assertEquals("The Crown is paused on Netflix.", status(TvDriver(playback = Playback.PAUSED, title = "The Crown"), "tv"))
        assertEquals("The TV is on, showing Netflix. Nothing is playing.", status(TvDriver(playback = Playback.STOPPED), "tv"))
        assertEquals("Netflix is loading on the TV.", status(TvDriver(playback = Playback.BUFFERING), "tv"))
        assertEquals("Netflix is playing on the TV. It's muted.", status(TvDriver(playback = Playback.PLAYING, muted = true), "tv"))
        // Not known: as before.
        assertEquals("The TV is on, showing Netflix.", status(TvDriver(playback = null), "tv"))
        assertEquals("The TV is off.", status(TvDriver(on = false, playback = null), "tv"))
        // The whole home ends with the same line.
        assertEquals("No lights are set up. Netflix is paused on the TV.", status(TvDriver(playback = Playback.PAUSED)))
    }

    @Test
    fun stopOnAnAppThatCannotStopPausesIt() = runTest {
        val youtube = TvDriver(playback = Playback.PLAYING, app = "YouTube", canStop = false)
        assertEquals(ToolResult(true, "Paused. YouTube can only pause, not stop."), run(youtube, "stop"))
        assertEquals(listOf<Command>(Command.PressKey(TvKey.PAUSE)), youtube.sent)
        val paused = TvDriver(playback = Playback.PAUSED, app = "YouTube", canStop = false)
        assertEquals(ToolResult(true, "It's already paused."), run(paused, "stop"))
        assertTrue(paused.sent.isEmpty())
        // An app that offers stop, or one not known, still gets the stop key.
        val prime = TvDriver(playback = Playback.PLAYING, app = "Prime Video", canStop = true)
        assertEquals("Stopped.", run(prime, "stop").message)
        assertEquals(listOf<Command>(Command.PressKey(TvKey.STOP)), prime.sent)
    }
}
