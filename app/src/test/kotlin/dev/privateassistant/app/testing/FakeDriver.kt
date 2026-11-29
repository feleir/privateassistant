package dev.privateassistant.app.testing

import dev.privateassistant.core.Command
import dev.privateassistant.core.CommandException
import dev.privateassistant.core.Device
import dev.privateassistant.core.DeviceDriver
import dev.privateassistant.core.DriverStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/**
 * The driver the JVM tests add to the home in place of Casambi or the TV: it holds [devices] in memory and reaches
 * nothing, so no light command ever leaves a test. Connected from the start; a test sets [status] and [devices] itself
 * to show other states.
 *
 * Every command is kept in [log], in order. By default a command changes nothing; with [applies] a light does what it
 * is told (on or off, a level, a white), as the real lights would report it, and a command to a group changes its
 * members. [failing] and [ignoring] stand for lights that do not take a command.
 *
 * @param id the driver's id, which the devices' ids start with (`casambi:unit:1`).
 */
class FakeDriver(
    override val id: String,
    devices: List<Device>,
    private val applies: Boolean = false,
) : DeviceDriver {
    override val devices = MutableStateFlow(devices)
    override val status = MutableStateFlow(DriverStatus.CONNECTED)

    /** Every command received: the device it was for and the command, in the order they came. */
    val log = ArrayList<Pair<String, Command>>()

    /** Devices whose commands fail at once, as a Bluetooth write that isn't acknowledged does. */
    val failing = mutableSetOf<String>()

    /** Devices that take a command without ever reporting the result. */
    val ignoring = mutableSetOf<String>()

    override suspend fun execute(deviceId: String, command: Command) {
        log += deviceId to command
        if (deviceId in failing) throw CommandException("The lights didn't respond.")
        if (!applies || deviceId in ignoring) return
        devices.update { all ->
            val target = all.firstOrNull { it.id == deviceId } ?: return@update all
            val ids = if (target.memberIds.isNotEmpty()) target.memberIds.toSet() else setOf(deviceId)
            all.map { d ->
                if (d.id !in ids) d else when (command) {
                    is Command.SetPower -> d.copy(state = d.state.copy(on = command.on))
                    is Command.SetLevel -> d.copy(state = d.state.copy(on = command.level > 0f, level = command.level))
                    is Command.SetColorTemp -> d.copy(state = d.state.copy(colorTempK = command.kelvin))
                    else -> d
                }
            }
        }
    }
}
