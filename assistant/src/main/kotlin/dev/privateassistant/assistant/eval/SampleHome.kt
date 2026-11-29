package dev.privateassistant.assistant.eval

import dev.privateassistant.core.Capability
import dev.privateassistant.core.Device
import dev.privateassistant.core.DeviceKind
import dev.privateassistant.core.DeviceState
import kotlinx.coroutines.runBlocking

/** A made-up home for running the evaluation without hardware: `./gradlew :assistant:eval`. */
object SampleHome {
    private val full = setOf(Capability.ON_OFF, Capability.DIM, Capability.COLOR_TEMP, Capability.COLOR)
    private val white = setOf(Capability.ON_OFF, Capability.DIM, Capability.COLOR_TEMP)
    private val dim = setOf(Capability.ON_OFF, Capability.DIM)

    private fun light(n: Int, name: String, room: String, caps: Set<Capability>, on: Boolean = false) =
        Device(
            "casambi:unit:$n", name, DeviceKind.LIGHT, caps,
            DeviceState(on = on, level = if (on) 0.8f else 0f, colorTempK = if (Capability.COLOR_TEMP in caps) 3000 else null),
            room = room, colorTempRangeK = 2200..6000,
        )

    val devices: List<Device> = listOf(
        light(1, "Kitchen Island", "Kitchen", full, on = true),
        light(2, "Kitchen Ceiling", "Kitchen", white),
        light(3, "Floor Lamp", "Living Room", full),
        light(4, "Sofa Spots", "Living Room", white, on = true),
        light(5, "Dining Pendant", "Dining Room", white),
        light(6, "Bedside Lamp", "Bedroom", full),
        light(7, "Wardrobe", "Bedroom", dim),
        light(8, "Hallway", "Hall", dim),
        Device("casambi:group:1", "Downstairs", DeviceKind.LIGHT_GROUP, full, memberIds = (1..5).map { "casambi:unit:$it" }),
        Device("casambi:group:2", "Upstairs", DeviceKind.LIGHT_GROUP, full, memberIds = (6..7).map { "casambi:unit:$it" }),
        Device("casambi:scene:1", "Movie Night", DeviceKind.SCENE, setOf(Capability.ACTIVATE)),
        Device("casambi:scene:2", "Dinner", DeviceKind.SCENE, setOf(Capability.ACTIVATE)),
        Device("casambi:scene:3", "Relax", DeviceKind.SCENE, setOf(Capability.ACTIVATE)),
        Device(
            "androidtv:main", "TV", DeviceKind.TV,
            // As the household's Android TV box reports itself (TvController): it takes text, so `search_tv` can type.
            setOf(Capability.ON_OFF, Capability.MEDIA_REMOTE, Capability.VOLUME, Capability.APP_LAUNCH, Capability.TEXT_INPUT),
            DeviceState(on = true, currentApp = "Netflix", volume = 0.3f),
        ),
    )

    @JvmStatic
    fun main(args: Array<String>) {
        val cases = EvalSuite.build(EvalSuite.loadTemplates(), devices)
        val report = runBlocking { EvalRunner(devices).run(cases) }
        println(report.toText())
    }
}
