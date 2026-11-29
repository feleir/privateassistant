package dev.privateassistant.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import dev.privateassistant.app.data.Forecast
import dev.privateassistant.app.data.LocationDetector
import dev.privateassistant.app.data.SettingsStore
import dev.privateassistant.app.data.WeatherCache
import dev.privateassistant.app.data.WeatherSchedule
import dev.privateassistant.app.weather.WeatherFeature
import dev.privateassistant.core.HttpFetcher
import dev.privateassistant.core.WeatherNow
import dev.privateassistant.core.WeatherProvider
import dev.privateassistant.core.WeatherReport
import dev.privateassistant.core.WeatherTool
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import java.io.File
import java.io.IOException

/**
 * The forecast loop (weather/WeatherFeature.kt) on a test clock: what shows at start, when it asks again after a
 * failure or when the network comes back, and what it logs. The weather service is a fake: nothing leaves the computer.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WeatherFeatureTest {
    @get:Rule val tmp = TemporaryFolder()

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private val urls = mutableListOf<String>()
    private var answer: suspend () -> String = { BODY }

    /** Time the tablet slept through: its clock moves on while its timers stand still. */
    private var slept = 0L

    @Before
    fun clearLog() = ShadowLog.clear()

    private fun cacheFile() = File(tmp.root, "weather.json")

    private fun store(name: String? = "Madrid", lat: Double? = LAT) = SettingsStore(File(tmp.root, "settings.json"), warn = {}).apply {
        update { it.copy(home = it.home.copy(locationName = name, latitude = lat, longitude = lat?.let { LON })) }
    }

    private fun TestScope.feature(settings: SettingsStore, network: NetworkWatch = NetworkWatch(context)) = WeatherFeature(
        settings,
        WeatherProvider(HttpFetcher { url -> urls += url; answer() }),
        WeatherCache(cacheFile()),
        network,
        backgroundScope,
        clock = { START + testScheduler.currentTime + slept },
        io = StandardTestDispatcher(testScheduler),
    )

    private fun weatherLines(start: String) = ShadowLog.getLogsForTag("Weather").filter { it.msg.startsWith(start) }

    @Test
    fun noPlaceMeansNoForecastAndNoRequest() = runTest {
        val weather = feature(store(name = null, lat = null))
        weather.start()
        runCurrent()
        assertNull(weather.weather.value)
        assertNull(weather.fetchedAt.value)
        assertTrue(urls.isEmpty())
    }

    @Test
    fun theKeptForecastShowsAtOnceThenTheFreshOneReplacesItAndIsKept() = runTest {
        val kept = WeatherReport("Madrid", "°C", WeatherNow(3.0, 1.0, 0, 4.0), emptyList())
        WeatherCache(cacheFile()).save(Forecast(kept, START - HOUR), LAT, LON, fahrenheit = false)
        answer = { delay(1_000); BODY }

        val weather = feature(store())
        weather.start()
        runCurrent()
        assertEquals("shown before the service answers", kept, weather.weather.value)
        assertEquals(START - HOUR, weather.fetchedAt.value)

        advanceTimeBy(1_001)
        assertEquals(12.5, weather.weather.value!!.now.temperature, 0.0)
        assertEquals("Madrid", weather.weather.value!!.place)
        assertEquals(START + 1_000, weather.fetchedAt.value)
        assertFalse(weather.failed.value)
        assertEquals(Forecast(weather.weather.value!!, START + 1_000), WeatherCache(cacheFile()).load(LAT, LON, false, START + 2_000))
        assertTrue("the weather service only", urls.all { it.startsWith("https://api.open-meteo.com/v1/forecast?") })
    }

    @Test
    fun aMeasuredPlaceIsAskedForWithoutItsPlaceholderName() = runTest {
        val weather = feature(store(name = LocationDetector.HERE))
        weather.start()
        runCurrent()
        assertEquals(WeatherTool.UNNAMED_PLACE, weather.weather.value!!.place)
    }

    @Test
    fun aFailureIsRetriedAfter10sThen30sThenEveryMinuteAndLoggedOnce() = runTest {
        answer = { throw IOException("Failed to open https://api.open-meteo.com/v1/forecast?latitude=40.4168") }
        val weather = feature(store())
        weather.start()
        runCurrent()
        assertEquals(1, urls.size)
        assertTrue(weather.failed.value)

        advanceTimeBy(9_999)
        assertEquals("not before 10 s", 1, urls.size)
        advanceTimeBy(2)
        assertEquals(2, urls.size)
        advanceTimeBy(30_000)
        assertEquals(3, urls.size)
        advanceTimeBy(60_000)
        assertEquals(4, urls.size)

        answer = { BODY }
        advanceTimeBy(60_000)
        assertEquals(5, urls.size)
        assertFalse(weather.failed.value)
        assertEquals(12.5, weather.weather.value!!.now.temperature, 0.0)

        assertEquals("one line per run of failures, without the address or the place", 1, weatherLines("Forecast failed").size)
        assertFalse(weatherLines("Forecast failed").single().msg.contains("40.4168"))
        assertEquals(1, weatherLines("Forecast received after 4 failed attempts").size)
    }

    @Test
    fun aNetworkBackAfterAFailureBringsTheRetryForwardOnceItSettles() = runTest {
        var calls = 0
        answer = { if (calls++ == 0) throw IOException("offline") else BODY }
        val network = NetworkWatch(context)
        val weather = feature(store(), network)
        weather.start()
        runCurrent()
        assertTrue(weather.failed.value)

        advanceTimeBy(WeatherSchedule.MIN_GAP_MILLIS + 1_000)
        network.cameBack()
        runCurrent()
        assertEquals("the network is left to settle first", 1, urls.size)
        advanceTimeBy(WeatherSchedule.NETWORK_SETTLE_MILLIS + 1)
        assertEquals("well before the 10 s retry", 2, urls.size)
        assertFalse(weather.failed.value)
    }

    @Test
    fun aNetworkBackRightAfterAnAttemptWaitsForTheRetry() = runTest {
        answer = { throw IOException("offline") }
        val network = NetworkWatch(context)
        val weather = feature(store(), network)
        weather.start()
        runCurrent()

        advanceTimeBy(1_000)
        network.cameBack()
        advanceTimeBy(8_000)
        assertEquals("within the minimum gap: ignored", 1, urls.size)
        advanceTimeBy(1_001)
        assertEquals(2, urls.size)
    }

    @Test
    fun aNetworkBackRefreshesOnlyAForecastThatWentStaleInSleep() = runTest {
        val network = NetworkWatch(context)
        val weather = feature(store(), network)
        weather.start()
        runCurrent()
        assertEquals(1, urls.size)

        advanceTimeBy(10 * 60_000L)
        network.cameBack()
        advanceTimeBy(WeatherSchedule.NETWORK_SETTLE_MILLIS + 1)
        assertEquals("a fresh forecast is kept", 1, urls.size)

        slept = 2 * HOUR
        network.cameBack()
        advanceTimeBy(WeatherSchedule.NETWORK_SETTLE_MILLIS + 1)
        assertEquals("hours late after deep sleep: asked again", 2, urls.size)
    }

    @Test
    fun aPreviewIsNotReplacedByAChangeOfPlace() = runTest {
        val settings = store(name = null, lat = null)
        val weather = feature(settings)
        val preview = WeatherReport("Madrid", "°C", WeatherNow(20.0, 19.0, 0, 5.0), emptyList())
        weather.showForPreview(preview, fetchedAtMillis = START, failed = true)
        weather.start()
        settings.update { it.copy(home = it.home.copy(latitude = LAT, longitude = LON)) }
        runCurrent()
        assertEquals(preview, weather.weather.value)
        assertTrue(weather.failed.value)
        assertTrue("screenshots never ask the weather service", urls.isEmpty())
    }

    private companion object {
        const val HOUR = 3_600_000L
        const val START = 1_764_000_000_000L
        const val LAT = 40.4168
        const val LON = -3.7038

        /** Open-Meteo's answer, cut to what the parser reads. */
        val BODY = """
            {"current": {"temperature_2m": 12.5, "apparent_temperature": 10.0, "weather_code": 2, "wind_speed_10m": 9.0},
             "daily": {"time": ["2026-11-26"], "temperature_2m_min": [7.0], "temperature_2m_max": [14.0], "weather_code": [2],
                       "precipitation_probability_max": [30], "sunrise": ["2026-11-26T08:05"], "sunset": ["2026-11-26T17:52"]}}
        """.trimIndent()
    }
}
