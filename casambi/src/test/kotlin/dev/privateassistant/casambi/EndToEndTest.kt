package dev.privateassistant.casambi

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

class EndToEndTest {
    private val store = InMemoryCasambiStore()
    private val clients = ArrayList<CasambiClient>()
    private val config = CasambiConfig(handshakeTimeoutMs = 500)

    private fun client(transport: BleTransport, cloud: FakeCloud, config: CasambiConfig = this.config) =
        CasambiClient(transport, cloud, store, config).also { clients.add(it) }

    @AfterTest
    fun tearDown() = clients.forEach { it.close() }

    private fun test(block: suspend CoroutineScope.() -> Unit) = runBlocking { withTimeout(20_000) { block() } }

    private suspend fun CasambiClient.awaitUnit(id: Int, predicate: (CasambiUnit) -> Boolean): CasambiUnit =
        withTimeout(5_000) { units.first { list -> list.any { it.id == id && predicate(it) } } }.first { it.id == id }

    private suspend fun awaitTrue(what: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 5_000
        while (!condition()) {
            check(System.currentTimeMillis() < deadline) { "timed out waiting for $what" }
            kotlinx.coroutines.delay(5)
        }
    }

    // ------------------------------------------------------------------ Evolution

    @Test
    fun evolutionConnectAuthenticateCommandAndState() = test {
        val device = FakeEvolutionDevice()
        val cloud = FakeCloud(evolution = true)
        val c = client(device, cloud)

        assertFailsWith<NotConnectedException> { c.connect() }
        val info = c.setup(TEST_MAC, TEST_PASSWORD)
        assertEquals("Home", info.name)
        assertEquals(CasambiConnectionState.DISCONNECTED, c.connectionState.value)
        assertEquals(listOf(5, 6), c.units.value.map { it.id })
        assertEquals(listOf(12), c.scenes.map { it.id })

        c.connect()
        assertEquals(CasambiConnectionState.CONNECTED, c.connectionState.value)
        assertEquals(CasambiProtocol.EVOLUTION, c.protocol)
        assertEquals(listOf(TEST_MAC), device.connectedTo)
        assertEquals(247, device.requestedMtu)
        assertEquals(2, device.reads) // detection + key exchange, like the reference
        val conn = assertNotNull(c.connectionInfo.value)
        assertEquals(0x18, conn.gatewayUnitId)
        assertEquals(11, conn.deviceProtocolVersion)
        assertEquals(0x9e, conn.deviceMtu)

        // handshake as seen by the device: public key, then the authentication with the admin key
        assertEquals(67, device.writes[0].value.size)
        assertTrue(device.writes.all { it.withResponse && it.characteristic == CasambiUuids.AUTH_CHAR })
        assertEquals(1, device.authPackets.size)
        assertEquals(0x04, device.authPackets[0][0].toInt())
        assertEquals(7, device.authPackets[0][1].toInt())

        // commands: the first operation uses packet counter 2 and origin 1
        c.setLevel(CasambiTarget.Unit(5), 0x80)
        c.turnOn(CasambiTarget.Group(10))
        c.setColorTemperature(CasambiTarget.Network, 2700)
        c.setRgb(CasambiTarget.Unit(6), Rgb(255, 128, 0))
        c.setVertical(CasambiTarget.Unit(5), 0x64)
        c.setWhite(CasambiTarget.Unit(5), 0xC8)
        c.setSlider(CasambiTarget.Unit(5), 0x11)
        c.activateScene(12, 0x7F)
        c.turnOff(CasambiTarget.Network)
        c.setUnitState(5, UnitState(dimmer = 0x40, temperature = 6000))
        assertEquals(
            listOf(
                "2801" + "01" + "0001" + "0501" + "0000" + "80",
                "2802" + "01" + "0002" + "0a02" + "0000" + "ff05",
                "2801" + "03" + "0003" + "0000" + "0000" + "36",
                "2803" + "07" + "0004" + "0601" + "0000" + "5600ff", // hue 86/1023 (LE), saturation 255
                "2801" + "04" + "0005" + "0501" + "0000" + "64",
                "2801" + "05" + "0006" + "0501" + "0000" + "c8",
                "2801" + "0c" + "0007" + "0501" + "0000" + "11",
                "2801" + "01" + "0008" + "0c04" + "0000" + "7f",
                "2801" + "01" + "0009" + "0000" + "0000" + "00",
                "2802" + "30" + "000a" + "0501" + "0000" + "40ff",
            ),
            device.operations.map { it.toHex() },
        )
        assertEquals("02000000", device.writes[2].value.copyOfRange(0, 4).toHex())
        assertEquals("03000000", device.writes[3].value.copyOfRange(0, 4).toHex())
        assertTrue(device.errors.isEmpty(), device.errors.toString())
        assertFailsWith<IllegalArgumentException> { c.setLevel(CasambiTarget.Unit(5), 256) }
        assertFailsWith<IllegalArgumentException> { c.setXy(CasambiTarget.Unit(5), Xy(0.3, 0.3)) } // no XY control

        // state notification: unit 5 on+online, dimmer 0x80, temperature byte 0x7f; unit 6 online but off
        val updates = async(start = CoroutineStart.UNDISPATCHED) { c.unitUpdates.first { it.id == 6 } }
        device.pushGarbage() // dropped, connection survives
        device.push(9, bytes(1, 2, 3)) // network config: ignored
        device.push(6, bytes(5, 0x03, 0x10, 0x80, 0x7F) + bytes(6, 0x02, 0x10, 0x00, 0x00) + bytes(77, 0x03, 0x00, 0x01))
        val kitchen = c.awaitUnit(5) { it.state != null }
        assertTrue(kitchen.online)
        assertTrue(kitchen.on)
        assertTrue(kitchen.isOn)
        assertEquals(0x80, kitchen.state!!.dimmer)
        assertEquals(4343, kitchen.state.temperature)
        val hall = updates.await()
        assertTrue(hall.online)
        assertFalse(hall.isOn)
        assertEquals(0, hall.state!!.dimmer)

        // a later update replaces the snapshot
        device.push(6, bytes(5, 0x02, 0x10, 0x00, 0x7F))
        assertFalse(c.awaitUnit(5) { !it.on }.isOn)
        assertEquals(CasambiConnectionState.CONNECTED, c.connectionState.value)
    }

