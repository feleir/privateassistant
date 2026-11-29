package dev.privateassistant.app.routines

import android.content.Context
import android.os.PowerManager
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import dev.privateassistant.app.AppClock
import dev.privateassistant.app.R
import dev.privateassistant.app.data.SettingsStore
import dev.privateassistant.app.drivers.CasambiController
import dev.privateassistant.app.drivers.SwitchPress
import dev.privateassistant.core.Agenda
import dev.privateassistant.core.BuiltInRoutines
import dev.privateassistant.core.DeviceKind
import dev.privateassistant.core.DriverStatus
import dev.privateassistant.app.time.FileTextStore
import dev.privateassistant.core.DoNotDisturbKeeper
import dev.privateassistant.core.EntityResolver
import dev.privateassistant.core.Home
import dev.privateassistant.core.HomeLightLevels
import dev.privateassistant.core.RingKind
import dev.privateassistant.core.Routine
import dev.privateassistant.core.RoutineEngine
import dev.privateassistant.core.RoutineRun
import dev.privateassistant.core.RoutineSchedule
import dev.privateassistant.core.RoutineStep
import dev.privateassistant.core.RoutineTrigger
import dev.privateassistant.core.ToolCall
import dev.privateassistant.core.ToolResult
import dev.privateassistant.core.WeatherReport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.time.Instant
import java.time.ZoneId

/** What "Press the button now" is doing. */
sealed interface ButtonBinding {
    data object Idle : ButtonBinding
    data class Listening(val secondsLeft: Int) : ButtonBinding
    data class Heard(val trigger: RoutineTrigger.WallSwitch) : ButtonBinding
    data object NothingHeard : ButtonBinding
}

/** Turns the events of one button into the action to bind. Pure, for tests. */
object PressClassifier {
    /** A hold if the switch reported one, else a short press if it reported the release, else whatever it sent. */
    fun actionOf(events: List<SwitchPress>): String = when {
        events.any { it.action == SwitchPress.HOLD || it.action == SwitchPress.RELEASE_AFTER_HOLD } -> RoutineTrigger.LONG_PRESS
        events.any { it.action == SwitchPress.RELEASE } -> RoutineTrigger.SHORT_PRESS
        else -> events.firstOrNull()?.action ?: RoutineTrigger.SHORT_PRESS
    }

    fun triggerOf(events: List<SwitchPress>): RoutineTrigger.WallSwitch? {
        val first = events.firstOrNull() ?: return null
        val same = events.filter { it.unitId == first.unitId && it.button == first.button }
        return RoutineTrigger.WallSwitch(first.unitId, first.unitName, first.button, actionOf(same))
    }

    /** Plain words for the Status page. */
    @Composable
    fun describe(action: String): String = stringResource(
        when (action) {
            SwitchPress.PRESS -> R.string.routines_press_pressed
            SwitchPress.RELEASE -> R.string.routines_press_released
            SwitchPress.HOLD -> R.string.routines_press_held
            SwitchPress.RELEASE_AFTER_HOLD -> R.string.routines_press_let_go
            else -> R.string.routines_press_other
        },
    )
}

/**
 * Routines and wall switches, kept out of the rest of the app's wiring: the saved routines, the
 * engine that runs them through [runTool], the alarm for time and sun triggers, and the
 * wall-switch listener.
 *
 * AppGraph builds it before its tools, so what it is given is used as follows. The constructor reads [home] (the
 * engine's light levels) and [scope]; [engine] calls [runTool] only when a routine runs, and [recentPresses] reads
 * [casambi] on first use. [weather] is a function because AppGraph builds the forecast after this: it is read from
 * [start] on, as are [settings] and [agenda]. [showProblem] shows what went wrong in an automatic run.
 */
