package dev.privateassistant.app

import dev.privateassistant.app.drivers.CasambiNodePicker
import dev.privateassistant.app.drivers.FoundTv
import dev.privateassistant.app.drivers.ScanStartLimiter
import dev.privateassistant.app.drivers.SeenNode
import dev.privateassistant.app.drivers.SwitchPress
import dev.privateassistant.app.drivers.TvRules
import dev.privateassistant.casambi.SwitchEvent
import dev.privateassistant.casambi.SwitchEventSource
import dev.privateassistant.casambi.SwitchEventType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DriverRulesTest {
    @Test
    fun reconnectPrefersTheStrongestNodeOfTheSavedNetwork() {
        val members = CasambiNodePicker.networkAddresses("aabbccddee01", listOf("aabbccddee05", "AA:BB:CC:DD:EE:06", ""))
        assertEquals(setOf("AA:BB:CC:DD:EE:01", "AA:BB:CC:DD:EE:05", "AA:BB:CC:DD:EE:06"), members)
        val seen = listOf(
            SeenNode("AA:BB:CC:DD:EE:05", -80, 1_000),
            SeenNode("AA:BB:CC:DD:EE:06", -55, 1_000),
            SeenNode("11:22:33:44:55:66", -40, 1_000), // a neighbour's network, or one of ours with a new private address
            SeenNode("AA:BB:CC:DD:EE:01", -50, -60_000), // too old
        )
        assertEquals(
            listOf("AA:BB:CC:DD:EE:06", "AA:BB:CC:DD:EE:05", "11:22:33:44:55:66", "AA:BB:CC:DD:EE:01"),
            CasambiNodePicker.candidates(seen, members, "aabbccddee01", now = 2_000),
        )
        // Nothing heard: the saved address is still tried.
        assertEquals(listOf("AA:BB:CC:DD:EE:01"), CasambiNodePicker.candidates(emptyList(), members, "AA:BB:CC:DD:EE:01", now = 0))
    }

    /**
     * Tablet, 25 Nov 2026: a neighbouring network's node (same advertised name, stronger signal)
     * rejects our key. Once it has, it is not tried again, even though unknown nodes are otherwise
     * tried in case ours changed their private address; the saved address always stays.
     */
    @Test
    fun aNodeThatRejectedOurKeyIsNotTriedAgain() {
        val members = CasambiNodePicker.networkAddresses("871109c07434", emptyList())
        val seen = listOf(
            SeenNode("CA:99:A3:4D:F6:4F", -56, 1_000), // the other network, closer
            SeenNode("87:11:09:C0:74:34", -81, 1_000),
            SeenNode("11:22:33:44:55:66", -90, 1_000),
        )
        assertEquals(
            listOf("87:11:09:C0:74:34", "11:22:33:44:55:66"),
            CasambiNodePicker.candidates(seen, members, "871109c07434", now = 2_000, rejected = setOf("CA:99:A3:4D:F6:4F")),
        )
        // A member is never excluded: if our own key is rejected, the error must still be seen.
        assertEquals(
            listOf("87:11:09:C0:74:34"),
            CasambiNodePicker.candidates(emptyList(), members, "871109c07434", now = 0, rejected = setOf("87:11:09:C0:74:34")),
        )
    }

    @Test
    fun scanStartsStayUnderAndroidsLimit() {
        var now = 0L
        val limiter = ScanStartLimiter(maxStarts = 4, windowMs = 30_000) { now }
        repeat(4) { assertEquals(0L, limiter.tryStart()); now += 1_000 }
        assertEquals(26_000L, limiter.tryStart())
        now = 30_000
        assertEquals(0L, limiter.tryStart())
    }

    private fun event(type: SwitchEventType, unit: Int = 32, index: Int = 1) = SwitchEvent(
        unitId = unit, button = 1, buttonIndex = index, type = type, source = SwitchEventSource.BUTTON_EVENT, held = false,
        pressDurationMs = null, inputCode = null, inputChannel = null, inputValue16 = null, opcode = 30, origin = 0, target = 0,
        age = 0, invocationFlags = 0, packetSequence = null, eventId = "x",
    )

    @Test
    fun switchEventsBecomePressesWithPlainActions() {
        assertEquals(SwitchPress(32, "Hall switch", 1, "press", 5), SwitchPress.from(event(SwitchEventType.BUTTON_PRESS), "Hall switch", 5))
        assertEquals("release", SwitchPress.from(event(SwitchEventType.BUTTON_RELEASE), null, 0).action)
        assertEquals("hold", SwitchPress.from(event(SwitchEventType.BUTTON_HOLD), null, 0).action)
        assertEquals("release_after_hold", SwitchPress.from(event(SwitchEventType.BUTTON_RELEASE_AFTER_HOLD), null, 0).action)
        assertEquals("input", SwitchPress.from(event(SwitchEventType.INPUT_EVENT), null, 0).action)
        assertEquals("Switch 32", SwitchPress.from(event(SwitchEventType.BUTTON_PRESS), " ", 0).unitName)
    }

    @Test
    fun duckingMutesOnlyWhatItCanUndo() {
        assertTrue(TvRules.shouldMuteForDuck(isOn = true, muted = false))
        assertFalse(TvRules.shouldMuteForDuck(isOn = true, muted = true)) // already muted by the user
        assertFalse(TvRules.shouldMuteForDuck(isOn = true, muted = null)) // unknown: the mute key toggles
        assertFalse(TvRules.shouldMuteForDuck(isOn = false, muted = false))
        assertTrue(TvRules.shouldUnmuteAfterDuck(mutedByUs = true, muted = true))
        assertFalse(TvRules.shouldUnmuteAfterDuck(mutedByUs = true, muted = false)) // someone unmuted it meanwhile
        assertFalse(TvRules.shouldUnmuteAfterDuck(mutedByUs = false, muted = true))
    }

    @Test
    fun theTvIsFoundAgainByItsServiceName() {
        val found = listOf(FoundTv("Bedroom TV", "192.168.1.20"), FoundTv("Mi Box", "192.168.1.31"))
        assertEquals("192.168.1.31", TvRules.rediscoveredHost(found, "Mi Box", "MIBOX4"))
        assertEquals("192.168.1.31", TvRules.rediscoveredHost(found, null, "Mi Box"))
        assertNull(TvRules.rediscoveredHost(found, "Kitchen TV", null))
        assertNull(TvRules.rediscoveredHost(found + FoundTv("Mi Box", "192.168.1.32"), "Mi Box", null))
    }
}
