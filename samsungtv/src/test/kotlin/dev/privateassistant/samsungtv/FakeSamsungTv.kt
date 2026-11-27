package dev.privateassistant.samsungtv

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CopyOnWriteArraySet
import kotlin.concurrent.thread

/**
 * Just enough of a Samsung Tizen TV for the client: the remote-control WebSocket (plain `ws://`, or with [secure]
 * `wss://` with a self-signed certificate as the TV's on 8002) and one HTTP server for UPnP RenderingControl and
 * `/api/v2/`.
 * The protocol shapes follow the household's TV as tested on 26 November 2026 (fixtures in `resources/samsung/`).
 *
 * [upnpSeesKeys] false models a soundbar on ARC whose level the TV's UPnP service does not report: keys then change
 * [soundbarVolume] / [soundbarMuted] and [volume] / [muted] stay as they were.
 */
class FakeSamsungTv(private val secure: Boolean = false) : AutoCloseable {
    enum class Answer {
        /** The owner chooses Allow on the TV's prompt. */
        ALLOW,
        /** The owner chooses Deny. */
        DENY,
        /** The prompt times out on the TV. */
        TIME_OUT,
        /** The prompt is on screen and nobody answers. */
        SILENT,
    }

    /** What happens to a connection without an accepted token. */
    @Volatile var answer = Answer.ALLOW
    /** The token the next Allow hands out. */
    @Volatile var issuedToken = "12345678"
    val acceptedTokens = CopyOnWriteArraySet<String>()
    /** Some firmware sends the token on every connect, some only once. */
    @Volatile var tokenOnEveryConnect = true

    @Volatile var volume = 32
    @Volatile var muted = false
    @Volatile var upnpSeesKeys = true
    @Volatile var soundbarVolume = 20
    @Volatile var soundbarMuted = false
    /** SetVolume answers a SOAP fault (UPnP error 402), as for arguments the TV does not take. */
    @Volatile var refuseSetVolume = false
    /** When false, the UPnP and info server refuses connections, as a TV in standby does. */
    @Volatile var httpUp = true
    /** Sent as a WebSocket ping before the TV answers the connection, as while its prompt is on screen. */
    @Volatile var pingBeforeAnswer = false

    val paths = CopyOnWriteArrayList<String>()
    val messages = CopyOnWriteArrayList<String>()
    val keys = CopyOnWriteArrayList<String>()
    val soapActions = CopyOnWriteArrayList<String>()
    val soapBodies = CopyOnWriteArrayList<String>()
    val pongs = CopyOnWriteArrayList<String>()
    /** Frames from the client that were not masked (RFC 6455 requires every client frame to be). */
    @Volatile var unmaskedFrames = 0

    private val ws: ServerSocket = if (secure) tlsServer() else ServerSocket(0)
    private val http = ServerSocket(0)
    private val sockets = CopyOnWriteArrayList<Socket>()
    val wsPort: Int get() = ws.localPort
    val httpPort: Int = http.localPort

    init {
        thread(isDaemon = true, name = "fake-samsung-ws") { accept(ws) { serveWebSocket(it) } }
        thread(isDaemon = true, name = "fake-samsung-http") { accept(http) { serveHttp(it) } }
    }

    fun config() = SamsungTvConfig(
        remotePort = wsPort, secure = secure, infoPort = httpPort, upnpPort = httpPort,
        connectTimeoutMillis = 2_000, answerTimeoutMillis = 800, keyGapMillis = 20, upnpTimeoutMillis = 2_000,
    )

    private fun accept(server: ServerSocket, serve: (Socket) -> Unit) {
        while (!server.isClosed) {
            val s = runCatching { server.accept() }.getOrNull() ?: break
            sockets += s
            thread(isDaemon = true) { runCatching { s.use { serve(it) } } }
        }
    }

    // ------------------------------------------------------------ WebSocket

