package dev.privateassistant.androidtv

import dev.privateassistant.androidtv.proto.Framing
import dev.privateassistant.androidtv.proto.OuterMessage
import dev.privateassistant.androidtv.proto.PoloEncoding
import dev.privateassistant.androidtv.proto.PoloOptions
import dev.privateassistant.androidtv.proto.PoloPairingRequestAck
import dev.privateassistant.androidtv.proto.PoloSecret
import dev.privateassistant.androidtv.proto.RemoteAppInfo
import dev.privateassistant.androidtv.proto.RemoteConfigure
import dev.privateassistant.androidtv.proto.RemoteDeviceInfo
import dev.privateassistant.androidtv.proto.RemoteImeBatchEdit
import dev.privateassistant.androidtv.proto.RemoteImeKeyInject
import dev.privateassistant.androidtv.proto.RemoteImeShowRequest
import dev.privateassistant.androidtv.proto.RemoteKeyInject
import dev.privateassistant.androidtv.proto.RemoteMessage
import dev.privateassistant.androidtv.proto.RemotePingRequest
import dev.privateassistant.androidtv.proto.RemoteSetActive
import dev.privateassistant.androidtv.proto.RemoteSetVolumeLevel
import dev.privateassistant.androidtv.proto.RemoteStart
import dev.privateassistant.androidtv.proto.RemoteTextFieldStatus
import java.io.Closeable
import java.net.InetAddress
import java.net.ServerSocket
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager
import kotlin.concurrent.thread

/**
 * An in-process stand-in for an Android TV: a TLS pairing server and a TLS remote server on
 * localhost, with its own self-signed certificate. It behaves the way the protocol description
 * and the reference's handlers imply a device behaves:
 *
 * - pairing port: accepts any client certificate, answers the polo handshake, "shows" a code
 *   (see [shownCodes]) and remembers the client certificate when the right secret arrives;
 * - remote port: the TLS handshake fails for client certificates that were never paired;
 *   otherwise it sends remote_configure, remote_set_active, remote_start, the volume and the
 *   foreground app, and reacts to keys (POWER toggles is-on, VOLUME_* change the volume).
 */
class FakeTv(private val tlsProtocol: String? = null) : Closeable {
    val certificatePem: ClientCertificate = TestCerts.server
    val certificate: X509Certificate = Pem.parseCertificate(certificatePem.certificatePem)

    // ---- knobs
    @Volatile var nonce = "ABCD"
    @Volatile var features = 622 // what a real device typically announces; includes an unknown bit (8)
    @Volatile var isOn = true
    @Volatile var volume = 10
    @Volatile var volumeMax = 15
    @Volatile var muted = false
    @Volatile var currentApp = "com.google.android.tvlauncher"
    @Volatile var imeCounter = 3
    @Volatile var imeFieldCounter = 4
    /** Close the pairing connection right after showing the code, like pressing cancel on the TV. */
    @Volatile var cancelPairingAfterCode = false
    /** Don't answer the pairing request at all. */
    @Volatile var silentPairing = false
    /** Accept the connection but never send remote_start (and close after remote_set_active if set). */
    @Volatile var closeInsteadOfStart = false
    @Volatile var volumeStep = 1
    /**
     * What the SEARCH key opens: a search box with a focused text field, which the TV reports with
     * `remote_ime_show_request` ([SearchOpens.SHOW_REQUEST]) or a `remote_ime_key_inject` naming the new field
     * ([SearchOpens.KEY_INJECT]); or nothing that takes text ([SearchOpens.NOTHING], a voice-only panel).
     */
    @Volatile var searchOpens = SearchOpens.SHOW_REQUEST

    enum class SearchOpens { SHOW_REQUEST, KEY_INJECT, NOTHING }

    // ---- observations
    val shownCodes = LinkedBlockingQueue<String>()
    val pairingClientNames = LinkedBlockingQueue<String>()
    val keys = LinkedBlockingQueue<RemoteKeyInject>()
    val appLinks = LinkedBlockingQueue<String>()
    val textEdits = LinkedBlockingQueue<RemoteImeBatchEdit>()
    val pongs = LinkedBlockingQueue<Int>()
    val clientConfigures = LinkedBlockingQueue<RemoteConfigure>()
    val clientSetActives = LinkedBlockingQueue<Int>()
    val remoteConnections = AtomicInteger()
    val rejectedHandshakes = AtomicInteger()
    private val paired = CopyOnWriteArrayList<String>()

    private val open = CopyOnWriteArrayList<SSLSocket>()
    @Volatile private var closed = false

    private fun fingerprint(cert: X509Certificate) = MessageDigest.getInstance("SHA-256").digest(cert.encoded).hex()

