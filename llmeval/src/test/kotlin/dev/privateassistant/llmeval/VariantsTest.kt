package dev.privateassistant.llmeval

import dev.privateassistant.assistant.Assistant
import dev.privateassistant.assistant.eval.SampleHome
import dev.privateassistant.core.LightsTool
import dev.privateassistant.core.ToolCall
import dev.privateassistant.core.jsonArgs
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class VariantsTest {
    private fun lights(vararg args: Pair<String, Any?>) = ToolCall("control_lights", jsonArgs(*args))

    @Test
    fun variantsKeepTheDeviceListsAndOnlyChangeDescriptions() {
        val prompt = Assistant.systemPrompt(SampleHome.devices)
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default)
        val home = dev.privateassistant.core.Home(scope)
        val none = dev.privateassistant.core.HttpFetcher { "" }
        val specs = listOf(
            LightsTool(home), dev.privateassistant.core.SceneTool(home), dev.privateassistant.core.TvTool(home), dev.privateassistant.core.TvAppTool(home),
            dev.privateassistant.core.StatusTool(home), dev.privateassistant.core.TimerTool(dev.privateassistant.core.TimerManager(scope)), dev.privateassistant.core.TimeTool(),
            dev.privateassistant.core.WeatherTool(home, dev.privateassistant.core.WeatherProvider(none)), dev.privateassistant.core.NewsTool(home, dev.privateassistant.core.NewsProvider(none)),
        ).map { it.spec }
        val spec = specs.first()
        for (v in Variants.all) {
            val changed = v.systemPrompt(prompt)
            assertTrue(changed.contains("Lights: Kitchen Island") && changed.contains("Scenes: Movie Night"), v.name)
            val tool = v.tools(specs).first()
            assertEquals(spec.name, tool.name)
            assertEquals(spec.parameters["properties"]!!.jsonObject.keys, tool.parameters["properties"]!!.jsonObject.keys, v.name)
            assertEquals(spec.parameters["required"], tool.parameters["required"])
        }
        // The app now ships variant v4; "original" reproduces the text before the evaluation.
        assertEquals(Variants.byName("v4").systemPrompt(prompt), prompt)
        assertEquals(Variants.byName("v4").tools(specs), specs)
        assertTrue(Variants.byName("original").systemPrompt(prompt).startsWith(Variants.ORIGINAL_PROMPT + "\n"))
        assertTrue(Variants.byName("v2").tools(specs).first().parameters["properties"]!!.jsonObject["action"]!!.jsonObject["description"]!!.jsonPrimitive.content.contains("no \"dim\""))
    }

    @Test
    fun lenientReadsInventedActions() {
        assertEquals(jsonArgs("target" to "Hall", "brightness_change" to -25), Variants.lenient(lights("target" to "Hall", "action" to "dim")).args)
        assertEquals(jsonArgs("target" to "Hall", "brightness" to 20), Variants.lenient(lights("target" to "Hall", "action" to "set_brightness", "brightness" to 20)).args)
        assertEquals(jsonArgs("target" to "Hall", "action" to "off"), Variants.lenient(lights("target" to "Hall", "action" to "off")).args)
    }

    @Test
    fun groundedOnlyActsOnWhatWasSaid() {
        assertNotNull(Variants.grounded(lights("target" to "Hallway", "action" to "on"), "turn on the hall"))
        assertNotNull(Variants.grounded(lights("target" to "Dining Room", "action" to "off"), "turn on the dining room and the garage?"))
        assertNotNull(Variants.grounded(lights("target" to "all", "action" to "off"), "switch everything off"))
        assertNull(Variants.grounded(lights("target" to "all", "brightness" to 20), "set it to 20 percent"))
        assertNull(Variants.grounded(lights("target" to "Emma's Room", "action" to "off"), "kill the lights in mia's bedroom"))
        assertNull(Variants.grounded(ToolCall("activate_scene", jsonArgs("scene" to "Relax")), "make the bedroom cosy"))
        assertNotNull(Variants.grounded(ToolCall("control_tv", jsonArgs("action" to "pause")), "pause"))
    }
}
