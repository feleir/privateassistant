package dev.privateassistant.core

import dev.privateassistant.core.i18n.Say
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

@Serializable
data class CountdownTimer(val id: Int, val label: String?, val durationSeconds: Long, val endsAtMillis: Long)

/**
 * Countdown timers, kept in [store] so they survive the app being stopped. The app plays the alarm
 * when [fired] emits.
 *
 * Time is measured on the wall clock ([clock]), not by how long a coroutine has slept: a coroutine
 * delay stops while the CPU sleeps, so each timer looks at the clock at least once a second, and
 * [checkDue] fires everything that is due at once (the app calls it when the system alarm wakes it).
 */
class TimerManager(
    private val scope: CoroutineScope,
    private val store: TextStore? = null,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    @Serializable
    private data class Saved(val nextId: Int = 1, val timers: List<CountdownTimer> = emptyList())

    private val _timers = MutableStateFlow<List<CountdownTimer>>(emptyList())
    private val _fired = MutableSharedFlow<CountdownTimer>(extraBufferCapacity = 8)
    private val jobs = HashMap<Int, Job>()
    private var nextId = 1

    val timers: StateFlow<List<CountdownTimer>> = _timers.asStateFlow()
    val fired: SharedFlow<CountdownTimer> = _fired.asSharedFlow()

    @Synchronized
    fun start(seconds: Long, label: String? = null): CountdownTimer {
        val timer = CountdownTimer(nextId++, label, seconds, clock() + seconds * 1000)
        _timers.update { it + timer }
        jobs[timer.id] = countdown(timer)
        save()
        return timer
    }

    private fun countdown(timer: CountdownTimer): Job = scope.launch {
        while (true) {
            val left = timer.endsAtMillis - clock()
            if (left <= 0) break
            delay(left.coerceAtMost(1000))
        }
        finish(timer.id)?.let { _fired.tryEmit(it) }
    }

    @Synchronized
    fun cancel(id: Int): Boolean {
        val job = jobs[id] ?: return false
        job.cancel()
        finish(id)
        return true
    }

    @Synchronized
    fun cancelAll(): Int {
        val ids = jobs.keys.toList()
        ids.forEach { cancel(it) }
        return ids.size
    }

    /** Cancels timers matching [label] (case- and accent-insensitive). Returns how many were cancelled. */
    @Synchronized
    fun cancelByLabel(label: String): Int {
        val want = Text.fold(label).trim()
        if (want.isEmpty()) return 0
        val matching = _timers.value.filter { t ->
            val have = t.label?.let { Text.fold(it).trim() } ?: return@filter false
            have == want || want in have || have in want
        }
        matching.forEach { cancel(it.id) }
        return matching.size
    }

    /** Extends a running timer by [deltaSeconds] (clamped to 24 h max). Returns the updated timer, or null if not found. */
    @Synchronized
    fun addSeconds(id: Int, deltaSeconds: Long): CountdownTimer? {
        val current = _timers.value.firstOrNull { it.id == id } ?: return null
        val maxEnd = clock() + 24L * 3600 * 1000
        val newEnd = (current.endsAtMillis + deltaSeconds * 1000).coerceIn(clock() + 1000, maxEnd)
        val updated = current.copy(
            durationSeconds = (current.durationSeconds + deltaSeconds).coerceAtLeast(1L),
            endsAtMillis = newEnd,
        )
        jobs.remove(id)?.cancel()
        _timers.update { list -> list.map { if (it.id == id) updated else it } }
        jobs[id] = countdown(updated)
        save()
        return updated
    }

    /** Re-arms a recently cancelled timer (for UI undo) if time remains on it. */
    @Synchronized
    fun restoreTimer(timer: CountdownTimer): CountdownTimer? {
        if (timer.endsAtMillis <= clock()) return null
        if (_timers.value.any { it.id == timer.id }) return timer
        _timers.update { it + timer }
        jobs[timer.id] = countdown(timer)
        save()
        return timer
    }

    /** Whole seconds until [timer] rings, on this manager's [clock] (0 once it is due). */
    fun secondsLeft(timer: CountdownTimer): Long = ((timer.endsAtMillis - clock()) / 1000).coerceAtLeast(0)

    /** Fires every timer whose time has come. Safe to call at any time, e.g. when the system alarm wakes the app. */
    fun checkDue() {
        val now = clock()
        for (t in _timers.value.filter { it.endsAtMillis <= now }) {
            val job = synchronized(this) { jobs[t.id] }
            finish(t.id)?.let {
                job?.cancel()
                _fired.tryEmit(it)
            }
        }
    }

    /**
     * Loads the timers saved by the previous run. A timer still running carries on; one that ended
     * less than [graceMillis] ago fires now, late but still ringing; older ones are returned so the
     * caller can say when they finished.
     */
    fun restore(graceMillis: Long = DEFAULT_GRACE_MILLIS): List<CountdownTimer> {
        val saved = runCatching { store?.read()?.let { json.decodeFromString(Saved.serializer(), it) } }.getOrNull() ?: return emptyList()
        val now = clock()
        val missed = ArrayList<CountdownTimer>()
        val late = ArrayList<CountdownTimer>()
        synchronized(this) {
            nextId = maxOf(nextId, saved.nextId)
            for (t in saved.timers) {
                if (_timers.value.any { it.id == t.id }) continue
                when {
                    t.endsAtMillis > now -> {
                        _timers.update { it + t }
                        jobs[t.id] = countdown(t)
                    }
                    now - t.endsAtMillis <= graceMillis -> late += t
                    else -> missed += t
                }
            }
            save()
        }
        late.forEach { _fired.tryEmit(it) }
        return missed
    }

    @Synchronized
    private fun finish(id: Int): CountdownTimer? {
        val timer = _timers.value.firstOrNull { it.id == id } ?: return null
        jobs.remove(id)
        _timers.update { list -> list.filterNot { it.id == id } }
        save()
        return timer
    }

    private fun save() {
        val s = store ?: return
        runCatching { s.write(json.encodeToString(Saved.serializer(), Saved(nextId, _timers.value))) }
    }

    companion object {
        /** How late something may still ring after the app was not running; older ones are reported instead. */
        const val DEFAULT_GRACE_MILLIS = 10 * 60_000L
        private val json = Json { ignoreUnknownKeys = true }

        fun speakDuration(totalSeconds: Long): String {
            val h = totalSeconds / 3600
            val m = totalSeconds % 3600 / 60
            val s = totalSeconds % 60
            return listOfNotNull(
                Say.Duration.hours(h).takeIf { h != 0L },
                Say.Duration.minutes(m).takeIf { m != 0L },
                Say.Duration.seconds(s).takeIf { s != 0L },
            ).joinToString(" ").ifEmpty { Say.Duration.seconds(0) }
        }
    }
}

