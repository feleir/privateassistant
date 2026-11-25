package dev.privateassistant.assistant

import dev.privateassistant.assistant.eval.EvalSuite
import dev.privateassistant.assistant.eval.SampleHome
import dev.privateassistant.core.Home
import dev.privateassistant.core.HomeConfig
import dev.privateassistant.core.LightsTool
import dev.privateassistant.core.SceneTool
import dev.privateassistant.core.TimerManager
import dev.privateassistant.core.TimerTool
import dev.privateassistant.core.ToolCall
import dev.privateassistant.core.ToolSpec
import dev.privateassistant.core.TvTool
import dev.privateassistant.core.jsonArgs
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CompactCallsTest {
    private fun specs(scope: kotlinx.coroutines.CoroutineScope): List<ToolSpec> {
        val home = Home(scope, HomeConfig())
        return listOf(LightsTool(home).spec, SceneTool(home).spec, TvTool(home).spec, TimerTool(TimerManager(scope)).spec)
    }

    @Test
    fun keyValueArgumentsBecomeTheToolCall() = runTest {
        val parsed = CompactCalls.parse("control_lights target=\"Living Room\" action=off", specs(backgroundScope))
        assertEquals(CompactCalls.Parsed.Calls(listOf(ToolCall("control_lights", jsonArgs("target" to "Living Room", "action" to "off")))), parsed)
    }

    @Test
    fun wordsBeforeTheFirstKeyFillTheFirstRequiredArgument() = runTest {
        val s = specs(backgroundScope)
        assertEquals(
            CompactCalls.Parsed.Calls(listOf(ToolCall("activate_scene", jsonArgs("scene" to "Movie Time")))),
            CompactCalls.parse("activate_scene Movie Time", s),
        )
        val dim = CompactCalls.parse("control_lights Living Room brightness=30", s) as CompactCalls.Parsed.Calls
        assertEquals("Living Room", (dim.calls.single().args["target"] as JsonPrimitive).content)
        // Integers are sent as numbers, as the tool's schema says.
        assertEquals(JsonPrimitive(30), dim.calls.single().args["brightness"])
    }

    @Test
    fun spokenPercentagesAreNormalisedLikeTheCommandModelsValues() = runTest {
        val parsed = CompactCalls.parse("control_lights target=Hall brightness=40 percent", specs(backgroundScope)) as CompactCalls.Parsed.Calls
        assertEquals(JsonPrimitive(40), parsed.calls.single().args["brightness"])
    }

    @Test
    fun instructionsShowExamplesWithNamesThatAreNotTheHomes() = runTest {
        val text = CompactCalls.instructions(specs(backgroundScope), "Lights: Floor Lamp\n")
        assertTrue("Examples" in text)
        // Examples show the format only; they must not teach this home's names or the test phrasings.
        assertTrue("Floor Lamp" !in text.substringAfter("Examples").substringBefore("Lights:"))
    }

    @Test
    fun examplesUseNeitherTheSampleHomesNamesNorTheBuiltInPhrasings() = runTest {
        val examples = CompactCalls.instructions(specs(backgroundScope), "")
            .substringAfter("Examples").lines().drop(1).filter { "->" in it }
        assertTrue(examples.isNotEmpty())
        val names = SampleHome.devices.map { it.name.lowercase() } + SampleHome.devices.mapNotNull { it.room?.lowercase() }
        // Built-in requests as they are said: with no sample name in an example, a templated phrasing
        // filled with the home's names cannot equal one, so the literal ones ("turn it off") are what is left.
        val literal = EvalSuite.loadTemplates().flatMap { listOf(it.say) + it.before }.filter { '{' !in it }.map { it.lowercase().trim() }.toSet()
        for (line in examples) {
            val said = line.substringBefore("->").trim().lowercase()
            for (name in names) assertTrue(!Regex("\\b${Regex.escape(name)}\\b").containsMatchIn(line.lowercase()), "$name in: $line")
            assertTrue(said !in literal, "built-in request in: $line")
        }
    }

    @Test
    fun instructionsCarryTheNativeRuleForNamesThatDoNotExist() = runTest {
        // The native prompt's measured sentence (Assistant.systemPrompt): only listed names exist, and
        // "it" with nothing controlled before is not a command; the model says so or asks which one.
        val native = Assistant.systemPrompt(SampleHome.devices)
        assertTrue("Only lights, rooms, groups and scenes listed below exist" in native)
        val text = CompactCalls.instructions(specs(backgroundScope), "Lights: Floor Lamp\n")
        assertTrue(CompactCalls.EXIST_RULE in text)
        assertTrue("Only the lights, rooms, groups and scenes listed below exist" in text)
        assertTrue("says \"it\" or \"them\" when nothing was controlled before" in text)
        assertTrue("give no command" in text && "ask(say so or ask which one)" in text)
        assertTrue("\"it\" or \"them\" means what was controlled last" in text)
        // The rule comes before the home's names it refers to ("listed below").
        assertTrue(text.indexOf(CompactCalls.EXIST_RULE) < text.indexOf("Lights: Floor Lamp"))
    }

    @Test
    fun severalCommandsOnSeparateLinesOrAfterSemicolons() = runTest {
        val parsed = CompactCalls.parse("control_lights target=Kitchen action=off; timer action=start seconds=600", specs(backgroundScope)) as CompactCalls.Parsed.Calls
        assertEquals(listOf("control_lights", "timer"), parsed.calls.map { it.name })
    }

    @Test
    fun noneAskAndChatAreTheirOwnOutcomes() = runTest {
        val s = specs(backgroundScope)
        assertEquals(CompactCalls.Parsed.Nothing, CompactCalls.parse("none", s))
        assertEquals(CompactCalls.Parsed.Ask("which lamp?"), CompactCalls.parse("ask(which lamp?)", s))
        assertEquals(CompactCalls.Parsed.Chat, CompactCalls.parse("chat", s))
    }

    @Test
    fun anythingOutsideTheSchemaIsInvalidNeverRewritten() = runTest {
        val s = specs(backgroundScope)
        // An invented tool, an invented enum value and an unknown argument are refused, not mapped
        // to something close: code may validate the model's choice but never make one for it.
        assertTrue(CompactCalls.parse("dim_lights target=Hall", s) is CompactCalls.Parsed.Invalid)
        assertTrue(CompactCalls.parse("control_lights target=Hall action=dim", s) is CompactCalls.Parsed.Invalid)
        assertTrue(CompactCalls.parse("control_lights target=Hall glow=yes", s) is CompactCalls.Parsed.Invalid)
        assertTrue(CompactCalls.parse("control_lights brightness=lots", s) is CompactCalls.Parsed.Invalid)
    }

    @Test
    fun instructionsListEveryToolArgumentAndEnumFromTheSchemas() = runTest {
        val s = specs(backgroundScope)
        val text = CompactCalls.instructions(s, "Lights: Floor Lamp, Bedroom\nRooms: Kitchen\n")
        for (spec in s) assertTrue(spec.name in text, spec.name)
        assertTrue("action=on|off|toggle" in text)
        assertTrue("Floor Lamp" in text && "none" in text && "ask(" in text && "chat" in text)
    }
}
