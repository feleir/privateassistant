package dev.privateassistant.lights.casambi

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.SystemClock
import android.util.Log
import dev.privateassistant.casambi.AuthenticationFailedException
import dev.privateassistant.casambi.CasambiAdvertisementParser
import dev.privateassistant.casambi.CasambiClient
import dev.privateassistant.casambi.CasambiConnectionState
import dev.privateassistant.casambi.CasambiException
import dev.privateassistant.casambi.CasambiNetworkInfo
import dev.privateassistant.casambi.CasambiTarget
import dev.privateassistant.casambi.CasambiUnit
import dev.privateassistant.casambi.CloudUnreachableException
import dev.privateassistant.casambi.NetworkNotFoundException
import dev.privateassistant.casambi.WrongPasswordException
import dev.privateassistant.lights.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

/**
 * Thin seam over [CasambiClient] so [PhoneCasambiManager] can be tested cleanly without Android BLE.
 */
interface CasambiSession {
    val connectionState: StateFlow<CasambiConnectionState>
    val network: StateFlow<CasambiNetworkInfo?>
    val units: StateFlow<List<CasambiUnit>>

    suspend fun setup(address: String, password: String): CasambiNetworkInfo
    suspend fun loadCached(address: String): Boolean
    suspend fun connect(gatewayAddress: String? = null)
    suspend fun disconnect()
    fun forget(address: String)

    suspend fun turnOn(target: CasambiTarget)
    suspend fun turnOff(target: CasambiTarget)
    suspend fun setLevel(target: CasambiTarget, level: Int)
    suspend fun setColorTemperature(target: CasambiTarget, kelvin: Int)
    suspend fun activateScene(sceneId: Int, level: Int = 0xFF)
}

class RealCasambiSession(private val client: CasambiClient) : CasambiSession {
    override val connectionState: StateFlow<CasambiConnectionState> = client.connectionState
    override val network: StateFlow<CasambiNetworkInfo?> = client.network
    override val units: StateFlow<List<CasambiUnit>> = client.units

    override suspend fun setup(address: String, password: String): CasambiNetworkInfo =
        client.setup(address, password)

    override suspend fun loadCached(address: String): Boolean = client.loadCached(address)
    override suspend fun connect(gatewayAddress: String?) = client.connect(gatewayAddress)
    override suspend fun disconnect() = client.disconnect()
    override fun forget(address: String) = client.forget(address)

    override suspend fun turnOn(target: CasambiTarget) = client.turnOn(target)
    override suspend fun turnOff(target: CasambiTarget) = client.turnOff(target)
    override suspend fun setLevel(target: CasambiTarget, level: Int) = client.setLevel(target, level)
    override suspend fun setColorTemperature(target: CasambiTarget, kelvin: Int) =
        client.setColorTemperature(target, kelvin)

    override suspend fun activateScene(sceneId: Int, level: Int) = client.activateScene(sceneId, level)
}

/** Platform BLE scanning & permission seam used by [PhoneCasambiManager]. */
interface BleScanner {
    fun hasPermission(): Boolean
    fun isBluetoothEnabled(): Boolean
    fun seenNodes(): Collection<SeenNode>
    fun forgetNode(address: String)
    fun clearSeen()
    fun nowElapsedMs(): Long

    /** Brief scan before connecting so Android sees random-address Casambi nodes freshly. */
    suspend fun scanBriefly(members: Set<String>)

    /** Continuous setup scan that reports discovered networks until [stopSetupScan]. */
    fun startSetupScan(
        onFound: (FoundNetwork) -> Unit,
        onError: (String) -> Unit,
        onStopped: () -> Unit,
    ): Boolean

    fun stopSetupScan()
}

