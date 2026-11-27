package dev.privateassistant.samsungtv

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/** RFC 6455 framing: what the client and the tests' fake TV both speak. */
internal object WsFrames {
    const val CONTINUATION = 0x0
    const val TEXT = 0x1
    const val BINARY = 0x2
    const val CLOSE = 0x8
    const val PING = 0x9
    const val PONG = 0xA

    /** The TV's `ms.channel.connect` lists every client; nothing it sends comes near this. */
    const val MAX_PAYLOAD = 1 shl 20

    class Frame(val fin: Boolean, val opcode: Int, val masked: Boolean, val payload: ByteArray)

    /** Writes one frame; a client passes a fresh 4-byte [mask], a server null. */
    fun write(out: OutputStream, opcode: Int, payload: ByteArray, mask: ByteArray?, fin: Boolean = true) {
        val head = ByteArrayOutputStream(14)
        head.write((if (fin) 0x80 else 0) or opcode)
        val maskBit = if (mask != null) 0x80 else 0
        val size = payload.size
        when {
            size < 126 -> head.write(maskBit or size)
            size <= 0xFFFF -> {
                head.write(maskBit or 126)
                head.write(size ushr 8 and 0xff)
                head.write(size and 0xff)
            }
            else -> {
                head.write(maskBit or 127)
                for (shift in 56 downTo 0 step 8) head.write((size.toLong() ushr shift and 0xff).toInt())
            }
        }
        val body = if (mask != null) {
            head.write(mask)
            ByteArray(size) { i -> (payload[i].toInt() xor mask[i and 3].toInt()).toByte() }
        } else payload
        out.write(head.toByteArray())
        out.write(body)
        out.flush()
    }

    /** The next frame, unmasked; null at a clean end of stream before a frame starts. */
    fun read(input: InputStream): Frame? {
        val b0 = input.read()
        if (b0 < 0) return null
        val b1 = input.readByte()
        val masked = b1 and 0x80 != 0
        var length = (b1 and 0x7f).toLong()
        if (length == 126L) length = (input.readByte().toLong() shl 8) or input.readByte().toLong()
        else if (length == 127L) {
            length = 0
            repeat(8) { length = (length shl 8) or input.readByte().toLong() }
        }
        if (length < 0 || length > MAX_PAYLOAD) throw IOException("WebSocket frame of $length bytes")
        val mask = if (masked) input.readExactly(4) else null
        val payload = input.readExactly(length.toInt())
        if (mask != null) for (i in payload.indices) payload[i] = (payload[i].toInt() xor mask[i and 3].toInt()).toByte()
        return Frame(fin = b0 and 0x80 != 0, opcode = b0 and 0x0f, masked = masked, payload = payload)
    }

    private fun InputStream.readByte(): Int {
        val b = read()
        if (b < 0) throw EOFException("WebSocket frame cut short")
        return b
    }

    private fun InputStream.readExactly(n: Int): ByteArray {
        val bytes = ByteArray(n)
        var off = 0
        while (off < n) {
            val got = read(bytes, off, n - off)
            if (got < 0) throw EOFException("WebSocket frame cut short")
            off += got
        }
        return bytes
    }
}

/**
 * A minimal WebSocket client (RFC 6455): text messages, answering pings, closing. Enough for the Samsung TV's remote
 * channel, which sends JSON events and receives JSON key clicks. Blocking; not for use from two threads at once
 * except that [sendText] and the pong in [receiveText] are serialised.
 */
internal class WebSocket private constructor(
    private val input: InputStream,
    private val output: OutputStream,
    private val onClose: () -> Unit,
) : Closeable {
    private val random = SecureRandom()
    private val writeLock = Any()
    @Volatile private var closed = false

    fun sendText(text: String) = send(WsFrames.TEXT, text.toByteArray(Charsets.UTF_8))

    /** The next text message, answering pings meanwhile; null once the other side closed. */
    fun receiveText(): String? {
        val message = ByteArrayOutputStream()
        var inText = false
        while (true) {
            val frame = WsFrames.read(input) ?: return null
            when (frame.opcode) {
                WsFrames.PING -> send(WsFrames.PONG, frame.payload)
                WsFrames.PONG -> Unit
                WsFrames.CLOSE -> {
                    if (!closed) runCatching { send(WsFrames.CLOSE, frame.payload.copyOf(minOf(2, frame.payload.size))) }
                    closed = true
                    return null
                }
                WsFrames.TEXT, WsFrames.BINARY -> {
                    message.reset()
                    inText = frame.opcode == WsFrames.TEXT
                    message.write(frame.payload)
                    if (frame.fin && inText) return message.toString(Charsets.UTF_8)
                }
                WsFrames.CONTINUATION -> {
                    message.write(frame.payload)
                    if (frame.fin && inText) return message.toString(Charsets.UTF_8)
                }
                else -> throw IOException("Unknown WebSocket opcode ${frame.opcode}")
            }
        }
    }

    private fun send(opcode: Int, payload: ByteArray) {
        val mask = ByteArray(4).also { random.nextBytes(it) }
        synchronized(writeLock) { WsFrames.write(output, opcode, payload, mask) }
    }

    /** Sends a normal close (1000) and closes the connection without waiting for the answer. */
    override fun close() {
        if (!closed) runCatching { send(WsFrames.CLOSE, byteArrayOf(0x03, 0xE8.toByte())) }
        closed = true
        onClose()
    }

    companion object {
        private const val GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"

        fun acceptFor(key: String): String =
            Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1").digest((key + GUID).toByteArray(Charsets.US_ASCII)))

        /** A socket already speaking WebSocket, for tests. */
        fun over(input: InputStream, output: OutputStream, onClose: () -> Unit) = WebSocket(input, output, onClose)

        /**
         * Upgrades [socket] (connected, TLS already set up if any) to a WebSocket on [path].
         * @throws IOException if the server does not switch protocols.
         */
        fun open(socket: Socket, hostHeader: String, path: String): WebSocket {
            val key = Base64.getEncoder().encodeToString(ByteArray(16).also { SecureRandom().nextBytes(it) })
            val out = socket.getOutputStream()
            out.write(
                ("GET $path HTTP/1.1\r\nHost: $hostHeader\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
                    "Sec-WebSocket-Key: $key\r\nSec-WebSocket-Version: 13\r\n\r\n").toByteArray(Charsets.US_ASCII),
            )
            out.flush()
            val input = BufferedInputStream(socket.getInputStream())
            val head = HttpHead.read(input) ?: throw EOFException("The TV closed the connection before answering")
            if (head.status != 101) throw IOException("The TV answered ${head.status} instead of switching to WebSocket")
            if (head.header("sec-websocket-accept") != acceptFor(key)) throw IOException("Wrong Sec-WebSocket-Accept")
            return WebSocket(input, out) { runCatching { socket.close() } }
        }
    }
}