    @Test
    fun evolutionSwitchEventsAreEmitted() = test {
        val device = FakeEvolutionDevice()
        val c = client(device, FakeCloud())
        c.setup(TEST_MAC, TEST_PASSWORD)
        c.connect()
        val event = async(start = CoroutineStart.UNDISPATCHED) { c.switchEvents.first() }
        // ButtonEvent1 press from unit 32 (captured frame), sent twice (mesh re-flood)
        val press = hex("0803" + "1e" + "20b1" + "2006" + "0004" + "890002")
        device.push(7, press)
        device.push(7, press)
        val ev = event.await()
        assertEquals(32, ev.unitId)
        assertEquals(1, ev.button)
        assertEquals(SwitchEventType.BUTTON_PRESS, ev.type)
        assertEquals(2L, ev.packetSequence) // the device used counter 1 for the authentication response
    }

    @Test
    fun forgettingTheLoadedNetworkUnloadsItsUnitsGroupsAndScenes() = test {
        val device = FakeEvolutionDevice()
        val c = client(device, FakeCloud())
        c.setup(TEST_MAC, TEST_PASSWORD)
        c.connect()
        assertFailsWith<IllegalStateException> { c.forget(TEST_MAC) }
        c.disconnect()
        c.forget(TEST_MAC)
        assertNull(c.network.value)
        assertTrue(c.units.value.isEmpty())
        assertTrue(c.scenes.isEmpty())
        assertFalse(c.isCached(TEST_MAC))
        assertFailsWith<NotConnectedException> { c.connect() }
    }

