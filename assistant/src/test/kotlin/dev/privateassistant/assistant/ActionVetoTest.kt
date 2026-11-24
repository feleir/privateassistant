package dev.privateassistant.assistant

import dev.privateassistant.core.LightsTool
import dev.privateassistant.core.SceneTool
import dev.privateassistant.core.TvTool
import dev.privateassistant.core.ToolCall
import dev.privateassistant.core.jsonArgs
import kotlin.test.Test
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
}
