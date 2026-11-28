package dev.privateassistant.assistant

import dev.privateassistant.core.Capability
import dev.privateassistant.core.Command
import dev.privateassistant.core.Device
import dev.privateassistant.core.DeviceDriver
import dev.privateassistant.core.DeviceKind
import dev.privateassistant.core.DeviceState
import dev.privateassistant.core.DriverStatus
import kotlinx.coroutines.flow.MutableStateFlow

class FakeDriver(override val id: String, initial: List<Device>) : DeviceDriver {
    override val devices = MutableStateFlow(initial)
    override val status = MutableStateFlow(DriverStatus.CONNECTED)
    val log = ArrayList<Pair<String, Command>>()

    override suspend fun execute(deviceId: String, command: Command) {
        log += deviceId to command
    }
}

private val FULL = setOf(Capability.ON_OFF, Capability.DIM, Capability.COLOR_TEMP, Capability.COLOR)
private val DIM = setOf(Capability.ON_OFF, Capability.DIM)

fun sampleLights() = listOf(
    Device("casambi:unit:1", "Kitchen Island", DeviceKind.LIGHT, FULL, DeviceState(on = true, level = 0.8f), room = "Kitchen"),
    Device("casambi:unit:2", "Kitchen Ceiling", DeviceKind.LIGHT, DIM, DeviceState(on = false, level = 0f), room = "Kitchen"),
    Device("casambi:unit:3", "Floor Lamp", DeviceKind.LIGHT, FULL, DeviceState(on = false), room = "Living Room"),
    Device("casambi:unit:4", "Sofa Spots", DeviceKind.LIGHT, DIM, DeviceState(on = false), room = "Living Room"),
    Device("casambi:unit:5", "Bedroom", DeviceKind.LIGHT, DIM, DeviceState(on = false)),
    Device("casambi:group:1", "Kitchen", DeviceKind.LIGHT_GROUP, FULL, room = "Kitchen"),
    Device("casambi:scene:1", "Movie Time", DeviceKind.SCENE, setOf(Capability.ACTIVATE)),
    Device("casambi:scene:2", "Relax", DeviceKind.SCENE, setOf(Capability.ACTIVATE)),
)

fun sampleTv(on: Boolean? = true) = listOf(
    Device(
        "androidtv:main", "TV", DeviceKind.TV,
        setOf(Capability.ON_OFF, Capability.MEDIA_REMOTE, Capability.VOLUME, Capability.APP_LAUNCH),
        DeviceState(on = on, currentApp = "Netflix"),
    ),
)

/** The trained command model from nlu/assets, loaded once for all tests. */
val commandModel: ModelUnderstanding by lazy { checkNotNull(ModelUnderstanding.shared()) { "command model files not found" } }

/** The intent table shipped next to the model. */
val shippedTable: IntentTable by lazy {
    IntentTable.parse(java.io.File(checkNotNull(ModelUnderstanding.findModelDir()) { "nlu/assets/nlu/en not found" }, "intents.json").readText())
}

/** An [Understanding] that returns scripted readings, with the shipped intent table. */
class FakeUnderstanding(private val readings: Map<String, Reading>) : Understanding {
    override val table: IntentTable get() = shippedTable
    override fun read(utterance: String): Reading? = readings[utterance]
}
