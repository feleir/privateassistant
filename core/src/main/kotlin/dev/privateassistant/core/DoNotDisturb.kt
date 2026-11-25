package dev.privateassistant.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.time.Instant
import java.time.ZonedDateTime

/** Android's interruption filters, as far as routines care. */
enum class DndFilter { ALL, PRIORITY, ALARMS, NONE, UNKNOWN }

/** The tablet's own Do Not Disturb switch. The app implements it with NotificationManager. */
interface DndSystem {
    /** "Do Not Disturb access" granted to this app (per Android user). */
    val accessGranted: Boolean
    fun current(): DndFilter

    /** @throws SecurityException without access. */
    fun set(filter: DndFilter)
}

/** What a routine step needs from Do Not Disturb. */
interface DoNotDisturbControl {
    fun turnOn(untilHour: Int, untilMinute: Int): ToolResult
    fun turnOff(): ToolResult
}

/** Do Not Disturb a routine turned on: the filter it set and when it ends. Kept in a file, so a restart remembers. */
@Serializable
data class DndHold(val filter: DndFilter, val endsAtMillis: Long)

/**
 * Turns Android's Do Not Disturb on for the night and off again in the morning, without ever
 * undoing what the household did by hand.
 *
 * On: "alarms only" ([DndFilter.ALARMS]), so the household's alarms and timers still ring. It ends
 * at the step's morning time, or earlier when an alarm rings ([onAlarmRang]) or a routine with a
 * "Turn off Do Not Disturb" step runs (Good morning). It is switched off only when this app turned
 * it on and the filter is still the one it set; if someone changed it meanwhile, or had it on
 * before, it is left alone.
 *
 * The end is one system alarm ([schedule]); after a restart [reschedule] sets it again, or ends a
 * night that is already over.
 */
class DoNotDisturbKeeper(
    private val system: DndSystem,
    private val store: TextStore,
    private val schedule: (Instant?) -> Unit,
    private val now: () -> ZonedDateTime = { ZonedDateTime.now() },
) : DoNotDisturbControl {
    private val json = Json { ignoreUnknownKeys = true }

    val accessGranted: Boolean get() = runCatching { system.accessGranted }.getOrDefault(false)

    /** True while a Do Not Disturb this app turned on is waiting to be ended. */
    val holding: Boolean
        @Synchronized get() = hold() != null

    @Synchronized
    override fun turnOn(untilHour: Int, untilMinute: Int): ToolResult {
        if (!accessGranted) return ToolResult(false, NO_ACCESS)
        val at = now()
        val ends = ClockWords.nextOccurrence(untilHour.coerceIn(0, 23), untilMinute.coerceIn(0, 59), emptySet(), at)
        val until = "Do Not Disturb until ${ClockWords.hm(ends)}."
        val current = current()
        var held = hold()
        // Someone changed it since this app set it: theirs now.
        if (held != null && current != held.filter) held = null.also { save(null) }
        if (held == null && current != DndFilter.ALL) {
            schedule(null)
            return ToolResult(true, "Do Not Disturb was already on.")
        }
        if (held == null) {
            try {
                system.set(DndFilter.ALARMS)
            } catch (e: SecurityException) {
                return ToolResult(false, NO_ACCESS)
            }
        }
        val next = DndHold(DndFilter.ALARMS, ends.toInstant().toEpochMilli())
        save(next)
        schedule(Instant.ofEpochMilli(next.endsAtMillis))
        return ToolResult(true, until)
    }

    /** "Turn off Do Not Disturb", e.g. in Good morning. */
    @Synchronized
    override fun turnOff(): ToolResult {
        val held = hold()
        val current = current()
        if (held == null) {
            return ToolResult(true, if (current == DndFilter.ALL) "Do Not Disturb was already off." else "Do Not Disturb was turned on by hand, so it stays on.")
        }
        return if (end(held)) ToolResult(true, "Do Not Disturb off.") else ToolResult(true, "Do Not Disturb was changed by hand, so it stays as it is.")
    }

    /** One of the household's alarms is ringing: the night is over. */
    @Synchronized
    fun onAlarmRang() {
        hold()?.let { end(it) }
    }

    /** The end alarm went off. One that arrives early (a stale alarm) just sets the end again. */
    @Synchronized
    fun onEndAlarm() {
        val held = hold() ?: return schedule(null)
        if (now().toInstant().toEpochMilli() >= held.endsAtMillis - EARLY_SLACK_MILLIS) end(held) else schedule(Instant.ofEpochMilli(held.endsAtMillis))
    }

    /** After a restart (Android forgets alarms) or a clock change: set the end again, or end a night that is over. */
    @Synchronized
    fun reschedule() = onEndAlarm()

    /** Switches it off if it is still as this app set it. Either way the hold is over. True when it was switched off. */
    private fun end(held: DndHold): Boolean {
        save(null)
        schedule(null)
        if (current() != held.filter) return false
        return try {
            system.set(DndFilter.ALL)
            true
        } catch (e: SecurityException) {
            false // access was withdrawn meanwhile; nothing more can be done
        }
    }

    private fun current(): DndFilter = runCatching { system.current() }.getOrDefault(DndFilter.UNKNOWN)

    private fun hold(): DndHold? = store.read()?.takeIf { it.isNotBlank() && it != "null" }?.let { runCatching { json.decodeFromString(DndHold.serializer(), it) }.getOrNull() }

    private fun save(hold: DndHold?) = store.write(hold?.let { json.encodeToString(DndHold.serializer(), it) } ?: "")

    companion object {
        const val NO_ACCESS = "Do Not Disturb isn't allowed yet. Open Settings, Status, and allow Do Not Disturb access."
        private const val EARLY_SLACK_MILLIS = 60_000L
    }
}
