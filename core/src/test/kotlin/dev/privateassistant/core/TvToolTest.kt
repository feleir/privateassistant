package dev.privateassistant.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The TV tool against what the Android TV remote protocol can tell (docs/TV.md): power, the current app, and the
 * volume with its mute flag, but never whether something is playing. The mute key only flips the sound, so muting
 * and unmuting are decided from the reported flag.
 */
class TvToolTest {
    private class TvDriver(muted: Boolean?, on: Boolean? = true) : DeviceDriver {
        override val id = "tv"
        override val devices = MutableStateFlow(
            listOf(Device("tv:1", "TV", DeviceKind.TV, setOf(Capability.MEDIA_REMOTE, Capability.VOLUME), DeviceState(on = on, muted = muted))),
        )
        override val status = MutableStateFlow(DriverStatus.CONNECTED)
        val sent = ArrayList<Command>()
        override suspend fun execute(deviceId: String, command: Command) {
            sent += command
            // The mute key flips the sound, as on the real box.
            if (command == Command.PressKey(TvKey.MUTE)) devices.value = devices.value.map { it.copy(state = it.state.copy(muted = it.state.muted?.not())) }
        }
    }

    private suspend fun run(driver: TvDriver, action: String): ToolResult {
        val home = Home(kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined)).also { it.addDriver(driver) }
        home.devices.first { it.isNotEmpty() }
        return TvTool(home).invoke(buildJsonObject { put("action", action) })
    }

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
}
