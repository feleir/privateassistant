package dev.privateassistant.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

// The skeleton light driver that docs/LIGHT-PROVIDERS.md points to ("Adding a provider today"). It is compiled and run
// here so the guide keeps matching the real interfaces (DeviceDriver, Device, Capability, DeviceState, Command, Home). Keep the two in step.

/** What the driver needs from the light system's own client. A real provider puts this in its own JVM module. */
interface ExampleBridge {
    suspend fun connect()
    suspend fun lights(): List<BridgeLight>
    suspend fun scenes(): List<BridgeScene>
    suspend fun setOn(lightId: String, on: Boolean)
    /** 1-100; a level above zero also switches the light on, as [Command.SetLevel] requires. */
    suspend fun setBrightness(lightId: String, percent: Int)
    suspend fun setKelvin(lightId: String, kelvin: Int)
    suspend fun setRgb(lightId: String, rgb: Int)
    suspend fun activate(sceneId: String)
    /** A light's new state whenever it changes, from this tablet, the system's own app or a wall switch. Ends when the link drops. */
    val changes: Flow<BridgeLight>
}

data class BridgeLight(
    val id: String, val name: String, val room: String?, val reachable: Boolean,
    val on: Boolean, val brightness: Int?, val kelvin: Int?,
    val dimmable: Boolean, val tunableWhite: Boolean, val color: Boolean,
)

data class BridgeScene(val id: String, val name: String)

/** Adapts [ExampleBridge] to the home model. Device ids are `example:light:<id>` and `example:scene:<id>`. */
class ExampleLightDriver(private val bridge: ExampleBridge, private val scope: CoroutineScope) : DeviceDriver {
    override val id = "example"

    private val _devices = MutableStateFlow<List<Device>>(emptyList())
    private val _status = MutableStateFlow(DriverStatus.NOT_CONFIGURED)
    override val devices: StateFlow<List<Device>> = _devices.asStateFlow()
    override val status: StateFlow<DriverStatus> = _status.asStateFlow()

    private var loop: Job? = null

