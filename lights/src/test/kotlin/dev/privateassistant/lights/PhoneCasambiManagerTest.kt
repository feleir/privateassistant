package dev.privateassistant.lights

import dev.privateassistant.casambi.CasambiConnectionState
import dev.privateassistant.casambi.CasambiGroup
import dev.privateassistant.casambi.CasambiNetworkInfo
import dev.privateassistant.casambi.CasambiScene
import dev.privateassistant.casambi.CasambiTarget
import dev.privateassistant.casambi.CasambiUnit
import dev.privateassistant.casambi.UnitControl
import dev.privateassistant.casambi.UnitControlType
import dev.privateassistant.casambi.UnitState
import dev.privateassistant.casambi.UnitType
import dev.privateassistant.lights.casambi.BleScanner
import dev.privateassistant.lights.casambi.CachedGroup
import dev.privateassistant.lights.casambi.CachedScene
import dev.privateassistant.lights.casambi.CachedUnit
import dev.privateassistant.lights.casambi.CasambiSession
import dev.privateassistant.lights.casambi.ConnectionPhase
import dev.privateassistant.lights.casambi.FoundNetwork
import dev.privateassistant.lights.casambi.LightsSnapshot
import dev.privateassistant.lights.casambi.LightsStore
import dev.privateassistant.lights.casambi.PhoneCasambiManager
import dev.privateassistant.lights.casambi.SeenNode
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class PhoneCasambiManagerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun sampleNetworkInfo(): CasambiNetworkInfo = CasambiNetworkInfo(
        uuid = "aabbccddeeff",
        id = "net-1",
        name = "Home Lights",
        revision = 1,
        protocolVersion = 11,
        grade = 1,
        groups = listOf(CasambiGroup(1, "Living Room", listOf(10, 11))),
        scenes = listOf(CasambiScene(5, "Evening")),
    )

    private fun sampleUnits(): List<CasambiUnit> {
        val dimmableTempType = UnitType(
            id = 1,
            model = "Spot",
            manufacturer = "Test",
            mode = "TW",
            stateLength = 4,
            controls = listOf(
                UnitControl(UnitControlType.DIMMER, 0, 8, 0, false),
                UnitControl(UnitControlType.TEMPERATURE, 8, 8, 0, false, min = 2700, max = 6500),
            ),
        )
        val switchType = UnitType(
            id = 2,
            model = "Relay",
            manufacturer = "Test",
            mode = "OnOff",
            stateLength = 1,
            controls = listOf(UnitControl(UnitControlType.ONOFF, 0, 1, 0, false)),
        )
        return listOf(
            CasambiUnit(
                id = 10,
                uuid = "u10",
                address = "AA:BB:CC:DD:EE:10",
                name = "Floor Lamp",
                firmwareVersion = "1.0",
                type = dimmableTempType,
                state = UnitState(dimmer = 200, temperature = 3000),
                on = true,
                online = true,
            ),
            CasambiUnit(
                id = 11,
                uuid = "u11",
                address = "AA:BB:CC:DD:EE:11",
                name = "Table Lamp",
                firmwareVersion = "1.0",
                type = switchType,
                state = UnitState(onOff = false),
                on = false,
                online = true,
            ),
        )
    }

    private fun seededStore(): LightsStore {
        val store = LightsStore(tempFolder.newFolder())
        store.saveSnapshot(
            LightsSnapshot(
                networkAddress = "AA:BB:CC:DD:EE:FF",
                networkName = "Home Lights",
                groups = listOf(
                    CachedGroup(id = 1, name = "Living Room", unitIds = listOf(10, 11), isOn = true, level = 200),
                ),
                units = listOf(
                    CachedUnit(
                        id = 10,
                        name = "Floor Lamp",
                        address = "AA:BB:CC:DD:EE:10",
                        groupId = 1,
                        isOn = true,
                        level = 200,
                        colorTempK = 3000,
                        minColorTempK = 2700,
                        maxColorTempK = 6500,
                        supportsDimmer = true,
                        supportsColorTemp = true,
                    ),
                    CachedUnit(
                        id = 11,
                        name = "Table Lamp",
                        address = "AA:BB:CC:DD:EE:11",
                        groupId = 1,
                        isOn = false,
                        level = 0,
                        supportsDimmer = false,
                    ),
                ),
                scenes = listOf(CachedScene(id = 5, name = "Evening")),
            ),
        )
        return store
    }

    @Test
    fun cachedSnapshotRoundTripsAndStartsDisconnected() = runTest {
        val dir = tempFolder.newFolder()
        val original = LightsSnapshot(
            networkAddress = "AA:BB:CC:DD:EE:FF",
            networkName = "Home Lights",
            groups = listOf(CachedGroup(1, "Kitchen", listOf(2), isOn = true, level = 128)),
            units = listOf(CachedUnit(2, "Island", groupId = 1, isOn = true, level = 128, supportsDimmer = true)),
            scenes = listOf(CachedScene(7, "Dinner")),
            pinnedIds = listOf("group:1", "scene:7"),
        )
        LightsStore(dir).saveSnapshot(original)

        val reloadedStore = LightsStore(dir)
        assertEquals(original, reloadedStore.loadSnapshot())

        val session = FakeCasambiSession(sampleNetworkInfo(), sampleUnits())
        val manager = PhoneCasambiManager(
            session = session,
            store = reloadedStore,
            scanner = FakeBleScanner(),
            scope = backgroundScope,
        )
        runCurrent()

        assertEquals(original, manager.snapshot.value)
        assertEquals(ConnectionPhase.IDLE, manager.phase.value)
        assertEquals(0, session.connectCalls)
    }

    @Test
    fun onDemandCommandConnectsAndAutoDisconnectsAfterIdleTimeout() = runTest {
        val store = seededStore()
        val session = FakeCasambiSession(sampleNetworkInfo(), sampleUnits())
        var widgetUpdates = 0
        val manager = PhoneCasambiManager(
            session = session,
            store = store,
            scanner = FakeBleScanner(),
            scope = backgroundScope,
            idleTimeoutMs = 45_000L,
            onStateChanged = { widgetUpdates++ },
        )

        assertEquals(0, session.connectCalls)
        assertEquals(ConnectionPhase.IDLE, manager.phase.value)

        manager.setAllOff()

        assertEquals(1, session.connectCalls)
        assertEquals(listOf("turnOff:Network"), session.commands)
        assertEquals(ConnectionPhase.CONNECTED, manager.phase.value)
        assertFalse(manager.snapshot.value.groups.first().isOn)
        assertTrue(widgetUpdates > 0)

        // Still connected just before the 45 s idle grace period elapses.
        advanceTimeBy(44_000L)
        runCurrent()
        assertEquals(0, session.disconnectCalls)
        assertEquals(ConnectionPhase.CONNECTED, manager.phase.value)

        // Automatically disconnects once the 45 s grace period expires.
        advanceTimeBy(1_500L)
        runCurrent()
        assertEquals(1, session.disconnectCalls)
        assertEquals(ConnectionPhase.IDLE, manager.phase.value)
    }

    @Test
    fun activeHoldPreventsIdleDisconnectUntilAllHoldsReleased() = runTest {
        val store = seededStore()
        val session = FakeCasambiSession(sampleNetworkInfo(), sampleUnits())
        val manager = PhoneCasambiManager(
            session = session,
            store = store,
            scanner = FakeBleScanner(),
            scope = backgroundScope,
            idleTimeoutMs = 45_000L,
        )

        val hold1 = manager.acquireHold()
        val hold2 = manager.acquireHold()
        runCurrent()

        assertEquals(2, manager.activeHoldCount)
        assertEquals(1, session.connectCalls)
        assertEquals(ConnectionPhase.CONNECTED, manager.phase.value)

        // Releasing hold1 twice is idempotent and does NOT disconnect while hold2 is still active.
        hold1.release()
        hold1.release()
        assertEquals(1, manager.activeHoldCount)

        advanceTimeBy(120_000L)
        runCurrent()
        assertEquals(0, session.disconnectCalls)
        assertEquals(ConnectionPhase.CONNECTED, manager.phase.value)

        // Releasing the final hold starts the 45 s countdown.
        hold2.release()
        assertEquals(0, manager.activeHoldCount)
        advanceTimeBy(44_000L)
        runCurrent()
        assertEquals(0, session.disconnectCalls)

        advanceTimeBy(1_500L)
        runCurrent()
        assertEquals(1, session.disconnectCalls)
        assertEquals(ConnectionPhase.IDLE, manager.phase.value)
    }

    @Test
    fun commandsDispatchAndUpdateCachedSnapshot() = runTest {
        val store = seededStore()
        val session = FakeCasambiSession(sampleNetworkInfo(), sampleUnits())
        val manager = PhoneCasambiManager(
            session = session,
            store = store,
            scanner = FakeBleScanner(),
            scope = backgroundScope,
            idleTimeoutMs = 45_000L,
        )

        // Toggle Living Room (currently on -> turns off)
        manager.toggleGroup(1)
        assertFalse(manager.snapshot.value.groups.first().isOn)

        // Set group level to 180 -> turns on at 180
        manager.setGroupLevel(1, 180)
        assertTrue(manager.snapshot.value.groups.first().isOn)
        assertEquals(180, manager.snapshot.value.groups.first().level)

        // Toggle unit 11 (currently on from setGroupLevel -> turns off)
        manager.toggleUnit(11)
        assertFalse(manager.snapshot.value.units.first { it.id == 11 }.isOn)

        // Set unit 10 level & color temp (clamped to 2700..6500)
        manager.setUnitLevel(10, 120)
        manager.setUnitColorTemp(10, 9000)
        val unit10 = manager.snapshot.value.units.first { it.id == 10 }
        assertEquals(120, unit10.level)
        assertEquals(6500, unit10.colorTempK)

        // Activate scene 5
        manager.activateScene(5)

        assertEquals(
            listOf(
                "turnOff:Group(1)",
                "setLevel:Group(1):180",
                "turnOff:Unit(11)",
                "setLevel:Unit(10):120",
                "setColorTemp:Unit(10):6500",
                "activateScene:5:255",
            ),
            session.commands,
        )
        // Reused a single BLE connection across all commands.
        assertEquals(1, session.connectCalls)
    }

    @Test
    fun setupPinningAndForgetLifecycle() = runTest {
        val store = LightsStore(tempFolder.newFolder())
        val session = FakeCasambiSession(sampleNetworkInfo(), sampleUnits())
        val manager = PhoneCasambiManager(
            session = session,
            store = store,
            scanner = FakeBleScanner(),
            scope = backgroundScope,
            idleTimeoutMs = 45_000L,
        )

        assertEquals(ConnectionPhase.NOT_CONFIGURED, manager.phase.value)

        val err = manager.setup("AA:BB:CC:DD:EE:FF", "Fallback", "secret")
        assertNull(err)
        assertTrue(manager.snapshot.value.isConfigured)
        assertEquals("Home Lights", manager.snapshot.value.networkName)

        manager.togglePinned("group:1")
        manager.togglePinned("scene:5")
        assertEquals(listOf("group:1", "scene:5"), manager.snapshot.value.pinnedIds)
        manager.togglePinned("group:1")
        assertEquals(listOf("scene:5"), manager.snapshot.value.pinnedIds)

        manager.forget()
        advanceUntilIdle()
        assertFalse(manager.snapshot.value.isConfigured)
        assertEquals(ConnectionPhase.NOT_CONFIGURED, manager.phase.value)
        assertEquals(listOf("AA:BB:CC:DD:EE:FF"), session.forgotten)
        assertFalse(store.loadSnapshot().isConfigured)
    }

    @Test
    fun fastPathReconnectSkipsBleScanAndFallsBackOnFailure() = runTest {
        val store = seededStore()
        val scanner = FakeBleScanner()
        val session = FakeCasambiSession(sampleNetworkInfo(), sampleUnits())
        val manager = PhoneCasambiManager(
            session = session,
            store = store,
            scanner = scanner,
            scope = backgroundScope,
            idleTimeoutMs = 90_000L,
        )

        // First connect has no cached lastGatewayAddress -> runs brief scan and saves the winning node.
        manager.toggleGroup(1)
        assertEquals(1, scanner.scanBrieflyCalls)
        assertEquals("AA:BB:CC:DD:EE:FF", manager.snapshot.value.lastGatewayAddress)
        assertEquals("AA:BB:CC:DD:EE:FF", store.loadSnapshot().lastGatewayAddress)

        // Wait for 90 s idle auto-disconnect.
        advanceTimeBy(91_000L)
        runCurrent()
        assertEquals(ConnectionPhase.IDLE, manager.phase.value)

        // Reconnect hits fast path directly -> NO scanBriefly call!
        manager.toggleGroup(1)
        assertEquals(1, scanner.scanBrieflyCalls)
        assertEquals(2, session.connectCalls)

        // Wait for disconnect again, then fail direct connect once to verify fallback to BLE scan.
        advanceTimeBy(91_000L)
        runCurrent()
        session.failNextConnect = true
        manager.toggleGroup(1)
        assertEquals(2, scanner.scanBrieflyCalls)
        assertEquals(ConnectionPhase.CONNECTED, manager.phase.value)
    }

    @Test
    fun supportsAllEightQuickSettingsTileSlots() = runTest {
        val store = seededStore()
        val manager = PhoneCasambiManager(
            session = FakeCasambiSession(sampleNetworkInfo(), sampleUnits()),
            store = store,
            scanner = FakeBleScanner(),
            scope = backgroundScope,
        )

        for (slot in 0 until PhoneCasambiManager.QUICK_TILE_SLOTS) {
            manager.setQuickTile(slot, "group:1")
            manager.setQuickTileIcon(slot, "sofa")
        }
        assertEquals(8, manager.snapshot.value.quickTileIds.size)
        assertEquals("group:1", manager.snapshot.value.quickTileIds[7])
        assertEquals("sofa", manager.snapshot.value.quickTileIcons[7])

        // Out-of-range slot is ignored cleanly.
        manager.setQuickTile(8, "group:1")
        assertEquals(8, manager.snapshot.value.quickTileIds.size)
    }
}

