package dev.privateassistant.app.drivers

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import dev.privateassistant.app.data.FileKeyValueStore
import dev.privateassistant.app.data.SettingsStore
import dev.privateassistant.casambi.CasambiClient
import dev.privateassistant.casambi.CasambiAdvertisementParser
import dev.privateassistant.casambi.CasambiConfig
import dev.privateassistant.casambi.CasambiConnectionState
import dev.privateassistant.casambi.CasambiException
import dev.privateassistant.casambi.CasambiNetworkInfo
import dev.privateassistant.casambi.CasambiStore
import dev.privateassistant.casambi.CasambiTarget
import dev.privateassistant.casambi.CasambiUnit
import dev.privateassistant.casambi.CloudUnreachableException
import dev.privateassistant.casambi.NetworkNotFoundException
import dev.privateassistant.casambi.Rgb
import dev.privateassistant.casambi.WrongPasswordException
import dev.privateassistant.core.Capability
import dev.privateassistant.core.Command
import dev.privateassistant.core.CommandException
import dev.privateassistant.core.Device
import dev.privateassistant.core.DeviceDriver
import dev.privateassistant.core.DeviceKind
import dev.privateassistant.core.DeviceState
import dev.privateassistant.core.DriverStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.IOException
import kotlin.math.roundToInt

data class FoundNetwork(val name: String, val address: String, val rssi: Int)

/**
 * Adapts the Casambi Bluetooth client to the home model: scanning, first-time
 * setup, keeping the connection alive, and translating commands and state.
 */
