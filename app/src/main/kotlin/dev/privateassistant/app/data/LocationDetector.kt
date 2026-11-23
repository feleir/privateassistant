package dev.privateassistant.app.data

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import dev.privateassistant.core.Place
import dev.privateassistant.core.WeatherProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import java.util.TimeZone

/**
 * Works out where the tablet is, for the weather.
 *
 * With the approximate-location permission it asks Android (city-level accuracy
 * is all the weather needs, so precise location is never requested). Without
 * it, it falls back to the main city of the tablet's time zone, which needs no
 * permission and is usually the right region.
 */
class LocationDetector(private val context: Context, private val weather: WeatherProvider) {

    data class Result(val place: Place, val approximate: Boolean)

    fun hasPermission(): Boolean =
        context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    suspend fun detect(): Result? {
        if (hasPermission()) {
            val fix = deviceLocation()
            if (fix != null) return Result(Place(placeName(fix) ?: "Home", round(fix.latitude), round(fix.longitude)), approximate = false)
        }
        return fromTimeZone()?.let { Result(it, approximate = true) }
    }

    /** Two decimals is about a kilometre: enough for a forecast, and no more precise than needed. */
    private fun round(value: Double) = Math.round(value * 100) / 100.0

    @SuppressLint("MissingPermission")
    private suspend fun deviceLocation(): Location? {
        val manager = context.getSystemService(LocationManager::class.java) ?: return null
        val providers = runCatching { manager.getProviders(true) }.getOrDefault(emptyList())
        providers.mapNotNull { runCatching { manager.getLastKnownLocation(it) }.getOrNull() }
            .maxByOrNull { it.time }
            ?.let { return it }
        val provider = listOf(LocationManager.NETWORK_PROVIDER, LocationManager.FUSED_PROVIDER, LocationManager.PASSIVE_PROVIDER)
            .firstOrNull { it in providers } ?: return null
        val result = CompletableDeferred<Location?>()
        runCatching { manager.getCurrentLocation(provider, null, context.mainExecutor) { result.complete(it) } }
            .onFailure { result.complete(null) }
        return withTimeoutOrNull(12_000) { result.await() }
    }

    private suspend fun placeName(location: Location): String? {
        if (!Geocoder.isPresent()) return null
        val result = CompletableDeferred<String?>()
        runCatching {
            Geocoder(context, Locale.getDefault()).getFromLocation(location.latitude, location.longitude, 1) { addresses ->
                val a = addresses.firstOrNull()
                result.complete(a?.locality ?: a?.subAdminArea ?: a?.adminArea)
            }
        }.onFailure { result.complete(null) }
        return withTimeoutOrNull(6_000) { result.await() }
    }

    /** "Europe/Madrid" → Madrid, looked up through the weather service's own place search. */
    private suspend fun fromTimeZone(): Place? = withContext(Dispatchers.IO) {
        val city = TimeZone.getDefault().id.substringAfterLast('/', "").replace('_', ' ')
        if (city.isBlank() || city.startsWith("GMT") || city == "UTC") return@withContext null
        runCatching { weather.geocode(city) }.getOrNull()
    }
}