@SuppressLint("MissingPermission")
class AndroidBleScanner(
    private val context: Context,
    private val transport: PhoneBleTransport,
    private val scope: CoroutineScope,
) : BleScanner {
    private val seen = ConcurrentHashMap<String, SeenNode>()
    private val limiter = ScanStartLimiter { SystemClock.elapsedRealtime() }
    private var setupCallback: ScanCallback? = null
    private var setupTimeout: Job? = null

    override fun hasPermission(): Boolean =
        context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED &&
            context.checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED

    override fun isBluetoothEnabled(): Boolean =
        context.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true

    override fun seenNodes(): Collection<SeenNode> = seen.values.toList()

    override fun forgetNode(address: String) {
        seen.remove(address)
    }

    override fun clearSeen() {
        seen.clear()
    }

    override fun nowElapsedMs(): Long = SystemClock.elapsedRealtime()

    private fun scanFilters(): List<ScanFilter> = listOf(
        ScanFilter.Builder()
            .setManufacturerData(CasambiAdvertisementParser.CASAMBI_MANUFACTURER_ID, ByteArray(0))
            .build(),
    )

    private fun scanSettings(): ScanSettings =
        ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()

    private fun record(result: ScanResult): Pair<SeenNode, String?>? {
        val scanRecord = result.scanRecord ?: return null
        val manufacturer = HashMap<Int, ByteArray>()
        scanRecord.manufacturerSpecificData?.let { data ->
            for (i in 0 until data.size()) manufacturer[data.keyAt(i)] = data.valueAt(i)
        }
        val parsed = CasambiAdvertisementParser.parse(
            result.device.address,
            manufacturer,
            scanRecord.serviceUuids.orEmpty().map { it.uuid },
            scanRecord.deviceName,
            result.rssi,
        ) ?: return null
        transport.rememberDevice(result.device)
        val node = SeenNode(parsed.address, result.rssi, SystemClock.elapsedRealtime())
        seen[node.address] = node
        return node to parsed.name
    }

    override suspend fun scanBriefly(members: Set<String>) {
        if (!hasPermission()) return
        if (setupCallback != null) {
            delay(CONNECT_SCAN_MS)
            return
        }
        val scanner = context.getSystemService(BluetoothManager::class.java)
            ?.adapter?.takeIf { it.isEnabled }?.bluetoothLeScanner ?: return
        while (true) {
            val wait = limiter.tryStart()
            if (wait == 0L) break
            delay(wait)
        }
        val heardOurs = CompletableDeferred<Unit>()
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val (node, _) = record(result) ?: return
                if (node.address in members) heardOurs.complete(Unit)
            }

            override fun onScanFailed(errorCode: Int) {
                Log.w(TAG, "Quick scan failed: $errorCode")
                heardOurs.complete(Unit)
            }
        }
        if (runCatching { scanner.startScan(scanFilters(), scanSettings(), callback) }.isFailure) return
        try {
            withTimeoutOrNull(CONNECT_SCAN_MS) {
                heardOurs.await()
                delay(CONNECT_SCAN_SETTLE_MS)
            }
        } finally {
            runCatching { scanner.stopScan(callback) }
        }
    }

    @Synchronized
    override fun startSetupScan(
        onFound: (FoundNetwork) -> Unit,
        onError: (String) -> Unit,
        onStopped: () -> Unit,
    ): Boolean {
        if (setupCallback != null) return true
        if (!hasPermission()) {
            onError(context.getString(R.string.casambi_permission_needed))
            return false
        }
        val scanner = context.getSystemService(BluetoothManager::class.java)
            ?.adapter?.takeIf { it.isEnabled }?.bluetoothLeScanner ?: run {
            onError(context.getString(R.string.ble_off))
            return false
        }
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val (node, name) = record(result) ?: return
                val entry = FoundNetwork(
                    name = name?.takeIf { it.isNotBlank() } ?: context.getString(R.string.casambi_network_default),
                    address = node.address,
                    rssi = result.rssi,
                )
                onFound(entry)
            }

            override fun onScanFailed(errorCode: Int) {
                Log.w(TAG, "Setup scan failed: $errorCode")
                setupCallback = null
                setupTimeout?.cancel()
                onStopped()
            }
        }
        limiter.tryStart()
        return runCatching {
            scanner.startScan(scanFilters(), scanSettings(), callback)
        }.onSuccess {
            setupCallback = callback
            setupTimeout?.cancel()
            setupTimeout = scope.launch {
                delay(SETUP_SCAN_MS)
                stopSetupScan()
                onStopped()
            }
        }.onFailure {
            onError(context.getString(R.string.casambi_bluetooth_problem))
        }.isSuccess
    }

    @Synchronized
    override fun stopSetupScan() {
        val cb = setupCallback ?: return
        setupCallback = null
        setupTimeout?.cancel()
        setupTimeout = null
        runCatching {
            context.getSystemService(BluetoothManager::class.java)?.adapter?.bluetoothLeScanner?.stopScan(cb)
        }
    }

    companion object {
        private const val TAG = "LightsScanner"
        private const val SETUP_SCAN_MS = 60_000L
        private const val CONNECT_SCAN_MS = 2_500L
        private const val CONNECT_SCAN_SETTLE_MS = 350L
    }
}

enum class ConnectionPhase {
    NOT_CONFIGURED,
    IDLE,
    CONNECTING,
    CONNECTED,
    ERROR,
}

/**
 * Phone-friendly on-demand Casambi controller.
 *
 * Unlike a wall-mounted tablet, a phone connects to the Casambi mesh ONLY while:
 * 1. At least one active hold is open ([acquireHold], e.g. UI foreground or Device Controls subscriber), OR
 * 2. A one-shot command (widget tap / Device Controls action) is executing.
 *
 * Once all holds are released and no command is in flight, an idle grace timer ([idleTimeoutMs],
 * default 90 s) disconnects BLE automatically so the phone saves battery and leaves the Casambi
 * gateway node free for other controllers.
 */