    private fun serveWebSocket(socket: Socket) {
        val input = BufferedInputStream(socket.getInputStream())
        val out = socket.getOutputStream()
        val head = readHead(input)
        val path = head.first().split(' ')[1]
        paths += path
        val key = head.first { it.startsWith("Sec-WebSocket-Key:", ignoreCase = true) }.substringAfter(':').trim()
        val accept = Base64.getEncoder().encodeToString(
            MessageDigest.getInstance("SHA-1").digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray()),
        )
        out.write("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: $accept\r\n\r\n".toByteArray())
        out.flush()

        if (pingBeforeAnswer) WsFrames.write(out, WsFrames.PING, "are you there".toByteArray(), mask = null)
        val token = query(path)["token"]
        if (token != null && token in acceptedTokens) {
            sendText(out, connectEvent(if (tokenOnEveryConnect) token else null))
        } else {
            when (answer) {
                Answer.ALLOW -> {
                    Thread.sleep(100)
                    acceptedTokens += issuedToken
                    sendText(out, connectEvent(issuedToken))
                }
                Answer.DENY -> {
                    sendText(out, """{"event":"ms.channel.unauthorized"}""")
                    return
                }
                Answer.TIME_OUT -> {
                    sendText(out, """{"event":"ms.channel.timeOut"}""")
                    return
                }
                Answer.SILENT -> Unit
            }
        }
        while (true) {
            val frame = WsFrames.read(input) ?: return
            if (!frame.masked) unmaskedFrames++
            when (frame.opcode) {
                WsFrames.TEXT -> onText(String(frame.payload, Charsets.UTF_8))
                WsFrames.PONG -> pongs += String(frame.payload, Charsets.UTF_8)
                WsFrames.CLOSE -> {
                    runCatching { WsFrames.write(out, WsFrames.CLOSE, frame.payload, mask = null) }
                    return
                }
            }
        }
    }

    private fun connectEvent(token: String?): String {
        // A real TV lists every connected client with its attributes; long enough to need the 16-bit length form.
        val clients = (1..3).joinToString(",") { """{"attributes":{"name":"Q2xpZW50$it"},"connectTime":1764000000000,"deviceName":"Q2xpZW50$it","id":"client-$it","isHost":false}""" }
        val tokenPart = token?.let { ""","token":"$it"""" } ?: ""
        return """{"data":{"clients":[$clients],"id":"5a1b2c3d-0000-0000-0000-000000000000"$tokenPart},"event":"ms.channel.connect"}"""
    }

    private fun onText(text: String) {
        messages += text
        val json = Json.parseToJsonElement(text).jsonObject
        if (json["method"]?.jsonPrimitive?.content != "ms.remote.control") return
        val key = json["params"]!!.jsonObject["DataOfCmd"]!!.jsonPrimitive.content
        keys += key
        when (key) {
            "KEY_VOLUP" -> if (upnpSeesKeys) volume = minOf(100, volume + 1) else soundbarVolume++
            "KEY_VOLDOWN" -> if (upnpSeesKeys) volume = maxOf(0, volume - 1) else soundbarVolume--
            "KEY_MUTE" -> if (upnpSeesKeys) muted = !muted else soundbarMuted = !soundbarMuted
        }
    }

    private fun sendText(out: OutputStream, text: String) = WsFrames.write(out, WsFrames.TEXT, text.toByteArray(), mask = null)

    private fun query(path: String): Map<String, String> =
        path.substringAfter('?', "").split('&').filter { '=' in it }.associate {
            it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8")
        }

    // ------------------------------------------------------------ HTTP

    private fun serveHttp(socket: Socket) {
        val input = BufferedInputStream(socket.getInputStream())
        val head = readHead(input)
        if (!httpUp) return
        val (method, path) = head.first().split(' ').let { it[0] to it[1] }
        val headers = head.drop(1).associate { it.substringBefore(':').trim().lowercase() to it.substringAfter(':').trim() }
        val length = headers["content-length"]?.toInt() ?: 0
        val body = String(input.readNBytes(length), Charsets.UTF_8)
        val (status, type, reply) = when {
            method == "GET" && path == "/api/v2/" -> Triple("200 OK", "application/json; charset=UTF-8", fixture("api-v2.json"))
            method == "POST" && path == "/upnp/control/RenderingControl1" -> soap(headers["soapaction"].orEmpty().trim('"'), body)
            else -> Triple("404 Not Found", "text/plain", "not found")
        }
        val bytes = reply.toByteArray(Charsets.UTF_8)
        socket.getOutputStream().apply {
            write("HTTP/1.1 $status\r\nContent-Type: $type\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
            write(bytes)
            flush()
        }
    }

    private fun soap(action: String, body: String): Triple<String, String, String> {
        soapActions += action.substringAfter('#')
        soapBodies += body
        val ok = "200 OK"
        val xml = "text/xml; charset=\"utf-8\""
        return when (action) {
            "urn:schemas-upnp-org:service:RenderingControl:1#GetVolume" ->
                Triple(ok, xml, fixture("get-volume-response.xml").replace(">32<", ">$volume<"))
            "urn:schemas-upnp-org:service:RenderingControl:1#GetMute" ->
                Triple(ok, xml, fixture("get-mute-response.xml").replace(">0<", ">${if (muted) 1 else 0}<"))
            "urn:schemas-upnp-org:service:RenderingControl:1#SetVolume" -> {
                val wanted = Regex("<DesiredVolume>(\\d+)</DesiredVolume>").find(body)?.groupValues?.get(1)?.toInt()
                if (wanted == null || wanted > 100 || refuseSetVolume) Triple("500 Internal Server Error", xml, fixture("soap-fault.xml"))
                else {
                    volume = wanted
                    Triple(ok, xml, envelope("<u:SetVolumeResponse xmlns:u=\"urn:schemas-upnp-org:service:RenderingControl:1\"></u:SetVolumeResponse>"))
                }
            }
            else -> Triple("500 Internal Server Error", xml, fixture("soap-fault.xml"))
        }
    }

    private fun envelope(inner: String) =
        """<?xml version="1.0" encoding="utf-8"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/"><s:Body>$inner</s:Body></s:Envelope>"""

    private fun readHead(input: InputStream): List<String> {
        val lines = mutableListOf<String>()
        val line = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b < 0) break
            if (b == '\n'.code) {
                val text = line.toString(Charsets.UTF_8).trimEnd('\r')
                line.reset()
                if (text.isEmpty()) break
                lines += text
            } else line.write(b)
        }
        return lines
    }

    /** The keys received once there are [count] of them (the server reads on its own thread), or after [millis]. */
    fun awaitKeys(count: Int, millis: Long = 2_000): List<String> {
        val end = System.currentTimeMillis() + millis
        while (keys.size < count && System.currentTimeMillis() < end) Thread.sleep(5)
        return keys.toList()
    }

    /** Stops the TV answering at all, as when it is unplugged. */
    fun unplug() {
        ws.close()
        http.close()
        sockets.forEach { runCatching { it.close() } }
    }

    override fun close() = unplug()

    companion object {
        /** A server socket with a self-signed certificate (`resources/samsung/fake-tv.p12`, made with keytool). */
        private fun tlsServer(): ServerSocket {
            val store = java.security.KeyStore.getInstance("PKCS12")
            FakeSamsungTv::class.java.getResourceAsStream("/samsung/fake-tv.p12")!!.use { store.load(it, "fakepass".toCharArray()) }
            val keys = javax.net.ssl.KeyManagerFactory.getInstance(javax.net.ssl.KeyManagerFactory.getDefaultAlgorithm())
            keys.init(store, "fakepass".toCharArray())
            val context = javax.net.ssl.SSLContext.getInstance("TLS")
            context.init(keys.keyManagers, null, null)
            return context.serverSocketFactory.createServerSocket(0)
        }

        fun fixture(name: String): String =
            FakeSamsungTv::class.java.getResourceAsStream("/samsung/$name")!!.readBytes().toString(Charsets.UTF_8).trimEnd('\n')
    }
}
