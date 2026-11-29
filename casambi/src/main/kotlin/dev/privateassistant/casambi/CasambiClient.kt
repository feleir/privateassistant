package dev.privateassistant.casambi

import java.security.SecureRandom
import java.time.ZonedDateTime
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

enum class CasambiConnectionState {
    DISCONNECTED,

    /** BLE connect, protocol detection, key exchange and authentication are in progress. */
    CONNECTING,

    /** Ready for commands; state notifications are flowing. */
    CONNECTED,
}

/**
 * @property deviceName name reported to the Casambi cloud when logging in (the reference's default).
 * @property requestedMtu ATT MTU requested right after connecting.
 * @property connectTimeoutMs upper bound for [BleTransport.connect].
 * @property handshakeTimeoutMs upper bound for each single wait for a handshake packet of the device.
 * @property reconnectOnSend like the reference, a command issued after the link was *lost* triggers
 *   exactly one reconnect attempt before it is sent. Never loops; an explicit
 *   [CasambiClient.disconnect] disables it until the next [CasambiClient.connect].
 * @property maxProtocolVersion if set, [CasambiClient.setup] / [CasambiClient.loadCached] refuse
 *   networks whose cloud `protocolVersion` is higher with [UnsupportedProtocolVersionException].
 *   The reference only logs a warning above version 11, hence the default of `null`.
 * @property logger optional sink for debug messages (never contains key material). Some carry a BLE exception's text
 *   (`$e`); that text comes from the Bluetooth stack and the transport (GATT status, addresses, characteristic UUIDs)
 *   and carries no user text: no names, passwords or session data.
 */
class CasambiConfig(
    val deviceName: String = "Casambi BT Python",
    val requestedMtu: Int = 247,
    val connectTimeoutMs: Long = 30_000,
    val handshakeTimeoutMs: Long = 15_000,
    val reconnectOnSend: Boolean = true,
    val maxProtocolVersion: Int? = null,
    val logger: ((String) -> Unit)? = null,
)

/** Facts learned about the gateway node while connecting. */
data class CasambiConnectionInfo(
    val address: String,
    val protocol: CasambiProtocol,
    /** Unit id of the node we are connected to, if it told us. */
    val gatewayUnitId: Int?,
    /** Protocol version byte reported by the node itself (not the cloud's `protocolVersion`). */
    val deviceProtocolVersion: Int?,
    val deviceMtu: Int?,
)

/**
 * Driver for one Casambi network over Bluetooth LE. Supports Evolution firmware (ECDH key exchange,
 * encrypted and authenticated channel) and Classic firmware (CMAC-signed commands); which one a
 * network speaks is detected while connecting.
 *
 * Typical use:
 * ```
 * val client = CasambiClient(transport, store = store)
 * if (!client.loadCached(mac)) client.setup(mac, password)   // internet needed only for setup()
 * client.connect()
 * client.units.collect { ... }
 * client.setLevel(CasambiTarget.Unit(3), 128)
 * ```
 *
 * All functions are safe to call from any thread / coroutine; commands are serialised internally.
 * Commands return once the packet has been written; the resulting state arrives through [units] /
 * [unitUpdates].
 *
 * ### Internet access
 * The Casambi cloud is contacted **only inside [setup]** (never by [loadCached], [connect] or any
 * command). See [setup] for the individual calls.
 *
 * ### Disconnects
 * When the link drops, [connectionState] becomes [CasambiConnectionState.DISCONNECTED] and every unit
 * is republished with `online = false`. The client does not reconnect on its own, except for the
 * single attempt described at [CasambiConfig.reconnectOnSend]. Call [connect] again to reconnect.
 *
 * @param scope scope for the internal notification pump; cancelled by [close].
 */