/** [agenda], when given, lets "cancel the timer" stop a timer that is ringing (timers ring through it). */
class TimerTool(private val timers: TimerManager, private val agenda: Agenda? = null) : Tool {
    override val spec = ToolSpec(
        NAME,
        "Start, cancel or check countdown timers.",
        schema {
            string("action", "What to do.", required = true, enum = listOf("start", "cancel", "status"))
            integer("seconds", "Duration in seconds, for start, e.g. 90 for a minute and a half, 600 for ten minutes, 7200 for two hours.")
            string("label", "Optional name, e.g. pasta.")
        },
    )

    override suspend fun invoke(args: JsonObject): ToolResult = when (args.str("action")?.lowercase() ?: "start") {
        "cancel" -> if (agenda?.stopRinging(RingKind.TIMER) == true) {
            // What is heard is the timer that rang; one still counting down is cancelled by asking again.
            ToolResult(true, Say.Timer.stopped())
        } else {
            val label = args.str("label")
            val n = if (label != null) timers.cancelByLabel(label) else timers.cancelAll()
            ToolResult(n > 0, if (n > 0) Say.Timer.cancelled() else Say.Timer.none())
        }
        "status" -> {
            val all = timers.timers.value
            val label = args.str("label")
            val list = if (label != null) {
                val want = Text.fold(label).trim()
                all.filter { t -> t.label?.let { Text.fold(it).trim() }?.let { it == want || want in it || it in want } == true }
                    .ifEmpty { all }
            } else {
                all
            }
            if (list.isEmpty()) ToolResult(true, Say.Timer.none())
            else ToolResult(true, list.joinToString(" ") { t ->
                // The timers' own clock (the app's AppClock; a fixed one in tests and the training data), not the wall clock.
                val left = TimerManager.speakDuration(timers.secondsLeft(t))
                t.label?.let { Say.Timer.leftNamed(left, it) } ?: Say.Timer.left(left)
            })
        }
        else -> {
            val seconds = args.int("seconds")?.toLong()
            if (seconds == null || seconds <= 0 || seconds > 24 * 3600) ToolResult(false, Say.Timer.howLong())
            else {
                timers.start(seconds, args.str("label"))
                ToolResult(true, Say.Timer.set(TimerManager.speakDuration(seconds)))
            }
        }
    }

    companion object {
        const val NAME = "timer"
    }
}
