package dev.privateassistant.casambi

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EvolutionPacketsTest {
    @Test
    fun authAnswerLevelZeroIsARejection() {
        // As answered by real nodes: accepted with an admin key, and a node of another network.
        assertTrue(EvolutionPackets.isAuthAccepted(byteArrayOf(0x05, 0x03) + ByteArray(32)))
        assertFalse(EvolutionPackets.isAuthAccepted(byteArrayOf(0x05, 0x00)))
        assertFalse(EvolutionPackets.isAuthAccepted(byteArrayOf(0x05)))
        assertFalse(EvolutionPackets.isAuthAccepted(ByteArray(0)))
        assertFalse(EvolutionPackets.isAuthAccepted(byteArrayOf(0x06, 0x03)))
    }

    @Test
    fun nodeInfoIsParsed() {
        val nonce = ByteArray(16) { (it + 1).toByte() }
        val info = EvolutionPackets.parseNodeInfo(hex("010b9e001800f0") + nonce)
        assertEquals(11, info.protocolVersion)
        assertEquals(0x9e, info.mtu)
        assertEquals(0x18, info.unitId)
        assertEquals(0xf0, info.flags)
        assertEquals(nonce.toHex(), info.nonce.toHex())
    }

    @Test
    fun shortOrForeignNodeInfoIsAProtocolError() {
        assertFailsWith<ProtocolException> { EvolutionPackets.parseNodeInfo(hex("010b")) }
        assertFailsWith<ProtocolException> { EvolutionPackets.parseNodeInfo(ByteArray(23) { 2 }) }
        assertFailsWith<ProtocolException> { EvolutionPackets.parseNodeInfo(ByteArray(0)) }
    }

    @Test
    fun operationEncoding() {
        val ctx = OperationsContext()
        // flags = lifetime(5) << 11 | payload length, opcode, origin (counts up from 1), target, age = 0
        assertEquals("28010100010501000080", ctx.prepareOperation(OpCode.SetLevel, OperationsContext.targetCode(CasambiTarget.Unit(5)), bytes(0x80)).toHex())
        assertEquals("2802010002" + "0a02" + "0000" + "ff05", ctx.prepareOperation(OpCode.SetLevel, OperationsContext.targetCode(CasambiTarget.Group(10)), bytes(0xFF, 0x05)).toHex())
        assertEquals("2801030003" + "0000" + "0000" + "36", ctx.prepareOperation(OpCode.SetTemperature, OperationsContext.targetCode(CasambiTarget.Network), bytes(0x36)).toHex())
        assertEquals("2801010004" + "0c04" + "0000" + "ff", ctx.prepareOperation(OpCode.SetLevel, OperationsContext.sceneCode(12), bytes(0xFF)).toHex())
        // explicit lifetime (4 bits)
        assertEquals("4800" + "2b" + "0005" + "0101" + "0000", ctx.prepareOperation(OpCode.ExtPacketSend, 0x0101, ByteArray(0), lifetime = 9).toHex())
        assertFailsWith<IllegalArgumentException> { ctx.prepareOperation(OpCode.SetState, 0, ByteArray(64)) }
    }

    @Test
    fun originCounterWrapsAt16Bits() {
        val ctx = OperationsContext().apply { origin = 0x1FFFF }
        assertEquals("2800" + "01" + "ffff" + "0000" + "0000", ctx.prepareOperation(OpCode.SetLevel, 0, ByteArray(0)).toHex())
    }

    /** Captured packet from the reference tests: decrypted `06 1f1020d5d50015`. */
    @Test
    fun unitStateFromCapture() {
        val records = EvolutionPackets.parseUnitStates(hex("1f1020d5d50015"))
        assertEquals(1, records.size)
        val u = records[0]
        assertEquals(31, u.unitId)
        assertEquals(0x10, u.flags)
        assertEquals(0, u.priority)
        assertEquals(0xD5, u.extraByte)
        assertEquals("d50015", u.state.toHex())
        assertFalse(u.online)
        assertFalse(u.on)
        assertNull(u.con)
        assertNull(u.sid)
    }

    @Test
    fun unitStateOptionalFieldsAndPadding() {
        // unit 5: on+online, con + sid present, no extra byte, 2 state bytes, 1 padding byte
        // unit 6: online only, 1 state byte
        val data = bytes(5, 0x01 or 0x02 or 0x04 or 0x08 or 0x40, 0x13, 0xC0, 0x51, 0x80, 0x36, 0x00) + bytes(6, 0x02, 0x00, 0x7F)
        val records = EvolutionPackets.parseUnitStates(data)
        assertEquals(2, records.size)
        assertEquals(5, records[0].unitId)
        assertTrue(records[0].on)
        assertTrue(records[0].online)
        assertEquals(0xC0, records[0].con)
        assertEquals(0x51, records[0].sid)
        assertEquals(0xFF, records[0].extraByte)
        assertEquals(3, records[0].priority)
        assertEquals("8036", records[0].state.toHex())
        assertEquals(6, records[1].unitId)
        assertFalse(records[1].on)
        assertTrue(records[1].online)
        assertEquals("7f", records[1].state.toHex())
    }

    @Test
    fun truncatedUnitStateDoesNotThrow() {
        assertEquals(0, EvolutionPackets.parseUnitStates(bytes(5, 3, 0)).size)
        assertEquals(0, EvolutionPackets.parseUnitStates(bytes(5, 0x04, 0x10)).size)
        // state shorter than announced: the record is still reported with what is there
        val r = EvolutionPackets.parseUnitStates(bytes(5, 3, 0x30, 0xAA))
        assertEquals(1, r.size)
        assertEquals("aa", r[0].state.toHex())
    }

    @Test
    fun invocationStreamParsing() {
        fun frame(flags: Int, opcode: Int, origin: Int, target: Int, age: Int, handle: Int?, payload: ByteArray): ByteArray {
            val f = flags or payload.size or (if (handle != null) 0x0200 else 0)
            return bytes(f shr 8, f, opcode, origin shr 8, origin, target shr 8, target, age shr 8, age) +
                (if (handle != null) bytes(handle) else ByteArray(0)) + payload
        }
        val a = frame(0, 10, 100, 200, 5, null, bytes(1, 2, 3))
        val b = frame(0x0800, 30, 0x2001, 0x2006, 4, 0x77, bytes(0x89, 0, 2))
        val frames = parseInvocationStream(a + b)
        assertEquals(2, frames.size)
        assertEquals(10, frames[0].opcode)
        assertEquals(100, frames[0].origin)
        assertEquals(200, frames[0].target)
        assertEquals(5, frames[0].age)
        assertNull(frames[0].originHandle)
        assertEquals("010203", frames[0].payload.toHex())
        assertEquals(3, frames[0].payloadLength)
        assertEquals(0, frames[0].offset)
        assertEquals(0x77, frames[1].originHandle)
        assertEquals(a.size, frames[1].offset)
        assertEquals("890002", frames[1].payload.toHex())

        // too short / truncated payload / trailing garbage
        assertEquals(0, parseInvocationStream(bytes(0, 1, 2)).size)
        assertEquals(0, parseInvocationStream(bytes(0, 10) + ByteArray(7) + bytes(1, 2)).size)
        assertEquals(1, parseInvocationStream(a + bytes(0xFF, 0xFF)).size)
    }
}
