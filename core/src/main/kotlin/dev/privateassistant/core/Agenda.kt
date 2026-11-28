package dev.privateassistant.core

import dev.privateassistant.core.i18n.Say
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

/** A wake-up alarm. [hour] is 0–23. Repeats on [days] (ISO numbers, Monday = 1) or rings once when empty. */
@Serializable
data class Alarm(
    val id: Int,
    val hour: Int,
    val minute: Int,
    val atMillis: Long,
    val days: List<Int> = emptyList(),
    val label: String? = null,
    /** A ten-minute snooze of an alarm that rang; it rings once and is then gone. */
    val snooze: Boolean = false,
) {
    val repeatDays: Set<DayOfWeek> get() = days.map { DayOfWeek.of(it) }.toSet()
    val repeating: Boolean get() = days.isNotEmpty()
}

@Serializable
data class Reminder(val id: Int, val text: String, val atMillis: Long)

/** Something that happened while nobody could hear it, or a reminder that was not dismissed. Shown until dismissed. */
@Serializable
data class Notice(val id: Int, val text: String, val atMillis: Long)

enum class RingKind { TIMER, ALARM, REMINDER }

/** What is ringing (timers, alarms) or on screen waiting to be dismissed (reminders). */
@Serializable
data class Ringing(
    val kind: RingKind,
    /** "Pasta timer", "Alarm", "Reminder". */
    val title: String,
    /** The reminder's text or the alarm's label, if any. */
    val detail: String? = null,
    /** When it was due. */
    val atMillis: Long,
    val startedAtMillis: Long,
    val sourceId: Int = 0,
) {
    /** The sentence spoken when it starts. */
    val spoken: String
        get() = when (kind) {
            RingKind.TIMER -> Say.Ring.timerDone(title.lowercase())
            RingKind.ALARM -> if (detail != null) Say.Ring.alarmLabel(detail) else ""
            RingKind.REMINDER -> Say.Ring.reminder(detail ?: "")
        }
}

/**
 * Alarms, reminders and what is ringing now, kept in [store] so they survive a restart.
 * Timers stay in [timers] (their own store) but ring through here, so everything that rings
 * is stopped, shown and limited in one place.
 *
 * Call [start] once, after anything that listens to [started] is subscribed.
 */
