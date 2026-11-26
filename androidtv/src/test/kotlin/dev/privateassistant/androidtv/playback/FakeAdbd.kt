package dev.privateassistant.androidtv.playback

import java.io.DataInputStream
import java.io.EOFException
import java.io.OutputStream
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/**
 * Just enough of the TV's adbd (classic ADB over TCP) to drive the real dadb client: the CNXN/AUTH handshake, then
 * shell v2 streams. It records every service the client asks to OPEN, which is how the tests prove what is sent.
 */
class FakeAdbd(private val mode: Mode, var output: String = "") : AutoCloseable {
    enum class Mode {
        /** The key is already allowed: the signature is accepted. */
        ALLOWED,
        /** A new key: the TV shows "Allow debugging?" and holds the connection open, answering nothing. */
        ASKING,
        /** The TV turns the key down and closes the connection. */
        DENIES,
    }

    private val server = ServerSocket(0)
    val port: Int get() = server.localPort
    val opened = CopyOnWriteArrayList<String>()
    @Volatile var publicKeyOffered = false
    private val sockets = CopyOnWriteArrayList<Socket>()

    init {
        thread(isDaemon = true, name = "fake-adbd") {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                sockets += socket
                thread(isDaemon = true) { runCatching { serve(socket) } }
            }
        }
    }

    private class Message(val command: Int, val arg0: Int, val arg1: Int, val payload: ByteArray)

    private fun DataInputStream.readIntLe(): Int = Integer.reverseBytes(readInt())

    private fun DataInputStream.message(): Message {
        val command = readIntLe()
        val arg0 = readIntLe()
        val arg1 = readIntLe()
        val length = readIntLe()
        readIntLe() // checksum
        readIntLe() // magic
        val payload = ByteArray(length).also { readFully(it) }
        return Message(command, arg0, arg1, payload)
    }

    private fun OutputStream.send(command: Int, arg0: Int, arg1: Int, payload: ByteArray = ByteArray(0)) {
        val header = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(command).putInt(arg0).putInt(arg1).putInt(payload.size)
            .putInt(payload.sumOf { it.toInt() and 0xff }).putInt(command xor -1)
        write(header.array())
        write(payload)
        flush()
    }

    private fun shellPacket(id: Int, data: ByteArray): ByteArray =
        ByteBuffer.allocate(5 + data.size).order(ByteOrder.LITTLE_ENDIAN).put(id.toByte()).putInt(data.size).put(data).array()

    private fun serve(socket: Socket) {
        val input = DataInputStream(socket.getInputStream().buffered())
        val out = socket.getOutputStream()
        check(input.message().command == CNXN)
        out.send(AUTH, TOKEN, 0, ByteArray(20) { it.toByte() })
        check(input.message().let { it.command == AUTH && it.arg0 == SIGNATURE })
        if (mode != Mode.ALLOWED) {
            out.send(AUTH, TOKEN, 0, ByteArray(20) { (it + 1).toByte() })
            val key = input.message()
            publicKeyOffered = key.command == AUTH && key.arg0 == RSA_PUBLIC
            if (mode == Mode.DENIES) socket.close()
            // ASKING: nothing more until the client gives up.
            runCatching { while (true) input.message() }
            return
        }
        out.send(CNXN, 0x01000001, 256 * 1024, "device::ro.product.model=MiTV-AFKR0;features=shell_v2,cmd\u0000".toByteArray())
        var nextRemote = 100
        try {
            while (true) {
                val m = input.message()
                if (m.command != OPEN) continue
                val destination = String(m.payload).trimEnd('\u0000')
                opened += destination
                val local = m.arg0
                val remote = nextRemote++
                out.send(OKAY, remote, local)
                out.send(WRTE, remote, local, shellPacket(1, output.toByteArray()))
                waitFor(input, OKAY)
                out.send(WRTE, remote, local, shellPacket(3, byteArrayOf(0)))
                waitFor(input, OKAY)
                out.send(CLSE, remote, local)
            }
        } catch (_: EOFException) {
        }
    }

    private fun waitFor(input: DataInputStream, command: Int) {
        while (input.message().command != command) Unit
    }

    /** Drops every connection, as a TV going to sleep would. */
    fun dropConnections() {
        for (s in sockets) runCatching { s.close() }
    }

    override fun close() {
        runCatching { server.close() }
        dropConnections()
    }

    companion object {
        private const val CNXN = 0x4e584e43
        private const val AUTH = 0x48545541
        private const val OPEN = 0x4e45504f
        private const val OKAY = 0x59414b4f
        private const val CLSE = 0x45534c43
        private const val WRTE = 0x45545257
        private const val TOKEN = 1
        private const val SIGNATURE = 2
        private const val RSA_PUBLIC = 3
    }
}