    /** Connects and keeps reconnecting. No I/O in the constructor: AppGraph builds every driver at start. */
    fun start() {
        if (loop?.isActive == true) return
        loop = scope.launch {
            var backoff = 3_000L
            while (isActive) {
                _status.value = DriverStatus.CONNECTING
                try {
                    bridge.connect()
                    val lights = bridge.lights().associateBy { it.id }.toMutableMap()
                    val scenes = bridge.scenes()
                    publish(lights.values, scenes)
                    _status.value = DriverStatus.CONNECTED
                    backoff = 3_000L
                    // State is observed, not assumed: the cards and the assistant show what the system reports.
                    bridge.changes.collect { light ->
                        lights[light.id] = light
                        publish(lights.values, scenes)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Log the type only; never names, addresses or keys (diagnostics are shared).
                }
                _status.value = DriverStatus.DISCONNECTED
                delay(backoff)
                backoff = (backoff * 2).coerceAtMost(60_000L)
            }
        }
    }

    private fun publish(lights: Collection<BridgeLight>, scenes: List<BridgeScene>) {
        _devices.value = lights.map(::toDevice) +
            scenes.map { Device("$id:scene:${it.id}", it.name, DeviceKind.SCENE, setOf(Capability.ACTIVATE)) }
    }

    private fun toDevice(l: BridgeLight) = Device(
        id = "$id:light:${l.id}",
        name = l.name,
        kind = DeviceKind.LIGHT,
        capabilities = buildSet {
            add(Capability.ON_OFF)
            if (l.dimmable) add(Capability.DIM)
            if (l.tunableWhite) add(Capability.COLOR_TEMP)
            if (l.color) add(Capability.COLOR)
        },
        // Levels are 0.0-1.0, colours 0xRRGGBB, white tone in kelvin; null means not known.
        state = DeviceState(online = l.reachable, on = l.on, level = l.brightness?.let { it / 100f }, colorTempK = l.kelvin),
        // The system's own room, if it has one. The owner's rooms (HomeConfig.rooms) override it.
        room = l.room,
        colorTempRangeK = if (l.tunableWhite) 2200..6500 else null,
    )

    override suspend fun execute(deviceId: String, command: Command) {
        // Messages are spoken and shown as they are: short and plain.
        if (_status.value != DriverStatus.CONNECTED) throw CommandException("The lights aren't reachable right now.")
        val device = _devices.value.firstOrNull { it.id == deviceId } ?: throw CommandException("I don't know that light.")
        val (kind, native) = deviceId.removePrefix("$id:").split(':', limit = 2).let { it[0] to it.getOrElse(1) { "" } }
        try {
            when {
                kind == "scene" ->
                    if (command is Command.Activate) bridge.activate(native) else throw CommandException("A scene can only be activated.")
                command is Command.SetPower -> bridge.setOn(native, command.on)
                command is Command.Toggle -> bridge.setOn(native, device.state.on != true)
                command is Command.SetLevel -> bridge.setBrightness(native, (command.level.coerceIn(0f, 1f) * 100).roundToInt())
                command is Command.AdjustLevel -> {
                    val now = if (device.state.on == true) device.state.level ?: 1f else 0f
                    // Never dim all the way to off by accident; "off" is its own command.
                    bridge.setBrightness(native, ((now + command.delta).coerceIn(0.05f, 1f) * 100).roundToInt())
                }
                command is Command.SetColorTemp ->
                    bridge.setKelvin(native, device.colorTempRangeK?.let { command.kelvin.coerceIn(it.first, it.last) } ?: command.kelvin)
                command is Command.SetColor -> bridge.setRgb(native, command.rgb)
                else -> throw CommandException("Lights can't do that.")
            }
        } catch (e: CommandException) {
            throw e
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw CommandException("The lights didn't respond.", e)
        }
    }
}

class ExampleLightDriverTest {
    private class FakeBridge(var lights: List<BridgeLight>, val scenes: List<BridgeScene> = emptyList()) : ExampleBridge {
        val calls = ArrayList<String>()
        override val changes = MutableSharedFlow<BridgeLight>()
        override suspend fun connect() {}
        override suspend fun lights() = lights
        override suspend fun scenes() = scenes
        override suspend fun setOn(lightId: String, on: Boolean) { calls += "on $lightId $on" }
        override suspend fun setBrightness(lightId: String, percent: Int) { calls += "brightness $lightId $percent" }
        override suspend fun setKelvin(lightId: String, kelvin: Int) { calls += "kelvin $lightId $kelvin" }
        override suspend fun setRgb(lightId: String, rgb: Int) { calls += "rgb $lightId $rgb" }
        override suspend fun activate(sceneId: String) { calls += "scene $sceneId" }
    }

    private val desk = BridgeLight("7", "Desk Lamp", "Office", reachable = true, on = false, brightness = 0, kelvin = 3000, dimmable = true, tunableWhite = true, color = false)

    @Test
    fun lightsAndScenesReachHomeAndTheTools() = runTest {
        val bridge = FakeBridge(listOf(desk), listOf(BridgeScene("s1", "Reading")))
        val driver = ExampleLightDriver(bridge, backgroundScope)
        val home = Home(backgroundScope)
        home.addDriver(driver)
        driver.start()
        driver.status.first { it == DriverStatus.CONNECTED }
        home.devices.first { it.size == 2 }

        // The tools find the light by its room and its name, as voice and the touch UI do.
        val dim = LightsTool(home).invoke(jsonArgs("target" to "office", "brightness" to 40))
        assertTrue(dim.ok, dim.message)
        val warm = LightsTool(home).invoke(jsonArgs("target" to "desk lamp", "white" to "warm"))
        assertTrue(warm.ok, warm.message)
        val scene = SceneTool(home).invoke(jsonArgs("scene" to "reading"))
        assertTrue(scene.ok, scene.message)
        assertEquals(listOf("brightness 7 40", "kelvin 7 2700", "scene s1"), bridge.calls)

        // A change the system reports shows in Home without asking.
        bridge.changes.subscriptionCount.first { it > 0 }
        bridge.changes.emit(desk.copy(on = true, brightness = 40))
        home.devices.first { list -> list.any { it.id == "example:light:7" && it.state.on == true && it.state.level == 0.4f } }
    }

    @Test
    fun aCommandWhileDisconnectedFailsWithASpeakableMessage() = runTest {
        val driver = ExampleLightDriver(FakeBridge(listOf(desk)), backgroundScope)
        val error = assertFailsWith<CommandException> { driver.execute("example:light:7", Command.SetPower(true)) }
        assertEquals("The lights aren't reachable right now.", error.message)
    }
}
