package dev.privateassistant.app

import dev.privateassistant.app.data.LocationDetector
import dev.privateassistant.app.data.SettingsStore
import dev.privateassistant.core.Place
import dev.privateassistant.core.i18n.Say
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** When the weather location is set by itself, and what may replace a saved one. No real location or network. */
class LocationPolicyTest {
    @get:Rule val tmp = TemporaryFolder()

    private val measured = LocationDetector.Result(Place(LocationDetector.HERE, 40.42, -3.70), approximate = false)
    private val guessed = LocationDetector.Result(Place("Madrid", 40.4168, -3.7038), approximate = true)

    private var permission = false
    private var found: LocationDetector.Result? = null
    private var asked = 0
    private val shown = mutableListOf<String>()

    private fun store() = SettingsStore(File(tmp.root, "settings.json"), warn = {})

    private fun SettingsStore.typed(name: String, lat: Double, lon: Double) = apply {
        update { it.copy(home = it.home.copy(locationName = name, latitude = lat, longitude = lon), locationApproximate = false) }
    }

    private fun SettingsStore.approximate() = apply {
        update { it.copy(home = it.home.copy(locationName = "Lisbon", latitude = 38.72, longitude = -9.14), locationApproximate = true) }
    }

    private fun TestScope.policy(settings: SettingsStore) =
        LocationPolicy(settings, hasPermission = { permission }, detect = { asked++; found }, scope = this, report = { shown += it })

    @Test
    fun aGuessNeverReplacesAMeasuredOrTypedPlace() {
        assertTrue("no place yet: anything found is used", LocationPolicy.shouldReplace(unset = true, currentApproximate = false, guessed))
        assertTrue("an approximate place gives way", LocationPolicy.shouldReplace(unset = false, currentApproximate = true, guessed))
        assertFalse("a typed or measured place stays", LocationPolicy.shouldReplace(unset = false, currentApproximate = false, guessed))
        assertTrue("a measured place replaces a typed one", LocationPolicy.shouldReplace(unset = false, currentApproximate = false, measured))
    }

    @Test
    fun itLooksOnlyWhenAskedWithNoPlaceOrToImproveAGuess() {
        assertTrue(LocationPolicy.shouldLook(force = true, unset = false, canImprove = false))
        assertTrue(LocationPolicy.shouldLook(force = false, unset = true, canImprove = false))
        assertTrue(LocationPolicy.shouldLook(force = false, unset = false, canImprove = true))
        assertFalse(LocationPolicy.shouldLook(force = false, unset = false, canImprove = false))
    }

    @Test
    fun theFirstPlaceFoundIsSavedWithHowItWasFound() = runTest {
        val settings = store()
        found = guessed
        policy(settings).detectLocation()
        runCurrent()
        assertEquals(1, asked)
        assertEquals("Madrid", settings.value.home.locationName)
        assertEquals(40.4168, settings.value.home.latitude!!, 0.0)
        assertTrue(settings.value.locationApproximate)
    }

    @Test
    fun aTypedPlaceIsNotLookedForAgainUnlessAsked() = runTest {
        val settings = store().typed("Seville", 37.39, -5.98)
        permission = true
        found = measured
        policy(settings).detectLocation()
        runCurrent()
        assertEquals("nothing is asked of Android or the weather service", 0, asked)

        // "Use this tablet's location": a measured place replaces the typed one.
        policy(settings).detectLocation(force = true)
        runCurrent()
        assertEquals(LocationDetector.HERE, settings.value.home.locationName)
        assertFalse(settings.value.locationApproximate)
    }

    @Test
    fun aForcedTimeZoneGuessKeepsTheTypedPlace() = runTest {
        val settings = store().typed("Seville", 37.39, -5.98)
        found = guessed
        policy(settings).detectLocation(force = true)
        runCurrent()
        assertEquals(1, asked)
        assertEquals("Seville", settings.value.home.locationName)
        assertTrue(shown.isEmpty())
    }

    @Test
    fun anApproximatePlaceIsImprovedOnceThereIsPermission() = runTest {
        val settings = store().approximate()
        found = measured
        policy(settings).detectLocation()
        runCurrent()
        assertEquals("without permission a guess is not looked for again", 0, asked)

        permission = true
        policy(settings).detectLocation()
        runCurrent()
        assertEquals(1, asked)
        assertEquals(40.42, settings.value.home.latitude!!, 0.0)
        assertFalse(settings.value.locationApproximate)
    }

    @Test
    fun nothingFoundIsSaidOnlyWhenTheUserAsked() = runTest {
        val settings = store()
        found = null
        policy(settings).detectLocation()
        runCurrent()
        assertTrue("the automatic search fails quietly", shown.isEmpty())
        assertNull(settings.value.home.latitude)

        policy(settings).detectLocation(force = true)
        runCurrent()
        assertEquals(listOf(Say.Shown.locationUnknown()), shown)
    }
}
