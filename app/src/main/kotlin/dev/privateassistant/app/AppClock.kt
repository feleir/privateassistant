package dev.privateassistant.app

import java.time.Clock
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZonedDateTime

/**
 * The time of day the app shows and schedules with: the clock on the screens, the weather's age, timers, alarms,
 * reminders, routines' next run, when a TV app was last opened, a wall switch's presses and what it heard. On the
 * tablet it is the system clock, read afresh each time as before.
 *
 * The JVM tests ([fixed], set by TestApp) stop it at one moment, so every screenshot shows the same date and times
 * on every run. Waits that only measure how long something took (the PIN pause, a notice's few seconds, the first
 * week's example, a listening turn, the TV search's gap) keep reading the system clock, so they still pass in a test.
 */
object AppClock {
    /** For tests only: the moment every read returns; null on the tablet. */
    @Volatile
    var fixed: Clock? = null

    fun millis(): Long = fixed?.millis() ?: System.currentTimeMillis()

    fun now(): LocalDateTime = fixed?.let { LocalDateTime.now(it) } ?: LocalDateTime.now()

    fun zoned(): ZonedDateTime = fixed?.let { ZonedDateTime.now(it) } ?: ZonedDateTime.now()

    fun instant(): Instant = fixed?.instant() ?: Instant.now()
}