internal class FakeCasambiSession(
    private val info: CasambiNetworkInfo,
    private val initialUnits: List<CasambiUnit>,
) : CasambiSession {
    private val _connectionState = MutableStateFlow(CasambiConnectionState.DISCONNECTED)
    private val _network = MutableStateFlow<CasambiNetworkInfo?>(null)
    private val _units = MutableStateFlow<List<CasambiUnit>>(emptyList())

    override val connectionState: StateFlow<CasambiConnectionState> = _connectionState
    override val network: StateFlow<CasambiNetworkInfo?> = _network
    override val units: StateFlow<List<CasambiUnit>> = _units

    var connectCalls = 0
    var disconnectCalls = 0
    var failNextConnect = false
    val commands = mutableListOf<String>()
    val forgotten = mutableListOf<String>()

    override suspend fun setup(address: String, password: String): CasambiNetworkInfo {
        _network.value = info
        _units.value = initialUnits
        return info
    }

    override suspend fun loadCached(address: String): Boolean {
        _network.value = info
        _units.value = initialUnits.map { it.copy(state = null, on = false, online = false) }
        return true
    }

    override suspend fun connect(gatewayAddress: String?) {
        connectCalls++
        if (failNextConnect) {
            failNextConnect = false
            throw java.io.IOException("Simulated transient BLE error")
        }
        _connectionState.value = CasambiConnectionState.CONNECTED
    }

    override suspend fun disconnect() {
        if (_connectionState.value != CasambiConnectionState.DISCONNECTED) {
            disconnectCalls++
        }
        _connectionState.value = CasambiConnectionState.DISCONNECTED
    }

    override fun forget(address: String) {
        forgotten += address
        _network.value = null
        _units.value = emptyList()
    }

    private fun targetLabel(target: CasambiTarget): String = when (target) {
        is CasambiTarget.Group -> "Group(${target.id})"
        is CasambiTarget.Unit -> "Unit(${target.id})"
        CasambiTarget.Network -> "Network"
    }

    override suspend fun turnOn(target: CasambiTarget) {
        commands += "turnOn:${targetLabel(target)}"
    }

    override suspend fun turnOff(target: CasambiTarget) {
        commands += "turnOff:${targetLabel(target)}"
    }

    override suspend fun setLevel(target: CasambiTarget, level: Int) {
        commands += "setLevel:${targetLabel(target)}:$level"
    }

    override suspend fun setColorTemperature(target: CasambiTarget, kelvin: Int) {
        commands += "setColorTemp:${targetLabel(target)}:$kelvin"
    }

    override suspend fun activateScene(sceneId: Int, level: Int) {
        commands += "activateScene:$sceneId:$level"
    }
}

internal class FakeBleScanner(
    private val permissionGranted: Boolean = true,
    private val bluetoothOn: Boolean = true,
) : BleScanner {
    var scanBrieflyCalls = 0
    override fun hasPermission(): Boolean = permissionGranted
    override fun isBluetoothEnabled(): Boolean = bluetoothOn
    override fun seenNodes(): Collection<SeenNode> = emptyList()
    override fun forgetNode(address: String) = Unit
    override fun clearSeen() = Unit
    override fun nowElapsedMs(): Long = 0L
    override suspend fun scanBriefly(members: Set<String>) {
        scanBrieflyCalls++
    }
    override fun startSetupScan(
        onFound: (FoundNetwork) -> Unit,
        onError: (String) -> Unit,
        onStopped: () -> Unit,
    ): Boolean = true

    override fun stopSetupScan() = Unit
}
