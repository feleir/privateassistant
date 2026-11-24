package dev.privateassistant.app

import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import dev.privateassistant.app.ui.HomeTheme
import dev.privateassistant.app.ui.LevelBar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.roundToInt

/** The brightness bar moves by the finger's travel from the current level; a tap steps 10% towards it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LevelBarTest {
    @get:Rule
    val compose = createComposeRule()

    private var committed: Float? = null

    private fun bar(value: Float) {
        compose.setContent { HomeTheme { LevelBar(value, { committed = it }, "Kitchen brightness", Modifier.width(400.dp)) } }
    }

    @Test
    fun dragIsRelativeToTheCurrentLevel() {
        bar(0.5f)
        // Touch down near the left end (10%) and move right by a fifth of the bar.
        compose.onNodeWithContentDescription("Kitchen brightness").performTouchInput {
            swipe(Offset(width * 0.1f, centerY), Offset(width * 0.3f, centerY), durationMillis = 300)
        }
        compose.waitForIdle()
        val v = committed!!
        // From 50% up by about 20% (less the few pixels of touch slop); the old bar would have jumped to 30%.
        assertTrue("committed $v", v in 0.6f..0.71f)
    }

    @Test
    fun dragLeftLowersFromTheCurrentLevel() {
        bar(0.8f)
        compose.onNodeWithContentDescription("Kitchen brightness").performTouchInput {
            swipe(Offset(width * 0.9f, centerY), Offset(width * 0.6f, centerY), durationMillis = 300)
        }
        compose.waitForIdle()
        val v = committed!!
        assertTrue("committed $v", v in 0.5f..0.6f)
    }

    @Test
    fun aTapStepsTenPercentTowardsWhereItLands() {
        bar(0.5f)
        compose.onNodeWithContentDescription("Kitchen brightness").performTouchInput { click(Offset(width * 0.95f, centerY)) }
        compose.waitForIdle()
        assertEquals(0.6f, committed!!, 0.001f)
        committed = null
        compose.onNodeWithContentDescription("Kitchen brightness").performTouchInput { click(Offset(width * 0.05f, centerY)) }
        compose.waitForIdle()
        // The bar still says 60% (the device has not reported yet), so a tap below it steps from there.
        assertEquals(0.5f, committed!!, 0.001f)
    }

    @Test
    fun aTapOnTheHandleChangesNothing() {
        bar(0.5f)
        compose.onNodeWithContentDescription("Kitchen brightness").performClick()
        compose.waitForIdle()
        assertNull(committed)
    }

    @Test
    fun afterADragTheBarHoldsTheNewLevelUntilTheLightsReport() {
        // The lights never report here, as while the Bluetooth round trip is still pending.
        bar(0.5f)
        compose.onNodeWithContentDescription("Kitchen brightness").performTouchInput {
            swipe(Offset(width * 0.1f, centerY), Offset(width * 0.3f, centerY), durationMillis = 300)
        }
        compose.waitForIdle()
        val shown = "${(committed!! * 100).roundToInt()}%"
        compose.onNodeWithContentDescription("Kitchen brightness").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, shown))
        // With no report at all it goes back to what the lights last said, rather than claim a level forever.
        compose.mainClock.advanceTimeBy(3_000)
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Kitchen brightness").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "50%"))
    }

    @Test
    fun talkBackReadsTheRoomAndItsLevel() {
        bar(0.4f)
        compose.onNodeWithContentDescription("Kitchen brightness")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "40%"))
    }
}
