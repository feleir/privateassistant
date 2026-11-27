package dev.privateassistant.assistant

import dev.privateassistant.core.HomeConfig
import dev.privateassistant.core.ToolCall
import dev.privateassistant.core.jsonArgs
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * "Everything except the X" and "the other rooms" are several rooms, one call each, which the language model works out
 * from the home's rooms (FunctionGemma data v4). The shipped command model must pass them on, not act on the named
 * room ("switch everything off but leave the bedroom on" switched the bedroom off) and not read them as a correction
 * ("the other rooms" taken as "the other one": the last change undone and a question asked). Phrasings below are not
 * the command model's training templates.
 */
class ExceptUnderstandingTest {
    private val planner = CommandPlanner(commandModel.table, HomeConfig(), { true })
    private val devices = sampleLights() + sampleTv()
    private val last = ToolCall("control_lights", jsonArgs("target" to "Kitchen", "action" to "on"))

    private fun passedOn(text: String, after: ToolCall?): Pair<Boolean, CommandPlanner.Plan> {
        val plan = planner.plan(commandModel.read(text), devices, after, null, talking = after != null)
        return (plan is CommandPlanner.Plan.Model) to plan
    }

    @Test
    fun everythingExceptGoesToTheLanguageModel() {
        for (text in listOf(
            "switch everything off but leave the bedroom on", "all the lights off apart from the kitchen", "turn off everything except the kitchen",
            "everything on except the bedroom and the living room", "dim all the rooms apart from the living room", "lights off everywhere but the kitchen",
            "turn on every light except the bedroom", "could you switch off all the lights apart from the kitchen please",
        )) for (after in listOf(null, last)) {
            val (model, plan) = passedOn(text, after)
            assertTrue(model, "$text: $plan")
        }
    }

    @Test
    fun theOtherRoomsAreNotACorrection() {
        for (text in listOf("now the other rooms as well", "and the other rooms", "now all the other rooms", "the remaining rooms too", "and the rest of the house too")) {
            val (model, plan) = passedOn(text, last)
            assertTrue(model, "$text: $plan")
        }
    }
}
