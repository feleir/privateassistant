package dev.privateassistant.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * "Turn off the bedroom" when the bedroom is already off: the owner heard "Bedroom off.", as if something had
 * happened. With the lights' state known the reply says they were already so (the command still goes, so a light
 * whose reported state is stale ends up right anyway). Unknown or mixed states reply as before.
 */
class LightsAlreadyTest {
    private class Lights(vararg states: Pair<String, Boolean?>) : DeviceDriver {
        override val id = "casambi"
        override val devices = MutableStateFlow(
            states.mapIndexed { i, (room, on) ->
                Device("casambi:l$i", "Lamp $i", DeviceKind.LIGHT, setOf(Capability.ON_OFF, Capability.DIM), DeviceState(on = on), room = room)
            },
        )
        override val status = MutableStateFlow(DriverStatus.CONNECTED)
        val sent = ArrayList<Pair<String, Command>>()
        override suspend fun execute(deviceId: String, command: Command) {
            sent += deviceId to command
        }
    }

    private suspend fun TestScope.lights(driver: Lights, target: String, action: String): String {
        val home = Home(backgroundScope).also { it.addDriver(driver) }
        home.devices.first { it.isNotEmpty() }
        return LightsTool(home).invoke(buildJsonObject { put("target", target); put("action", action) }).message
    }

    @Test
    fun aRoomAlreadyOffSaysSo() = runTest {
        val bedroom = Lights("Bedroom" to false, "Bedroom" to false)
        assertEquals("The Bedroom lights are already off.", lights(bedroom, "bedroom", "off"))
        // Still sent: the reported state may be stale.
        assertEquals(2, bedroom.sent.size)
        assertEquals("The Bedroom lights are already on.", lights(Lights("Bedroom" to true, "Bedroom" to true), "bedroom", "on"))
    }

    @Test
    fun oneLightAlreadyOffSaysSo() = runTest {
        assertEquals("Lamp 0 is already off.", lights(Lights("Bedroom" to false), "lamp 0", "off"))
    }

    @Test
    fun everyLightAlreadyOff() = runTest {
        assertEquals("All lights are already off.", lights(Lights("Bedroom" to false, "TV" to false), "all", "off"))
    }

    @Test
    fun mixedOrUnknownStatesReplyAsBefore() = runTest {
        assertEquals("Bedroom off.", lights(Lights("Bedroom" to true, "Bedroom" to false), "bedroom", "off"))
        assertEquals("Bedroom off.", lights(Lights("Bedroom" to null, "Bedroom" to false), "bedroom", "off"))
    }
}
