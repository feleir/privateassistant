package dev.privateassistant.assistant

import dev.privateassistant.core.Capability
import dev.privateassistant.core.Command
import dev.privateassistant.core.Device
import dev.privateassistant.core.DeviceKind
import dev.privateassistant.core.DeviceState
import dev.privateassistant.core.Home
import dev.privateassistant.core.LightsTool
import dev.privateassistant.core.SceneTool
import dev.privateassistant.core.StatusTool
import dev.privateassistant.core.ToolRegistry
import dev.privateassistant.core.TvAppTool
import dev.privateassistant.core.TvTool
import dev.privateassistant.assistant.eval.EvalRunner
import dev.privateassistant.assistant.eval.EvalSuite
import dev.privateassistant.assistant.eval.HomeFile
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A home like the owner's (25 November): Casambi groups Bedroom, TV and Other lights (9 lights), and
 * scenes the owner named "beedrom" (their spelling) and "TV". A room's name must beat a scene's that is
 * only close to it, a scene's exact name must beat a room's that is only close to it, and a brightness
 * request is never a scene.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class OwnerHomeTest {
    private class Rig(scope: TestScope) {
        val driver: FakeDriver
        val home: Home
        val tools: ToolRegistry

        init {
            val dim = setOf(Capability.ON_OFF, Capability.DIM)
            val bedroom = (1..2).map { Device("casambi:unit:$it", "Bed light $it", DeviceKind.LIGHT, dim, DeviceState(on = true, level = 0.4f), room = "Bedroom") }
            val tv = (3..4).map { Device("casambi:unit:$it", "TV light $it", DeviceKind.LIGHT, dim, DeviceState(on = true, level = 0.5f), room = "TV") }
            val other = (5..13).map { Device("casambi:unit:$it", "Light $it", DeviceKind.LIGHT, dim, DeviceState(on = it < 8, level = 0.5f), room = "Other lights") }
            driver = FakeDriver(
                "casambi",
                bedroom + tv + other + listOf(
                    Device("casambi:group:1", "Bedroom", DeviceKind.LIGHT_GROUP, dim, room = "Bedroom", memberIds = bedroom.map { it.id }),
                    Device("casambi:group:2", "TV", DeviceKind.LIGHT_GROUP, dim, room = "TV", memberIds = tv.map { it.id }),
                    Device("casambi:group:3", "Other lights", DeviceKind.LIGHT_GROUP, dim, room = "Other lights", memberIds = other.map { it.id }),
                    Device("casambi:scene:1", "beedrom", DeviceKind.SCENE, setOf(Capability.ACTIVATE)),
                    Device("casambi:scene:2", "TV", DeviceKind.SCENE, setOf(Capability.ACTIVATE)),
                ),
            )
            home = Home(scope.backgroundScope).also { it.addDriver(driver) }
            tools = ToolRegistry(listOf(LightsTool(home), SceneTool(home), TvTool(home), TvAppTool(home), StatusTool(home)))
        }

        suspend fun say(text: String): AssistantReply {
            driver.log.clear()
            return Assistant(home, tools, null, understanding = commandModel).handle(text)
        }
    }

    @Test
    fun aBrightnessForTheBedroomSetsTheBedroomLightsNotTheBeedromScene() = runTest {
        val rig = Rig(this)
        runCurrent()
        for (text in listOf("set the bedroom to 30 percent", "set the bedroom to 30%", "bedroom to thirty percent")) {
            val reply = rig.say(text)
            assertEquals(AssistantReply.Route.FAST_PATH, reply.route, text)
            assertEquals(listOf("casambi:group:1" to Command.SetLevel(0.3f)), rig.driver.log.toList(), text)
        }
    }

    /** The log line names what answered, the outcome, the tools and the time, never the words or the devices. */
    @Test
    fun theLogLineCarriesNoWordsOrNames() = runTest {
        val rig = Rig(this)
        runCurrent()
        val line = rig.say("set the bedroom to 30 percent").logLine(7)
        assertEquals("Request: command model, done, tools control_lights, 7 ms", line)
        val asked = AssistantReply("Which one?", AssistantReply.Route.FAST_PATH, outcome = AssistantReply.Outcome.ASKED).logLine(3)
        assertEquals("Request: command model, asked, tools none, 3 ms", asked)
        for (secret in listOf("bedroom", "30", "percent", "beedrom")) kotlin.test.assertFalse(secret in line.lowercase().replace("7 ms", ""), secret)
        assertEquals("Request: language model, done, tools activate_scene (1 failed), 900 ms",
            AssistantReply("x", AssistantReply.Route.MODEL, listOf(dev.privateassistant.core.ToolCall(SceneTool.NAME) to dev.privateassistant.core.ToolResult(false, "no"))).logLine(900))
    }

    @Test
    fun theBedroomByNameIsTheRoom() = runTest {
        val rig = Rig(this)
        runCurrent()
        rig.say("turn on the bedroom")
        assertEquals(listOf("casambi:group:1" to Command.SetPower(true)), rig.driver.log.toList())
    }

    @Test
    fun theSceneByItsOwnNameIsTheScene() = runTest {
        val rig = Rig(this)
        runCurrent()
        for (text in listOf("turn on beedrom", "bedroom scene")) {
            val reply = rig.say(text)
            assertEquals(listOf("casambi:scene:1" to Command.Activate), rig.driver.log.toList(), text)
            assertEquals(SceneTool.NAME, reply.actions.single().first.name, text)
        }
    }

    /** nlu/data/near-names-test.json on nlu/data/near-names-home.json (the same kind of home): every case right. */
    @Test
    fun theNearNamesSetIsAllRight() = runBlocking {
        val data = File(checkNotNull(ModelUnderstanding.findModelDir()) { "nlu/assets/nlu/en not found" }, "../../../data")
        val (devices, config) = HomeFile.load(File(data, "near-names-home.json"))
        val templates = EvalSuite.parseTemplates(File(data, "near-names-test.json").readText())
        val cases = EvalSuite.build(templates, devices)
        assertEquals(templates.size, cases.size)
        val report = EvalRunner(devices, config, understanding = commandModel).run(cases)
        assertEquals(emptyList(), report.outcomes.filter { !it.passed }.map { "${it.case.utterance} -> ${it.got} (wanted ${it.expected})" })
    }
}