    @Test
    fun evolutionOfflineReconnectFromCacheNeedsNoCloud() = test {
        val cloud = FakeCloud()
        client(FakeEvolutionDevice(), cloud).setup(TEST_MAC, TEST_PASSWORD)

        // "app restart": new client, same store, no internet
        cloud.reachable = false
        cloud.requests.clear()
        val device = FakeEvolutionDevice()
        val c = client(device, cloud)
        assertTrue(c.isCached("aabbccddee01"))
        assertFalse(c.loadCached("11:22:33:44:55:66"))
        assertTrue(c.loadCached(TEST_MAC))
        c.connect()
        c.turnOn(CasambiTarget.Unit(5))
        assertEquals(1, device.operations.size)
        assertEquals(0, cloud.requests.size)
    }

    @Test
    fun evolutionWithoutKeyStoreKeysSkipsAuthentication() = test {
        // a network profile with an empty key store: the channel is usable right after the key exchange
        store.put("casambi/$TEST_UUID/networkid", TEST_NETWORK_ID)
        store.put("casambi/$TEST_UUID/network", networkJson(3, evolution = true).replace(Regex("\"keys\":\\[.*?]", RegexOption.DOT_MATCHES_ALL), "\"keys\":[]"))
        store.put("casambi/types/100", """{"expires":${Long.MAX_VALUE / 2},"fixture":$FIXTURE_100}""")
        val device = FakeEvolutionDevice(sessionKey = null)
        val c = client(device, FakeCloud().apply { reachable = false })
        assertTrue(c.loadCached(TEST_MAC))
        c.connect()
        c.setLevel(CasambiTarget.Unit(5), 1)
        assertEquals(2, device.writes.size)
        assertEquals(1, device.operations.size)
    }

    @Test
    fun evolutionAuthenticationFailures() = test {
        for (behaviour in listOf(FakeEvolutionDevice.AuthBehaviour.SILENT, FakeEvolutionDevice.AuthBehaviour.BAD_MAC, FakeEvolutionDevice.AuthBehaviour.REJECT)) {
            val device = FakeEvolutionDevice().apply { authBehaviour = behaviour }
            val c = client(device, FakeCloud())
            c.setup(TEST_MAC, TEST_PASSWORD)
            assertFailsWith<AuthenticationFailedException>(behaviour.name) { c.connect() }
            assertEquals(CasambiConnectionState.DISCONNECTED, c.connectionState.value)
            assertFalse(device.connected)
            assertFailsWith<NotConnectedException> { c.setLevel(CasambiTarget.Network, 1) }
        }
        // the device expects another session key than the cloud handed out
        val device = FakeEvolutionDevice(sessionKey = ByteArray(16) { 9 })
        val c = client(device, FakeCloud())
        c.setup(TEST_MAC, TEST_PASSWORD)
        assertFailsWith<AuthenticationFailedException> { c.connect() }
        assertEquals(CasambiConnectionState.DISCONNECTED, c.connectionState.value)
    }

    /**
     * Regression (tablet, 25 Nov 2026): a node of a neighbouring network with the same advertised
     * name completes the key exchange, then answers the authentication with `05 00` ("level 0").
     * The client took any well-signed answer as success, reported CONNECTED, and every unit stayed
     * offline until the node hung up 10 s later. CONNECTED must mean the key was accepted.
     */
    @Test
    fun evolutionNodeOfAnotherNetworkIsNotConnected() = test {
        val device = FakeEvolutionDevice().apply { authBehaviour = FakeEvolutionDevice.AuthBehaviour.REJECT }
        val c = client(device, FakeCloud())
        c.setup(TEST_MAC, TEST_PASSWORD)
        val states = ArrayList<CasambiConnectionState>()
        val watcher = launch(start = CoroutineStart.UNDISPATCHED) { c.connectionState.collect { states.add(it) } }
        val e = assertFailsWith<AuthenticationFailedException> { c.connect() }
        watcher.cancel()
        assertTrue("another network" in e.message.orEmpty(), e.message)
        assertFalse(CasambiConnectionState.CONNECTED in states, "states: $states")
        assertNull(c.connectionInfo.value)
        assertFalse(device.connected)
    }

