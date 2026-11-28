package dev.privateassistant.app

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.core.app.ApplicationProvider
import dev.privateassistant.app.ui.AppRoot
import dev.privateassistant.core.MeasurementSystem
import dev.privateassistant.core.ToolCall
import dev.privateassistant.core.jsonArgs
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The owner's two choices for the household: "Look things up online", asked in the first-run wizard with On chosen,
 * and the Units (metric by default), offered next to the weather and used by the kitchen tools.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w1280dp-h800dp-land-hdpi")
class LookupsAndUnitsTest {
    @get:Rule
    val compose = createComposeRule()

    private val graph get() = ApplicationProvider.getApplicationContext<App>().graph

    private fun show() {
        compose.setContent { AppRoot(graph, onVoiceSettingChanged = {}, nightOverride = false) }
        compose.waitForIdle()
    }

    private fun count(text: String, substring: Boolean = false) = compose.onAllNodesWithText(text, substring = substring).fetchSemanticsNodes().size

    /** Moves past a setup step, whichever button it currently offers. */
    private fun advance() {
        compose.waitForIdle()
        val skip = compose.onAllNodesWithText("Skip for now")
        if (skip.fetchSemanticsNodes().isNotEmpty()) skip[0].performClick() else compose.onNodeWithText("Next").performClick()
        compose.waitForIdle()
    }

    /** From the welcome screen to the lookup step: Lights, TV and Voice skipped. */
    private fun toTheLookupStep() {
        show()
        compose.onNodeWithText("Start").performClick()
        repeat(3) { advance() }
    }

    /** Fails if [node]'s text is clipped or ends in "…". */
    private fun assertNotCut(node: SemanticsNodeInteraction, what: String) {
        val layouts = mutableListOf<TextLayoutResult>()
        node.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
        val text = layouts.first()
        val last = text.lineCount - 1
        val shown = text.getLineEnd(last, visibleEnd = true)
        assertFalse(
            "$what is cut short: shows ${text.layoutInput.text.take(shown)}",
            shown < text.layoutInput.text.length || text.isLineEllipsized(last) || text.getLineRight(last) > text.size.width + 1,
        )
    }

    // ---- Look things up online -------------------------------------------------------

    @Test
    fun theWizardAsksAfterVoiceWithOnChosen() {
        toTheLookupStep()
        assertEquals(1, count("Step 4 of 6 · Looking things up"))
        assertEquals(1, count("Look things up online"))
        assertEquals(1, count("how tall is Everest", substring = true))
        assertEquals("names where to change it", 1, count("Settings → Tablet & privacy → Privacy", substring = true))
        assertEquals("home commands never depend on it", 1, count("Lights, the TV, timers and lists", substring = true))
        compose.onNodeWithText("On").assertIsSelected()
        compose.onNodeWithText("Off").assertIsNotSelected()
        // Shown chosen, not yet written: until Next it is still "never chosen", which behaves as Off.
        assertTrue(graph.settings.value.lookupChoicePending)
        assertFalse(graph.settings.value.lookUpOnline)
        for (text in listOf("On", "Off")) assertNotCut(compose.onNodeWithText(text), text)
        advance()
        assertTrue(graph.settings.value.lookUpOnline)
        assertFalse(graph.settings.value.lookupChoicePending)
        assertEquals("Weather comes next", 1, count("Step 5 of 6 · Weather"))
    }

    @Test
    fun offIsWrittenAsAChoice() {
        toTheLookupStep()
        compose.onNodeWithText("Off").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Off").assertIsSelected()
        advance()
        assertFalse(graph.settings.value.lookUpOnline)
        assertTrue(graph.settings.value.lookupChoiceMade)
        // Back to the step: the choice made is what it shows.
        compose.onNodeWithText("Back").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Off").assertIsSelected()
    }

