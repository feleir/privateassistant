package dev.privateassistant.app

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bathtub
import dev.privateassistant.app.drivers.TvRules
import dev.privateassistant.app.ui.RoomIcons
import dev.privateassistant.app.ui.doneIcon
import dev.privateassistant.app.voice.SpeechScore
import dev.privateassistant.app.voice.VoiceDone
import dev.privateassistant.app.voice.pipeline.WakeSeed
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The app's own comparisons fold accents the way the assistant does ([dev.privateassistant.core.Text.fold]). */
class AccentMatchingTest {
    @Test
    fun speechScoringDoesNotCountAMissingAccentOrSplitAnAccentedWord() {
        assertTrue(SpeechScore.exact("Turn off the salón.", "turn off the salon"))
        assertEquals(listOf("lampara", "del", "salon"), SpeechScore.words("Lámpara del Salón"))
        assertEquals(0.0, SpeechScore.wordErrorRate("Apaga el baño", "apaga el bano"), 1e-9)
    }

    /** The command model hands over "bano"; the done icon is still the Baño room's. */
    @Test
    fun theDoneIconFindsAnAccentedRoom() {
        val chosen = mapOf("Baño" to "bath")
        assertEquals(Icons.Default.Bathtub, RoomIcons.forRoom("Baño", chosen).image)
        assertEquals(Icons.Default.Bathtub, doneIcon(VoiceDone(VoiceDone.Kind.LIGHTS, "bano", on = false), listOf("Cocina", "Baño"), chosen))
        assertEquals(Icons.Default.Bathtub, doneIcon(VoiceDone(VoiceDone.Kind.LIGHTS, "BAÑO", on = true), listOf("Cocina", "Baño"), chosen))
    }

    @Test
    fun aTitleThatIsOnlyTheAppsNameIgnoresAccents() {
        assertTrue(TvRules.namesTheApp("Peliculas", "Películas"))
        assertTrue(TvRules.namesTheApp("FÚTBOL TOTAL", "Fútbol Total"))
    }

    @Test
    fun theWakePhraseIsStrippedBeforeAccentedWords() {
        assertEquals("Apaga el salón", WakeSeed.strip("Hey computer, apaga el salón", "hey computer"))
        assertEquals("Enciende la cocina", WakeSeed.strip("Óye casa, enciende la cocina", "oye casa"))
        assertEquals("Ñandú", WakeSeed.strip("hey computer Ñandú", "hey computer"))
    }
}