    @Test
    fun connectFailureIsABluetoothException() = test {
        val device = FakeEvolutionDevice().apply { failConnect = true }
        val c = client(device, FakeCloud())
        c.setup(TEST_MAC, TEST_PASSWORD)
        assertFailsWith<BluetoothException> { c.connect() }
        assertEquals(CasambiConnectionState.DISCONNECTED, c.connectionState.value)
        // and it can be retried
        device.failConnect = false
        c.connect()
        assertEquals(CasambiConnectionState.CONNECTED, c.connectionState.value)
    }

    @Test
    fun lostLinkIsSurfacedAndNextCommandReconnectsOnce() = test {
        val device = FakeEvolutionDevice()
        val c = client(device, FakeCloud())
        c.setup(TEST_MAC, TEST_PASSWORD)
        c.connect()
        device.push(6, bytes(5, 0x03, 0x10, 0x80, 0x7F))
        c.awaitUnit(5) { it.online }

        val seen = async(start = CoroutineStart.UNDISPATCHED) { c.unitUpdates.first { it.id == 5 && !it.online } to c.connectionState.value }
        device.dropLink()
        val (unit, stateSeenByObserver) = seen.await()
        assertFalse(unit.online)
        assertEquals(0x80, unit.state!!.dimmer) // last known state is kept
        assertEquals(CasambiConnectionState.DISCONNECTED, stateSeenByObserver)
        assertEquals(CasambiConnectionState.DISCONNECTED, c.connectionState.value)
        assertNull(c.protocol)

        // one reconnect attempt on the next command (as the reference does) ...
        c.setLevel(CasambiTarget.Unit(5), 0x10)
        assertEquals(2, device.connectedTo.size)
        assertEquals(CasambiConnectionState.CONNECTED, c.connectionState.value)
        assertEquals("10", device.operations.last().toHex().takeLast(2))

        // ... but only one: when the device is gone the command fails and nothing loops
        device.failConnect = true
        device.dropLink()
        awaitTrue("disconnect") { c.connectionState.value == CasambiConnectionState.DISCONNECTED }
        assertFailsWith<BluetoothException> { c.setLevel(CasambiTarget.Unit(5), 0x20) }
        assertFailsWith<NotConnectedException> { c.setLevel(CasambiTarget.Unit(5), 0x20) }
        assertEquals(2, device.connectedTo.size)
    }

    @Test
    fun explicitDisconnectDoesNotReconnect() = test {
        val device = FakeEvolutionDevice()
        val c = client(device, FakeCloud())
        c.setup(TEST_MAC, TEST_PASSWORD)
        c.connect()
        c.disconnect()
        assertEquals(CasambiConnectionState.DISCONNECTED, c.connectionState.value)
        assertFalse(device.connected)
        assertFailsWith<NotConnectedException> { c.turnOn(CasambiTarget.Network) }
        assertEquals(1, device.connectedTo.size)
        c.disconnect() // idempotent
        c.connect("AA:BB:CC:DD:EE:02") // another node of the network as gateway
        assertEquals("AA:BB:CC:DD:EE:02", device.connectedTo.last())
    }

    @Test
    fun reconnectOnSendCanBeDisabled() = test {
        val device = FakeEvolutionDevice()
        val c = client(device, FakeCloud(), CasambiConfig(reconnectOnSend = false, handshakeTimeoutMs = 500))
        c.setup(TEST_MAC, TEST_PASSWORD)
        c.connect()
        device.dropLink()
        awaitTrue("disconnect") { c.connectionState.value == CasambiConnectionState.DISCONNECTED }
        assertFailsWith<NotConnectedException> { c.turnOn(CasambiTarget.Network) }
        assertEquals(1, device.connectedTo.size)
    }

    @Test
    fun maxProtocolVersionIsEnforcedWhenConfigured() = test {
        val c = client(FakeEvolutionDevice(), FakeCloud(), CasambiConfig(maxProtocolVersion = 9))
        val e = assertFailsWith<UnsupportedProtocolVersionException> { c.setup(TEST_MAC, TEST_PASSWORD) }
        assertEquals(10, e.version)
        assertNull(c.network.value)
    }

