package dev.privateassistant.app

import dev.privateassistant.core.Command
import dev.privateassistant.core.Device
import dev.privateassistant.core.DeviceKind
import dev.privateassistant.core.DeviceState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.math.abs

/*
 * Lights that respond at once (UX-TIER1-AUDIT §7 #1). A touch shows the state it asked for straight
 * away; the lights' own report then confirms it. A command that fails, or that no light confirms in
 * time, reverts to what the lights report and is shown on its card as "Didn't respond", with Retry.
 *
 * Only lights that were answering when the command was sent are waited for. A light that doesn't
 * report at all (wall switch off, out of range) is a Settings matter, never a "Didn't respond".
 */

/** A light command sent from the touch UI, kept until every light it changes reports the result. */
data class LightSend(
    val id: Long,
    /** Where the command went: one light, or a Casambi group. */
    val target: String,
    val command: Command,
    /** The lights it changes (a group's members). */
    val lights: Set<String>,
    /** Who to name in a message, e.g. "Kitchen" or "Floor Lamp". */
    val label: String,
    /** The lights that have not yet reported the result. */
    val waitingOn: Set<String> = emptySet(),
)

/** A command the user sent that didn't take: it failed, or its lights didn't confirm it in time. */
data class LightFailure(val id: Long, val target: String, val command: Command, val lights: Set<String>, val label: String)

/** What a card or a light row shows besides the reported state. */
sealed interface LightActivity {
    data object Settled : LightActivity

    /** Sent and not yet confirmed. [turningOn] is the power asked for, or null for a brightness or tone change. */
    data class Pending(val turningOn: Boolean?) : LightActivity

    data class Failed(val failures: List<LightFailure>) : LightActivity
}

/** The requested-versus-reported state as pure functions, so it can be tested without a UI or a clock. */
data class LightRequestState(val sends: List<LightSend> = emptyList(), val failures: List<LightFailure> = emptyList()) {

    /**
     * Records [send]. It waits only for the lights that answer and are not already in the asked-for state.
     * A later command for the same thing (power and brightness, or tone) replaces an earlier one, and any
     * failure shown for those lights gives way to it.
     */
    fun sent(send: LightSend, reported: List<Device>): LightRequestState {
        val byId = reported.associateBy { it.id }
        val waiting = send.lights.filterTo(mutableSetOf()) { id -> byId[id]?.let { it.state.online && !matches(send.command, it.state) } == true }
        val older = sends.map { if (aspect(it.command) == aspect(send.command)) it.copy(waitingOn = it.waitingOn - send.lights) else it }
            .filter { it.waitingOn.isNotEmpty() }
        val kept = failures.map { it.copy(lights = it.lights - send.lights) }.filter { it.lights.isNotEmpty() }
        return LightRequestState(if (waiting.isEmpty()) older else older + send.copy(waitingOn = waiting), kept)
    }

    /**
     * Applies a report: a light now in the asked-for state is confirmed, and one that stopped answering is
     * no longer waited for. A failure whose lights have since reached the state after all goes away.
     */
    fun reported(devices: List<Device>): LightRequestState {
        val byId = devices.associateBy { it.id }
        fun stillWaiting(id: String, command: Command) = byId[id]?.let { it.state.online && !matches(command, it.state) } == true
        val open = sends.map { s -> s.copy(waitingOn = s.waitingOn.filterTo(mutableSetOf()) { stillWaiting(it, s.command) }) }.filter { it.waitingOn.isNotEmpty() }
        val failed = failures.filter { f -> f.lights.any { stillWaiting(it, f.command) } }
        return if (open == sends && failed == failures) this else LightRequestState(open, failed)
    }

    /** The send [id] failed or timed out: its lights show what they report again, and the failure what is still missing. */
    fun failed(id: Long): LightRequestState {
        val send = sends.firstOrNull { it.id == id } ?: return this
        return LightRequestState(sends - send, failures + LightFailure(send.id, send.target, send.command, send.waitingOn, send.label))
    }

    /** The failure [id] has been shown long enough. */
    fun cleared(id: Long): LightRequestState = if (failures.none { it.id == id }) this else copy(failures = failures.filterNot { it.id == id })

    /** [devices] as Home shows them: each light's report with what it was just asked to do laid over it. */
    fun overlay(devices: List<Device>): List<Device> {
        if (sends.isEmpty()) return devices
        return devices.map { d ->
            if (d.kind != DeviceKind.LIGHT) return@map d
            val pending = sends.filter { d.id in it.waitingOn }
            if (pending.isEmpty()) d else d.copy(state = pending.fold(d.state) { state, s -> applied(s.command, state) })
        }
    }