class Agenda(
    private val scope: CoroutineScope,
    val timers: TimerManager,
    private val store: TextStore? = null,
    private val clock: () -> Long = System::currentTimeMillis,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    private val graceMillis: Long = TimerManager.DEFAULT_GRACE_MILLIS,
    /** Timers and alarms stop ringing by themselves after this long. */
    private val ringLimitMillis: Long = RING_LIMIT_MILLIS,
) {
    @Serializable
    private data class Saved(
        val nextId: Int = 1,
        val alarms: List<Alarm> = emptyList(),
        val reminders: List<Reminder> = emptyList(),
        val notices: List<Notice> = emptyList(),
        val ringing: List<Ringing> = emptyList(),
    )

    private val _alarms = MutableStateFlow<List<Alarm>>(emptyList())
    private val _reminders = MutableStateFlow<List<Reminder>>(emptyList())
    private val _notices = MutableStateFlow<List<Notice>>(emptyList())
    private val _ringing = MutableStateFlow<List<Ringing>>(emptyList())
    private val _started = MutableSharedFlow<Ringing>(extraBufferCapacity = 8)
    private val changed = Channel<Unit>(Channel.CONFLATED)
    private var nextId = 1
    private var running = false

    /** Sorted by when they next ring. */
    val alarms: StateFlow<List<Alarm>> = _alarms.asStateFlow()
    val reminders: StateFlow<List<Reminder>> = _reminders.asStateFlow()
    val notices: StateFlow<List<Notice>> = _notices.asStateFlow()
    val ringing: StateFlow<List<Ringing>> = _ringing.asStateFlow()

    /** Each thing as it starts ringing, for sound and speech. */
    val started: SharedFlow<Ringing> = _started.asSharedFlow()

    fun now(): ZonedDateTime = ZonedDateTime.ofInstant(Instant.ofEpochMilli(clock()), zone())

    fun start() {
        if (running) return
        running = true
        load()
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            timers.fired.collect { t ->
                val title = t.label?.let { Say.Ring.timerNamed(it.replaceFirstChar { c -> c.uppercase() }) } ?: Say.Ring.timer()
                ring(Ringing(RingKind.TIMER, title, null, t.endsAtMillis, clock(), t.id))
            }
        }
        for (t in timers.restore(graceMillis)) {
            val name = t.label?.let { Say.Ring.timerNamed(it) } ?: Say.Ring.aTimer()
            addNotice(Say.Ring.finished(name, at(t.endsAtMillis)), t.endsAtMillis)
        }
        checkDue()
        scope.launch {
            while (true) {
                checkDue()
                val next = nextDueMillis()
                val wait = if (next == null) 60_000L else (next - clock()).coerceIn(20L, 1000L)
                withTimeoutOrNull(wait) { changed.receive() }
            }
        }
    }

    // ---- alarms -------------------------------------------------------------

    /** Sets an alarm for [at]. With [days] it repeats at that time on those days. */
    @Synchronized
    fun addAlarm(at: ZonedDateTime, days: Set<DayOfWeek> = emptySet(), label: String? = null): Alarm {
        val first = if (days.isEmpty()) at else ClockWords.nextOccurrence(at.hour, at.minute, days, now())
        val alarm = Alarm(nextId++, first.hour, first.minute, first.toInstant().toEpochMilli(), days.map { it.value }.sorted(), label)
        setAlarms(_alarms.value + alarm)
        return alarm
    }

    @Synchronized
    fun cancelAlarm(id: Int): Boolean {
        if (_alarms.value.none { it.id == id }) return false
        setAlarms(_alarms.value.filterNot { it.id == id })
        return true
    }

    /**
     * Puts back an alarm that [cancelAlarm] removed (the screen's Undo). A repeating alarm whose time
     * passed meanwhile moves on to its next day; a one-off keeps its time and rings if it is due.
     */
    @Synchronized
    fun restoreAlarm(alarm: Alarm) {
        if (_alarms.value.any { it.id == alarm.id }) return
        val back = if (alarm.repeating && alarm.atMillis < clock()) {
            alarm.copy(atMillis = ClockWords.nextOccurrence(alarm.hour, alarm.minute, alarm.repeatDays, now()).toInstant().toEpochMilli())
        } else alarm
        setAlarms(_alarms.value + back)
    }

    /** Changes the days an alarm repeats on; an empty set makes it ring once, at its next time. */
    @Synchronized
    fun setAlarmDays(id: Int, days: Set<DayOfWeek>) {
        val alarm = _alarms.value.firstOrNull { it.id == id } ?: return
        val next = ClockWords.nextOccurrence(alarm.hour, alarm.minute, days, now())
        setAlarms(_alarms.value.map { if (it.id == id) it.copy(days = days.map { d -> d.value }.sorted(), atMillis = next.toInstant().toEpochMilli(), snooze = false) else it })
    }

    private fun setAlarms(list: List<Alarm>) {
        _alarms.value = list.sortedBy { it.atMillis }
        save()
    }

    // ---- reminders ----------------------------------------------------------

    @Synchronized
    fun addReminder(text: String, atMillis: Long): Reminder {
        val r = Reminder(nextId++, text.trim().trimEnd('.'), atMillis)
        _reminders.value = (_reminders.value + r).sortedBy { it.atMillis }
        save()
        return r
    }

    @Synchronized
    fun cancelReminder(id: Int): Boolean {
        if (_reminders.value.none { it.id == id }) return false
        _reminders.value = _reminders.value.filterNot { it.id == id }
        save()
        return true
    }

    /** Puts back a reminder that [cancelReminder] removed (the screen's Undo). */
    @Synchronized
    fun restoreReminder(reminder: Reminder) {
        if (_reminders.value.any { it.id == reminder.id }) return
        _reminders.value = (_reminders.value + reminder).sortedBy { it.atMillis }
        save()
    }

    // ---- ringing and notices -------------------------------------------------

    /**
     * Stops everything ringing and dismisses a reminder on screen, or with [kind] only what is of that kind. Returns
     * false when nothing was.
     */
    @Synchronized
    fun stopRinging(kind: RingKind? = null): Boolean {
        val stopping = _ringing.value.filter { kind == null || it.kind == kind }
        if (stopping.isEmpty()) return false
        _ringing.value = _ringing.value - stopping.toSet()
        save()
        return true
    }

    /** Snoozes ringing alarms for [minutes]; returns when they ring again, or null if no alarm was ringing. */
    @Synchronized
    fun snooze(minutes: Int = SNOOZE_MINUTES): ZonedDateTime? {
        val alarms = _ringing.value.filter { it.kind == RingKind.ALARM }
        if (alarms.isEmpty()) return null
        val at = now().plusMinutes(minutes.toLong()).withSecond(0).withNano(0)
        for (r in alarms) {
            _alarms.value = (_alarms.value + Alarm(nextId++, at.hour, at.minute, at.toInstant().toEpochMilli(), label = r.detail, snooze = true)).sortedBy { it.atMillis }
        }
        _ringing.value = _ringing.value - alarms.toSet()
        save()
        return at
    }

    @Synchronized
    fun dismissNotice(id: Int) {
        _notices.value = _notices.value.filterNot { it.id == id }
        save()
    }

    /** The earliest moment anything (timer, alarm, reminder) is due: what the system alarm should be set to. */
    fun nextWakeMillis(): Long? =
        (timers.timers.value.map { it.endsAtMillis } + _alarms.value.map { it.atMillis } + _reminders.value.map { it.atMillis }).minOrNull()

    private fun nextDueMillis(): Long? {
        val expiry = _ringing.value.filter { it.kind != RingKind.REMINDER }.map { it.startedAtMillis + ringLimitMillis }
        return (listOfNotNull(nextWakeMillis()) + expiry).minOrNull()
    }

    /** Rings everything that is due and stops what has rung too long. Safe to call at any time. */
    fun checkDue() {
        timers.checkDue()
        val now = clock()
        val toRing = ArrayList<Ringing>()
        synchronized(this) {
            var dirty = false
            for (a in _alarms.value.filter { it.atMillis <= now }) {
                dirty = true
                _alarms.value = if (a.repeating) {
                    val next = ClockWords.nextOccurrence(a.hour, a.minute, a.repeatDays, now())
                    _alarms.value.map { if (it.id == a.id) it.copy(atMillis = next.toInstant().toEpochMilli()) else it }.sortedBy { it.atMillis }
                } else {
                    _alarms.value.filterNot { it.id == a.id }
                }
                if (now - a.atMillis <= graceMillis) toRing += Ringing(RingKind.ALARM, Say.Ring.alarm(), a.label, a.atMillis, now, a.id)
                else addNotice(Say.Ring.alarmMissed(at(a.atMillis)), a.atMillis)
            }
            for (r in _reminders.value.filter { it.atMillis <= now }) {
                dirty = true
                _reminders.value = _reminders.value.filterNot { it.id == r.id }
                if (now - r.atMillis <= graceMillis) toRing += Ringing(RingKind.REMINDER, Say.Ring.reminderTitle(), r.text, r.atMillis, now, r.id)
                else addNotice(Say.Ring.reminderFrom(at(r.atMillis), r.text), r.atMillis)
            }
            val expired = _ringing.value.filter { it.kind != RingKind.REMINDER && now - it.startedAtMillis >= ringLimitMillis }
            if (expired.isNotEmpty()) {
                dirty = true
                _ringing.value = _ringing.value - expired.toSet()
                // Nobody stopped it: a timer left ringing is worth knowing about when someone comes back.
                for (e in expired.filter { it.kind == RingKind.TIMER }) addNotice(Say.Ring.finished(e.title.lowercase(), at(e.atMillis)), e.atMillis)
            }
            if (dirty) save()
        }
        toRing.forEach(::ring)
    }

    private fun ring(r: Ringing) {
        synchronized(this) {
            _ringing.value = _ringing.value + r
            save()
        }
        _started.tryEmit(r)
        changed.trySend(Unit)
    }

    private fun addNotice(text: String, atMillis: Long) {
        synchronized(this) {
            _notices.value = _notices.value + Notice(nextId++, text, atMillis)
            save()
        }
    }

    /** For previews and screenshot tests only: shows [r] as ringing without sound. */
    fun showRingingForPreview(r: Ringing?) {
        _ringing.value = listOfNotNull(r)
    }

    fun at(millis: Long): String = ClockWords.hm(ZonedDateTime.ofInstant(Instant.ofEpochMilli(millis), zone()))

    /**
     * Whatever was ringing when the app stopped (Android ended it, or an update was installed) is not rung again. A
     * reminder stays on screen as a notice; a timer that was cut short within its ring limit gets the notice it
     * would have had for ringing out unheard. Older records are dropped, and the file is written again at once:
     * otherwise it keeps saying something rings until the next change, which may be days away.
     */
    private fun load() {
        val saved = runCatching { store?.read()?.let { json.decodeFromString(Saved.serializer(), it) } }.getOrNull() ?: return
        val now = clock()
        synchronized(this) {
            nextId = maxOf(nextId, saved.nextId)
            _alarms.value = saved.alarms.sortedBy { it.atMillis }
            _reminders.value = saved.reminders.sortedBy { it.atMillis }
            val reminders = saved.ringing.filter { it.kind == RingKind.REMINDER }
                .map { Notice(nextId++, Say.Ring.reminderFrom(at(it.atMillis), it.detail.toString()), it.atMillis) }
            val cutShort = saved.ringing.filter { it.kind == RingKind.TIMER && now - it.startedAtMillis in 0..ringLimitMillis + graceMillis }
                .map { Notice(nextId++, Say.Ring.finished(it.title.lowercase(), at(it.atMillis)), it.atMillis) }
            _notices.value = saved.notices + reminders + cutShort
            _ringing.value = emptyList()
            if (saved.ringing.isNotEmpty()) save()
        }
    }

    private fun save() {
        changed.trySend(Unit)
        val s = store ?: return
        runCatching { s.write(json.encodeToString(Saved.serializer(), Saved(nextId, _alarms.value, _reminders.value, _notices.value, _ringing.value))) }
    }

    companion object {
        const val RING_LIMIT_MILLIS = 4 * 60_000L
        const val SNOOZE_MINUTES = 10
        private val json = Json { ignoreUnknownKeys = true }
    }
}
