package dev.privateassistant.casambi

import java.time.ZoneOffset
import java.time.ZonedDateTime
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ClassicProtocolTest {
    private val rfcKey = hex("2b7e151628aed2a6abf7158809cf4f3c")

    @Test
    fun commandEncodingMatchesAndroidLayout() {
        val b = ClassicCommandBuilder()
        // [len+239][ordinal|flags][div][target?][lifetime=200][payload...]
        assertEquals("f5c71203c854", b.build(7, bytes(0x54), targetId = 3, div = 0x12, lifetime = 200).toHex())
        assertEquals("f44401c8ff", b.build(4, bytes(0xFF), targetId = null, div = 0x01, lifetime = 200).toHex())
        // target id 0 is "no target"
        assertEquals("f44401c8ff", b.build(4, bytes(0xFF), targetId = 0, div = 0x01, lifetime = 200).toHex())
        assertFailsWith<IllegalArgumentException> { b.build(4, bytes(1), targetId = 256) }
    }

    @Test
    fun commandIdCountsFrom1To255() {
        val b = ClassicCommandBuilder(initialDiv = 0x03)
        assertEquals(4, b.nextDiv())
        b.div = 255
        assertEquals(1, b.nextDiv())
        b.div = 0x03
        assertEquals(0x04, b.build(4, bytes(0x80))[2].toInt())
    }

    /** `classic_session_operations` of the casambi-classic-ble golden vector file (command id 1 each). */
    @Test
    fun sessionOperationGoldenVectors() {
        val unit = CasambiTarget.Unit(5)
        val group = CasambiTarget.Group(10)
        val all = CasambiTarget.Network
        fun level(t: CasambiTarget, p: String) = ClassicCommandBuilder().forTarget(t, ClassicOrdinal.UNIT_LEVEL, ClassicOrdinal.GROUP_LEVEL, ClassicOrdinal.ALL_LEVEL, hex(p))
        fun temp(t: CasambiTarget, p: String) = ClassicCommandBuilder().forTarget(t, ClassicOrdinal.UNIT_TEMPERATURE, ClassicOrdinal.GROUP_TEMPERATURE, ClassicOrdinal.ALL_TEMPERATURE, hex(p))
        fun color(t: CasambiTarget, p: String) = ClassicCommandBuilder().forTarget(t, ClassicOrdinal.UNIT_COLOR, ClassicOrdinal.GROUP_COLOR, ClassicOrdinal.ALL_COLOR, hex(p))
        fun vertical(t: CasambiTarget, p: String) = ClassicCommandBuilder().forTarget(t, ClassicOrdinal.UNIT_VERTICAL, ClassicOrdinal.GROUP_VERTICAL, ClassicOrdinal.ALL_VERTICAL, hex(p))
        fun white(t: CasambiTarget, p: String) = ClassicCommandBuilder().forTarget(t, ClassicOrdinal.UNIT_WHITE, ClassicOrdinal.GROUP_WHITE, ClassicOrdinal.ALL_WHITE, hex(p))

        assertEquals("f44401c8ff", level(all, "ff").toHex())
        assertEquals("f5c70105c880", level(unit, "80").toHex())
        assertEquals("f5da010ac840", level(group, "40").toHex())
        assertEquals("f5c1010cc8ff", ClassicCommandBuilder().build(ClassicOrdinal.SCENE_LEVEL, hex("ff"), targetId = 12).toHex())
        assertEquals("f44501c836", temp(all, "36").toHex())
        assertEquals("f5c80105c836", temp(unit, "36").toHex())
        assertEquals("f5db010ac836", temp(group, "36").toHex())
        assertEquals("f64601c8ff8000", color(all, "ff8000").toHex())
        assertEquals("f7c90105c8ff8000", color(unit, "ff8000").toHex())
        assertEquals("f7dc010ac8ff8000", color(group, "ff8000").toHex())
        assertEquals("f45601c864", vertical(all, "64").toHex())
        assertEquals("f5d80105c864", vertical(unit, "64").toHex())
        assertEquals("f5dd010ac864", vertical(group, "64").toHex())
        assertEquals("f45701c8c8", white(all, "c8").toHex())
        assertEquals("f5d90105c8c8", white(unit, "c8").toHex())
        assertEquals("f5de010ac8c8", white(group, "c8").toHex())
    }

    @Test
    fun conformantFrameWithoutKeysHasZeroSignatureAndSequence() {
        val signer = ClassicSigner(null, null, false)
        val cmd = ClassicCommandBuilder().build(4, bytes(0xFF), div = 1)
        val pkt = signer.frame(cmd, ByteArray(8) { 0x11 }, ClassicHeaderMode.CONFORMANT, ClassicKeyPreference.AUTO)
        // [auth=0x02][sig(4x00)][seq=0x0001][cmd...]
        assertEquals("02" + "00000000" + "0001" + cmd.toHex(), pkt.toHex())
    }

    @Test
    fun legacyFrameWithoutKeysHasZeroSignature() {
        val signer = ClassicSigner(null, null, false)
        val cmd = ClassicCommandBuilder().build(4, bytes(0xFF), div = 1)
        val pkt = signer.frame(cmd, ByteArray(8) { 0x11 }, ClassicHeaderMode.LEGACY, ClassicKeyPreference.AUTO)
        assertEquals("00000000" + cmd.toHex(), pkt.toHex())
    }

    @Test
    fun conformantFrameWithVisitorKeyIsSignedOverSequenceAndCommand() {
        val hash = hex("1122334455667788")
        val signer = ClassicSigner(rfcKey, null, false)
        val cmd = ClassicCommandBuilder().build(4, bytes(0xFF), div = 1)
        val pkt = signer.frame(cmd, hash, ClassicHeaderMode.CONFORMANT, ClassicKeyPreference.AUTO)
        assertEquals(0x02, pkt[0].toInt())
        assertContentEquals(bytes(0, 1), pkt.copyOfRange(5, 7))
        assertContentEquals(cmd, pkt.copyOfRange(7, pkt.size))
        assertContentEquals(ClassicCrypto.cmacPrefix(rfcKey, hash, pkt.copyOfRange(5, pkt.size), 4), pkt.copyOfRange(1, 5))
        // sequence counts up, never 0
        assertContentEquals(bytes(0, 2), signer.frame(cmd, hash, ClassicHeaderMode.CONFORMANT, ClassicKeyPreference.AUTO).copyOfRange(5, 7))
    }

    @Test
    fun legacyFrameWithVisitorKeyIsSignedOverCommandOnly() {
        val hash = hex("1122334455667788")
        val cmd = ClassicCommandBuilder().build(4, bytes(0xFF), div = 1)
        val pkt = ClassicSigner(rfcKey, null, false).frame(cmd, hash, ClassicHeaderMode.LEGACY, ClassicKeyPreference.AUTO)
        assertContentEquals(ClassicCrypto.cmacPrefix(rfcKey, hash, cmd, 4), pkt.copyOfRange(0, 4))
        assertContentEquals(cmd, pkt.copyOfRange(4, pkt.size))
    }

    @Test
    fun keySelection() {
        val hash = ByteArray(8)
        val visitor = ByteArray(16) { 1 }
        val manager = ByteArray(16) { 2 }
        val cmd = bytes(1, 2, 3)
        fun auth(s: ClassicSigner, p: ClassicKeyPreference) = s.frame(cmd, hash, ClassicHeaderMode.CONFORMANT, p)
        // auto: manager key only when the cloud session is a manager session
        assertEquals(3, auth(ClassicSigner(visitor, manager, true), ClassicKeyPreference.AUTO)[0].toInt())
        assertEquals(2, auth(ClassicSigner(visitor, manager, false), ClassicKeyPreference.AUTO)[0].toInt())
        assertEquals(3, auth(ClassicSigner(null, manager, false), ClassicKeyPreference.AUTO)[0].toInt())
        // the bootstrap packets prefer the visitor key
        assertEquals(2, auth(ClassicSigner(visitor, manager, true), ClassicKeyPreference.VISITOR)[0].toInt())
        assertEquals(3, auth(ClassicSigner(null, manager, true), ClassicKeyPreference.VISITOR)[0].toInt())
        // manager signatures are 16 bytes long
        val m = auth(ClassicSigner(visitor, manager, true), ClassicKeyPreference.MANAGER)
        assertEquals(1 + 16 + 2 + 3, m.size)
        assertContentEquals(ClassicCrypto.cmac(manager, hash, m.copyOfRange(17, m.size)), m.copyOfRange(1, 17))
    }

    @Test
    fun connectionHashWithDeviceInfo() {
        val info = ClassicPackets.parseConnectionHash(hex("0102030405060708") + bytes(1, 0, 23, 5, 0))
        assertEquals("0102030405060708", info.connHash8.toHex())
        assertEquals(1, info.unitId)
        assertEquals(23, info.mtu)
        assertEquals(5, info.protocolVersion)
        assertEquals(0, info.flags)
        assertNull(ClassicPackets.parseConnectionHash(ByteArray(8)).unitId)
        assertFailsWith<ClassicHandshakeException> { ClassicPackets.parseConnectionHash(bytes(1, 2, 3)) }
    }

    @Test
    fun unitStateRecords() {
        val one = ClassicPackets.parseUnitStates(bytes(5, 0x82, 0xAA, 0xBB))
        assertEquals(1, one.size)
        assertEquals(5, one[0].unitId)
        assertTrue(one[0].online)
        assertEquals("aabb", one[0].state.toHex())

        // unit 1: online, extra1, 2 state bytes; unit 2: offline, extra2, 1 state byte
        val two = ClassicPackets.parseUnitStates(bytes(1, 0xA2, 0x10, 0xAA, 0xBB, 2, 0x41, 0x20, 0xCC))
        assertEquals(2, two.size)
        assertEquals(1, two[0].unitId)
        assertTrue(two[0].online)
        assertEquals(0x10, two[0].extraByte)
        assertEquals("aabb", two[0].state.toHex())
        assertEquals(2, two[1].unitId)
        assertFalse(two[1].online)
        assertEquals("cc", two[1].state.toHex())

        // priority flag, command responses (id 0xF0) are skipped
        val mixed = ClassicPackets.parseUnitStates(bytes(0xF0, 0x02, 0x07, 0x01, 3, 0x91, 0x40))
        assertEquals(1, mixed.size)
        assertEquals(3, mixed[0].unitId)
        assertEquals(14, mixed[0].priority)
    }

    @Test
    fun malformedUnitStateRecordsAreDropped() {
        for (frame in listOf(bytes(5), bytes(5, 0x22), bytes(5, 0x62, 0x11), bytes(5, 0x82, 0xAA))) {
            assertEquals(0, ClassicPackets.parseUnitStates(frame).size, frame.toHex())
        }
    }

    @Test
    fun unsignedNotificationIsAcceptedAsRawStateStream() {
        // What Classic devices send in practice: no signature at all, byte 0 is the unit id.
        val raw = bytes(5, 0x82, 0xAA, 0xBB)
        val frame = assertNotNull(ClassicPackets.parseNotification(raw, ByteArray(8), rfcKey, null, ClassicHeaderMode.CONFORMANT))
        assertEquals(ClassicPackets.RxMode.RAW, frame.mode)
        assertContentEquals(raw, frame.payload)
        assertNull(frame.verified)
    }

    @Test
    fun signedConformantNotificationIsVerifiedAndUnwrapped() {
        val hash = hex("1122334455667788")
        val payload = bytes(5, 0x82, 0xAA, 0xBB)
        val signed = bytes(0, 9) + payload
        val raw = bytes(2) + ClassicCrypto.cmacPrefix(rfcKey, hash, signed, 4) + signed
        val frame = assertNotNull(ClassicPackets.parseNotification(raw, hash, rfcKey, null, ClassicHeaderMode.LEGACY))
        assertEquals(ClassicPackets.RxMode.CONFORMANT, frame.mode)
        assertEquals(true, frame.verified)
        assertEquals(9, frame.seq)
        assertContentEquals(payload, frame.payload)
    }

    @Test
    fun signedLegacyNotificationIsVerifiedAndUnwrapped() {
        val hash = hex("1122334455667788")
        val payload = bytes(7, 0x81, 0x40)
        val raw = ClassicCrypto.cmacPrefix(rfcKey, hash, payload, 4) + payload
        val frame = assertNotNull(ClassicPackets.parseNotification(raw, hash, null, rfcKey, ClassicHeaderMode.CONFORMANT))
        assertEquals(ClassicPackets.RxMode.LEGACY, frame.mode)
        assertEquals(true, frame.verified)
        assertContentEquals(payload, frame.payload)
    }

    @Test
    fun implausibleNotificationIsRejected() {
        assertNull(ClassicPackets.parseNotification(bytes(0x55), ByteArray(8), null, null, ClassicHeaderMode.CONFORMANT))
        assertNull(ClassicPackets.parseNotification(ByteArray(0), ByteArray(8), null, null, ClassicHeaderMode.CONFORMANT))
    }

    @Test
    fun timeSyncPayload() {
        val now = ZonedDateTime.of(2026, 11, 23, 14, 5, 9, 123_000_000, ZoneOffset.ofHours(1))
        val p = ClassicPackets.timeSync(7, now, longitude = 24.9384, latitude = 60.1699)
        assertEquals(
            "07" + "07ea" + "0b" + "17" + "0e" + "05" + "09" + // cmd, date and time
                "003c" + "00000000" + "00" + // UTC+60 min, no DST data
                "18f03b" + "3c2b7f" + "0000" + "01e078" + "00", // lon, lat (16.16 fixed point, low 24 bits), 0, ms*1000, lon >> 24
            p.toHex(),
        )
        // negative offset and longitude, no location
        val west = ClassicPackets.timeSync(10, ZonedDateTime.of(2026, 1, 2, 3, 4, 5, 0, ZoneOffset.ofHoursMinutes(-3, -30)), longitude = -0.1276, latitude = null)
        assertEquals("0a" + "07ea" + "01" + "02" + "03" + "04" + "05" + "ff2e" + "00000000" + "00" + "ffdf56" + "000000" + "0000" + "000000" + "ff", west.toHex())
        assertEquals(27, p.size)
    }
}
