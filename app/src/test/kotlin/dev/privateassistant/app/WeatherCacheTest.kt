package dev.privateassistant.app

import dev.privateassistant.app.data.Forecast
import dev.privateassistant.app.data.WeatherCache
import dev.privateassistant.app.data.WeatherSchedule
import dev.privateassistant.core.WeatherDay
import dev.privateassistant.core.WeatherNow
import dev.privateassistant.core.WeatherReport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.net.UnknownHostException
import java.time.LocalDate
import java.time.LocalDateTime

/** The last good forecast kept on disk, and when the next request is made after a failure. */
class WeatherCacheTest {
    @get:Rule val tmp = TemporaryFolder()

    private val hour = 3_600_000L
    private val fetchedAt = 1_764_000_000_000L
    private val today = LocalDate.of(2026, 11, 23)
    private val report = WeatherReport(
        "Madrid", "°C", WeatherNow(12.5, 10.0, 2, 9.0),
        listOf(
            WeatherDay(today, 7.0, 14.0, 2, 30, sunrise = LocalDateTime.of(2026, 11, 23, 8, 5), sunset = LocalDateTime.of(2026, 11, 23, 17, 52)),
            WeatherDay(today.plusDays(1), 5.0, 11.0, 61, null),
        ),
    )

    private fun cache() = WeatherCache(File(tmp.root, "weather.json"))

    @Test
    fun theLastForecastSurvivesARestart() {
        cache().save(Forecast(report, fetchedAt), 40.4168, -3.7038, fahrenheit = false)
        val loaded = cache().load(40.4168, -3.7038, fahrenheit = false, nowMillis = fetchedAt + hour)
        assertEquals(Forecast(report, fetchedAt), loaded)
    }

    @Test
    fun aForecastForAnotherPlaceOrUnitIsNotShown() {
        cache().save(Forecast(report, fetchedAt), 40.4168, -3.7038, fahrenheit = false)
        assertNull(cache().load(41.3874, 2.1686, fahrenheit = false, nowMillis = fetchedAt + hour))
        assertNull(cache().load(40.4168, -3.7038, fahrenheit = true, nowMillis = fetchedAt + hour))
    }

    @Test
    fun aForecastOlderThanADayIsDropped() {
        cache().save(Forecast(report, fetchedAt), 40.4168, -3.7038, fahrenheit = false)
        assertEquals(report, cache().load(40.4168, -3.7038, false, nowMillis = fetchedAt + 23 * hour)?.report)
        assertNull(cache().load(40.4168, -3.7038, false, nowMillis = fetchedAt + 25 * hour))
    }

    @Test
    fun aDamagedOrMissingFileMeansNoForecastNotACrash() {
        assertNull(cache().load(40.4168, -3.7038, false, fetchedAt))
        File(tmp.root, "weather.json").writeText("{\"fetchedAtMillis\": 17640") // torn write
        assertNull(cache().load(40.4168, -3.7038, false, fetchedAt))
        File(tmp.root, "weather.json").writeText("{\"fetchedAtMillis\": 1, \"days\": [{\"date\": \"not a date\"}]}")
        assertNull(cache().load(40.4168, -3.7038, false, fetchedAt))
    }

    @Test
    fun afterAFailureTheForecastIsRetriedSoonThenEveryMinute() {
        assertEquals(30 * 60_000L, WeatherSchedule.delayAfter(failuresInRow = 0))
        assertEquals(10_000L, WeatherSchedule.delayAfter(1))
        assertEquals(30_000L, WeatherSchedule.delayAfter(2))
        assertEquals(60_000L, WeatherSchedule.delayAfter(3))
        assertEquals(60_000L, WeatherSchedule.delayAfter(50))
    }

    @Test
    fun theNetworkComingBackTriggersARetryOnlyWhenOneIsNeeded() {
        val now = fetchedAt + 10 * 60_000L
        // Failing: retry at once, unless an attempt was made only moments ago.
        assertTrue(WeatherSchedule.refreshOnNetwork(failuresInRow = 1, fetchedAtMillis = fetchedAt, lastAttemptMillis = now - 20_000, nowMillis = now))
        assertFalse(WeatherSchedule.refreshOnNetwork(failuresInRow = 1, fetchedAtMillis = fetchedAt, lastAttemptMillis = now - 2_000, nowMillis = now))
        // Nothing shown yet: retry.
        assertTrue(WeatherSchedule.refreshOnNetwork(0, fetchedAtMillis = null, lastAttemptMillis = now - 20_000, nowMillis = now))
        // A fresh forecast: nothing to do.
        assertFalse(WeatherSchedule.refreshOnNetwork(0, fetchedAtMillis = fetchedAt, lastAttemptMillis = now - 20_000, nowMillis = now))
        // A forecast gone stale while the tablet slept (timers stop in deep sleep): refresh it.
        assertTrue(WeatherSchedule.refreshOnNetwork(0, fetchedAtMillis = fetchedAt, lastAttemptMillis = fetchedAt, nowMillis = fetchedAt + 2 * hour))
    }

    @Test
    fun aFailureIsLoggedWithoutTheAddressOrThePosition() {
        val line = WeatherSchedule.failureLog(IOException("Failed to open https://api.open-meteo.com/v1/forecast?latitude=40.4168&longitude=-3.7038 near 40.4168,-3.7038"))
        assertTrue(line, line.startsWith("Forecast failed: IOException"))
        assertFalse(line, line.contains("http"))
        assertFalse(line, line.contains("40.41"))
        assertFalse(line, line.contains("3.70"))
        assertEquals("Forecast failed: UnknownHostException", WeatherSchedule.failureLog(UnknownHostException(null)))
        assertTrue(WeatherSchedule.failureLog(IOException("x".repeat(500))).length < 140)
    }
}