    // ------------------------------------------------------------------ Classic

    private fun classicCommand(device: FakeClassicDevice, write: Write, conformant: Boolean, expectedSeq: Int?): ByteArray {
        val v = write.value
        return if (conformant) {
            assertEquals(0x02, v[0].toInt()) // visitor
            val signed = v.copyOfRange(5, v.size)
            assertContentEquals(ClassicCrypto.cmacPrefix(TEST_VISITOR_KEY, device.connHash, signed, 4), v.copyOfRange(1, 5))
            assertEquals(expectedSeq, ((signed[0].toInt() and 0xFF) shl 8) or (signed[1].toInt() and 0xFF))
            signed.copyOfRange(2, signed.size)
        } else {
            val cmd = v.copyOfRange(4, v.size)
            assertContentEquals(ClassicCrypto.cmacPrefix(TEST_VISITOR_KEY, device.connHash, cmd, 4), v.copyOfRange(0, 4))
            cmd
        }
    }

    private suspend fun classicRoundTrip(conformant: Boolean) {
        val device = FakeClassicDevice(conformant)
        val c = client(device, FakeCloud(evolution = false))
        c.setup(TEST_MAC, TEST_PASSWORD)
        c.connect()
        assertEquals(CasambiConnectionState.CONNECTED, c.connectionState.value)
        assertEquals(CasambiProtocol.CLASSIC, c.protocol)
        assertEquals(listOf(device.dataChar), device.enabled.toList())
        assertEquals(1, c.connectionInfo.value!!.gatewayUnitId)
        assertEquals(5, c.connectionInfo.value!!.deviceProtocolVersion)

        // bootstrap: "version" on the data channel (write without response), then a time-sync
        assertEquals(2, device.writes.size)
        assertEquals(device.dataChar, device.writes[0].characteristic)
        assertFalse(device.writes[0].withResponse)
        assertEquals("00010b", classicCommand(device, device.writes[0], conformant, 1).toHex())
        assertEquals(device.timeChar, device.writes[1].characteristic)
        assertTrue(device.writes[1].withResponse)
        val timeSync = classicCommand(device, device.writes[1], conformant, 2)
        assertEquals(27, timeSync.size)
        assertEquals(if (conformant) 7 else 10, timeSync[0].toInt())
        assertEquals(java.time.LocalDate.now().year, ((timeSync[1].toInt() and 0xFF) shl 8) or (timeSync[2].toInt() and 0xFF))

        // commands
        c.setLevel(CasambiTarget.Unit(5), 0x80)
        c.turnOn(CasambiTarget.Group(10))
        c.setColorTemperature(CasambiTarget.Network, 2700)
        c.setRgb(CasambiTarget.Unit(5), Rgb(255, 128, 0))
        c.setVertical(CasambiTarget.Group(10), 0x64)
        c.setWhite(CasambiTarget.Network, 0xC8)
        c.activateScene(12, 0x7F)
        c.turnOff(CasambiTarget.Unit(6))
        val commands = device.writes.drop(2).mapIndexed { i, w ->
            assertEquals(device.dataChar, w.characteristic)
            assertTrue(w.withResponse)
            classicCommand(device, w, conformant, 3 + i)
        }
        // command ids count up from a random start
        val firstDiv = commands[0][2].toInt() and 0xFF
        commands.forEachIndexed { i, cmd -> assertEquals(((firstDiv - 1 + i) % 255) + 1, cmd[2].toInt() and 0xFF) }
        fun strip(cmd: ByteArray) = cmd.copyOfRange(0, 2).toHex() + "__" + cmd.copyOfRange(3, cmd.size).toHex()
        assertEquals(
            listOf(
                "f5c7__05c880", // unit level
                "f9da__0ac8ff01000001", // group level "restore last"
                "f445__c836", // all temperature, 2700 K / 50
                "f7c9__05c8ff8000", // unit colour, raw RGB
                "f5dd__0ac864", // group vertical
                "f457__c8c8", // all white
                "f8c1__0cc87f000001", // scene level
                "f5c7__06c800", // unit level 0
            ),
            commands.map(::strip),
        )
        // Evolution-only operations are refused instead of sending nonsense
        assertFailsWith<UnsupportedOperationException> { c.setSlider(CasambiTarget.Unit(5), 1) }
        assertFailsWith<UnsupportedOperationException> { c.setUnitState(5, UnitState(dimmer = 1)) }

        // state notifications are unsigned record streams
        device.notify(device.dataChar, bytes(0)) // network config marker: ignored
        device.notify(device.dataChar, bytes(5, 0x82, 0x80, 0x7F, 6, 0x02, 0x00, 0x00))
        val kitchen = c.awaitUnit(5) { it.state != null }
        assertTrue(kitchen.online)
        assertTrue(kitchen.isOn)
        assertEquals(0x80, kitchen.state!!.dimmer)
        assertEquals(4343, kitchen.state.temperature)
        val hall = c.awaitUnit(6) { it.state != null }
        assertFalse(hall.online)
        assertFalse(hall.isOn)

        // partial update (dimmer byte only) keeps the temperature
        device.notify(device.dataChar, bytes(5, 0x81, 0x00))
        val off = c.awaitUnit(5) { it.state?.dimmer == 0 }
        assertFalse(off.isOn)
        assertEquals(4343, off.state!!.temperature)

        // a signed notification is accepted as well
        val payload = bytes(6, 0x82, 0x33, 0x00)
        val signed = if (conformant) {
            val body = bytes(0, 1) + payload
            bytes(2) + ClassicCrypto.cmacPrefix(TEST_VISITOR_KEY, device.connHash, body, 4) + body
        } else {
            ClassicCrypto.cmacPrefix(TEST_VISITOR_KEY, device.connHash, payload, 4) + payload
        }
        device.notify(device.dataChar, signed)
        assertEquals(0x33, c.awaitUnit(6) { it.online }.state!!.dimmer)

        device.dropLink()
        awaitTrue("disconnect") { c.connectionState.value == CasambiConnectionState.DISCONNECTED }
        assertTrue(c.units.value.none { it.online })
    }

