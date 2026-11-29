package dev.privateassistant.app.weather

import android.util.Log
import dev.privateassistant.app.AppClock
import dev.privateassistant.app.NetworkWatch
import dev.privateassistant.app.data.Forecast
import dev.privateassistant.app.data.LocationDetector
import dev.privateassistant.app.data.SettingsStore
import dev.privateassistant.app.data.WeatherCache
import dev.privateassistant.app.data.WeatherSchedule
import dev.privateassistant.core.Place
import dev.privateassistant.core.WeatherProvider
import dev.privateassistant.core.WeatherReport
import dev.privateassistant.core.WeatherTool
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The forecast on show: fetched for the weather location in [settings] from [provider], kept in [cache] for the next
 * start, and asked for again when [network] comes back. Builds nothing and launches nothing until [start], so the
 * graph can hand [weather] to what is built after it (the routines' sun times).
 *
 * @param clock the time a forecast arrived and the network rule are read from ([AppClock]); a test's own clock.
 * @param io where [cache] is written.
 */
class WeatherFeature(
    private val settings: SettingsStore,
    private val provider: WeatherProvider,
    private val cache: WeatherCache,
    private val network: NetworkWatch,
    private val scope: CoroutineScope,
    private val clock: () -> Long = AppClock::millis,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val _weather = MutableStateFlow<WeatherReport?>(null)
    /** The forecast on show: the last one received, or after a restart the one kept from before it (up to a day old). */
    val weather: StateFlow<WeatherReport?> = _weather.asStateFlow()

    private val _fetchedAt = MutableStateFlow<Long?>(null)
    /** When [weather] arrived (epoch millis); null while there is none. An old forecast says so on screen. */
    val fetchedAt: StateFlow<Long?> = _fetchedAt.asStateFlow()

    private val _failed = MutableStateFlow(false)
    /** True after a forecast request failed, until one succeeds; false while the first one is still on its way. */
    val failed: StateFlow<Boolean> = _failed.asStateFlow()

    /** Set by [showForPreview]: screenshot tests never ask the weather service. */
    private var preview = false

    /**
     * Fetches the forecast for the weather location and keeps it on show, starting from the one kept on
     * disk. Half an hour apart; after a failure again at 10 s, 30 s, then every minute
     * ([WeatherSchedule]), and at once when the network comes back. A failure is a Settings matter
     * (weatherHealth), logged once per run of failures without the place or the request. Call once.
     */
    fun start() {
        network.start()
        scope.launch {
            settings.settings.map { Triple(it.home.latitude, it.home.longitude, it.home.usMeasures) }
                .distinctUntilChanged()
                .collectLatest { (lat, lon, fahrenheit) ->
                    if (preview) return@collectLatest
                    if (lat == null || lon == null) {
                        show(null)
                        return@collectLatest
                    }
                    // What was kept from before a restart, or nothing for a new place: never another place's weather.
                    // A few kilobytes, read at once (like the settings) so a restart never shows a blank first.
                    show(cache.load(lat, lon, fahrenheit, clock()))
                    _failed.value = false
                    var failures = 0
                    while (true) {
                        val name = settings.value.home.locationName?.takeIf { it != LocationDetector.HERE } ?: WeatherTool.UNNAMED_PLACE
                        val attemptAt = clock()
                        try {
                            val forecast = Forecast(provider.forecast(Place(name, lat, lon), fahrenheit), clock())
                            show(forecast)
                            if (failures > 0) Log.i(TAG, "Forecast received after $failures failed attempts")
                            failures = 0
                            _failed.value = false
                            withContext(io) { cache.save(forecast, lat, lon, fahrenheit) }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            if (failures == 0) Log.w(TAG, WeatherSchedule.failureLog(e))
                            failures++
                            _failed.value = true
                        }
                        val woken = withTimeoutOrNull(WeatherSchedule.delayAfter(failures)) {
                            network.back.first {
                                WeatherSchedule.refreshOnNetwork(failures, _fetchedAt.value, attemptAt, clock())
                            }
                        } != null
                        if (woken) delay(WeatherSchedule.NETWORK_SETTLE_MILLIS)
                    }
                }
        }
    }

    /** For previews and screenshot tests only: shows [report]; from then on a change of place or unit fetches nothing. */
    fun showForPreview(report: WeatherReport?, fetchedAtMillis: Long, failed: Boolean) {
        preview = true
        show(report?.let { Forecast(it, fetchedAtMillis) })
        _failed.value = failed
    }

    private fun show(forecast: Forecast?) {
        _weather.value = forecast?.report
        _fetchedAt.value = forecast?.fetchedAtMillis
    }

    companion object {
        private const val TAG = "Weather"
    }
}
