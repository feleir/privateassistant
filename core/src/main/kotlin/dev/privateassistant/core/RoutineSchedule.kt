package dev.privateassistant.core

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.tan

/** Sunrise and sunset of one day, in local time; either may be null in polar day or night. */
data class SunTimes(val sunrise: LocalDateTime?, val sunset: LocalDateTime?)

/** When the next automatic run is due, and which routines it is for. */
data class RoutineAlarm(val at: Instant, val routineIds: List<String>)

/**
 * Works out when time and sunrise/sunset triggers next fire. Pure: the app's alarm scheduler
 * asks it for the next [RoutineAlarm] and sets one system alarm for it.
 */
object RoutineSchedule {
    /** How late a run may still start. Anything later (the tablet was off or asleep) is skipped, not run stale. */
    val GRACE: Duration = Duration.ofMinutes(10)

    private const val SEARCH_DAYS = 9L

    /** The next time [trigger] of [routine] fires strictly after [now], or null if it never can (no days, no sun times). */
    fun nextFire(routine: Routine, trigger: RoutineTrigger, now: ZonedDateTime, sun: (LocalDate) -> SunTimes?): ZonedDateTime? {
        val zone = now.zone
        val lead = Duration.ofMinutes(routine.leadMinutes.toLong())
        // The lead can move a start into the previous day, so look one day back as well.
        for (offset in -1L..SEARCH_DAYS) {
            val date = now.toLocalDate().plusDays(offset)
            val target: ZonedDateTime = when (trigger) {
                is RoutineTrigger.AtTime -> {
                    if (date.dayOfWeek.value !in trigger.days) continue
                    ZonedDateTime.of(date, LocalTime.of(trigger.hour.coerceIn(0, 23), trigger.minute.coerceIn(0, 59)), zone)
                }
                is RoutineTrigger.Sun -> {
                    if (date.dayOfWeek.value !in trigger.days) continue
                    val times = sun(date) ?: continue
                    val at = (if (trigger.event == SunEvent.SUNRISE) times.sunrise else times.sunset) ?: continue
                    at.atZone(zone).plusMinutes(trigger.offsetMinutes.toLong())
                }
                is RoutineTrigger.WallSwitch -> return null
            }
            val start = target.minus(lead)
            if (start.isAfter(now)) return start
        }
        return null
    }

    /** The soonest automatic run across all enabled routines, with every routine due at that same minute. */
    fun next(routines: List<Routine>, now: ZonedDateTime, sun: (LocalDate) -> SunTimes?): RoutineAlarm? {
        val fires = routines.filter { it.enabled }.flatMap { r ->
            r.triggers.mapNotNull { t -> nextFire(r, t, now, sun)?.let { r.id to it.toInstant() } }
        }
        val first = fires.minOfOrNull { it.second } ?: return null
        val due = fires.filter { Duration.between(first, it.second) < Duration.ofMinutes(1) }.map { it.first }.distinct()
        return RoutineAlarm(first, due)
    }

    /** True when an alarm meant for [scheduledAt] is still worth acting on at [now]. */
    fun isFresh(scheduledAt: Instant, now: Instant, grace: Duration = GRACE): Boolean =
        !now.isBefore(scheduledAt.minusSeconds(120)) && Duration.between(scheduledAt, now) <= grace

    /**
     * Sun times for a date: the forecast's own values when it has that day, otherwise
     * calculated from the location. Null without either.
     */
    fun sunTimes(date: LocalDate, forecast: List<WeatherDay>, latitude: Double?, longitude: Double?, zone: ZoneId): SunTimes? {
        forecast.firstOrNull { it.date == date && (it.sunrise != null || it.sunset != null) }?.let { return SunTimes(it.sunrise, it.sunset) }
        if (latitude == null || longitude == null) return null
        return SunCalculator.sunTimes(date, latitude, longitude, zone)
    }
}

/**
 * Sunrise and sunset from the standard NOAA approximation (within a minute or two away from the
 * poles). Used when the forecast has not been fetched, so a sunset routine still runs offline.
 */
object SunCalculator {
    private const val ZENITH = 90.833 // centre of the sun 50' below the horizon: refraction plus its radius

    fun sunTimes(date: LocalDate, latitude: Double, longitude: Double, zone: ZoneId): SunTimes =
        SunTimes(event(date, latitude, longitude, zone, rising = true), event(date, latitude, longitude, zone, rising = false))

    private fun event(date: LocalDate, lat: Double, lon: Double, zone: ZoneId, rising: Boolean): LocalDateTime? {
        val n = date.dayOfYear
        val lngHour = lon / 15
        val t = n + ((if (rising) 6.0 else 18.0) - lngHour) / 24
        val m = 0.9856 * t - 3.289
        var l = m + 1.916 * sin(rad(m)) + 0.020 * sin(rad(2 * m)) + 282.634
        l = norm(l, 360.0)
        var ra = deg(kotlin.math.atan(0.91764 * tan(rad(l))))
        ra = norm(ra, 360.0)
        ra += floor(l / 90) * 90 - floor(ra / 90) * 90
        ra /= 15
        val sinDec = 0.39782 * sin(rad(l))
        val cosDec = cos(asin(sinDec))
        val cosH = (cos(rad(ZENITH)) - sinDec * sin(rad(lat))) / (cosDec * cos(rad(lat)))
        if (cosH > 1 || cosH < -1) return null
        val h = (if (rising) 360 - deg(acos(cosH)) else deg(acos(cosH))) / 15
        val localMean = h + ra - 0.06571 * t - 6.622
        val utcHours = norm(localMean - lngHour, 24.0)
        val seconds = Math.round(utcHours * 3600)
        val utc = date.atStartOfDay().plusSeconds(seconds).atOffset(ZoneOffset.UTC)
        val local = utc.atZoneSameInstant(zone).toLocalDateTime()
        // Far east or west of the zone's meridian the UTC day can differ from the local one; keep the local date.
        return if (local.toLocalDate() == date) local else local.withYear(date.year).withDayOfYear(date.dayOfYear)
    }

    private fun rad(d: Double) = Math.toRadians(d)
    private fun deg(r: Double) = Math.toDegrees(r)
    private fun norm(v: Double, range: Double) = ((v % range) + range) % range
}
