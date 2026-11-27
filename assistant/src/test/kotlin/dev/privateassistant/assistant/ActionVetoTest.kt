package dev.privateassistant.assistant

import dev.privateassistant.core.LightsTool
import dev.privateassistant.core.SceneTool
import dev.privateassistant.core.TvTool
import dev.privateassistant.core.ToolCall
import dev.privateassistant.core.jsonArgs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The veto blocks light and scene calls whose target was never said, and nothing else. */
class ActionVetoTest {
    private fun lights(target: String) = ToolCall(LightsTool.NAME, jsonArgs("target" to target, "action" to "off"))

    @Test
    fun namedTargetsPass() {
        assertTrue(ActionVeto.allows(lights("Kitchen"), "turn off the kitchen"))
        assertTrue(ActionVeto.allows(lights("Hallway"), "hall lights off"))
        assertTrue(ActionVeto.allows(lights("all"), "switch everything off"))
        assertTrue(ActionVeto.allows(ToolCall(SceneTool.NAME, jsonArgs("scene" to "Movie Night")), "movie night please"))
    }

    @Test
    fun unnamedTargetsAreBlocked() {
        // "turn it off" with nothing before it must not become every light.
        assertFalse(ActionVeto.allows(lights("all"), "turn it off"))
        // A room the home does not have must not become a different one.
        assertFalse(ActionVeto.allows(lights("Hallway"), "and the garage?"))
    }

    @Test
    fun theEarlierRequestCounts() {
        assertTrue(ActionVeto.allows(lights("Bedroom"), "bedroom on a bit dimmer"))
    }

    @Test
    fun otherToolsAreNeverBlocked() {
        assertTrue(ActionVeto.allows(ToolCall(TvTool.NAME, jsonArgs("action" to "off")), "turn it off"))
        assertTrue(ActionVeto.allows(lights("here"), "lights off"))
    }

    private val rooms = listOf("Kitchen", "Living Room", "Dining Room", "Bedroom", "Hall")

    /**
     * "Everything except the kitchen" is one call for each other room (data v3 and v4), none of which the user named. The
     * calls pass together when they are exactly the home's rooms the user did not name, and the user named the others:
     * the answer is "every room but what was said", nothing more.
     */
    @Test
    fun everyRoomButTheNamedOnesPassesTogether() {
        val others = listOf("Living Room", "Dining Room", "Bedroom", "Hall").map(::lights)
        assertTrue(ActionVeto.allowed(others, "turn off every light apart from the kitchen", rooms).all { it })
        // Two kept, and "the other rooms" after a command for one.
        assertTrue(ActionVeto.allowed(listOf("Kitchen", "Living Room", "Dining Room").map(::lights), "everything on except the bedroom and the hall", rooms).all { it })
        assertTrue(ActionVeto.allowed(listOf("Kitchen", "Living Room", "Bedroom", "Hall").map(::lights), "turn the dining room on now the other rooms as well", rooms).all { it })
    }

    @Test
    fun otherwiseEachCallIsCheckedAlone() {
        // A room missing from the rest: not "every room but", each call on its own (blocked, unnamed).
        assertEquals(listOf(false, false, false), ActionVeto.allowed(listOf("Living Room", "Dining Room", "Bedroom").map(::lights), "everything off except the kitchen", rooms))
        // Nothing named to keep: "turn it off" must not become every room.
        assertTrue(ActionVeto.allowed(rooms.map(::lights), "turn it off", rooms).none { it })
        // A named room among the calls: the named one passes, the others do not.
        assertEquals(listOf(true, false, false, false), ActionVeto.allowed(listOf("Kitchen", "Living Room", "Dining Room", "Bedroom").map(::lights), "kitchen off", rooms))
        // A target that is not a room (a light) is not part of "every room but".
        assertEquals(listOf(false, false, false, false), ActionVeto.allowed(listOf("Living Room", "Dining Room", "Bedroom", "Hallway Spots").map(::lights), "all off except the kitchen", rooms))
        // One call for the one other room of a two-room home is the same rule.
        assertEquals(listOf(true), ActionVeto.allowed(listOf(lights("Hall")), "everything off but the kitchen", listOf("Kitchen", "Hall")))
    }
}