    @Test
    fun classicConformantRoundTrip() = test { classicRoundTrip(conformant = true) }

    @Test
    fun classicLegacyRoundTrip() = test { classicRoundTrip(conformant = false) }

    @Test
    fun classicHashStartingWith01IsNotMistakenForEvolution() = test {
        val device = object : FakeTransport() {
            override suspend fun read(characteristic: java.util.UUID): ByteArray =
                if (characteristic == CasambiUuids.AUTH_CHAR) hex("01b2c3d4e5f60718") + bytes(1, 0, 23, 5, 0) else throw java.io.IOException("missing")
            override suspend fun enableNotifications(characteristic: java.util.UUID) {
                if (characteristic != CasambiUuids.AUTH_CHAR) throw java.io.IOException("missing")
            }
            override suspend fun write(characteristic: java.util.UUID, value: ByteArray, withResponse: Boolean) {
                writes.add(Write(characteristic, value, withResponse))
            }
        }
        val c = client(device, FakeCloud(evolution = false))
        c.setup(TEST_MAC, TEST_PASSWORD)
        c.connect()
        assertEquals(CasambiProtocol.CLASSIC, c.protocol)
    }

    @Test
    fun deviceWithoutCasambiCharacteristicsIsAProtocolError() = test {
        val device = object : FakeTransport() {
            override suspend fun read(characteristic: java.util.UUID): ByteArray = throw java.io.IOException("missing")
            override suspend fun enableNotifications(characteristic: java.util.UUID) = throw java.io.IOException("missing")
            override suspend fun write(characteristic: java.util.UUID, value: ByteArray, withResponse: Boolean) = throw java.io.IOException("missing")
        }
        val c = client(device, FakeCloud())
        c.setup(TEST_MAC, TEST_PASSWORD)
        assertFailsWith<ProtocolException> { c.connect() }
        assertFalse(device.connected)
    }
}
