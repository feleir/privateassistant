package dev.privateassistant.app.drivers

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Resources
import android.os.SystemClock
import android.util.Log
import dev.privateassistant.app.AppClock
import dev.privateassistant.app.R
import dev.privateassistant.app.data.FileKeyValueStore
import dev.privateassistant.app.data.SettingsStore
import dev.privateassistant.casambi.AuthenticationFailedException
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
import dev.privateassistant.core.i18n.Say
import dev.privateassistant.core.Device
import dev.privateassistant.core.DeviceDriver
import dev.privateassistant.core.DeviceKind
import dev.privateassistant.core.DeviceState
import dev.privateassistant.core.DriverStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt

data class FoundNetwork(val name: String, val address: String, val rssi: Int) {
    /**
     * What the setup screen shows. The advertised Bluetooth name is not the network's name in the
     * Casambi app (that is only known after the password), so lights of different networks can
     * advertise the same one. Then the label adds the signal and the address's last four digits,
     * which stay the same while the list re-sorts by signal.
     */
    fun label(all: List<FoundNetwork>, resources: Resources): String {
        if (all.count { it.name == name } < 2) return name
        val signal = when {
            rssi >= -65 -> R.string.casambi_signal_strong
            rssi >= -80 -> R.string.casambi_signal_medium
            else -> R.string.casambi_signal_weak
        }
        return resources.getString(signal, name, address.filter { it != ':' }.takeLast(4))
    }
}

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

    private val transport = AndroidBleTransport(context.applicationContext)
    private val client = CasambiClient(
        transport = transport,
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

    private val _switchPresses = MutableSharedFlow<SwitchPress>(extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private val _recentSwitchPresses = MutableStateFlow<List<SwitchPress>>(emptyList())

    /** Wall-switch button events as they arrive (not replayed). Evolution networks only. See [SwitchPress] for the actions. */
    val switchPresses: SharedFlow<SwitchPress> = _switchPresses.asSharedFlow()

    /** The last [RECENT_PRESSES] switch events, newest first. Cleared when the network is removed. */
    val recentSwitchPresses: StateFlow<List<SwitchPress>> = _recentSwitchPresses.asStateFlow()

    private var loop: Job? = null
    private var scanCallback: ScanCallback? = null
    private var scanTimeout: Job? = null

    /** Casambi nodes heard by any scan, by address. Feeds the choice of node to connect through. */
    private val seen = ConcurrentHashMap<String, SeenNode>()

    /** Nodes not in the network's configuration that turned out to be ours (authenticated successfully). */
    private val learned = ConcurrentHashMap.newKeySet<String>()

    /** Nodes not in the network's configuration that refused our key: another network's, not tried again. */
    private val rejected = ConcurrentHashMap.newKeySet<String>()
    private val scanLimiter = ScanStartLimiter { SystemClock.elapsedRealtime() }

    init {
        scope.launch {
            combine(client.units, client.network) { units, network -> toDevices(units, network) }.collect { _devices.value = it }
        }
        scope.launch {
            client.switchEvents.collect { event ->
                val name = client.units.value.firstOrNull { it.id == event.unitId }?.name
                val press = SwitchPress.from(event, name, AppClock.millis())
                _recentSwitchPresses.update { (listOf(press) + it).take(RECENT_PRESSES) }
                _switchPresses.emit(press)
            }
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
            _error.value = context.getString(R.string.casambi_permission_needed)
            return
        }
        loop = scope.launch {
            if (!runCatching { client.loadCached(address) }.getOrDefault(false)) {
                _status.value = DriverStatus.ERROR
                _error.value = context.getString(R.string.casambi_saved_incomplete)
                return@launch
            }
            var backoff = 3_000L
            while (true) {
                _status.value = DriverStatus.CONNECTING
                try {
                    connectThroughNearestNode(address)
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

    /**
     * Android connects to a node with a random address reliably only right after it was seen in a
     * scan. So each attempt first listens briefly for Casambi nodes, then connects through the
     * strongest node of this network (any node can act as the gateway), trying a few in turn.
     */
    private suspend fun connectThroughNearestNode(savedAddress: String) {
        scanForNodes()
        val members = CasambiNodePicker.networkAddresses(savedAddress, client.units.value.map { it.address }, learned)
        val candidates = CasambiNodePicker.candidates(seen.values, members, savedAddress, SystemClock.elapsedRealtime(), rejected = rejected)
        var failure: Exception? = null
        var failureFromMember = false
        for (candidate in candidates) {
            val member = candidate in members
            try {
                client.connect(candidate)
                if (!member) learned += candidate
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.d(TAG, "Connecting through ${if (member) "a node of the network" else "an unknown node"} failed: ${e.message}")
                // A node that failed is tried last next time.
                seen.remove(candidate)
                if (!member && e is AuthenticationFailedException) rejected += candidate
                // Keep the most telling error: one of our own nodes over a stranger, and a wrong
                // key over a node out of range.
                val better = when {
                    failure == null -> true
                    member != failureFromMember -> member
                    else -> e is CasambiException
                }
                if (better) {
                    failure = e
                    failureFromMember = member
                }
            }
        }
        throw failure ?: IOException(context.getString(R.string.casambi_none_nearby))
    }

    /**
     * Listens for Casambi nodes for a few seconds (less once one of ours is heard). Uses the
     * setup scan's results instead if that is running, and never starts scans faster than Android
     * allows.
     */
    @SuppressLint("MissingPermission")
    private suspend fun scanForNodes() {
        if (scanCallback != null) {
            delay(RECONNECT_SCAN_MS)
            return
        }
        val scanner = context.getSystemService(BluetoothManager::class.java)?.adapter?.takeIf { it.isEnabled }?.bluetoothLeScanner ?: return
        while (true) {
            val wait = scanLimiter.tryStart()
            if (wait == 0L) break
            delay(wait)
        }
        val heardOurs = kotlinx.coroutines.CompletableDeferred<Unit>()
        val members = CasambiNodePicker.networkAddresses(settings.value.casambiAddress, client.units.value.map { it.address }, learned)
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val (node, _) = record(result) ?: return
                if (node.address in members) heardOurs.complete(Unit)
            }

            override fun onScanFailed(errorCode: Int) {
                Log.w(TAG, "Reconnect scan failed: $errorCode")
                heardOurs.complete(Unit)
            }
        }
        val started = runCatching { scanner.startScan(scanFilters(), scanSettings(), callback) }.isSuccess
        if (!started) return
        try {
            kotlinx.coroutines.withTimeoutOrNull(RECONNECT_SCAN_MS) {
                heardOurs.await()
                // A moment longer so a stronger node of ours can be heard too.
                delay(RECONNECT_SCAN_SETTLE_MS)
            }
        } finally {
            runCatching { scanner.stopScan(callback) }
        }
    }

    /** Filters on Casambi's manufacturer id, so the scan also works with the screen off. */
    private fun scanFilters(): List<ScanFilter> =
        listOf(ScanFilter.Builder().setManufacturerData(CasambiAdvertisementParser.CASAMBI_MANUFACTURER_ID, ByteArray(0)).build())

    private fun scanSettings(): ScanSettings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()

    /** Parses a scan result; remembers Casambi network nodes for connecting. Returns the node and its advertised name. */
    private fun record(result: ScanResult): Pair<SeenNode, String?>? {
        val scanRecord = result.scanRecord ?: return null
        val manufacturer = HashMap<Int, ByteArray>()
        scanRecord.manufacturerSpecificData?.let { data -> for (i in 0 until data.size()) manufacturer[data.keyAt(i)] = data.valueAt(i) }
        val network = CasambiAdvertisementParser.parse(
            result.device.address, manufacturer, scanRecord.serviceUuids.orEmpty().map { it.uuid }, scanRecord.deviceName, result.rssi,
        ) ?: return null
        transport.rememberDevice(result.device)
        val node = SeenNode(network.address, result.rssi, SystemClock.elapsedRealtime())
        seen[node.address] = node
        return node to network.name
    }

    fun reconnect() {
        scope.launch {
            stopLoop()
            start()
        }
    }

    private suspend fun stopLoop() {
        loop?.cancelAndJoin()
        loop = null
        runCatching { client.disconnect() }
    }

    /** Removes the network: its lights, groups, scenes and switch events disappear at once. */
    fun forget() {
        val address = settings.value.casambiAddress
        settings.update { it.copy(casambiAddress = null, casambiName = null) }
        scope.launch {
            stopLoop()
            if (address != null) runCatching { client.forget(address) }.onFailure { Log.w(TAG, "Forgetting the network failed", it) }
            // The client unloads the network; clear here too so nothing lingers if that failed.
            _devices.value = emptyList()
            _recentSwitchPresses.value = emptyList()
            seen.clear()
            learned.clear()
            rejected.clear()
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
        // What was learned about other nodes holds for the previous network only.
        learned.clear()
        rejected.clear()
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

    /** What setup shows when adding the network failed. */
    private fun describe(e: Throwable): String = when (e) {
        is WrongPasswordException -> context.getString(R.string.casambi_wrong_password)
        is NetworkNotFoundException -> context.getString(R.string.casambi_network_unknown)
        is CloudUnreachableException -> context.getString(R.string.casambi_cloud_unreachable)
        is CasambiException -> e.message ?: context.getString(R.string.casambi_no_response)
        is IOException -> e.message ?: context.getString(R.string.casambi_bluetooth_problem)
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

    // i18n 0.4: spoken. The CommandException messages below are the lights tool's result, said by the assistant (and shown
    // after a tap); they move to the replies catalogue with the other driver errors.
    override suspend fun execute(deviceId: String, command: Command) {
        if (client.connectionState.value != CasambiConnectionState.CONNECTED) throw CommandException(Say.Driver.lightsUnreachable())
        val parts = deviceId.split(':')
        val number = parts.getOrNull(2)?.toIntOrNull() ?: throw CommandException(Say.Driver.unknownLight(deviceId))
        val device = _devices.value.firstOrNull { it.id == deviceId }
        try {
            if (parts[1] == "scene") {
                if (command is Command.Activate) client.activateScene(number) else throw CommandException(Say.Driver.sceneOnly())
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
                else -> throw CommandException(Say.Driver.lightsCant())
            }
        } catch (e: CasambiException) {
            throw CommandException(Say.Driver.lightsNoResponse(), e)
        } catch (e: IOException) {
            throw CommandException(Say.Driver.lightsNoResponse(), e)
        }
    }

    // ---- scanning -----------------------------------------------------------

    @SuppressLint("MissingPermission")
    @Synchronized
    fun startScan() {
        if (scanCallback != null || !hasPermission()) return
        val scanner = context.getSystemService(BluetoothManager::class.java)?.adapter?.bluetoothLeScanner ?: run {
            _error.value = context.getString(R.string.casambi_bluetooth_off)
            return
        }
        _found.value = emptyList()
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val (node, name) = record(result) ?: return
                val entry = FoundNetwork(name ?: context.getString(R.string.casambi_network_default), node.address, result.rssi)
                _found.update { list -> (list.filterNot { it.address == entry.address } + entry).sortedByDescending { it.rssi } }
            }

            override fun onScanFailed(errorCode: Int) {
                scanCallback = null
                scanTimeout?.cancel()
                _scanning.value = false
            }
        }
        // The user asked for it, so it is not delayed; it still counts towards Android's limit.
        scanLimiter.tryStart()
        runCatching {
            scanner.startScan(scanFilters(), scanSettings(), callback)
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
        private const val RECONNECT_SCAN_MS = 4_000L
        private const val RECONNECT_SCAN_SETTLE_MS = 800L
        const val RECENT_PRESSES = 20
    }
}