    /** What [lights] (a room's, or one light) are doing: a failure first, then a command on its way. */
    fun activity(lights: Collection<String>): LightActivity {
        val ids = lights.toSet()
        val failed = failures.filter { f -> f.lights.any { it in ids } }
        if (failed.isNotEmpty()) return LightActivity.Failed(failed)
        val pending = sends.filter { s -> s.waitingOn.any { it in ids } }
        if (pending.isEmpty()) return LightActivity.Settled
        return LightActivity.Pending((pending.lastOrNull { it.command is Command.SetPower }?.command as Command.SetPower?)?.on)
    }

    companion object {
        /** How close a reported brightness must be to the one asked for (Casambi sends 0–255). */
        const val LEVEL_TOLERANCE = 0.02f
        const val KELVIN_TOLERANCE = 100

        /** True when [state] already is what [command] asks for. A field the light doesn't report can't be checked, so it counts. */
        fun matches(command: Command, state: DeviceState): Boolean = when (command) {
            is Command.SetPower -> state.on == command.on
            is Command.SetLevel -> if (command.level <= 0f) state.on == false else state.on == true && (state.level?.let { abs(it - command.level) < LEVEL_TOLERANCE } ?: true)
            is Command.SetColorTemp -> state.colorTempK?.let { abs(it - command.kelvin) <= KELVIN_TOLERANCE } ?: true
            else -> true
        }

        /** [state] as it will be once [command] takes. */
        fun applied(command: Command, state: DeviceState): DeviceState = when (command) {
            is Command.SetPower -> state.copy(on = command.on)
            is Command.SetLevel -> state.copy(on = command.level > 0f, level = command.level)
            is Command.SetColorTemp -> state.copy(colorTempK = command.kelvin)
            else -> state
        }

        /** Commands that decide the same thing: a later one replaces an earlier one. Power and brightness go together. */
        private fun aspect(command: Command): Int = when (command) {
            is Command.SetColorTemp -> 1
            else -> 0
        }

        /** The commands this tracks. Others (scenes, the TV) are sent as before. */
        fun isTracked(command: Command): Boolean = command is Command.SetPower || command is Command.SetLevel || command is Command.SetColorTemp
    }
}

/**
 * Sends light commands for the touch UI and keeps [LightRequestState] up to date: from the lights' reports,
 * when a command fails, and when it isn't confirmed within [confirmMillis]. A failure is shown for
 * [failureMillis], or until a later command, a retry or a late report clears it.
 */
class LightRequests(
    private val scope: CoroutineScope,
    private val reported: StateFlow<List<Device>>,
    private val confirmMillis: Long = CONFIRM_MILLIS,
    private val failureMillis: Long = FAILURE_SHOWN_MILLIS,
    private val execute: suspend (String, Command) -> Unit,
) {
    private val _state = MutableStateFlow(LightRequestState())
    val state: StateFlow<LightRequestState> = _state.asStateFlow()

    private val _devices = MutableStateFlow(reported.value)
    /** Devices as Home shows them: what each light reported, with what the user just asked for laid over it. */
    val devices: StateFlow<List<Device>> = _devices.asStateFlow()

    private val _failed = MutableSharedFlow<LightFailure>(extraBufferCapacity = 8)
    /** Each failure once, as it happens, for a message where no card shows it. */
    val failed: SharedFlow<LightFailure> = _failed.asSharedFlow()

    private var nextId = 1L

    init {
        scope.launch { reported.collect { set(_state.value.reported(it), it) } }
    }

    private fun set(state: LightRequestState, devices: List<Device> = reported.value) {
        _state.value = state
        _devices.value = state.overlay(devices)
    }

    /** Sends [command] to [target], which changes [lights]; [label] names them in a message ("Kitchen"). */
    fun send(target: String, command: Command, lights: Collection<String>, label: String) {
        val id = nextId++
        set(_state.value.sent(LightSend(id, target, command, lights.toSet(), label), reported.value))
        scope.launch {
            val timeout = launch {
                delay(confirmMillis)
                fail(id)
            }
            try {
                execute(target, command)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                timeout.cancel()
                fail(id)
            }
        }
    }

    /** Sends each of [failures] again, exactly as it was sent the first time. */
    fun retry(failures: List<LightFailure>) {
        for (f in failures) send(f.target, f.command, f.lights, f.label)
    }

    private fun fail(id: Long) {
        val next = _state.value.failed(id)
        // Already confirmed, replaced or failed: nothing to show.
        if (next === _state.value) return
        val failure = next.failures.first { it.id == id }
        set(next)
        _failed.tryEmit(failure)
        scope.launch {
            delay(failureMillis)
            set(_state.value.cleared(id))
        }
    }

    companion object {
        /** A Casambi light normally reports within a second; after this long the command is taken not to have worked. */
        const val CONFIRM_MILLIS = 5_000L

        /** How long "Didn't respond · Retry" stays on a card unless something clears it first. */
        const val FAILURE_SHOWN_MILLIS = 20_000L
    }
}
