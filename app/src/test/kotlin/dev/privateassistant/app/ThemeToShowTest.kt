package dev.privateassistant.app

import dev.privateassistant.app.ui.Palettes
import dev.privateassistant.app.ui.themeToShow
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * When the window's palette follows the one wanted: a theme picked by hand and anything during setup at
 * once; a change from sunrise, sunset or 22:00 only once the dashboard is shown afresh.
 */
class ThemeToShowTest {
    private val auto = Palettes.AUTO to Palettes.Midnight.key

    @Test
    fun sunsetOrNightWaitsWhileTheDashboardStaysOpen() {
        assertEquals(Palettes.Paper, themeToShow(Palettes.Paper, Palettes.Midnight, auto, auto, resets = 3, appliedAt = 3, onboardingDone = true))
        assertEquals(Palettes.Midnight, themeToShow(Palettes.Midnight, Palettes.Night, auto, auto, resets = 0, appliedAt = 0, onboardingDone = true))
    }

    @Test
    fun theWaitingChangeAppliesWhenTheDashboardIsShownAfresh() {
        assertEquals(Palettes.Midnight, themeToShow(Palettes.Paper, Palettes.Midnight, auto, auto, resets = 4, appliedAt = 3, onboardingDone = true))
    }

    @Test
    fun aThemePickedByHandAppliesAtOnce() {
        val dusk = Palettes.Dusk.key to Palettes.Midnight.key
        assertEquals(Palettes.Dusk, themeToShow(Palettes.Paper, Palettes.Dusk, dusk, auto, resets = 3, appliedAt = 3, onboardingDone = true))
    }

    @Test
    fun aNewNightThemeAppliesAtOnce() {
        val autoDusk = Palettes.AUTO to Palettes.Dusk.key
        assertEquals(Palettes.Dusk, themeToShow(Palettes.Midnight, Palettes.Dusk, autoDusk, auto, resets = 0, appliedAt = 0, onboardingDone = true))
    }

    @Test
    fun duringSetupEveryChangeAppliesAtOnce() {
        assertEquals(Palettes.Midnight, themeToShow(Palettes.Paper, Palettes.Midnight, auto, auto, resets = 0, appliedAt = 0, onboardingDone = false))
    }

    @Test
    fun nothingWantedChangesNothing() {
        assertEquals(Palettes.Paper, themeToShow(Palettes.Paper, Palettes.Paper, auto, auto, resets = 0, appliedAt = 0, onboardingDone = true))
    }
}