    /** Set up before the wizard asked: the choice once, on its own, never switched on behind the household's back. */
    @Test
    fun aTabletSetUpBeforeTheStepIsAskedOnce() {
        graph.settings.update { it.copy(onboardingDone = true, firstUseAtMillis = 1L) }
        assertTrue(graph.settings.value.lookupChoicePending)
        show()
        assertEquals(1, count("Look things up online"))
        assertEquals("not the whole wizard again", 0, count("Step", substring = true))
        assertEquals(0, count("Back"))
        assertFalse("until chosen it behaves as Off", graph.settings.value.lookUpOnline)
        compose.onNodeWithText("On").assertIsSelected()
        compose.onNodeWithText("Done").performClick()
        compose.waitForIdle()
        assertTrue(graph.settings.value.lookUpOnline)
        assertFalse(graph.settings.value.lookupChoicePending)
        assertEquals("the dashboard", 0, count("Look things up online"))
        assertTrue("the dashboard's rail", count("Settings") >= 1)
        // Saved as a choice, so the next start does not ask again.
        assertFalse("never again", dev.privateassistant.app.data.SettingsStore(java.io.File(ApplicationProvider.getApplicationContext<App>().filesDir, "settings.json")).value.lookupChoicePending)
    }

    @Test
    fun offOnTheOneOffStepStaysUntilDone() {
        graph.settings.update { it.copy(onboardingDone = true, firstUseAtMillis = 1L) }
        show()
        compose.onNodeWithText("Off").performClick()
        compose.waitForIdle()
        assertEquals("still asking", 1, count("Look things up online"))
        compose.onNodeWithText("Off").assertIsSelected()
        compose.onNodeWithText("Done").performClick()
        compose.waitForIdle()
        assertFalse(graph.settings.value.lookUpOnline)
        assertTrue(graph.settings.value.lookupChoiceMade)
        assertEquals(0, count("Look things up online"))
    }

    @Test
    fun aTabletThatHadSwitchedLookupsOnIsNotAsked() {
        graph.settings.update { it.copy(onboardingDone = true, firstUseAtMillis = 1L, lookUpOnline = true) }
        show()
        assertEquals(0, count("Look things up online"))
        assertTrue(graph.settings.value.lookUpOnline)
    }

    // ---- Units --------------------------------------------------------------------------

    private fun said(tool: String, vararg args: Pair<String, Any?>) = runBlocking { graph.tools.invoke(ToolCall(tool, jsonArgs(*args))).message }

    @Test
    fun unitsAreMetricUntilChangedInSettingsAndTheKitchenToolsFollow() {
        graph.settings.update { it.copy(onboardingDone = true, lookupChoiceMade = true, firstUseAtMillis = 1L, roomTaps = 1) }
        assertEquals(MeasurementSystem.METRIC, graph.settings.value.home.measurement)
        assertEquals("1 cup is 250 millilitres.", said("convert_units", "amount" to "1", "from" to "cup", "to" to "millilitre"))
        assertEquals("Cook chicken to 74 degrees Celsius in the thickest part.", said("food_safety", "food" to "chicken", "about" to "temperature"))
        show()
        compose.onNodeWithText("Settings").performClick()
        compose.onAllNodesWithText("Your home")[0].performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Units and clock").performClick()
        compose.waitForIdle()
        val metric = "Metric (250 ml cup, grams, °C)"
        val us = "US (240 ml cup, ounces, °F)"
        compose.onNodeWithText(metric).assertIsSelected()
        for (label in listOf(metric, us)) assertNotCut(compose.onNodeWithText(label), label)
        compose.onNodeWithText(us).performClick()
        compose.waitForIdle()
        assertEquals(MeasurementSystem.US, graph.settings.value.home.measurement)
        assertEquals("1 cup is 240 millilitres.", said("convert_units", "amount" to "1", "from" to "cup", "to" to "millilitre"))
        assertEquals("A salmon fillet takes 12 to 15 minutes in the oven at 400 degrees Fahrenheit.", said("cooking_time", "food" to "salmon"))
        assertEquals("Cook chicken to 165 degrees Fahrenheit in the thickest part.", said("food_safety", "food" to "chicken", "about" to "temperature"))
        // A unit the user names wins whatever the setting.
        assertEquals("350 degrees Fahrenheit is about 177 degrees Celsius.", said("convert_units", "amount" to "350", "from" to "fahrenheit", "to" to "celsius"))
    }

    @Test
    fun theWizardOffersUnitsWithTheWeather() {
        toTheLookupStep()
        advance()
        assertEquals(1, count("Step 5 of 6 · Weather"))
        compose.onNodeWithText("Metric (250 ml cup, grams, °C)").performScrollTo().assertIsSelected()
        compose.onNodeWithText("US (240 ml cup, ounces, °F)").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(MeasurementSystem.US, graph.settings.value.home.measurement)
    }
}