class CasambiClient(
    private val transport: BleTransport,
    http: CasambiHttp = UrlConnectionCasambiHttp(),
    store: CasambiStore,
    private val config: CasambiConfig = CasambiConfig(),
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) {
    private val repository = NetworkRepository(http, store, config)
    private val opMutex = Mutex()
    private val lock = Any()
    private val opContext = OperationsContext()
    private val switchDecoder = SwitchEventStreamDecoder()
    private val random = SecureRandom()

    private var loaded: LoadedNetwork? = null
    private var link: Link? = null
    private var linkLost = false
    private var lastGatewayAddress: String? = null

    private val _connectionState = MutableStateFlow(CasambiConnectionState.DISCONNECTED)
    private val _network = MutableStateFlow<CasambiNetworkInfo?>(null)
    private val _units = MutableStateFlow<List<CasambiUnit>>(emptyList())
    private val _unitUpdates = MutableSharedFlow<CasambiUnit>(extraBufferCapacity = 256, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private val _switchEvents = MutableSharedFlow<SwitchEvent>(extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private val _connectionInfo = MutableStateFlow<CasambiConnectionInfo?>(null)

    val connectionState: StateFlow<CasambiConnectionState> = _connectionState.asStateFlow()

    /** Static network description; `null` until [setup] or [loadCached] succeeded. */
    val network: StateFlow<CasambiNetworkInfo?> = _network.asStateFlow()

    /** Latest snapshot of every unit, updated on every state notification. */
    val units: StateFlow<List<CasambiUnit>> = _units.asStateFlow()

    /** One emission per received unit state (and per unit when the link drops). Not replayed. */
    val unitUpdates: SharedFlow<CasambiUnit> = _unitUpdates.asSharedFlow()

    /** Button / input events of switches. Evolution only; Classic networks never emit here. */
    val switchEvents: SharedFlow<SwitchEvent> = _switchEvents.asSharedFlow()

    /** Details about the current connection, `null` while not connected. */
    val connectionInfo: StateFlow<CasambiConnectionInfo?> = _connectionInfo.asStateFlow()

    /** Protocol of the current connection, `null` while not connected. */
    val protocol: CasambiProtocol? get() = _connectionInfo.value?.protocol

    val groups: List<CasambiGroup> get() = _network.value?.groups ?: emptyList()
    val scenes: List<CasambiScene> get() = _network.value?.scenes ?: emptyList()

    // ------------------------------------------------------------------ setup / cache

    /**
     * Loads the network configuration, preferring the Casambi cloud, and caches it in the
     * [CasambiStore]. This is the only function that uses the internet. Mirrors the reference's
     * `logIn()` + `update()`:
     *
     * 1. `GET /network/uuid/{mac}` resolves the cloud network id (every call).
     * 2. `POST /network/{id}/session` logs in with [password] — only if no unexpired session is cached.
     * 3. `PUT /network/{id}/` with the cached revision fetches the configuration and keys; the answer
     *    is stored unless the cloud says `UPTODATE`.
     * 4. `GET /fixture/{type}` for every unit type that is not cached or whose cache entry (28 days,
     *    7 days for failed lookups) expired.
     *
     * If the cloud cannot be reached (or answers the configuration request with an error) and a
     * cached configuration exists, the cache is used silently. Call it again whenever the app wants
     * to pick up changes made in the Casambi app; it is never required again for connecting.
     *
     * @param address Bluetooth MAC of the network as found by scanning (`AA:BB:CC:DD:EE:FF`, separators optional).
     * @param forceOffline do not contact the cloud at all (equivalent to [loadCached], but throws).
     * @throws NetworkNotFoundException the cloud does not know this MAC.
     * @throws WrongPasswordException the cloud rejected the password (HTTP 401/403).
     * @throws CloudAuthenticationException the login failed with another HTTP status.
     * @throws CloudUnreachableException no connectivity and nothing cached.
     * @throws NetworkUpdateException the configuration could not be fetched and nothing is cached.
     * @throws UnsupportedProtocolVersionException see [CasambiConfig.maxProtocolVersion].
     * @throws IllegalStateException when called for a different network while connected.
     */
    suspend fun setup(address: String, password: String, forceOffline: Boolean = false): CasambiNetworkInfo = opMutex.withLock {
        val net = repository.setup(networkUuid(address), password, forceOffline)
        install(net)
        net.info
    }

    /**
     * Loads the configuration cached by an earlier [setup] without any network access.
     * @return `false` if nothing is cached for [address].
     */
    suspend fun loadCached(address: String): Boolean = opMutex.withLock {
        val net = repository.loadCached(networkUuid(address)) ?: return@withLock false
        install(net)
        true
    }

    /** Whether a configuration for [address] is cached (no network access). */
    fun isCached(address: String): Boolean = repository.isCached(networkUuid(address))

    /**
     * Deletes everything cached for [address] (network id, cloud session, configuration and keys).
     * If that network is the one loaded, it is unloaded too: [network] becomes `null` and [units]
     * empty, so its lights, groups and scenes disappear at once. [disconnect] first.
     */
    fun forget(address: String) {
        val uuid = networkUuid(address)
        synchronized(lock) {
            if (loaded?.info?.uuid == uuid) check(link == null) { "Disconnect before forgetting the connected network." }
        }
        repository.invalidate(uuid)
        synchronized(lock) {
            if (loaded?.info?.uuid != uuid) return
            loaded = null
            lastGatewayAddress = null
            _units.value = emptyList()
            _network.value = null
        }
    }

    private fun install(net: LoadedNetwork) {
        val max = config.maxProtocolVersion
        if (max != null && net.info.protocolVersion > max) {
            throw UnsupportedProtocolVersionException(net.info.protocolVersion, "Protocol version ${net.info.protocolVersion} is newer than the supported $max.")
        }
        synchronized(lock) {
            val sameNetwork = loaded?.info?.uuid == net.info.uuid
            check(sameNetwork || link == null) { "Disconnect before switching to another network." }
            if (!sameNetwork) lastGatewayAddress = null
            val previous = if (sameNetwork) _units.value.associateBy { it.id } else emptyMap()
            loaded = net
            // Keep live state of units that still exist with the same fixture type.
            _units.value = net.units.map { u ->
                val old = previous[u.id]
                if (old != null && old.type == u.type) u.copy(state = old.state, on = old.on, online = old.online) else u
            }
            _network.value = net.info
        }
    }

    // ------------------------------------------------------------------ connection

    /**
     * Connects to the network set up before, detects Evolution vs. Classic and performs the
     * matching handshake. Returns when commands can be sent. No-op if already connected.
     *
     * @param gatewayAddress optional MAC of the node to connect to if it is not the address the
     *   network was set up with (any node of the network can act as gateway).
     * @throws NotConnectedException neither [setup] nor [loadCached] succeeded before.
     * @throws BluetoothException the BLE link could not be established or broke during the handshake.
     * @throws ProtocolException the device did not behave like a Casambi node.
     * @throws AuthenticationFailedException the device did not accept the session key.
     */
    suspend fun connect(gatewayAddress: String? = null) = opMutex.withLock {
        if (gatewayAddress != null) lastGatewayAddress = gatewayAddress
        connectLocked()
    }

    /** Disconnects. Safe to call in any state. */
    suspend fun disconnect() = opMutex.withLock {
        val l = synchronized(lock) {
            val l = link
            link = null
            linkLost = false
            l
        }
        l?.shutdown()
        try { transport.disconnect() } catch (e: CancellationException) { throw e } catch (e: Exception) { log("disconnect failed: $e") }
        if (l != null) markDisconnected()
    }

    /** Releases the internal coroutine scope. The client must not be used afterwards. */
    fun close() {
        synchronized(lock) { link?.shutdown(); link = null }
        scope.cancel()
    }

    private suspend fun connectLocked() {
        val net = synchronized(lock) { loaded } ?: throw NotConnectedException("Network not set up. Call setup() or loadCached() first.")
        if (synchronized(lock) { link?.established == true }) return

        val address = CasambiAdvertisementParser.normalizeMac(lastGatewayAddress ?: net.info.uuid)
            ?: throw IllegalArgumentException("Invalid Bluetooth address")
        val l = Link(net, address)
        synchronized(lock) { link = l; linkLost = false }
        _connectionState.value = CasambiConnectionState.CONNECTING
        switchDecoder.reset()
        try {
            l.open()
            synchronized(lock) {
                if (link !== l || l.lost) throw BluetoothException("Connection lost during handshake.")
                l.established = true
            }
            _connectionInfo.value = l.info()
            _connectionState.value = CasambiConnectionState.CONNECTED
            l.startPump()
        } catch (e: Throwable) {
            synchronized(lock) { if (link === l) link = null }
            l.shutdown()
            // Also runs when the caller cancelled connect(): the link must not be left half open.
            withContext(NonCancellable) {
                try { transport.disconnect() } catch (e2: Exception) { /* best effort */ }
            }
            _connectionInfo.value = null
            _connectionState.value = CasambiConnectionState.DISCONNECTED
            throw when (e) {
                is CancellationException, is CasambiException -> e
                else -> BluetoothException(e.message ?: e.toString(), e)
            }
        }
    }

    private fun onConnectionLost(l: Link) {
        val wasEstablished = synchronized(lock) {
            l.lost = true
            if (link !== l) return
            if (l.established) { link = null; linkLost = true; true } else false
        }
        if (wasEstablished) {
            log("connection lost")
            markDisconnected()
            l.shutdown()
        } else {
            // Mid-handshake: wake whoever waits for the device.
            l.inbox.close(BluetoothException("Connection lost during handshake."))
        }
    }

    private fun markDisconnected() {
        // State first: observers reacting to the unit updates must already see the link as down.
        _connectionInfo.value = null
        _connectionState.value = CasambiConnectionState.DISCONNECTED
        val changed = synchronized(lock) {
            val updated = _units.value.map { it.copy(online = false) }
            _units.value = updated
            updated
        }
        changed.forEach { _unitUpdates.tryEmit(it) }
    }

    // ------------------------------------------------------------------ commands

    /** Turns the target on, restoring its last level. */
    suspend fun turnOn(target: CasambiTarget) = send(
        evolution = { operation(OpCode.SetLevel, target, EVOLUTION_RESTORE_LEVEL) },
        classic = { it.forTarget(target, ClassicOrdinal.UNIT_LEVEL, ClassicOrdinal.GROUP_LEVEL, ClassicOrdinal.ALL_LEVEL, CLASSIC_RESTORE_LEVEL) },
    )

    /** Turns the target off (level 0). */
    suspend fun turnOff(target: CasambiTarget) = setLevel(target, 0)

    /** Sets the brightness, [level] in 0..255; 0 turns the target off. */
    suspend fun setLevel(target: CasambiTarget, level: Int) {
        require(level in 0..255) { "level must be in 0..255" }
        val payload = byteArrayOf(level.toByte())
        send(
            evolution = { operation(OpCode.SetLevel, target, payload) },
            classic = { it.forTarget(target, ClassicOrdinal.UNIT_LEVEL, ClassicOrdinal.GROUP_LEVEL, ClassicOrdinal.ALL_LEVEL, payload) },
        )
    }

    /**
     * Sets the colour temperature in Kelvin (sent in steps of 50 K). The value is not clamped to the
     * unit's range ([CasambiUnit.minColorTemperature] / [CasambiUnit.maxColorTemperature]).
     */
    suspend fun setColorTemperature(target: CasambiTarget, kelvin: Int) {
        require(kelvin in 0..12750) { "kelvin must be in 0..12750" }
        val payload = byteArrayOf((kelvin / 50).toByte())
        send(
            evolution = { operation(OpCode.SetTemperature, target, payload) },
            classic = { it.forTarget(target, ClassicOrdinal.UNIT_TEMPERATURE, ClassicOrdinal.GROUP_TEMPERATURE, ClassicOrdinal.ALL_TEMPERATURE, payload) },
        )
    }

    /**
     * Sets the colour. Evolution transmits hue and saturation only (brightness stays a separate
     * [setLevel]); Classic transmits the three RGB bytes.
     */
    suspend fun setRgb(target: CasambiTarget, rgb: Rgb) {
        send(
            evolution = {
                val (h, s) = rgb.toHs()
                val hue = Math.rint(h * 1023).toInt()
                val sat = Math.rint(s * 255).toInt()
                operation(OpCode.SetColor, target, byteArrayOf(hue.toByte(), (hue ushr 8).toByte(), sat.toByte()))
            },
            classic = { it.forTarget(target, ClassicOrdinal.UNIT_COLOR, ClassicOrdinal.GROUP_COLOR, ClassicOrdinal.ALL_COLOR, byteArrayOf(rgb.r.toByte(), rgb.g.toByte(), rgb.b.toByte())) },
        )
    }

    /** Sets a CIE xy colour. Evolution only; a unit target must have an XY control. */
    suspend fun setXy(target: CasambiTarget, xy: Xy) {
        var coordLen = 11
        if (target is CasambiTarget.Unit) {
            val control = unit(target.id)?.type?.control(UnitControlType.XY)
                ?: throw IllegalArgumentException("The control isn't supported by this unit.")
            coordLen = control.length / 2
        }
        val mask = (1 shl coordLen) - 1
        val x = Math.rint(xy.x * mask).toInt() and mask
        val y = Math.rint(xy.y * mask).toInt() and mask
        val v = (x shl coordLen) or y
        send(
            evolution = { operation(OpCode.SetColorXY, target, byteArrayOf(v.toByte(), (v ushr 8).toByte(), (v ushr 16).toByte())) },
            classic = null,
        )
    }

    /** Sets the vertical balance (upper/lower light source), 0..255. */
    suspend fun setVertical(target: CasambiTarget, vertical: Int) {
        require(vertical in 0..255) { "vertical must be in 0..255" }
        val payload = byteArrayOf(vertical.toByte())
        send(
            evolution = { operation(OpCode.SetVertical, target, payload) },
            classic = { it.forTarget(target, ClassicOrdinal.UNIT_VERTICAL, ClassicOrdinal.GROUP_VERTICAL, ClassicOrdinal.ALL_VERTICAL, payload) },
        )
    }

    /** Sets the white level, 0..255. */
    suspend fun setWhite(target: CasambiTarget, white: Int) {
        require(white in 0..255) { "white must be in 0..255" }
        val payload = byteArrayOf(white.toByte())
        send(
            evolution = { operation(OpCode.SetWhite, target, payload) },
            classic = { it.forTarget(target, ClassicOrdinal.UNIT_WHITE, ClassicOrdinal.GROUP_WHITE, ClassicOrdinal.ALL_WHITE, payload) },
        )
    }

    /** Sets the slider control, 0..255. Evolution only. */
    suspend fun setSlider(target: CasambiTarget, value: Int) {
        require(value in 0..255) { "value must be in 0..255" }
        send(evolution = { operation(OpCode.SetSlider, target, byteArrayOf(value.toByte())) }, classic = null)
    }

    /**
     * Writes a complete state to one unit in a single operation; fields that are `null` are sent
     * with the fixture's default value. Evolution only.
     */
    suspend fun setUnitState(unitId: Int, state: UnitState) {
        val u = unit(unitId) ?: throw IllegalArgumentException("Unknown unit $unitId")
        val bytes = UnitStateCodec.encode(u.type, state, synchronized(lock) { loaded?.rawRgb } ?: false)
        send(evolution = { operation(OpCode.SetState, CasambiTarget.Unit(unitId), bytes) }, classic = null)
    }

    /** Activates a scene; [level] 0..255 is the relative brightness of the scene (0 switches it off). */
    suspend fun activateScene(sceneId: Int, level: Int = 0xFF) {
        require(level in 0..255) { "level must be in 0..255" }
        send(
            evolution = { opContext.prepareOperation(OpCode.SetLevel, OperationsContext.sceneCode(sceneId), byteArrayOf(level.toByte())) },
            classic = { it.build(ClassicOrdinal.SCENE_LEVEL, byteArrayOf(level.toByte(), 0x00, 0x00, 0x01), targetId = sceneId) },
        )
    }

    private fun operation(op: OpCode, target: CasambiTarget, payload: ByteArray): ByteArray =
        opContext.prepareOperation(op, OperationsContext.targetCode(target), payload)

    private fun unit(id: Int): CasambiUnit? = _units.value.firstOrNull { it.id == id }

    private suspend fun send(evolution: (() -> ByteArray)?, classic: ((ClassicCommandBuilder) -> ByteArray)?) = opMutex.withLock {
        var l = synchronized(lock) { link?.takeIf { it.established } }
        if (l == null) {
            val mayReconnect = config.reconnectOnSend && synchronized(lock) { linkLost }
            if (!mayReconnect) throw NotConnectedException("Not connected.")
            log("Trying to reconnect broken connection once.")
            synchronized(lock) { linkLost = false }
            connectLocked()
            l = synchronized(lock) { link?.takeIf { it.established } } ?: throw NotConnectedException("Not connected.")
        }
        when (l.protocol) {
            CasambiProtocol.EVOLUTION -> l.sendEvolution((evolution ?: throw UnsupportedOperationException("Not supported on Evolution networks.")).invoke())
            CasambiProtocol.CLASSIC -> l.sendClassic((classic ?: throw UnsupportedOperationException("Not supported on Classic networks.")).invoke(l.classicBuilder))
            null -> throw NotConnectedException("Not connected.")
        }
    }

    // ------------------------------------------------------------------ incoming data

    private fun applyUnitState(net: LoadedNetwork, rec: UnitStateRecord) {
        val updated = synchronized(lock) {
            val list = _units.value
            val idx = list.indexOfFirst { it.id == rec.unitId }
            if (idx < 0) return@synchronized null
            val old = list[idx]
            val raw = UnitStateCodec.merge(old.type, old.state?.raw, rec.state, 0, net.rawRgb)
            val unit = old.copy(state = UnitStateCodec.decode(old.type, raw, net.rawRgb), on = rec.on, online = rec.online)
            _units.value = list.toMutableList().also { it[idx] = unit }
            unit
        }
        if (updated == null) log("State notification for unknown unit ${rec.unitId}") else _unitUpdates.tryEmit(updated)
    }

    private fun log(message: String) {
        config.logger?.invoke(message)
    }

    private fun networkUuid(address: String): String {
        val mac = CasambiAdvertisementParser.normalizeMac(address) ?: throw IllegalArgumentException("Not a Bluetooth MAC address: $address")
        return mac.replace(":", "").lowercase()
    }

    private companion object {
        // Both only read (copied into each packet), never changed.
        /** Evolution SetLevel payload for "on at the last level": level 0xFF, flags 0x05, as the reference sends it. */
        val EVOLUTION_RESTORE_LEVEL = byteArrayOf(0xFF.toByte(), 0x05)
        /** Classic's level command for the same request: level 0xFF and the four bytes the reference sends with it. */
        val CLASSIC_RESTORE_LEVEL = byteArrayOf(0xFF.toByte(), 0x01, 0x00, 0x00, 0x01)
    }

    // ------------------------------------------------------------------ one BLE connection

    private inner class Link(val net: LoadedNetwork, val address: String) {
        val inbox = Channel<BleNotification>(Channel.UNLIMITED)
        @Volatile var established = false
        @Volatile var lost = false
        @Volatile var protocol: CasambiProtocol? = null
        private val jobs = ArrayList<Job>()

        // Evolution
        private var nodeInfo: EvolutionPackets.NodeInfo? = null
        private lateinit var nonce: ByteArray
        private lateinit var encryptor: EvolutionEncryptor
        private var outPacketCount = 2

        // Classic
        private var classicInfo: ClassicPackets.ConnectionInfo? = null
        @Volatile private var headerMode = ClassicHeaderMode.CONFORMANT
        private var txChar: UUID = CasambiUuids.AUTH_CHAR
        val classicBuilder = ClassicCommandBuilder()
        private val signer = ClassicSigner(net.classicVisitorKey, net.classicManagerKey, net.cloudSessionIsManager)

        fun info() = CasambiConnectionInfo(
            address = address,
            protocol = protocol!!,
            gatewayUnitId = nodeInfo?.unitId ?: classicInfo?.unitId,
            deviceProtocolVersion = nodeInfo?.protocolVersion ?: classicInfo?.protocolVersion,
            deviceMtu = nodeInfo?.mtu ?: classicInfo?.mtu,
        )

        fun shutdown() {
            synchronized(jobs) { jobs.forEach { it.cancel() }; jobs.clear() }
            inbox.close()
        }

        private fun launchJob(block: suspend () -> Unit) {
            // UNDISPATCHED: the flow subscription must exist before the next GATT operation runs.
            val job = scope.launch(start = CoroutineStart.UNDISPATCHED) { block() }
            synchronized(jobs) { jobs.add(job) }
        }

        suspend fun open() {
            launchJob { transport.notifications.collect { inbox.trySend(it) } }
            launchJob { transport.connectionLost.collect { onConnectionLost(this) } }

            gatt("connect") { withTimeout(config.connectTimeoutMs) { transport.connect(address) } }
            try { transport.requestMtu(config.requestedMtu) } catch (e: CancellationException) { throw e } catch (e: Exception) { log("MTU request failed: $e") }

            // Protocol detection, in the reference's order:
            //  1) legacy Classic: CA51 (connection hash) readable and CA52 notifiable
            //  2) Evolution: the FE4D characteristic reads a NodeInfo packet (first byte 0x01)
            //  3) conformant Classic: the FE4D characteristic reads the connection hash
            val ca51 = tryRead(CasambiUuids.CLASSIC_HASH_CHAR)
            if (ca51 != null && ca51.size >= 8 && tryNotify(CasambiUuids.CLASSIC_DATA_CHAR)) {
                classicInfo = ClassicPackets.parseConnectionHash(ca51)
                headerMode = ClassicHeaderMode.LEGACY
                txChar = CasambiUuids.CLASSIC_DATA_CHAR
                tryNotify(CasambiUuids.CLASSIC_CA53_CHAR)
                openClassic()
                return
            }

            val first = tryRead(CasambiUuids.AUTH_CHAR)
                ?: throw ProtocolException("No supported Casambi characteristics found (Classic ca51/ca52 or EVO/Classic-conformant auth char).")

            // Deviation from the reference: a conformant Classic connection hash is random and may
            // start with 0x01 as well. It is 13 bytes long while NodeInfo has 23, and the cloud profile
            // tells Classic networks apart, so use both to avoid misdetecting one in 256 connections.
            val looksClassic = !net.hasKeyStore && net.info.protocolVersion in 0..9 && first.size < 23
            if (first.size >= 2 && first[0].toInt() == 0x01 && !looksClassic) {
                protocol = CasambiProtocol.EVOLUTION
                openEvolution()
                return
            }

            classicInfo = ClassicPackets.parseConnectionHash(first)
            headerMode = ClassicHeaderMode.CONFORMANT
            txChar = CasambiUuids.AUTH_CHAR
            tryNotify(CasambiUuids.AUTH_CHAR)
            tryNotify(CasambiUuids.CLASSIC_CONFORMANT_CA53_CHAR)
            openClassic()
        }

        fun startPump() {
            val job = scope.launch {
                for (n in inbox) {
                    try {
                        when (protocol) {
                            CasambiProtocol.EVOLUTION -> handleEvolution(n.value)
                            CasambiProtocol.CLASSIC -> handleClassic(n.value)
                            null -> Unit
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        log("Failed to process notification: $e")
                    }
                }
            }
            synchronized(jobs) { jobs.add(job) }
        }

        // ---------------------------------------------------------------- Evolution

        private suspend fun openEvolution() {
            // The reference reads the characteristic again when it starts the key exchange and uses
            // the nonce of this second read.
            val info = EvolutionPackets.parseNodeInfo(gatt("read NodeInfo") { transport.read(CasambiUuids.AUTH_CHAR) })
            nodeInfo = info
            nonce = info.nonce

            // The device initiates the key exchange as soon as notifications are enabled.
            gatt("enable notifications") { transport.enableNotifications(CasambiUuids.AUTH_CHAR) }
            val offer = awaitHandshake("the device's public key")
            if (offer.isEmpty() || offer[0].toInt() != 0x02) {
                log("Key exchange initiation from $address was type ${offer.firstOrNull()?.toInt()?.and(0xFF)}, ${offer.size} bytes.")
                throw ProtocolException("Invalid key exchange initiation.")
            }
            val devicePublicKey = EvolutionKeyExchange.decodePublicKey(offer, 1)
            val keyPair = EvolutionKeyExchange.generateKeyPair()
            val transportKey = EvolutionKeyExchange.deriveTransportKey(keyPair, devicePublicKey)

            gatt("write public key") {
                transport.write(CasambiUuids.AUTH_CHAR, EvolutionPackets.keyExchangeResponse(EvolutionKeyExchange.encodePublicKey(keyPair.public)), true)
            }
            val ack = awaitHandshake("the key exchange acknowledgement")
            if (ack.size != 1 || ack[0].toInt() != 0x03) throw ProtocolException("Failed to negotiate key!")
            encryptor = EvolutionEncryptor(transportKey)

            // Networks without a key store need no authentication.
            val key = net.bestKey() ?: return
            val auth = EvolutionPackets.authPacket(key.id, key.key, nonce, transportKey)
            gatt("write authentication") {
                transport.write(CasambiUuids.AUTH_CHAR, encryptor.encryptThenMac(auth, EvolutionPackets.outgoingNonce(nonce, 1)), true)
            }
            val response = try {
                awaitHandshake("the authentication response")
            } catch (e: ProtocolException) {
                throw AuthenticationFailedException("No authentication response from the device.", e)
            }
            val verdict = try {
                encryptor.decryptAndVerify(response, EvolutionPackets.incomingNonce(nonce, response))
            } catch (e: InvalidSignatureException) {
                throw AuthenticationFailedException("Failed to verify authentication response.", e)
            }
            // The answer is encrypted with the transport key from the key exchange, which works with
            // any node, so a valid signature proves nothing about the network key. The reference
            // stops there; the content tells: `05 <level>` with level 0 means the node rejected the
            // key (seen from a neighbouring network's node, which then drops the link after ~10 s).
            if (!EvolutionPackets.isAuthAccepted(verdict)) {
                log("Authentication rejected by $address (answer type ${verdict.firstOrNull()?.toInt()?.and(0xFF)}, level ${verdict.getOrNull(1)?.toInt()?.and(0xFF)}).")
                throw AuthenticationFailedException("The light rejected this network's key; it probably belongs to another network.")
            }
        }

        suspend fun sendEvolution(operation: ByteArray) {
            val counter = outPacketCount
            val packet = encryptor.encryptThenMac(EvolutionPackets.operationPacket(counter, operation), EvolutionPackets.outgoingNonce(nonce, counter))
            gatt("write") { transport.write(CasambiUuids.AUTH_CHAR, packet, true) }
            outPacketCount = counter + 1
        }

        private fun handleEvolution(data: ByteArray) {
            if (data.size < 4) return
            val plain = try {
                encryptor.decryptAndVerify(data, EvolutionPackets.incomingNonce(nonce, data))
            } catch (e: InvalidSignatureException) {
                // Drop the packet, keep the connection.
                log("Invalid signature for incoming packet, dropped.")
                return
            }
            if (plain.isEmpty()) return
            val sequence = (data[0].toLong() and 0xFF) or ((data[1].toLong() and 0xFF) shl 8) or
                ((data[2].toLong() and 0xFF) shl 16) or ((data[3].toLong() and 0xFF) shl 24)
            val body = plain.copyOfRange(1, plain.size)
            when (plain[0].toInt() and 0xFF) {
                EvolutionPackets.TYPE_UNIT_STATE -> EvolutionPackets.parseUnitStates(body).forEach { applyUnitState(net, it) }
                EvolutionPackets.TYPE_SWITCH_EVENT -> switchDecoder.decode(body, sequence).first.forEach { _switchEvents.tryEmit(it) }
                // The network's own idea of its configuration is ignored; the cloud profile is used.
                EvolutionPackets.TYPE_NETWORK_CONFIG -> Unit
                else -> Unit
            }
        }

        // ---------------------------------------------------------------- Classic

        private suspend fun openClassic() {
            protocol = CasambiProtocol.CLASSIC
            // The official app seeds the command id with a random byte.
            classicBuilder.div = random.nextInt(255) + 1
            val info = classicInfo!!

            // Classic has no key exchange. The device stays silent until it has seen the "version"
            // packet; the official app follows up with a time-sync. Both are best effort.
            delay(100)
            try {
                transport.write(txChar, signer.frame(ClassicPackets.VERSION, info.connHash8, headerMode, ClassicKeyPreference.VISITOR), false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("Classic version packet failed: $e")
            }
            val conformant = headerMode == ClassicHeaderMode.CONFORMANT
            val timeSync = ClassicPackets.timeSync(if (conformant) 7 else 10, ZonedDateTime.now(), net.longitude, net.latitude)
            try {
                transport.write(
                    if (conformant) CasambiUuids.CLASSIC_CONFORMANT_CA51_CHAR else CasambiUuids.CLASSIC_HASH_CHAR,
                    signer.frame(timeSync, info.connHash8, headerMode, ClassicKeyPreference.VISITOR),
                    true,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("Classic time-sync failed: $e")
            }
        }

        suspend fun sendClassic(command: ByteArray) {
            val packet = signer.frame(command, classicInfo!!.connHash8, headerMode, ClassicKeyPreference.AUTO)
            gatt("write") { transport.write(txChar, packet, true) }
        }

        private fun handleClassic(data: ByteArray) {
            val frame = ClassicPackets.parseNotification(data, classicInfo!!.connHash8, net.classicVisitorKey, net.classicManagerKey, headerMode) ?: return
            // Follow the device if it frames differently than assumed ("raw" is not a header mode).
            if (frame.mode == ClassicPackets.RxMode.CONFORMANT && headerMode != ClassicHeaderMode.CONFORMANT) headerMode = ClassicHeaderMode.CONFORMANT
            if (frame.mode == ClassicPackets.RxMode.LEGACY && headerMode != ClassicHeaderMode.LEGACY) headerMode = ClassicHeaderMode.LEGACY

            val payload = frame.payload
            if (payload.isEmpty()) return
            when (payload[0].toInt() and 0xFF) {
                0 -> Unit // network configuration
                255 -> Unit // log message
                else -> ClassicPackets.parseUnitStates(payload).forEach { applyUnitState(net, it) }
            }
        }

        // ---------------------------------------------------------------- helpers

        private suspend fun awaitHandshake(what: String): ByteArray =
            try {
                withTimeout(config.handshakeTimeoutMs) { inbox.receive() }.value
            } catch (e: TimeoutCancellationException) {
                throw ProtocolException("Timed out waiting for $what.")
            } catch (e: ClosedReceiveChannelException) {
                throw BluetoothException("Connection lost while waiting for $what.")
            }

        private suspend fun tryRead(characteristic: UUID): ByteArray? =
            try {
                transport.read(characteristic)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }

        private suspend fun tryNotify(characteristic: UUID): Boolean =
            try {
                transport.enableNotifications(characteristic)
                true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                false
            }

        private suspend fun <T> gatt(what: String, block: suspend () -> T): T =
            try {
                block()
            } catch (e: TimeoutCancellationException) {
                throw BluetoothException("Bluetooth $what timed out.", e)
            } catch (e: CancellationException) {
                throw e
            } catch (e: CasambiException) {
                throw e
            } catch (e: Exception) {
                throw BluetoothException("Bluetooth $what failed: ${e.message ?: e}", e)
            }
    }
}
