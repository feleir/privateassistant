package dev.privateassistant.app

import androidx.compose.ui.unit.sp
import dev.privateassistant.app.ui.AppTypography
import dev.privateassistant.app.ui.IdleClockStyle
import dev.privateassistant.app.ui.TypeScale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The type scale stays small and every M3 role uses a step of it (UX-SKILL-REVIEW S-04). */
class TypeScaleTest {
    private val roles = with(AppTypography) {
        listOf(
            displayLarge, displayMedium, displaySmall, headlineLarge, headlineMedium, headlineSmall,
            titleLarge, titleMedium, titleSmall, bodyLarge, bodyMedium, bodySmall, labelLarge, labelMedium, labelSmall,
        )
    }
    private val scale = with(TypeScale) { listOf(Clock, BigNumber, Heading, Name, State, Body, Hint) }

    @Test
    fun everyRoleIsAStepOfTheScale() {
        for (role in roles) assertTrue("${role.fontSize} is not on the scale", role.fontSize in scale)
        // Seven steps for the M3 roles, plus the idle clock: no two closer than 4 sp.
        assertEquals(7, roles.map { it.fontSize }.toSet().size)
        val sorted = scale.map { it.value }.sorted()
        for ((a, b) in sorted.zipWithNext()) assertTrue("$a and $b are too close to tell apart", b - a >= 4f)
        assertEquals(TypeScale.IdleClock, IdleClockStyle.fontSize)
    }

    @Test
    fun nothingIsSmallerThanAHint() {
        for (role in roles) assertTrue(role.fontSize.value >= 16f)
        assertEquals(16.sp, TypeScale.Hint)
    }

    @Test
    fun clocksAndCountdownsUseFiguresOfEqualWidth() {
        assertEquals("tnum", AppTypography.displayLarge.fontFeatureSettings)
        assertEquals("tnum", AppTypography.displayMedium.fontFeatureSettings)
        assertEquals("tnum", IdleClockStyle.fontFeatureSettings)
    }
}
