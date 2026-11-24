package dev.privateassistant.core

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
import kotlinx.serialization.json.JsonObject

data class CountdownTimer(val id: Int, val label: String?, val durationSeconds: Long, val endsAtMillis: Long)

/** In-memory countdown timers. The app plays the alarm when [fired] emits. */
class TimerManager(private val scope: CoroutineScope, private val clock: () -> Long = System::currentTimeMillis) {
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
        jobs[timer.id] = scope.launch {
            delay(seconds * 1000)
            remove(timer.id)
            _fired.emit(timer)
        }
        return timer
    }

    @Synchronized
    fun cancel(id: Int): Boolean {
        val job = jobs[id] ?: return false
        job.cancel()
        remove(id)
        return true
    }

    @Synchronized
    fun cancelAll(): Int {
        val ids = jobs.keys.toList()
        ids.forEach { cancel(it) }
        return ids.size
    }

    @Synchronized
    private fun remove(id: Int) {
        jobs.remove(id)
        _timers.update { list -> list.filterNot { it.id == id } }
    }

    companion object {
        fun speakDuration(totalSeconds: Long): String {
            val h = totalSeconds / 3600
            val m = totalSeconds % 3600 / 60
            val s = totalSeconds % 60
            fun unit(n: Long, word: String) = if (n == 0L) null else "$n $word" + if (n == 1L) "" else "s"
            return listOfNotNull(unit(h, "hour"), unit(m, "minute"), unit(s, "second")).joinToString(" ").ifEmpty { "0 seconds" }
        }
    }
}

class TimerTool(private val timers: TimerManager) : Tool {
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
        "cancel" -> {
            val n = timers.cancelAll()
            ToolResult(n > 0, if (n > 0) "Timer cancelled." else "There's no timer running.")
        }
        "status" -> {
            val list = timers.timers.value
            if (list.isEmpty()) ToolResult(true, "There's no timer running.")
            else ToolResult(true, list.joinToString(" ") { t ->
                val left = ((t.endsAtMillis - System.currentTimeMillis()) / 1000).coerceAtLeast(0)
                "${TimerManager.speakDuration(left)} left" + (t.label?.let { " on the $it timer" } ?: "") + "."
            })
        }
        else -> {
            val seconds = args.int("seconds")?.toLong()
            if (seconds == null || seconds <= 0 || seconds > 24 * 3600) ToolResult(false, "How long should the timer be?")
            else {
                timers.start(seconds, args.str("label"))
                ToolResult(true, "Timer set for ${TimerManager.speakDuration(seconds)}.")
            }
        }
    }

    companion object {
        const val NAME = "timer"
    }
}