class PhoneCasambiManager(
    private val session: CasambiSession,
    private val store: LightsStore,
    private val scanner: BleScanner,
    private val scope: CoroutineScope,
    private val idleTimeoutMs: Long = DEFAULT_IDLE_TIMEOUT_MS,
    private val errorMessages: ErrorMessages = DefaultErrorMessages,
    private val onStateChanged: () -> Unit = {},
) {
    /** Reference-counted lease keeping BLE connected while held. Safe to release multiple times. */
    inner class Hold internal constructor() {
        private val released = AtomicBoolean(false)
        fun release() {
            if (released.compareAndSet(false, true)) {
                releaseHoldInternal()
            }
        }
    }

    interface ErrorMessages {
        val permissionNeeded: String
        val bluetoothOff: String
        val savedIncomplete: String
        val noneNearby: String
        val wrongPassword: String
        val networkUnknown: String
        val cloudUnreachable: String
        val noResponse: String
        val bluetoothProblem: String
    }

    object DefaultErrorMessages : ErrorMessages {
        override val permissionNeeded = "Allow Bluetooth access to control Casambi lights."
        override val bluetoothOff = "Bluetooth is turned off."
        override val savedIncomplete = "Saved network configuration is incomplete."
        override val noneNearby = "No Casambi lights found nearby."
        override val wrongPassword = "Incorrect network password."
        override val networkUnknown = "Casambi network was not found."
        override val cloudUnreachable = "Cannot reach Casambi cloud."
        override val noResponse = "Lights did not respond."
        override val bluetoothProblem = "Bluetooth communication error."
    }

    class AndroidErrorMessages(private val context: Context) : ErrorMessages {
        override val permissionNeeded get() = context.getString(R.string.casambi_permission_needed)
        override val bluetoothOff get() = context.getString(R.string.ble_off)
        override val savedIncomplete get() = context.getString(R.string.casambi_saved_incomplete)
        override val noneNearby get() = context.getString(R.string.casambi_none_nearby)
        override val wrongPassword get() = context.getString(R.string.casambi_wrong_password)
        override val networkUnknown get() = context.getString(R.string.casambi_network_unknown)
        override val cloudUnreachable get() = context.getString(R.string.casambi_cloud_unreachable)
        override val noResponse get() = context.getString(R.string.casambi_no_response)
        override val bluetoothProblem get() = context.getString(R.string.casambi_bluetooth_problem)
    }

    private val initialSnapshot = store.loadSnapshot()

    private val _snapshot = MutableStateFlow(initialSnapshot)
    private val _phase = MutableStateFlow(
        if (initialSnapshot.isConfigured) ConnectionPhase.IDLE else ConnectionPhase.NOT_CONFIGURED,
    )
    private val _error = MutableStateFlow<String?>(null)
    private val _found = MutableStateFlow<List<FoundNetwork>>(emptyList())
    private val _scanning = MutableStateFlow(false)

    val snapshot: StateFlow<LightsSnapshot> = _snapshot.asStateFlow()
    val phase: StateFlow<ConnectionPhase> = _phase.asStateFlow()
    val error: StateFlow<String?> = _error.asStateFlow()
    val found: StateFlow<List<FoundNetwork>> = _found.asStateFlow()
    val scanning: StateFlow<Boolean> = _scanning.asStateFlow()

    private val lifecycleLock = Any()
    private val commandMutex = Mutex()
    private var activeHolds = 0
    private var inFlightCommands = 0
    private var idleTimerJob: Job? = null
    private var connectJob: Job? = null
    private val learned = ConcurrentHashMap.newKeySet<String>()
    private val rejected = ConcurrentHashMap.newKeySet<String>()

    private val observerJobs = mutableListOf<Job>()

    val activeHoldCount: Int
        get() = synchronized(lifecycleLock) { activeHolds }

    init {
        observerJobs += scope.launch {
            combine(session.network, session.units) { net, units -> net to units }.collect { (net, units) ->
                if (net != null) {
                    applyLiveUpdate(net, units)
                }
            }
        }
        observerJobs += scope.launch {
            session.connectionState.collect { state ->
                when (state) {
                    CasambiConnectionState.CONNECTED -> {
                        _phase.value = ConnectionPhase.CONNECTED
                        _error.value = null
                    }
                    CasambiConnectionState.CONNECTING -> {
                        if (_snapshot.value.isConfigured) _phase.value = ConnectionPhase.CONNECTING
                    }
                    CasambiConnectionState.DISCONNECTED -> {
                        if (!_snapshot.value.isConfigured) {
                            _phase.value = ConnectionPhase.NOT_CONFIGURED
                        } else if (_phase.value != ConnectionPhase.ERROR) {
                            _phase.value = ConnectionPhase.IDLE
                        }
                    }
                }
            }
        }
    }

    fun hasPermission(): Boolean = scanner.hasPermission()

    // ---- on-demand BLE holds & idle auto-disconnect -------------------------

    /**
     * Acquires an active BLE hold (e.g. while the UI is open or Device Controls are streaming).
     * Cancels any idle disconnect countdown and initiates an on-demand connection if configured.
     */
    fun acquireHold(): Hold {
        val shouldConnect: Boolean
        synchronized(lifecycleLock) {
            activeHolds++
            idleTimerJob?.cancel()
            idleTimerJob = null
            shouldConnect = _snapshot.value.isConfigured &&
                session.connectionState.value != CasambiConnectionState.CONNECTED &&
                connectJob?.isActive != true
        }
        if (shouldConnect) {
            triggerBackgroundConnect()
        }
        return Hold()
    }

    private fun releaseHoldInternal() {
        val shouldScheduleIdle: Boolean
        synchronized(lifecycleLock) {
            if (activeHolds > 0) activeHolds--
            shouldScheduleIdle = activeHolds == 0 && inFlightCommands == 0 && _snapshot.value.isConfigured
        }
        if (shouldScheduleIdle) {
            scheduleIdleDisconnect()
        }
    }

    private fun triggerBackgroundConnect() {
        val job = scope.launch {
            runCatching {
                commandMutex.withLock {
                    if (_snapshot.value.isConfigured) {
                        ensureConnectedLocked()
                    }
                }
            }
        }
        synchronized(lifecycleLock) { connectJob = job }
    }

    /** Manually triggers a reconnect attempt (for example when the user taps the status pill). */
    fun reconnect() {
        if (!_snapshot.value.isConfigured) return
        _error.value = null
        triggerBackgroundConnect()
    }

    private fun scheduleIdleDisconnect() {
        synchronized(lifecycleLock) {
            idleTimerJob?.cancel()
            idleTimerJob = scope.launch {
                delay(idleTimeoutMs)
                val shouldDisconnect = synchronized(lifecycleLock) {
                    activeHolds == 0 && inFlightCommands == 0
                }
                if (!shouldDisconnect) return@launch
                commandMutex.withLock {
                    val stillIdle = synchronized(lifecycleLock) {
                        activeHolds == 0 && inFlightCommands == 0
                    }
                    if (!stillIdle) return@withLock
                    runCatching { session.disconnect() }
                    if (_snapshot.value.isConfigured) {
                        _phase.value = ConnectionPhase.IDLE
                    }
                }
            }
        }
    }

    private suspend fun ensureConnectedLocked() {
        if (session.connectionState.value == CasambiConnectionState.CONNECTED) return
        val current = _snapshot.value
        val savedAddress = current.networkAddress
            ?: throw IOException(errorMessages.savedIncomplete)
        if (!scanner.hasPermission()) {
            _phase.value = ConnectionPhase.ERROR
            _error.value = errorMessages.permissionNeeded
            throw IOException(errorMessages.permissionNeeded)
        }
        if (!scanner.isBluetoothEnabled()) {
            _phase.value = ConnectionPhase.ERROR
            _error.value = errorMessages.bluetoothOff
            throw IOException(errorMessages.bluetoothOff)
        }

        _phase.value = ConnectionPhase.CONNECTING
        _error.value = null

        if (session.network.value == null) {
            val loaded = runCatching { session.loadCached(savedAddress) }.getOrDefault(false)
            if (!loaded) {
                _phase.value = ConnectionPhase.ERROR
                _error.value = errorMessages.savedIncomplete
                throw IOException(errorMessages.savedIncomplete)
            }
        }

        val unitAddresses = (session.units.value.map { it.address } + current.units.map { it.address }).filter { it.isNotBlank() }
        val members = NodePicker.networkAddresses(savedAddress, unitAddresses, learned)

        // Fast path: try direct BLE connect to the last known working gateway node before paying
        // for a discovery scan (~2.5-3s). Falls back to scan + NodePicker if unreachable.
        val fastTarget = current.lastGatewayAddress?.takeIf { it.isNotBlank() && it !in rejected }
        if (fastTarget != null) {
            try {
                withTimeout(FAST_CONNECT_TIMEOUT_MS) {
                    session.connect(fastTarget)
                }
                if (fastTarget !in members) learned += fastTarget
                _phase.value = ConnectionPhase.CONNECTED
                _error.value = null
                return
            } catch (e: TimeoutCancellationException) {
                Log.d(TAG, "Fast direct connect timed out; falling back to BLE scan")
                runCatching { session.disconnect() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.d(TAG, "Fast direct connect failed (${e.javaClass.simpleName}); falling back to BLE scan")
                scanner.forgetNode(fastTarget)
                if (fastTarget !in members && e is AuthenticationFailedException) rejected += fastTarget
                runCatching { session.disconnect() }
            }
        }

        scanner.scanBriefly(members)

        val candidates = NodePicker.candidates(
            seen = scanner.seenNodes(),
            members = members,
            savedAddress = savedAddress,
            now = scanner.nowElapsedMs(),
            rejected = rejected,
        )

        var bestFailure: Exception? = null
        var failureFromMember = false
        for (candidate in candidates) {
            val isMember = candidate in members
            try {
                session.connect(candidate)
                if (!isMember) learned += candidate
                if (_snapshot.value.lastGatewayAddress != candidate) {
                    persistAndPublish(_snapshot.value.copy(lastGatewayAddress = candidate))
                }
                _phase.value = ConnectionPhase.CONNECTED
                _error.value = null
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.d(TAG, "Node connection attempt failed (${e.javaClass.simpleName})")
                scanner.forgetNode(candidate)
                if (!isMember && e is AuthenticationFailedException) rejected += candidate
                val better = when {
                    bestFailure == null -> true
                    isMember != failureFromMember -> isMember
                    else -> e is CasambiException
                }
                if (better) {
                    bestFailure = e
                    failureFromMember = isMember
                }
            }
        }

        val failure = bestFailure ?: IOException(errorMessages.noneNearby)
        _phase.value = ConnectionPhase.ERROR
        _error.value = describeError(failure)
        throw failure
    }

    // ---- setup & scanning ---------------------------------------------------

    fun startScan() {
        if (_scanning.value) return
        _found.value = emptyList()
        _error.value = null
        val started = scanner.startSetupScan(
            onFound = { entry ->
                _found.update { list ->
                    (list.filterNot { it.address == entry.address } + entry).sortedByDescending { it.rssi }
                }
            },
            onError = { msg ->
                _error.value = msg
                _scanning.value = false
            },
            onStopped = {
                _scanning.value = false
            },
        )
        _scanning.value = started
    }

    fun stopScan() {
        scanner.stopSetupScan()
        _scanning.value = false
    }

    /**
     * Pairs a Casambi network (one-time internet call for network config & keys), caches the
     * snapshot locally, and connects over BLE. Returns `null` on success or an error message.
     */
    suspend fun setup(address: String, fallbackName: String, password: String): String? {
        stopScan()
        return commandMutex.withLock {
            synchronized(lifecycleLock) {
                idleTimerJob?.cancel()
                idleTimerJob = null
                connectJob?.cancel()
                connectJob = null
            }
            runCatching { session.disconnect() }
            learned.clear()
            rejected.clear()
            try {
                val info = session.setup(address, password)
                val next = buildSnapshot(
                    address = address,
                    name = info.name.ifBlank { fallbackName },
                    net = info,
                    units = session.units.value,
                    previous = LightsSnapshot(),
                )
                persistAndPublish(next)
                _error.value = null
                _phase.value = ConnectionPhase.IDLE
                // Pull initial live state over BLE if Bluetooth is ready; setup still succeeds if offline right now.
                runCatching { ensureConnectedLocked() }
                val shouldIdle = synchronized(lifecycleLock) { activeHolds == 0 && inFlightCommands == 0 }
                if (shouldIdle) scheduleIdleDisconnect()
                null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Network setup failed (${e.javaClass.simpleName})")
                val msg = describeError(e)
                _error.value = msg
                msg
            }
        }
    }

    /**
     * Re-fetches the Casambi network configuration (new bulbs, renamed rooms, scenes) from the
     * Casambi cloud without wiping widget favourites, Quick Settings tiles, or last gateway.
     */
    suspend fun resync(password: String): String? {
        val current = _snapshot.value
        val address = current.networkAddress ?: return errorMessages.savedIncomplete
        stopScan()
        return commandMutex.withLock {
            synchronized(lifecycleLock) {
                idleTimerJob?.cancel()
                idleTimerJob = null
                connectJob?.cancel()
                connectJob = null
            }
            runCatching { session.disconnect() }
            try {
                val info = session.setup(address, password)
                val next = buildSnapshot(
                    address = address,
                    name = info.name.ifBlank { current.networkName ?: "" },
                    net = info,
                    units = session.units.value,
                    previous = current,
                )
                persistAndPublish(next)
                _error.value = null
                _phase.value = ConnectionPhase.IDLE
                runCatching { ensureConnectedLocked() }
                val shouldIdle = synchronized(lifecycleLock) { activeHolds == 0 && inFlightCommands == 0 }
                if (shouldIdle) scheduleIdleDisconnect()
                null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Network resync failed (${e.javaClass.simpleName})")
                val msg = describeError(e)
                _error.value = msg
                msg
            }
        }
    }

    /** Clears all saved Casambi keys and cached state from the phone. */
    suspend fun forget() {
        stopScan()
        commandMutex.withLock {
            synchronized(lifecycleLock) {
                idleTimerJob?.cancel()
                idleTimerJob = null
                connectJob?.cancel()
                connectJob = null
            }
            val address = _snapshot.value.networkAddress
            runCatching { session.disconnect() }
            if (address != null) {
                runCatching { session.forget(address) }
            }
            learned.clear()
            rejected.clear()
            scanner.clearSeen()
            store.clearSnapshot()
            _snapshot.value = LightsSnapshot()
            _error.value = null
            _phase.value = ConnectionPhase.NOT_CONFIGURED
            onStateChanged()
        }
    }

    // ---- widget favourites --------------------------------------------------

    fun togglePinned(itemId: String) {
        val current = _snapshot.value
        val nextPinned = if (itemId in current.pinnedIds) {
            current.pinnedIds - itemId
        } else {
            (current.pinnedIds + itemId).distinct().take(MAX_WIDGET_TILES)
        }
        persistAndPublish(current.copy(pinnedIds = nextPinned))
    }

    fun setPinnedIds(ids: List<String>) {
        val current = _snapshot.value
        persistAndPublish(current.copy(pinnedIds = ids.distinct().take(MAX_WIDGET_TILES)))
    }

    /** Assigns (or clears when [itemId] is null) Quick Settings tile slot [slotIndex] (0..3). */
    fun setQuickTile(slotIndex: Int, itemId: String?) {
        if (slotIndex !in 0 until QUICK_TILE_SLOTS) return
        val current = _snapshot.value
        val updated = current.quickTileIds.toMutableMap()
        val updatedIcons = current.quickTileIcons.toMutableMap()
        if (itemId == null) {
            updated.remove(slotIndex)
            updatedIcons.remove(slotIndex)
        } else {
            updated[slotIndex] = itemId
            // Reset custom icon override when changing target so auto-matching picks the right room icon.
            updatedIcons.remove(slotIndex)
        }
        persistAndPublish(current.copy(quickTileIds = updated, quickTileIcons = updatedIcons))
    }

    /** Sets a custom icon key (or null for automatic name matching) for Quick Settings tile [slotIndex]. */
    fun setQuickTileIcon(slotIndex: Int, iconKey: String?) {
        if (slotIndex !in 0 until QUICK_TILE_SLOTS) return
        val current = _snapshot.value
        val updatedIcons = current.quickTileIcons.toMutableMap()
        if (iconKey == null) updatedIcons.remove(slotIndex) else updatedIcons[slotIndex] = iconKey
        persistAndPublish(current.copy(quickTileIcons = updatedIcons))
    }

    // ---- high-level commands ------------------------------------------------

    suspend fun setAllOff() = runCommand(
        execute = { session.turnOff(CasambiTarget.Network) },
        optimistic = { snap ->
            snap.copy(
                units = snap.units.map { it.copy(isOn = false, level = 0) },
                groups = snap.groups.map { it.copy(isOn = false, level = 0) },
            )
        },
    )

    suspend fun setGroupOn(groupId: Int, on: Boolean) = runCommand(
        execute = {
            val target = CasambiTarget.Group(groupId)
            if (on) session.turnOn(target) else session.turnOff(target)
        },
        optimistic = { snap ->
            val group = snap.groups.firstOrNull { it.id == groupId }
            val memberIds = group?.unitIds?.toSet().orEmpty()
            val updatedUnits = snap.units.map { u ->
                if (u.id in memberIds) {
                    u.copy(isOn = on, level = if (on) u.level.takeIf { it > 0 } ?: 255 else 0)
                } else {
                    u
                }
            }
            recomputeGroups(snap.copy(units = updatedUnits), fallbackGroupOverride = groupId to (on to null))
        },
    )

    suspend fun toggleGroup(groupId: Int) {
        var nextOn = false
        runCommand(
            execute = {
                // Decide direction after BLE connects so external wall-switch/tablet changes aren't inverted.
                val currentlyOn = _snapshot.value.groups.firstOrNull { it.id == groupId }?.isOn == true
                nextOn = !currentlyOn
                val target = CasambiTarget.Group(groupId)
                if (nextOn) session.turnOn(target) else session.turnOff(target)
            },
            optimistic = { snap ->
                val group = snap.groups.firstOrNull { it.id == groupId }
                val memberIds = group?.unitIds?.toSet().orEmpty()
                val updatedUnits = snap.units.map { u ->
                    if (u.id in memberIds) {
                        u.copy(isOn = nextOn, level = if (nextOn) u.level.takeIf { it > 0 } ?: 255 else 0)
                    } else {
                        u
                    }
                }
                recomputeGroups(snap.copy(units = updatedUnits), fallbackGroupOverride = groupId to (nextOn to null))
            },
        )
    }

    suspend fun setGroupLevel(groupId: Int, level: Int) {
        val clamped = level.coerceIn(0, 255)
        runCommand(
            execute = { session.setLevel(CasambiTarget.Group(groupId), clamped) },
            optimistic = { snap ->
                val group = snap.groups.firstOrNull { it.id == groupId }
                val memberIds = group?.unitIds?.toSet().orEmpty()
                val on = clamped > 0
                val updatedUnits = snap.units.map { u ->
                    if (u.id in memberIds) u.copy(isOn = on, level = clamped) else u
                }
                recomputeGroups(snap.copy(units = updatedUnits), fallbackGroupOverride = groupId to (on to clamped))
            },
        )
    }

    suspend fun setUnitOn(unitId: Int, on: Boolean) = runCommand(
        execute = {
            val target = CasambiTarget.Unit(unitId)
            if (on) session.turnOn(target) else session.turnOff(target)
        },
        optimistic = { snap ->
            val updatedUnits = snap.units.map { u ->
                if (u.id == unitId) {
                    u.copy(isOn = on, level = if (on) u.level.takeIf { it > 0 } ?: 255 else 0)
                } else {
                    u
                }
            }
            recomputeGroups(snap.copy(units = updatedUnits))
        },
    )

    suspend fun toggleUnit(unitId: Int) {
        var nextOn = false
        runCommand(
            execute = {
                val currentlyOn = _snapshot.value.units.firstOrNull { it.id == unitId }?.isOn == true
                nextOn = !currentlyOn
                val target = CasambiTarget.Unit(unitId)
                if (nextOn) session.turnOn(target) else session.turnOff(target)
            },
            optimistic = { snap ->
                val updatedUnits = snap.units.map { u ->
                    if (u.id == unitId) {
                        u.copy(isOn = nextOn, level = if (nextOn) u.level.takeIf { it > 0 } ?: 255 else 0)
                    } else {
                        u
                    }
                }
                recomputeGroups(snap.copy(units = updatedUnits))
            },
        )
    }

    suspend fun setUnitLevel(unitId: Int, level: Int) {
        val clamped = level.coerceIn(0, 255)
        runCommand(
            execute = { session.setLevel(CasambiTarget.Unit(unitId), clamped) },
            optimistic = { snap ->
                val updatedUnits = snap.units.map { u ->
                    if (u.id == unitId) u.copy(isOn = clamped > 0, level = clamped) else u
                }
                recomputeGroups(snap.copy(units = updatedUnits))
            },
        )
    }

    suspend fun setUnitColorTemp(unitId: Int, kelvin: Int) {
        val unit = _snapshot.value.units.firstOrNull { it.id == unitId }
        val minK = unit?.minColorTempK ?: 1000
        val maxK = unit?.maxColorTempK ?: 10000
        val clamped = kelvin.coerceIn(minK, maxK)
        runCommand(
            execute = { session.setColorTemperature(CasambiTarget.Unit(unitId), clamped) },
            optimistic = { snap ->
                snap.copy(
                    units = snap.units.map { u ->
                        if (u.id == unitId) u.copy(colorTempK = clamped) else u
                    },
                )
            },
        )
    }

    suspend fun activateScene(sceneId: Int, level: Int = 255) {
        val clamped = level.coerceIn(0, 255)
        runCommand(
            execute = { session.activateScene(sceneId, clamped) },
            optimistic = { it },
        )
    }

    private suspend fun runCommand(
        execute: suspend () -> Unit,
        optimistic: (LightsSnapshot) -> LightsSnapshot,
    ) {
        synchronized(lifecycleLock) {
            inFlightCommands++
            idleTimerJob?.cancel()
            idleTimerJob = null
        }
        try {
            commandMutex.withLock {
                ensureConnectedLocked()
                try {
                    execute()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Light command failed (${e.javaClass.simpleName})")
                    _error.value = describeError(e)
                    throw e
                }
                val updated = optimistic(_snapshot.value)
                persistAndPublish(updated)
            }
        } finally {
            val shouldScheduleIdle = synchronized(lifecycleLock) {
                if (inFlightCommands > 0) inFlightCommands--
                activeHolds == 0 && inFlightCommands == 0 && _snapshot.value.isConfigured
            }
            if (shouldScheduleIdle) {
                scheduleIdleDisconnect()
            }
        }
    }

    // ---- snapshot mapping & helpers -----------------------------------------

    private fun applyLiveUpdate(net: CasambiNetworkInfo, units: List<CasambiUnit>) {
        val current = _snapshot.value
        val address = current.networkAddress ?: return
        val next = buildSnapshot(
            address = address,
            name = net.name.ifBlank { current.networkName ?: "" },
            net = net,
            units = units,
            previous = current,
        )
        if (next != current) {
            persistAndPublish(next)
        }
    }

    private fun buildSnapshot(
        address: String,
        name: String,
        net: CasambiNetworkInfo,
        units: List<CasambiUnit>,
        previous: LightsSnapshot,
    ): LightsSnapshot {
        val prevUnitsById = previous.units.associateBy { it.id }
        val groupByUnitId = HashMap<Int, Int>()
        for (g in net.groups) {
            for (uid in g.unitIds) {
                groupByUnitId.putIfAbsent(uid, g.id)
            }
        }
        val cachedUnits = units.map { u ->
            val prev = prevUnitsById[u.id]
            val hasLiveState = u.state != null || u.online
            val isOn = if (hasLiveState) u.isOn else (prev?.isOn ?: false)
            val level = if (hasLiveState) {
                u.state?.dimmer ?: if (u.isOn) 255 else 0
            } else {
                prev?.level ?: 0
            }
            val temp = if (hasLiveState) u.state?.temperature ?: prev?.colorTempK else prev?.colorTempK
            CachedUnit(
                id = u.id,
                name = u.name,
                address = u.address,
                groupId = groupByUnitId[u.id],
                isOn = isOn,
                level = level,
                colorTempK = temp,
                minColorTempK = u.minColorTemperature,
                maxColorTempK = u.maxColorTemperature,
                supportsDimmer = u.supportsDimmer,
                supportsColorTemp = u.supportsColorTemperature,
                online = u.online,
            )
        }
        val unitById = cachedUnits.associateBy { it.id }
        val cachedGroups = net.groups.map { g ->
            val members = g.unitIds.mapNotNull { unitById[it] }
            val lit = members.filter { it.isOn }
            val avgLevel = lit.takeIf { it.isNotEmpty() }?.map { it.level }?.average()?.roundToInt() ?: 0
            CachedGroup(
                id = g.id,
                name = g.name,
                unitIds = g.unitIds,
                isOn = lit.isNotEmpty(),
                level = avgLevel,
                supportsDimmer = members.isEmpty() || members.any { it.supportsDimmer },
            )
        }
        val cachedScenes = net.scenes.map { CachedScene(id = it.id, name = it.name) }
        return LightsSnapshot(
            networkAddress = address,
            networkName = name,
            lastGatewayAddress = previous.lastGatewayAddress,
            groups = cachedGroups,
            units = cachedUnits,
            scenes = cachedScenes,
            pinnedIds = previous.pinnedIds,
            quickTileIds = previous.quickTileIds,
            quickTileIcons = previous.quickTileIcons,
        )
    }

    private fun recomputeGroups(
        snap: LightsSnapshot,
        fallbackGroupOverride: Pair<Int, Pair<Boolean, Int?>>? = null,
    ): LightsSnapshot {
        val byId = snap.units.associateBy { it.id }
        val groups = snap.groups.map { g ->
            val members = g.unitIds.mapNotNull { byId[it] }
            if (members.isEmpty()) {
                if (fallbackGroupOverride != null && fallbackGroupOverride.first == g.id) {
                    val (on, lvl) = fallbackGroupOverride.second
                    g.copy(isOn = on, level = lvl ?: if (on) g.level.takeIf { it > 0 } ?: 255 else 0)
                } else {
                    g
                }
            } else {
                val lit = members.filter { it.isOn }
                val avgLevel = lit.takeIf { it.isNotEmpty() }?.map { it.level }?.average()?.roundToInt() ?: 0
                g.copy(isOn = lit.isNotEmpty(), level = avgLevel)
            }
        }
        return snap.copy(groups = groups)
    }

    private fun persistAndPublish(next: LightsSnapshot) {
        store.saveSnapshot(next)
        _snapshot.value = next
        onStateChanged()
    }

    fun describeError(e: Throwable): String = when (e) {
        is WrongPasswordException -> errorMessages.wrongPassword
        is NetworkNotFoundException -> errorMessages.networkUnknown
        is CloudUnreachableException -> errorMessages.cloudUnreachable
        is CasambiException -> e.message ?: errorMessages.noResponse
        is IOException -> e.message ?: errorMessages.bluetoothProblem
        else -> e.message ?: errorMessages.bluetoothProblem
    }

    fun close() {
        stopScan()
        synchronized(lifecycleLock) {
            idleTimerJob?.cancel()
            connectJob?.cancel()
        }
        observerJobs.forEach { it.cancel() }
    }

    companion object {
        private const val TAG = "LightsManager"
        const val DEFAULT_IDLE_TIMEOUT_MS = 90_000L
        const val FAST_CONNECT_TIMEOUT_MS = 4_500L
        const val MAX_WIDGET_TILES = 6
        const val QUICK_TILE_SLOTS = 8
    }
}
