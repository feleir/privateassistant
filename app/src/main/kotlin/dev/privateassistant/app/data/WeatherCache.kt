package dev.privateassistant.app.data

import dev.privateassistant.core.WeatherDay
import dev.privateassistant.core.WeatherNow
import dev.privateassistant.core.WeatherReport
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import kotlin.math.abs

/** A forecast and when it arrived (epoch millis), so an old one can say how old it is. */
data class Forecast(val report: WeatherReport, val fetchedAtMillis: Long)

/**
 * The last good forecast, kept in one small JSON file so a restart (or Wi-Fi that is slow to come back
 * after a wake) shows it at once instead of nothing. It is shown only for the place and unit it was
 * fetched for, and only for a day: after that the "now" in it is no longer worth showing.
 */
class WeatherCache(private val file: File) {
    private val json = Json { ignoreUnknownKeys = true }

    /** The kept forecast for this place and unit, or null if there is none, it is too old, or the file is damaged. */
    fun load(latitude: Double, longitude: Double, fahrenheit: Boolean, nowMillis: Long): Forecast? {
        val saved = try {
            if (!file.isFile) return null
            json.decodeFromString(SavedForecast.serializer(), file.readText(Charsets.UTF_8))
        } catch (e: Exception) {
            return null
        }
        if (saved.fahrenheit != fahrenheit || !samePlace(saved.latitude, latitude) || !samePlace(saved.longitude, longitude)) return null
        if (nowMillis - saved.fetchedAtMillis > MAX_AGE_MILLIS) return null
        return runCatching { saved.toForecast() }.getOrNull()
    }

    /** Keeps [forecast] for the next start. A failed write only means the next start has nothing to show at first. */
    fun save(forecast: Forecast, latitude: Double, longitude: Double, fahrenheit: Boolean) {
        val saved = SavedForecast.of(forecast, latitude, longitude, fahrenheit)
        runCatching { DurableFiles.write(file, json.encodeToString(SavedForecast.serializer(), saved).toByteArray(Charsets.UTF_8), keepBackup = false) }
    }

    private fun samePlace(a: Double, b: Double) = abs(a - b) < 1e-4

    companion object {
        /** Older than this, a kept forecast is not shown at start. */
        const val MAX_AGE_MILLIS = 24 * 60 * 60_000L
    }
}

/** The file's shape: plain values and ISO dates, so `core`'s data classes stay free of serialization. */
@Serializable
private data class SavedForecast(
    val fetchedAtMillis: Long,
    val latitude: Double,
    val longitude: Double,
    val fahrenheit: Boolean,
    val place: String,
    val unit: String,
    val temperature: Double,
    val feelsLike: Double,
    val code: Int,
    val windKmh: Double,
    val days: List<SavedDay>,
) {
    fun toForecast() = Forecast(
        WeatherReport(place, unit, WeatherNow(temperature, feelsLike, code, windKmh), days.map { it.toDay() }),
        fetchedAtMillis,
    )

    companion object {
        fun of(f: Forecast, latitude: Double, longitude: Double, fahrenheit: Boolean) = with(f.report) {
            SavedForecast(
                f.fetchedAtMillis, latitude, longitude, fahrenheit, place, unit,
                now.temperature, now.feelsLike, now.code, now.windKmh, days.map { SavedDay.of(it) },
            )
        }
    }
}

@Serializable
private data class SavedDay(
    /** ISO date, "2026-11-23". */
    val date: String,
    val min: Double,
    val max: Double,
    val code: Int,
    val rainChance: Int? = null,
    /** ISO local date-times, "2026-11-23T08:05". */
    val sunrise: String? = null,
    val sunset: String? = null,
) {
    fun toDay() = WeatherDay(LocalDate.parse(date), min, max, code, rainChance, sunrise?.let(LocalDateTime::parse), sunset?.let(LocalDateTime::parse))

    companion object {
        fun of(d: WeatherDay) = SavedDay(d.date.toString(), d.min, d.max, d.code, d.rainChance, d.sunrise?.toString(), d.sunset?.toString())
    }
}

/**
 * When the forecast is asked for. Half an hour apart while it works; after a failure (often Wi-Fi not
 * back yet after a restart or a wake) again after 10 s, 30 s, then every minute.
 */
object WeatherSchedule {
    const val REFRESH_MILLIS = 30 * 60_000L

    /** How long a network that has just come back is left to settle before the forecast is asked for. */
    const val NETWORK_SETTLE_MILLIS = 2_000L

    /** Network callbacks can come in bursts; no second attempt within this long of the last one. */
    const val MIN_GAP_MILLIS = 5_000L

    fun delayAfter(failuresInRow: Int): Long = when {
        failuresInRow <= 0 -> REFRESH_MILLIS
        failuresInRow == 1 -> 10_000L
        failuresInRow == 2 -> 30_000L
        else -> 60_000L
    }

    /**
     * Whether a network that has just come back (validated) should bring the next attempt forward: when
     * the last one failed, nothing is shown yet, or the forecast went stale while the tablet slept (its
     * timers stop in deep sleep, so the half-hourly refresh can be hours late).
     */
    fun refreshOnNetwork(failuresInRow: Int, fetchedAtMillis: Long?, lastAttemptMillis: Long, nowMillis: Long): Boolean {
        if (nowMillis - lastAttemptMillis < MIN_GAP_MILLIS) return false
        return failuresInRow > 0 || fetchedAtMillis == null || nowMillis - fetchedAtMillis >= REFRESH_MILLIS
    }

    /**
     * One log line for a failed request: the kind of exception and a short message, with any address
     * and any number that could be a position removed. Never the place or the request itself.
     */
    fun failureLog(e: Throwable): String {
        val detail = e.message.orEmpty()
            .replace(Regex("""\w+://\S*"""), "<address>")
            .replace(Regex("""-?\d+\.\d+"""), "<number>")
            .replace(Regex("""\s+"""), " ")
            .trim()
            .take(80)
        val kind = e.javaClass.simpleName.ifEmpty { "Exception" }
        return if (detail.isEmpty()) "Forecast failed: $kind" else "Forecast failed: $kind: $detail"
    }
}