class CasambiController(
    private val context: Context,
    store: FileKeyValueStore,
    private val settings: SettingsStore,
    private val scope: CoroutineScope,
) : DeviceDriver {
    override val id = "casambi"

    private val client = CasambiClient(
        transport = AndroidBleTransport(context.applicationContext),
        store = object : CasambiStore {
            override fun get(key: String): String? = store.get(key)
            override fun put(key: String, value: String) = store.put(key, value)
            override fun remove(key: String) = store.put(key, null)
        },
        config = CasambiConfig(deviceName = "Home tablet", logger = { Log.d(TAG, it) }),
    )

    private val _devices = MutableStateFlow<List<Device>>(emptyList())
    private val _status = MutableStateFlow(DriverStatus.NOT_CONFIGURED)
    private val _error = MutableStateFlow<String?>(null)
    private val _found = MutableStateFlow<List<FoundNetwork>>(emptyList())
    private val _scanning = MutableStateFlow(false)

    override val devices: StateFlow<List<Device>> = _devices.asStateFlow()
    override val status: StateFlow<DriverStatus> = _status.asStateFlow()
    val error: StateFlow<String?> = _error.asStateFlow()
    val found: StateFlow<List<FoundNetwork>> = _found.asStateFlow()
    val scanning: StateFlow<Boolean> = _scanning.asStateFlow()

    private var loop: Job? = null
    private var scanCallback: ScanCallback? = null
    private var scanTimeout: Job? = null

    init {
        scope.launch {
            combine(client.units, client.network) { units, network -> toDevices(units, network) }.collect { _devices.value = it }
        }
    }

    fun hasPermission(): Boolean =
        context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED &&
            context.checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED

    /** Connects to the configured network and keeps reconnecting. Safe to call repeatedly. */
    @Synchronized
    fun start() {
        val address = settings.value.casambiAddress
        if (address == null) {
            _status.value = DriverStatus.NOT_CONFIGURED
            // Nothing set up yet: look for networks straight away so setup is one tap.
            startScan()
            return
        }
        if (loop?.isActive == true) return
        if (!hasPermission()) {
            _status.value = DriverStatus.ERROR
            _error.value = "Bluetooth permission is needed."
            return
        }
        loop = scope.launch {
            if (!runCatching { client.loadCached(address) }.getOrDefault(false)) {
                _status.value = DriverStatus.ERROR
                _error.value = "The saved network is incomplete. Remove it and add it again."
                return@launch
            }
            var backoff = 3_000L
            while (true) {
                _status.value = DriverStatus.CONNECTING
                try {
                    client.connect()
                    _status.value = DriverStatus.CONNECTED
                    _error.value = null
                    backoff = 3_000L
                    client.connectionState.first { it == CasambiConnectionState.DISCONNECTED }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Casambi connection failed", e)
                    _error.value = describe(e)
                }
                _status.value = DriverStatus.DISCONNECTED
                delay(backoff)
                backoff = (backoff * 2).coerceAtMost(60_000L)
            }
        }
    }

    fun reconnect() {
        scope.launch {
            stopLoop()
            start()
        }
    }

    private suspend fun stopLoop() {
        loop?.cancel()
        loop = null
        runCatching { client.disconnect() }
    }

    fun forget() {
        val address = settings.value.casambiAddress
        settings.update { it.copy(casambiAddress = null, casambiName = null) }
        scope.launch {
            stopLoop()
            if (address != null) runCatching { client.forget(address) }
            _error.value = null
            _status.value = DriverStatus.NOT_CONFIGURED
            startScan()
        }
    }

    /**
     * Adds a network: fetches its configuration and keys from Casambi's cloud
     * (the one step that needs internet), then connects over Bluetooth.
     * Returns an error message, or null on success.
     */
    suspend fun setup(address: String, name: String, password: String): String? {
        stopScan()
        stopLoop()
        return try {
            val info = client.setup(address, password)
            settings.update { it.copy(casambiAddress = address, casambiName = info.name.ifBlank { name }) }
            start()
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Casambi setup failed", e)
            describe(e)
        }
    }

    private fun describe(e: Throwable): String = when (e) {
        is WrongPasswordException -> "Wrong network password."
        is NetworkNotFoundException -> "Casambi doesn't know this network. Check its sharing settings in the Casambi app."
        is CloudUnreachableException -> "Couldn't reach Casambi's servers. Internet is needed the first time."
        is CasambiException -> e.message ?: "The lights didn't respond."
        is IOException -> e.message ?: "Bluetooth problem."
        else -> e.message ?: e.javaClass.simpleName
    }

    // ---- model mapping ------------------------------------------------------

    private fun toDevices(units: List<CasambiUnit>, network: CasambiNetworkInfo?): List<Device> {
        val groups = network?.groups.orEmpty()
        val byId = units.associateBy { it.id }
        val out = ArrayList<Device>()
        for (unit in units) {
            val room = groups.firstOrNull { unit.id in it.unitIds }?.name
            out += Device(
                "$id:unit:${unit.id}", unit.name, DeviceKind.LIGHT, capabilities(unit),
                DeviceState(
                    online = unit.online,
                    on = unit.isOn,
                    level = unit.state?.dimmer?.let { it / 255f },
                    colorTempK = unit.state?.temperature,
                    rgb = unit.state?.rgb?.let { (it.r shl 16) or (it.g shl 8) or it.b },
                ),
                room = room,
                colorTempRangeK = range(unit),
            )
        }
        for (group in groups) {
            val members = group.unitIds.mapNotNull { byId[it] }
            if (members.isEmpty()) continue
            val lit = members.filter { it.isOn }
            out += Device(
                "$id:group:${group.id}", group.name, DeviceKind.LIGHT_GROUP,
                members.flatMap { capabilities(it) }.toSet(),
                DeviceState(
                    online = members.any { it.online },
                    on = lit.isNotEmpty(),
                    level = lit.mapNotNull { it.state?.dimmer }.takeIf { it.isNotEmpty() }?.average()?.let { (it / 255).toFloat() },
                ),
                room = group.name,
                memberIds = members.map { "$id:unit:${it.id}" },
            )
        }
        for (scene in network?.scenes.orEmpty()) {
            out += Device("$id:scene:${scene.id}", scene.name, DeviceKind.SCENE, setOf(Capability.ACTIVATE))
        }
        return out
    }

    private fun capabilities(unit: CasambiUnit): Set<Capability> = buildSet {
        add(Capability.ON_OFF)
        if (unit.supportsDimmer) add(Capability.DIM)
        if (unit.supportsColorTemperature) add(Capability.COLOR_TEMP)
        if (unit.supportsRgb) add(Capability.COLOR)
    }

    private fun range(unit: CasambiUnit): IntRange? {
        val min = unit.minColorTemperature ?: return null
        val max = unit.maxColorTemperature ?: return null
        return if (max > min) min..max else null
    }

    override suspend fun execute(deviceId: String, command: Command) {
        if (client.connectionState.value != CasambiConnectionState.CONNECTED) throw CommandException("The lights aren't reachable right now.")
        val parts = deviceId.split(':')
        val number = parts.getOrNull(2)?.toIntOrNull() ?: throw CommandException("Unknown light $deviceId")
        val device = _devices.value.firstOrNull { it.id == deviceId }
        try {
            if (parts[1] == "scene") {
                if (command is Command.Activate) client.activateScene(number) else throw CommandException("A scene can only be activated.")
                return
            }
            val target: CasambiTarget = if (parts[1] == "group") CasambiTarget.Group(number) else CasambiTarget.Unit(number)
            when (command) {
                is Command.SetPower -> if (command.on) client.turnOn(target) else client.turnOff(target)
                Command.Toggle -> if (device?.state?.on == true) client.turnOff(target) else client.turnOn(target)
                is Command.SetLevel -> client.setLevel(target, (command.level.coerceIn(0f, 1f) * 255).roundToInt())
                is Command.AdjustLevel -> {
                    val current = if (device?.state?.on == true) device.state.level ?: 1f else 0f
                    // Never dim all the way to off by accident; "off" is its own command.
                    val next = (current + command.delta).coerceIn(0.05f, 1f)
                    client.setLevel(target, (next * 255).roundToInt())
                }
                is Command.SetColorTemp -> {
                    val kelvin = device?.colorTempRangeK?.let { command.kelvin.coerceIn(it.first, it.last) } ?: command.kelvin
                    client.setColorTemperature(target, kelvin)
                }
                is Command.SetColor -> client.setRgb(target, Rgb((command.rgb shr 16) and 0xFF, (command.rgb shr 8) and 0xFF, command.rgb and 0xFF))
                else -> throw CommandException("Lights can't do that.")
            }
        } catch (e: CasambiException) {
            throw CommandException("The lights didn't respond.", e)
        } catch (e: IOException) {
            throw CommandException("The lights didn't respond.", e)
        }
    }

    // ---- scanning -----------------------------------------------------------

    @SuppressLint("MissingPermission")
    @Synchronized
    fun startScan() {
        if (scanCallback != null || !hasPermission()) return
        val scanner = context.getSystemService(BluetoothManager::class.java)?.adapter?.bluetoothLeScanner ?: run {
            _error.value = "Bluetooth is turned off."
            return
        }
        _found.value = emptyList()
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val record = result.scanRecord ?: return
                val manufacturer = HashMap<Int, ByteArray>()
                record.manufacturerSpecificData?.let { data -> for (i in 0 until data.size()) manufacturer[data.keyAt(i)] = data.valueAt(i) }
                val network = CasambiAdvertisementParser.parse(
                    result.device.address, manufacturer, record.serviceUuids.orEmpty().map { it.uuid }, record.deviceName, result.rssi,
                ) ?: return
                val entry = FoundNetwork(network.name ?: "Casambi network", network.address, result.rssi)
                _found.update { list -> (list.filterNot { it.address == entry.address } + entry).sortedByDescending { it.rssi } }
            }

            override fun onScanFailed(errorCode: Int) {
                scanCallback = null
                scanTimeout?.cancel()
                _scanning.value = false
            }
        }
        runCatching {
            scanner.startScan(null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), callback)
        }.onSuccess {
            scanCallback = callback
            _scanning.value = true
            // Scanning costs battery and radio time; stop by itself and let the user ask again.
            scanTimeout?.cancel()
            scanTimeout = scope.launch {
                delay(SCAN_MILLIS)
                stopScan()
            }
        }
    }

    @SuppressLint("MissingPermission")
    @Synchronized
    fun stopScan() {
        val callback = scanCallback ?: return
        scanCallback = null
        scanTimeout?.cancel()
        _scanning.value = false
        runCatching { context.getSystemService(BluetoothManager::class.java)?.adapter?.bluetoothLeScanner?.stopScan(callback) }
    }

    companion object {
        private const val TAG = "Casambi"
        private const val SCAN_MILLIS = 60_000L
    }
}
