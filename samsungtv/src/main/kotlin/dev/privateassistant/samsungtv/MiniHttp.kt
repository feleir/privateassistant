package dev.privateassistant.samsungtv

import kotlinx.coroutines.CoroutineDispatcher
import java.io.ByteArrayOutputStream
import java.io.BufferedInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket

/** A status line and headers, read byte by byte so nothing after them is consumed. */
internal class HttpHead(val status: Int, private val headers: Map<String, String>) {
    fun header(name: String): String? = headers[name.lowercase()]

    companion object {
        private const val MAX_HEAD = 16 * 1024

        /** Null when the stream ends before a status line. */
        fun read(input: InputStream): HttpHead? {
            val lines = mutableListOf<String>()
            val line = ByteArrayOutputStream()
            var total = 0
            while (true) {
                val b = input.read()
                if (b < 0) {
                    if (lines.isEmpty() && line.size() == 0) return null
                    throw EOFException("HTTP head cut short")
                }
                if (++total > MAX_HEAD) throw IOException("HTTP head too long")
                if (b == '\n'.code) {
                    val text = line.toString(Charsets.ISO_8859_1).trimEnd('\r')
                    line.reset()
                    if (text.isEmpty()) break
                    lines += text
                } else line.write(b)
            }
            val status = lines.firstOrNull()?.split(' ')?.getOrNull(1)?.toIntOrNull() ?: throw IOException("Not an HTTP answer")
            val headers = lines.drop(1).filter { ':' in it }.associate { it.substringBefore(':').trim().lowercase() to it.substringAfter(':').trim() }
            return HttpHead(status, headers)
        }
    }
}

internal class HttpResponse(val status: Int, val body: String)

/**
 * HTTP/1.1 over a plain socket, one request per connection. The TV's UPnP and info services are plain HTTP on the
 * LAN; a socket is not subject to Android's cleartext policy, which is meant for internet traffic.
 */
internal object MiniHttp {
    private const val MAX_BODY = 1 shl 20

    /** @throws SamsungUnreachableException when nothing answers or the connection breaks. */
    suspend fun request(
        host: String,
        port: Int,
        method: String,
        path: String,
        timeoutMillis: Int,
        io: CoroutineDispatcher,
        headers: List<Pair<String, String>> = emptyList(),
        body: String? = null,
    ): HttpResponse {
        val socket = Socket()
        return try {
            blockingOn(socket, io) {
                socket.use {
                    socket.connect(InetSocketAddress(host, port), timeoutMillis)
                    socket.soTimeout = timeoutMillis
                    val bytes = body?.toByteArray(Charsets.UTF_8)
                    val request = buildString {
                        append("$method $path HTTP/1.1\r\nHost: $host:$port\r\n")
                        for ((k, v) in headers) append("$k: $v\r\n")
                        if (bytes != null) append("Content-Length: ${bytes.size}\r\n")
                        append("Connection: close\r\n\r\n")
                    }
                    val out = socket.getOutputStream()
                    out.write(request.toByteArray(Charsets.ISO_8859_1))
                    if (bytes != null) out.write(bytes)
                    out.flush()
                    val input = BufferedInputStream(socket.getInputStream())
                    val head = HttpHead.read(input) ?: throw EOFException("No answer from $host:$port")
                    HttpResponse(head.status, readBody(input, head).toString(Charsets.UTF_8))
                }
            }
        } catch (e: IOException) {
            throw SamsungUnreachableException("Couldn't reach $host:$port (${e.message ?: e::class.simpleName})", e)
        }
    }

    private fun readBody(input: InputStream, head: HttpHead): ByteArray {
        val length = head.header("content-length")?.toIntOrNull()
        return when {
            length != null -> {
                if (length > MAX_BODY) throw IOException("HTTP body of $length bytes")
                input.readNBytes(length).also { if (it.size < length) throw EOFException("HTTP body cut short") }
            }
            head.header("transfer-encoding")?.contains("chunked", ignoreCase = true) == true -> {
                val out = ByteArrayOutputStream()
                while (true) {
                    val size = readLine(input).substringBefore(';').trim().toInt(16)
                    if (size == 0) break
                    if (out.size() + size > MAX_BODY) throw IOException("HTTP body too long")
                    out.write(input.readNBytes(size))
                    readLine(input)
                }
                out.toByteArray()
            }
            else -> input.readNBytes(MAX_BODY)
        }
    }

    private fun readLine(input: InputStream): String {
        val line = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b < 0) throw EOFException("HTTP chunk cut short")
            if (b == '\n'.code) return line.toString(Charsets.ISO_8859_1).trimEnd('\r')
            line.write(b)
        }
    }
}