class RoutinesFeature(
    private val context: Context,
    private val scope: CoroutineScope,
    private val home: Home,
    private val casambi: CasambiController,
    private val settings: SettingsStore,
    private val agenda: Agenda,
    private val weather: () -> StateFlow<WeatherReport?>,
    private val runTool: suspend (ToolCall) -> ToolResult,
    private val showProblem: (String) -> Unit,
) {
    val store: RoutineStore = RoutineStore(File(context.filesDir, "routines.json")) { BuiltInRoutines.defaults() }

    private val alarms = RoutineAlarms(context)

    /** Android's Do Not Disturb for the night (the Goodnight step), ended in the morning by [alarms]. */
    val doNotDisturb = DoNotDisturbKeeper(AndroidDnd(context), FileTextStore(File(context.filesDir, "dnd.json")), schedule = alarms::setDndEnd)

    val engine: RoutineEngine = RoutineEngine(
        scope,
        isOff = { target ->
            val match = EntityResolver(home.config.value).resolveLights(target, home.devices.value)
            match?.devices?.takeIf { it.isNotEmpty() }?.all { it.state.on == false }
        },
        lightLevels = HomeLightLevels(home),
        doNotDisturb = doNotDisturb,
    ) { call: ToolCall -> runTool(call) }
    private val previewPresses = MutableSharedFlow<SwitchPress>(extraBufferCapacity = 16)
    private val previewRecent = MutableStateFlow<List<SwitchPress>>(emptyList())

    private val _binding = MutableStateFlow<ButtonBinding>(ButtonBinding.Idle)
    val binding: StateFlow<ButtonBinding> = _binding.asStateFlow()
    private var bindJob: Job? = null

    private val _nextRun = MutableStateFlow<Instant?>(null)
    /** When the next automatic run is due, for the Routines page. */
    val nextRun: StateFlow<Instant?> = _nextRun.asStateFlow()

    /** The last switch presses, newest first: the driver's own list plus any shown for screenshots. */
    val recentPresses: StateFlow<List<SwitchPress>> by lazy {
        combine(casambi.recentSwitchPresses, previewRecent) { a, b -> (a + b).sortedByDescending { it.atMillis }.take(RECENT) }
            .stateIn(scope, SharingStarted.Eagerly, emptyList())
    }

    val exactAlarmsAllowed: Boolean get() = alarms.canExact()

    /** "Do Not Disturb access" is granted to this app in this Android user. */
    val dndAccessGranted: Boolean get() = doNotDisturb.accessGranted

    /** True when [routines] contain a step that turns Do Not Disturb on, in a routine that is on. */
    fun usesDoNotDisturb(routines: List<Routine>): Boolean =
        routines.any { r -> r.enabled && r.steps.any { it is RoutineStep.DoNotDisturb && it.on } }

    private var wakeLock: PowerManager.WakeLock? = null

    fun start() {
        // The built-ins were written before the lights were known; point them at this home's rooms if still untouched.
        scope.launch {
            val devices = home.devices.first { list -> list.any { it.kind == DeviceKind.LIGHT && it.room != null } }
            val rooms = devices.mapNotNull { it.room }.distinct()
            val plain = BuiltInRoutines.defaults().associateBy { it.id }
            val fitted = BuiltInRoutines.forRooms(rooms).associateBy { it.id }
            store.update { list -> list.map { r -> if (plain[r.id] == r) fitted[r.id] ?: r else r } }
        }

        // Work out the next run whenever the routines, the forecast's sun times or the location change.
        scope.launch {
            combine(
                store.routines,
                weather().map { it?.days?.map { d -> Triple(d.date, d.sunrise, d.sunset) } }.distinctUntilChanged(),
                settings.settings.map { it.home.latitude to it.home.longitude }.distinctUntilChanged(),
            ) { _, _, _ -> }.collect { reschedule() }
        }

        scope.launch {
            merge(casambi.switchPresses, previewPresses).collect { press ->
                if (_binding.value is ButtonBinding.Listening) return@collect // "Press the button now" takes it
                val due = store.value.filter { r ->
                    r.enabled && r.triggers.any { it is RoutineTrigger.WallSwitch && it.matches(press.unitId, press.button, press.action) }
                }
                for (r in due) report(engine.run(r))
            }
        }

        scope.launch {
            engine.activeFades.map { it > 0 }.distinctUntilChanged().collect { fading -> holdAwake(fading) }
        }

        // One of the household's alarms ringing ends the night's Do Not Disturb. The ringing list,
        // not the event, so an alarm that rang while the app was starting is seen too.
        scope.launch {
            agenda.ringing.map { list -> list.any { it.kind == RingKind.ALARM } }.distinctUntilChanged().collect { ringing ->
                if (ringing && doNotDisturb.holding) {
                    Log.i(TAG, "An alarm rang: Do Not Disturb ends")
                    doNotDisturb.onAlarmRang()
                }
            }
        }
    }

    /**
     * Sets the one system alarm for the soonest run, and the end of the night's Do Not Disturb (or
     * ends it now, after a restart past its morning time). Safe to call at any time.
     */
    fun reschedule() {
        val alarm = RoutineSchedule.next(store.value, AppClock.zoned(), ::sunTimes)
        _nextRun.value = alarm?.at
        alarms.set(alarm)
        doNotDisturb.reschedule()
    }

    /** The morning time of a night's Do Not Disturb has come. */
    fun onDndEnd() {
        Log.i(TAG, "Do Not Disturb end alarm")
        doNotDisturb.onEndAlarm()
    }

    private fun sunTimes(date: java.time.LocalDate) = settings.value.home.let { h ->
        RoutineSchedule.sunTimes(date, weather().value?.days.orEmpty(), h.latitude, h.longitude, ZoneId.systemDefault())
    }

    private val handled = HashSet<String>()

    /**
     * The alarm went off. A run more than [RoutineSchedule.GRACE] late (the tablet was off or
     * asleep through it) is skipped. Waits up to half a minute for the lights to connect, since
     * the alarm may have started the app.
     */
    fun onAlarm(scheduledAt: Instant, ids: List<String>, done: () -> Unit) {
        val lock = partialWakeLock("routine-alarm", 90_000)
        scope.launch {
            try {
                if (!RoutineSchedule.isFresh(scheduledAt, AppClock.instant())) {
                    Log.i(TAG, "Skipped routines due at $scheduledAt: too late")
                    return@launch
                }
                val due = ids.filter { synchronized(handled) { handled.add("$it@$scheduledAt") } }.mapNotNull { id -> store.value.firstOrNull { it.id == id && it.enabled } }
                if (due.isNotEmpty() && casambi.status.value != DriverStatus.NOT_CONFIGURED) {
                    withTimeoutOrNull(30_000) { casambi.status.first { it == DriverStatus.CONNECTED } }
                }
                for (r in due) report(engine.run(r))
            } finally {
                reschedule()
                done()
                runCatching { lock?.release() }
            }
        }
    }

    /** Runs a routine now (Run now, or a draft being edited). */
    suspend fun runNow(routine: Routine): RoutineRun = engine.run(routine)

    /** "Press the button now": listens for 30 seconds and binds the first button heard. */
    fun listenForButton(seconds: Int = 30) {
        bindJob?.cancel()
        bindJob = scope.launch {
            _binding.value = ButtonBinding.Listening(seconds)
            val ticker = launch {
                for (left in seconds - 1 downTo 1) {
                    delay(1000)
                    _binding.value = ButtonBinding.Listening(left)
                }
            }
            // One subscription for the whole listen, so the release that follows a press is not missed.
            val events = mutableListOf<SwitchPress>()
            val collector = launch {
                merge(casambi.switchPresses, previewPresses).collect { p ->
                    val first = events.firstOrNull()
                    if (first == null || (p.unitId == first.unitId && p.button == first.button)) events += p
                }
            }
            withTimeoutOrNull(seconds * 1000L) { while (events.isEmpty()) delay(100) }
            ticker.cancel()
            if (events.isEmpty()) {
                collector.cancel()
                _binding.value = ButtonBinding.NothingHeard
                return@launch
            }
            // Gather the rest of this press (release or hold) for a moment before deciding what it was.
            delay(1500)
            collector.cancel()
            _binding.value = ButtonBinding.Heard(PressClassifier.triggerOf(events)!!)
        }
    }

    fun stopListening() {
        bindJob?.cancel()
        _binding.value = ButtonBinding.Idle
    }

    /** For screenshot tests: a press as if it came from the lights. */
    fun showPressForPreview(press: SwitchPress) {
        previewRecent.value = (listOf(press) + previewRecent.value).take(RECENT)
        previewPresses.tryEmit(press)
    }

    /** For screenshot tests: the binding state without waiting. */
    fun showBindingForPreview(state: ButtonBinding) {
        bindJob?.cancel()
        _binding.value = state
    }

    private fun report(run: RoutineRun) {
        Log.i(TAG, "${run.routine.name}: ${run.summary}")
        // Automatic runs are silent (nobody wants a spoken summary at 06:45); only a problem is shown.
        if (!run.ok && run.results.isNotEmpty()) showProblem(run.summary)
    }

    private fun holdAwake(on: Boolean) {
        if (on) {
            if (wakeLock?.isHeld != true) wakeLock = partialWakeLock("routine-fade", 2 * 60 * 60_000L)
        } else {
            runCatching { wakeLock?.takeIf { it.isHeld }?.release() }
            wakeLock = null
        }
    }

    private fun partialWakeLock(tag: String, timeoutMs: Long): PowerManager.WakeLock? = runCatching {
        context.getSystemService(PowerManager::class.java)?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "privateassistant:$tag")?.apply { acquire(timeoutMs) }
    }.getOrNull()

    companion object {
        private const val TAG = "Routines"
        const val RECENT = 8
    }
}