    fun isPaired(cert: ClientCertificate) = fingerprint(Pem.parseCertificate(cert.certificatePem)) in paired
    fun pair(cert: ClientCertificate) { paired += fingerprint(Pem.parseCertificate(cert.certificatePem)) }

    /** Forgets every paired client; a fresh TLS context also drops resumable TLS sessions. */
    fun forgetPairings() {
        paired.clear()
        remoteContext = context(onlyPaired = true)
    }

    private fun context(onlyPaired: Boolean): SSLContext {
        val keyStore = KeyStore.getInstance("PKCS12").apply {
            load(null, null)
            setKeyEntry("tv", Pem.parsePrivateKey(certificatePem.privateKeyPem), CharArray(0), arrayOf(certificate))
        }
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(keyStore, CharArray(0)) }
        val trust = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String?) {
                if (onlyPaired && fingerprint(chain[0]) !in paired) {
                    rejectedHandshakes.incrementAndGet()
                    throw CertificateException("unknown client certificate")
                }
            }
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit

            // A non-empty issuer list that doesn't contain the client's issuer: the client must
            // still present its certificate.
            override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf(certificate)
        }
        return SSLContext.getInstance("TLS").apply { init(kmf.keyManagers, arrayOf(trust), SecureRandom()) }
    }

    private val pairContext = context(onlyPaired = false)
    @Volatile private var remoteContext = context(onlyPaired = true)

    private val pairServer = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
    private val remoteServer = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
    val pairPort: Int get() = pairServer.localPort
    val apiPort: Int get() = remoteServer.localPort
    val host: String = "127.0.0.1"

    init {
        acceptLoop("fake-tv-pair", pairServer, { pairContext }, ::servePairing)
        acceptLoop("fake-tv-remote", remoteServer, { remoteContext }, ::serveRemote)
    }

    private fun acceptLoop(name: String, server: ServerSocket, context: () -> SSLContext, serve: (SSLSocket) -> Unit) {
        thread(name = name, isDaemon = true) {
            while (!closed) {
                val plain = try { server.accept() } catch (e: Exception) { break }
                thread(name = "$name-conn", isDaemon = true) {
                    // TLS is layered per connection so the context can be swapped at runtime.
                    val socket = context().socketFactory.createSocket(plain, plain.inetAddress.hostAddress, plain.port, true) as SSLSocket
                    try {
                        socket.useClientMode = false
                        socket.needClientAuth = true
                        tlsProtocol?.let { socket.enabledProtocols = arrayOf(it) }
                        socket.soTimeout = 30_000
                        socket.startHandshake()
                        open += socket
                        serve(socket)
                    } catch (e: Exception) {
                        // connection dropped or handshake rejected
                    } finally {
                        open -= socket
                        runCatching { socket.close() }
                    }
                }
            }
        }
    }

    // ---- pairing server

    private fun servePairing(socket: SSLSocket) {
        val client = socket.session.peerCertificates[0] as X509Certificate
        fun send(msg: OuterMessage) = Framing.write(socket.outputStream, msg.encode())
        while (true) {
            val msg = OuterMessage.decode(Framing.read(socket.inputStream) ?: return)
            when {
                msg.pairingRequest != null -> {
                    if (msg.pairingRequest.serviceName != "atvremote" || msg.protocolVersion != 2) {
                        send(OuterMessage(status = OuterMessage.STATUS_ERROR)); return
                    }
                    pairingClientNames += msg.pairingRequest.clientName ?: ""
                    if (silentPairing) continue
                    send(OuterMessage(pairingRequestAck = PoloPairingRequestAck("Fake TV")))
                }
                msg.options != null -> {
                    val hex6 = PoloEncoding(PoloEncoding.TYPE_HEXADECIMAL, 6)
                    if (msg.options.inputEncodings != listOf(hex6) || msg.options.preferredRole != PoloOptions.ROLE_INPUT) {
                        send(OuterMessage(status = OuterMessage.STATUS_BAD_CONFIGURATION)); return
                    }
                    send(OuterMessage(options = PoloOptions(inputEncodings = listOf(hex6), outputEncodings = listOf(hex6), preferredRole = PoloOptions.ROLE_OUTPUT)))
                }
                msg.configuration != null -> {
                    val c = msg.configuration
                    if (c.encoding != PoloEncoding(PoloEncoding.TYPE_HEXADECIMAL, 6) || c.clientRole != PoloOptions.ROLE_INPUT) {
                        send(OuterMessage(status = OuterMessage.STATUS_BAD_CONFIGURATION)); return
                    }
                    send(OuterMessage(configurationAck = true))
                    shownCodes += PairingSecret.codeForNonce(client, certificate, nonce)
                    if (cancelPairingAfterCode) return
                }
                msg.secret != null -> {
                    val expected = PairingSecret.hash(client, certificate, nonce)
                    if (!expected.contentEquals(msg.secret.secret)) {
                        send(OuterMessage(status = OuterMessage.STATUS_BAD_SECRET)); return
                    }
                    paired += fingerprint(client)
                    send(OuterMessage(secretAck = PoloSecret(MessageDigest.getInstance("SHA-256").digest(expected))))
                }
                else -> { send(OuterMessage(status = OuterMessage.STATUS_ERROR)); return }
            }
        }
    }

    // ---- remote server

    private val remoteClients = CopyOnWriteArrayList<SSLSocket>()

    private fun sendTo(socket: SSLSocket, msg: RemoteMessage) {
        synchronized(socket) { Framing.write(socket.outputStream, msg.encode()) }
    }

    /** Sends a message to every connected remote client. */
    fun broadcast(msg: RemoteMessage) = remoteClients.forEach { runCatching { sendTo(it, msg) } }

    fun ping(value: Int) = broadcast(RemoteMessage(remotePingRequest = RemotePingRequest(value, 1)))

    private fun volumeMessage() = RemoteMessage(
        remoteSetVolumeLevel = RemoteSetVolumeLevel(playerModel = "Fake TV", volumeMax = volumeMax, volumeLevel = volume, volumeMuted = muted),
    )

    fun appMessage() = RemoteMessage(
        remoteImeKeyInject = RemoteImeKeyInject(
            RemoteAppInfo(counter = imeCounter, appPackage = currentApp),
            RemoteTextFieldStatus(counterField = imeFieldCounter),
        ),
    )

    private fun serveRemote(socket: SSLSocket) {
        remoteConnections.incrementAndGet()
        remoteClients += socket
        try {
            sendTo(
                socket,
                RemoteMessage(
                    remoteConfigure = RemoteConfigure(
                        features,
                        RemoteDeviceInfo("Fake Box S", "FakeCorp", 1, "12", "com.google.android.tv.remote.service", "6.5.1"),
                    ),
                ),
            )
            while (true) {
                val msg = RemoteMessage.decode(Framing.read(socket.inputStream) ?: return)
                when {
                    msg.remoteConfigure != null -> {
                        clientConfigures += msg.remoteConfigure
                        sendTo(socket, RemoteMessage(remoteSetActive = RemoteSetActive(features)))
                    }
                    msg.remoteSetActive != null -> {
                        clientSetActives += msg.remoteSetActive.active
                        if (closeInsteadOfStart) return
                        sendTo(socket, RemoteMessage(remoteStart = RemoteStart(isOn)))
                        sendTo(socket, volumeMessage())
                        sendTo(socket, appMessage())
                    }
                    msg.remotePingResponse != null -> pongs += msg.remotePingResponse.val1
                    msg.remoteKeyInject != null -> {
                        val key = msg.remoteKeyInject
                        keys += key
                        if (key.direction == KeyDirection.SHORT.code) {
                            when (key.keyCode) {
                                KeyCode.POWER.code -> { isOn = !isOn; broadcast(RemoteMessage(remoteStart = RemoteStart(isOn))) }
                                KeyCode.VOLUME_UP.code -> { volume = minOf(volumeMax, volume + volumeStep); broadcast(volumeMessage()) }
                                KeyCode.VOLUME_DOWN.code -> { volume = maxOf(0, volume - volumeStep); broadcast(volumeMessage()) }
                                KeyCode.VOLUME_MUTE.code -> { muted = !muted; broadcast(volumeMessage()) }
                                KeyCode.SEARCH.code -> when (searchOpens) {
                                    SearchOpens.SHOW_REQUEST -> {
                                        imeFieldCounter++
                                        broadcast(RemoteMessage(remoteImeShowRequest = RemoteImeShowRequest(RemoteTextFieldStatus(counterField = imeFieldCounter))))
                                    }
                                    SearchOpens.KEY_INJECT -> {
                                        imeFieldCounter++
                                        currentApp = "com.google.android.katniss"
                                        broadcast(appMessage())
                                    }
                                    SearchOpens.NOTHING -> {}
                                }
                            }
                        }
                    }
                    msg.remoteAppLinkLaunchRequest != null -> appLinks += msg.remoteAppLinkLaunchRequest.appLink
                    msg.remoteImeBatchEdit != null -> textEdits += msg.remoteImeBatchEdit
                }
            }
        } finally {
            remoteClients -= socket
        }
    }

    /** Drops every open connection, like a TV going into deep standby or losing Wi-Fi. */
    fun dropConnections() = open.forEach { runCatching { it.close() } }

    override fun close() {
        closed = true
        runCatching { pairServer.close() }
        runCatching { remoteServer.close() }
        dropConnections()
    }

    companion object {
        fun <T> LinkedBlockingQueue<T>.await(seconds: Long = 10): T =
            poll(seconds, TimeUnit.SECONDS) ?: throw AssertionError("nothing arrived within $seconds s")
    }
}
