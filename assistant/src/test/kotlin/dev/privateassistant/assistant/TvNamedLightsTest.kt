package dev.privateassistant.assistant

import dev.privateassistant.assistant.eval.EvalRunner
import dev.privateassistant.assistant.eval.EvalSuite
import dev.privateassistant.assistant.eval.HomeFile
import dev.privateassistant.core.Command
import dev.privateassistant.core.Device
import dev.privateassistant.core.Home
import dev.privateassistant.core.HomeConfig
import dev.privateassistant.core.LightsTool
import dev.privateassistant.core.SceneTool
import dev.privateassistant.core.StatusTool
import dev.privateassistant.core.ToolRegistry
import dev.privateassistant.core.TvAppTool
import dev.privateassistant.core.TvTool
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * A home with these quirks (from a real report): "TV" is a Casambi light group (the lights around the TV), a
 * scene and the TV itself. Reported: "turn off the TV lights" sometimes turned off the TV. The command model read those
 * sentences as the TV (tv_off, unsure, so the language model got them), and with the TV named next to "lights"
 * it set every light ("set the TV lights to 30 percent"). Home: nlu/data/tv-names-quirks.json.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TvNamedLightsTest {
    private val dataDir = File(checkNotNull(ModelUnderstanding.findModelDir()) { "nlu/assets/nlu/en not found" }, "../../../data")
    private val quirks: Pair<List<Device>, HomeConfig> by lazy { HomeFile.load(File(dataDir, "tv-names-quirks.json")) }

    private class Rig(scope: TestScope, devices: List<Device>, config: HomeConfig) {
        val lights = FakeDriver("casambi", devices.filter { it.id.startsWith("casambi:") })
        val tv = FakeDriver("androidtv", devices.filter { it.id.startsWith("androidtv:") })
        val home = Home(scope.backgroundScope).also { it.addDriver(lights); it.addDriver(tv); it.updateConfig { config } }
        val tools = ToolRegistry(listOf(LightsTool(home), SceneTool(home), TvTool(home), TvAppTool(home), StatusTool(home)))

        suspend fun say(text: String): Pair<AssistantReply, List<Pair<String, Command>>> {
            lights.log.clear()
            tv.log.clear()
            val reply = Assistant(home, tools, null, understanding = commandModel).handle(text)
            return reply to (lights.log + tv.log)
        }
    }

    @Test
    fun theTvLightsAreTheLightGroupNotTheTv() = runTest {
        val rig = Rig(this, quirks.first, quirks.second)
        runCurrent()
        for (text in listOf("turn off the TV lights", "turn the TV lights off", "TV lights off", "switch off the lights in the TV room", "turn off TV lights")) {
            val (reply, sent) = rig.say(text)
            assertEquals(AssistantReply.Route.FAST_PATH, reply.route, "$text: ${reply.text}")
            assertEquals(listOf("casambi:group:2" to Command.SetPower(false)), sent, text)
        }
        val (_, dimmed) = rig.say("dim the TV lights")
        assertEquals(listOf("casambi:group:2"), dimmed.map { it.first }, "dim the TV lights")
        assertIs<Command.AdjustLevel>(dimmed.single().second)
        val (_, set) = rig.say("set the TV lights to 30 percent")
        assertEquals(listOf("casambi:group:2" to Command.SetLevel(0.3f)), set)
    }

    @Test
    fun theTvIsTheTvAndTheSceneIsTheScene() = runTest {
        val rig = Rig(this, quirks.first, quirks.second)
        runCurrent()
        for (text in listOf("turn off the TV", "switch the TV off", "TV off")) {
            val (reply, sent) = rig.say(text)
            assertEquals(listOf("androidtv:main" to Command.SetPower(false)), sent, "$text: ${reply.text}")
        }
        for (text in listOf("TV scene", "put on the TV scene")) {
            val (reply, sent) = rig.say(text)
            assertEquals(listOf("casambi:scene:2" to Command.Activate), sent, "$text: ${reply.text}")
        }
    }

    /** nlu/data/tv-names-test.json on nlu/data/tv-names-quirks.json: every case right, none left to the language model. */
    @Test
    fun theTvNamesSetIsAllRight() = runBlocking {
        val (devices, config) = quirks
        val templates = EvalSuite.parseTemplates(File(dataDir, "tv-names-test.json").readText())
        val cases = EvalSuite.build(templates, devices)
        assertEquals(templates.size, cases.size)
        val report = EvalRunner(devices, config, understanding = commandModel).run(cases)
        assertEquals(emptyList(), report.outcomes.filter { !it.passed }.map { "${it.case.utterance} -> ${it.got} (wanted ${it.expected})" })
    }
}
