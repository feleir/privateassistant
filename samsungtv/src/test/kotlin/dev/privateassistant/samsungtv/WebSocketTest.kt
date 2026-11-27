package dev.privateassistant.samsungtv

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WebSocketTest {
    @Test
    fun theAcceptValueIsTheOneInRfc6455() {
        // RFC 6455 section 1.3's example key.
        assertEquals("s3pPLMBiTxaQ9kYGzzhZRbK+xOo=", WebSocket.acceptFor("dGhlIHNhbXBsZSBub25jZQ=="))
    }

    @Test
    fun framesOfEveryLengthFormRoundTrip() {
        for (size in listOf(0, 1, 125, 126, 127, 65_535, 65_536, 70_000)) {
            val payload = ByteArray(size) { (it * 7).toByte() }
            for (mask in listOf(null, byteArrayOf(1, 2, 3, 4))) {
                val out = ByteArrayOutputStream()
                WsFrames.write(out, WsFrames.TEXT, payload, mask)
                val bytes = out.toByteArray()
                if (mask != null && size > 0) assertFalse(bytes.takeLast(size).toByteArray().contentEquals(payload), "masked on the wire")
                val frame = WsFrames.read(ByteArrayInputStream(bytes))!!
                assertEquals(WsFrames.TEXT, frame.opcode)
                assertTrue(frame.fin)
                assertEquals(mask != null, frame.masked)
                assertContentEquals(payload, frame.payload, "size $size")
            }
        }
    }

    @Test
    fun theHeaderUsesTheShortestLengthForm() {
        fun header(size: Int): List<Int> {
            val out = ByteArrayOutputStream()
            WsFrames.write(out, WsFrames.TEXT, ByteArray(size), mask = null)
            return out.toByteArray().take(2).map { it.toInt() and 0xff }
        }
        assertEquals(listOf(0x81, 125), header(125))
        assertEquals(listOf(0x81, 126), header(126))
        assertEquals(listOf(0x81, 127), header(65_536))
    }

    @Test
    fun aCleanEndOfStreamIsNoFrame() {
        assertNull(WsFrames.read(ByteArrayInputStream(ByteArray(0))))
    }

    @Test
    fun fragmentedTextIsJoinedAndPingsAreAnswered() {
        val server = ByteArrayOutputStream()
        WsFrames.write(server, WsFrames.TEXT, "{\"event\":".toByteArray(), mask = null, fin = false)
        WsFrames.write(server, WsFrames.PING, "p".toByteArray(), mask = null)
        WsFrames.write(server, WsFrames.CONTINUATION, "\"x\"}".toByteArray(), mask = null)
        WsFrames.write(server, WsFrames.CLOSE, byteArrayOf(0x03, 0xE8.toByte()), mask = null)
        val toServer = ByteArrayOutputStream()
        val ws = WebSocket.over(ByteArrayInputStream(server.toByteArray()), toServer) {}
        assertEquals("{\"event\":\"x\"}", ws.receiveText())
        assertNull(ws.receiveText(), "closed")
        val answers = ByteArrayInputStream(toServer.toByteArray())
        val pong = WsFrames.read(answers)!!
        assertEquals(WsFrames.PONG, pong.opcode)
        assertTrue(pong.masked, "client frames are masked")
        assertEquals("p", String(pong.payload))
        assertEquals(WsFrames.CLOSE, WsFrames.read(answers)!!.opcode)
    }
}
