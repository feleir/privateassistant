package dev.privateassistant.casambi

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AdvertisementTest {
    private val P = CasambiAdvertisementParser

    @Test
    fun networkEndpointNeedsManufacturerIdAndCasambiService() {
        val mfr = mapOf(963 to bytes(1, 2, 3))
        val evo = assertNotNull(P.parse("aa:bb:cc:dd:ee:01", mfr, listOf(CasambiUuids.SERVICE), "Net", -60))
        assertEquals("AA:BB:CC:DD:EE:01", evo.address)
        assertNull(evo.protocolHint)
        assertEquals("010203", evo.manufacturerData.toHex())
        assertEquals("Net", evo.name)
        assertEquals(-60, evo.rssi)

        val classic = assertNotNull(P.parse("AA:BB:CC:DD:EE:02", mfr, listOf(CasambiUuids.SERVICE_CLASSIC)))
        assertEquals(CasambiProtocol.CLASSIC, classic.protocolHint)

        // other units of the network advertise the manufacturer data without the service
        assertNull(P.parse("AA:BB:CC:DD:EE:03", mfr, emptyList()))
        // foreign devices
        assertNull(P.parse("AA:BB:CC:DD:EE:04", mapOf(76 to bytes(1)), listOf(CasambiUuids.SERVICE)))
        assertNull(P.parse("AA:BB:CC:DD:EE:05", emptyMap(), listOf(CasambiUuids.SERVICE)))
    }

    @Test
    fun rawScanRecord() {
        // flags | complete 16 bit UUIDs: FE4D | manufacturer data company 0x03C3 | complete local name
        val record = hex("020106" + "03034dfe" + "06ffc303aabbcc" + "0409" + "4e6574") + ByteArray(4)
        val net = assertNotNull(P.parseScanRecord("AA:BB:CC:DD:EE:FF", record, rssi = -70))
        assertEquals("aabbcc", net.manufacturerData.toHex())
        assertEquals("Net", net.name)
        assertNull(net.protocolHint)

        // 128 bit service UUID list (little endian on air) for the Classic service
        val fixed = hex("1107" + "fb349b5f80000080001000005aca0000" + "03ffc303")
        assertEquals(CasambiProtocol.CLASSIC, assertNotNull(P.parseScanRecord("AA:BB:CC:DD:EE:FF", fixed)).protocolHint)
        // a different 128 bit UUID is not Casambi
        assertNull(P.parseScanRecord("AA:BB:CC:DD:EE:FF", hex("1107" + "fb349b5f80000080001000005bca0000" + "03ffc303")))
        // truncated structure
        assertNull(P.parseScanRecord("AA:BB:CC:DD:EE:FF", hex("0303fe")))
    }

    /** `advertisements` of the casambi-classic-ble golden vector file. */
    @Test
    fun classicBeaconGoldenVectors() {
        data class V(val raw: String, val on: Boolean, val dim: Double, val pct: Int, val addr: Int, val status: Int, val flags: Int, val trailing: String)
        val vectors = listOf(
            V("11223344556601020304", true, 0.008, 1, 17, 1, 0, "0304"),
            V("112233445566ffff0a01", true, 1.0, 100, 17, 255, 127, "0a01"),
            V("112233445566fe000300", false, 0.0, 0, 17, 254, 127, "0300"),
            V("1122334455660380", true, 0.502, 50, 17, 3, 1, ""),
            V("11223344556605bf0102aabb", true, 0.749, 75, 17, 5, 2, "0102aabb"),
            V("66554433221100fe0708", false, 0.996, 100, 102, 0, 0, "0708"),
        )
        for (v in vectors) {
            val b = assertNotNull(P.parseClassicBeacon(hex(v.raw)), v.raw)
            assertEquals(v.on, b.isOn, v.raw)
            assertEquals(v.dim, b.dimLevel, 1e-9, v.raw)
            assertEquals(v.pct, b.levelPercent, v.raw)
            assertEquals(v.addr, b.addressByte, v.raw)
            assertEquals(v.status, b.rawStatusByte, v.raw)
            assertEquals(v.flags, b.unverifiedStatusFlags, v.raw)
            assertEquals(v.trailing, b.unverifiedTrailingBytes.toHex(), v.raw)
            assertTrue(P.matchesBeaconAddress("66:55:44:33:22:11", hex(v.raw)), v.raw)
        }
        val first = P.parseClassicBeacon(hex(vectors[0].raw))!!
        assertEquals("11:22:33:44:55:66", first.forwardMac)
        assertEquals("66:55:44:33:22:11", first.reversedMac)

        assertNull(P.parseClassicBeacon(hex("11223344556601")))
        assertNull(P.parseClassicBeacon(hex("11223344556601020304"), companyId = 76))
    }

    @Test
    fun macNormalisation() {
        assertEquals("AA:BB:CC:DD:EE:FF", P.normalizeMac("aa:bb:cc:dd:ee:ff"))
        assertEquals("AA:BB:CC:DD:EE:FF", P.normalizeMac("AA:BB:CC:DD:EE:FF"))
        assertEquals("AA:BB:CC:DD:EE:FF", P.normalizeMac("aabbccddeeff"))
        assertEquals("AA:BB:CC:DD:EE:FF", P.normalizeMac("AA-BB-CC-DD-EE-FF"))
        for (bad in listOf("66", "AA:BB:CC", "AA:BB:CC:DD:EE:123", "AA:BB:CC:DD:EE:", "-1:BB:CC:DD:EE:FF", "AA-BB-CC-DD-EE", "GG:GG:GG:GG:GG:GG", "GGGGGGGGGGGG", "not_hex_digits", "12345678-1234-1234-1234-123456789ABC")) {
            assertNull(P.normalizeMac(bad), bad)
        }
    }

    @Test
    fun beaconAddressMatching() {
        val beacon = hex("11223344556601020304")
        assertTrue(P.matchesBeaconAddress("66:55:44:33:22:11", beacon))
        assertTrue(P.matchesBeaconAddress("66:55:44:33:22:11", beacon, allowForward = false))
        assertTrue(P.matchesBeaconAddress("11:22:33:44:55:66", beacon))
        assertFalse(P.matchesBeaconAddress("11:22:33:44:55:66", beacon, allowForward = false))
        assertFalse(P.matchesBeaconAddress("AA:BB:CC:DD:EE:FF", beacon))
        assertFalse(P.matchesBeaconAddress("66:55:44:33:22:11", hex("1122")))
        assertFalse(P.matchesBeaconAddress("nonsense", beacon))
    }
}
