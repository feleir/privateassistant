package dev.privateassistant.assistant

import dev.privateassistant.core.Home
import dev.privateassistant.core.LightsTool
import dev.privateassistant.core.SceneTool
import dev.privateassistant.core.ToolRegistry
import dev.privateassistant.core.TvTool
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * [Assistant.choose]: the recogniser's alternatives read by the command model and planned against the home, as the
 * request itself would be, so an alternative counts as a command only if the assistant would really carry it out.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChooseHypothesisTest {
    private inner class Rig(scope: TestScope, understanding: Understanding) {
        val lights = FakeDriver("casambi", sampleLights())
        val tv = FakeDriver("androidtv", sampleTv())
        val home = Home(scope.backgroundScope).also {
            it.addDriver(lights)
            it.addDriver(tv)
        }
        val tools = ToolRegistry(listOf(LightsTool(home), SceneTool(home), TvTool(home)))
        val assistant = Assistant(home, tools, null, understanding = understanding)
    }

    private fun hyps(vararg texts: String) = texts.map { Hypothesis(it) }

    @Test
    fun theShippedModelPicksPlayOverBlake() = runTest {
        // The owner's "play", heard as "Blake" (26 November 2026), with "play" among Android's alternatives.
        val rig = Rig(this, commandModel)
        runCurrent()
        val choice = rig.assistant.choose(hyps("Blake", "play", "Blake."), addressed = true)
        assertEquals(1, choice.index)
        assertEquals(Hypotheses.Reason.ALTERNATIVE, choice.reason)
    }

    @Test
    fun theShippedModelKeepsOverheardTalkAsItIs() = runTest {
        val rig = Rig(this, commandModel)
        runCurrent()
        for (top in listOf("she turned off the lights", "and then he said turn it off", "he turned off the TV")) {
            val choice = rig.assistant.choose(hyps(top, "turn off the lights", "turn off the TV"), addressed = true)
            assertEquals(0, choice.index, top)
        }
    }

    @Test
    fun theShippedModelKeepsARealCommand() = runTest {
        val rig = Rig(this, commandModel)
        runCurrent()
        assertEquals(0, rig.assistant.choose(hyps("pause the TV", "pass the TV", "a TV"), addressed = true).index)
        // A light the home does not have is not a command it can carry out, however sure the reading.
        assertEquals(0, rig.assistant.choose(hyps("Blake", "turn on the garage lights"), addressed = true).index)
    }

    @Test
    fun anAlternativeIsPlannedWithTheConversation() = runTest {
        // "Turn it off" with nothing said before is a question back ("which lights?"), not a command to choose.
        val readings = mapOf("Blake" to Reading("other", 0.99f), "turn it off" to Reading("lights_off", 0.99f))
        val rig = Rig(this, FakeUnderstanding(readings))
        runCurrent()
        assertEquals(0, rig.assistant.choose(hyps("Blake", "turn it off"), addressed = true).index)
        // After a light command it follows that command, so it is one.
        val after = Rig(this, FakeUnderstanding(readings + ("turn on the kitchen" to Reading("lights_on", 0.99f, mapOf("target" to "kitchen")))))
        runCurrent()
        after.assistant.handle("turn on the kitchen")
        assertEquals(1, after.assistant.choose(hyps("Blake", "turn it off"), addressed = true).index)
    }

    @Test
    fun choosingChangesNothingInTheHome() = runTest {
        val rig = Rig(this, commandModel)
        runCurrent()
        rig.assistant.choose(hyps("Blake", "play", "turn off the lights", "pause the TV"), addressed = true)
        runCurrent()
        assertTrue(rig.lights.log.isEmpty(), "no light command")
        assertTrue(rig.tv.log.isEmpty(), "no TV command")
    }

    @Test
    fun withoutTheCommandModelTheTopIsTaken() = runTest {
        val lights = FakeDriver("casambi", sampleLights())
        val home = Home(backgroundScope).also { it.addDriver(lights) }
        val assistant = Assistant(home, ToolRegistry(listOf(LightsTool(home))), null, understanding = null)
        assertEquals(0, assistant.choose(hyps("Blake", "play"), addressed = true).index)
    }

    @Test
    fun theReadingsAreRememberedForTheRequestThatFollows() {
        var reads = 0
        val inner = object : Understanding {
            override val table get() = shippedTable
            override fun read(utterance: String): Reading? {
                reads++
                return Reading("other", 0.9f)
            }
        }
        val cached = RecentReadings(inner, capacity = 2)
        cached.read("play")
        cached.read("play")
        assertEquals(1, reads)
        cached.read("pause")
        cached.read("stop")
        cached.read("play")
        assertEquals(4, reads, "the oldest is forgotten beyond the capacity")
    }

    /** How long choosing takes with the shipped model on this machine, printed for docs/SPEECH.md. */
    @Test
    fun choosingTakesAFewReadings() = runTest {
        // No cache here: every reading is made, as for a request heard for the first time.
        val rig = Rig(this, commandModel)
        runCurrent()
        repeat(20) { commandModel.read("turn on the kitchen lights") }
        // The top and none of the alternatives is a command, so all five are read.
        val five = hyps("Blake", "Blake.", "Black cat", "plate", "Lake view")
        var worst = 0L
        val times = (1..20).map {
            val started = System.nanoTime()
            rig.assistant.choose(five, addressed = true)
            ((System.nanoTime() - started) / 1_000_000).also { worst = maxOf(worst, it) }
        }.sorted()
        println("Choosing among 5 hypotheses (top not understood): median ${times[times.size / 2]} ms, worst $worst ms")
        val one = (1..20).map {
            val started = System.nanoTime()
            rig.assistant.choose(hyps("turn on the kitchen lights $it", "turn on the kitchen light"), addressed = true)
            (System.nanoTime() - started) / 1_000_000
        }.sorted()
        println("Choosing when the top is understood (one reading): median ${one[one.size / 2]} ms")
    }
}
