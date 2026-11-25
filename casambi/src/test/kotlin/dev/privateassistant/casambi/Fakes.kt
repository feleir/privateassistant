package dev.privateassistant.casambi

import java.io.IOException
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow

internal const val TEST_MAC = "AA:BB:CC:DD:EE:01"
internal const val TEST_UUID = "aabbccddee01"
internal const val TEST_NETWORK_ID = "netid123"
internal const val TEST_PASSWORD = "secret"
internal val TEST_SESSION_KEY = hex("00112233445566778899aabbccddeeff")
internal val TEST_VISITOR_KEY = hex("0102030405060708090a0b0c0d0e0f10")

/** Fixture 100: 8 bit dimmer + 8 bit colour temperature (2700..6000 K). Fixture 200: unknown to the cloud. */
internal const val FIXTURE_100 = """{"id":100,"model":"TW Driver","vendor":"ACME","mode":"TW","stateLength":2,
 "controls":[{"type":"Dimmer","offset":0,"length":8,"default":0,"readonly":false},
             {"type":"Temperature","offset":8,"length":8,"default":0,"readonly":false,"min":2700,"max":6000},
             {"type":"Overheat","offset":16,"length":1,"default":0,"readonly":true}]}"""

internal fun networkJson(revision: Int, evolution: Boolean, status: String = "UPDATED"): String {
    val keys = if (evolution) {
        """"keyStore":{"keys":[{"id":1,"type":1,"role":1,"name":"visitor","key":"ffffffffffffffffffffffffffffffff"},
            {"id":7,"type":1,"role":3,"name":"admin","key":"${TEST_SESSION_KEY.toHex()}"}]},"""
    } else {
        """"visitorKey":"${TEST_VISITOR_KEY.toHex()}","managerKey":null,"""
    }
    return """{"status":"$status","network":{"name":"Home","revision":$revision,"protocolVersion":${if (evolution) 10 else 5},"grade":1,
        $keys "latitude":60.1699,"longitude":24.9384,
        "units":[{"type":100,"deviceID":5,"uuid":"u5","address":"aabbccddee05","name":"Kitchen","firmware":"26.24"},
                 {"type":100,"deviceID":6,"uuid":"u6","address":"aabbccddee06","name":"Hall","firmware":26.24},
                 {"type":200,"deviceID":9,"uuid":"u9","address":"aabbccddee09","name":"Mystery","firmware":"1"}],
        "grid":{"cells":[{"type":2,"groupID":10,"name":"Downstairs","cells":[{"type":1,"unit":5},{"type":1,"unit":6},{"type":1,"unit":99},{"type":3}]},
                         {"type":1,"unit":5}]},
        "scenes":[{"sceneID":12,"name":"Evening"}]}}"""
}

internal class FakeCloud(var evolution: Boolean = true) : CasambiHttp {
    val requests = CopyOnWriteArrayList<CasambiHttpRequest>()
    var reachable = true
    var revision = 3
    var known = true
    var loginStatus = 200
    var updateStatus = 200
    var sessionExpires = System.currentTimeMillis() + 3_600_000

    fun count(method: String, pathPart: String) = requests.count { it.method == method && pathPart in it.url }

    override suspend fun execute(request: CasambiHttpRequest): CasambiHttpResponse {
        if (!reachable) throw IOException("unreachable")
        requests.add(request)
        val path = request.url.removePrefix("https://api.casambi.com")
        return when {
            request.method == "GET" && path == "/network/uuid/$TEST_UUID" ->
                if (known) CasambiHttpResponse(200, """{"id":"$TEST_NETWORK_ID","uuid":"$TEST_UUID"}""") else CasambiHttpResponse(404, "")
            request.method == "POST" && path == "/network/$TEST_NETWORK_ID/session" -> when {
                loginStatus != 200 -> CasambiHttpResponse(loginStatus, "error")
                "\"password\":\"$TEST_PASSWORD\"" !in request.jsonBody!! -> CasambiHttpResponse(401, "Unauthorized")
                else -> CasambiHttpResponse(200, """{"session":"sess-token","network":"$TEST_NETWORK_ID","manager":false,"keyID":7,"expires":$sessionExpires}""")
            }
            request.method == "PUT" && path == "/network/$TEST_NETWORK_ID/" -> when {
                request.headers["X-Casambi-Session"] != "sess-token" -> CasambiHttpResponse(401, "no session")
                updateStatus != 200 -> CasambiHttpResponse(updateStatus, "error")
                "\"revision\":$revision" in request.jsonBody!! -> CasambiHttpResponse(200, """{"status":"UPTODATE"}""")
                else -> CasambiHttpResponse(200, networkJson(revision, evolution))
            }
            request.method == "GET" && path == "/fixture/100" -> CasambiHttpResponse(200, FIXTURE_100)
            request.method == "GET" && path.startsWith("/fixture/") -> CasambiHttpResponse(404, "")
            else -> CasambiHttpResponse(500, "unexpected ${request.method} $path")
        }
    }
}

internal class Write(val characteristic: UUID, val value: ByteArray, val withResponse: Boolean)

internal abstract class FakeTransport : BleTransport {
    private val _notifications = MutableSharedFlow<BleNotification>(extraBufferCapacity = 256)
    private val _connectionLost = MutableSharedFlow<Unit>(extraBufferCapacity = 16)
    override val notifications: Flow<BleNotification> = _notifications
    override val connectionLost: Flow<Unit> = _connectionLost

    val writes = CopyOnWriteArrayList<Write>()
    val connectedTo = CopyOnWriteArrayList<String>()
    @Volatile var connected = false
    @Volatile var failConnect = false
    @Volatile var requestedMtu = 0

    override suspend fun connect(address: String) {
        if (failConnect) throw IOException("device not found")
        connectedTo.add(address)
        connected = true
        onConnected()
    }

    protected open fun onConnected() {}

    override suspend fun requestMtu(mtu: Int): Int {
        requestedMtu = mtu
        return minOf(mtu, 158)
    }

    override suspend fun disconnect() {
        if (connected) {
            connected = false
            _connectionLost.tryEmit(Unit)
        }
    }

    /** The peer goes away. */
    fun dropLink() {
        connected = false
        _connectionLost.tryEmit(Unit)
    }

    protected fun requireConnected() {
        if (!connected) throw IOException("not connected")
    }

    fun notify(characteristic: UUID, value: ByteArray) {
        check(_notifications.tryEmit(BleNotification(characteristic, value)))
    }
}

/** Plays the device side of the Evolution handshake with the production crypto primitives. */
internal class FakeEvolutionDevice(
    private val sessionKey: ByteArray? = TEST_SESSION_KEY,
    private val expectedKeyId: Int = 7,
) : FakeTransport() {
    /**
     * How the device answers the authentication packet. Observed on real Evolution nodes (Nov 2026):
     * a node that accepts the key answers `05 <auth level> <32 bytes>` (level 3 for an admin key)
     * and starts streaming unit states; a node of *another* network answers `05 00` and drops the
     * link about 10 s later (HCI status 19). [REJECT] is that `05 00` answer to a correct-looking key.
     */
    enum class AuthBehaviour { ACCEPT, SILENT, BAD_MAC, REJECT }

    @Volatile var authBehaviour = AuthBehaviour.ACCEPT
    @Volatile var notificationsEnabled = false
    val operations = CopyOnWriteArrayList<ByteArray>() // decrypted type-7 payloads
    val authPackets = CopyOnWriteArrayList<ByteArray>()
    val errors = CopyOnWriteArrayList<String>()
    @Volatile var reads = 0

    private var nonce = ByteArray(16)
    private var keyPair = EvolutionKeyExchange.generateKeyPair()
    private var transportKey: ByteArray? = null
    private var encryptor: EvolutionEncryptor? = null
    private var stage = 0
    private var outCounter = 0

    override fun onConnected() {
        stage = 0
        notificationsEnabled = false
        transportKey = null
        encryptor = null
        outCounter = 0
        keyPair = EvolutionKeyExchange.generateKeyPair()
    }

    override suspend fun read(characteristic: UUID): ByteArray {
        requireConnected()
        if (characteristic != CasambiUuids.AUTH_CHAR) throw IOException("no such characteristic $characteristic")
        reads++
        // A fresh nonce for every read, to prove the client uses the one of the last read.
        java.security.SecureRandom().nextBytes(nonce)
        return hex("010b9e001800f0") + nonce
    }

    override suspend fun enableNotifications(characteristic: UUID) {
        requireConnected()
        if (characteristic != CasambiUuids.AUTH_CHAR) throw IOException("no such characteristic $characteristic")
        notificationsEnabled = true
        notify(CasambiUuids.AUTH_CHAR, byteArrayOf(0x02) + EvolutionKeyExchange.encodePublicKey(keyPair.public))
    }

    override suspend fun write(characteristic: UUID, value: ByteArray, withResponse: Boolean) {
        requireConnected()
        if (characteristic != CasambiUuids.AUTH_CHAR) throw IOException("no such characteristic $characteristic")
        writes.add(Write(characteristic, value, withResponse))
        when (stage) {
            0 -> {
                if (value.size != 67 || value[0].toInt() != 0x02 || value[65].toInt() != 0x0D || value[66].toInt() != 0x01) {
                    errors.add("bad key exchange packet ${value.toHex()}")
                    return
                }
                transportKey = EvolutionKeyExchange.deriveTransportKey(keyPair, EvolutionKeyExchange.decodePublicKey(value, 1))
                encryptor = EvolutionEncryptor(transportKey!!)
                stage = if (sessionKey != null) 1 else 2
                notify(CasambiUuids.AUTH_CHAR, byteArrayOf(0x03))
            }
            1 -> {
                val plain = decryptFromClient(value) ?: return
                authPackets.add(plain)
                val expected = byteArrayOf(0x04, expectedKeyId.toByte()) + sha256(sessionKey!!, nonce, transportKey!!)
                val counter = value.copyOfRange(0, 4).toHex()
                when {
                    counter != "01000000" -> errors.add("auth packet with counter $counter")
                    authBehaviour == AuthBehaviour.SILENT -> Unit
                    // A real node of another network (or one holding other keys) answers "level 0".
                    !plain.contentEquals(expected) || authBehaviour == AuthBehaviour.REJECT -> notify(CasambiUuids.AUTH_CHAR, deviceEncrypt(AUTH_REJECTED))
                    authBehaviour == AuthBehaviour.BAD_MAC -> notify(CasambiUuids.AUTH_CHAR, deviceEncrypt(authAccepted()).also { it[it.size - 1] = (it[it.size - 1].toInt() xor 1).toByte() })
                    else -> {
                        stage = 2
                        notify(CasambiUuids.AUTH_CHAR, deviceEncrypt(authAccepted()))
                    }
                }
            }
            else -> {
                val plain = decryptFromClient(value) ?: return
                if (plain[0].toInt() != 0x07) errors.add("unexpected packet type ${plain[0]}") else operations.add(plain.copyOfRange(1, plain.size))
            }
        }
    }

    private fun decryptFromClient(value: ByteArray): ByteArray? {
        val counter = (value[0].toInt() and 0xFF) or ((value[1].toInt() and 0xFF) shl 8) or ((value[2].toInt() and 0xFF) shl 16) or ((value[3].toInt() and 0xFF) shl 24)
        return try {
            encryptor!!.decryptAndVerify(value, EvolutionPackets.outgoingNonce(nonce, counter))
        } catch (e: InvalidSignatureException) {
            errors.add("bad MAC from client: ${value.toHex()}")
            null
        }
    }

    /** `counter:u32 LE | encrypted payload | CMAC`, nonce = counter || deviceNonce[4:]. */
    private fun deviceEncrypt(payload: ByteArray): ByteArray {
        outCounter++
        val header = byteArrayOf(outCounter.toByte(), (outCounter ushr 8).toByte(), 0, 0)
        return encryptor!!.encryptThenMac(header + payload, EvolutionPackets.incomingNonce(nonce, header))
    }

    fun push(type: Int, payload: ByteArray) = notify(CasambiUuids.AUTH_CHAR, deviceEncrypt(byteArrayOf(type.toByte()) + payload))

    fun pushGarbage() = notify(CasambiUuids.AUTH_CHAR, ByteArray(30) { 0x5A })

    /** `05 03` + 32 bytes whose meaning is unknown (not a plain SHA-256 of key, nonce and transport key). */
    private fun authAccepted(): ByteArray = byteArrayOf(0x05, 0x03) + ByteArray(32).also { java.security.SecureRandom().nextBytes(it) }

    private companion object {
        val AUTH_REJECTED = byteArrayOf(0x05, 0x00)
    }
}

/** A Classic device: no handshake, just a connection hash, signed writes and unsigned state notifications. */
internal class FakeClassicDevice(private val conformant: Boolean) : FakeTransport() {
    val connHash = hex("a1b2c3d4e5f60718")
    val enabled = CopyOnWriteArrayList<UUID>()
    private val info = connHash + bytes(1, 0, 23, 5, 0)

    val dataChar: UUID get() = if (conformant) CasambiUuids.AUTH_CHAR else CasambiUuids.CLASSIC_DATA_CHAR
    val timeChar: UUID get() = if (conformant) CasambiUuids.CLASSIC_CONFORMANT_CA51_CHAR else CasambiUuids.CLASSIC_HASH_CHAR

    override fun onConnected() = enabled.clear()

    override suspend fun read(characteristic: UUID): ByteArray {
        requireConnected()
        return when {
            conformant && characteristic == CasambiUuids.AUTH_CHAR -> info
            !conformant && characteristic == CasambiUuids.CLASSIC_HASH_CHAR -> info
            else -> throw IOException("no such characteristic $characteristic")
        }
    }

    override suspend fun enableNotifications(characteristic: UUID) {
        requireConnected()
        if (characteristic != dataChar) throw IOException("no such characteristic $characteristic")
        enabled.add(characteristic)
    }

    override suspend fun write(characteristic: UUID, value: ByteArray, withResponse: Boolean) {
        requireConnected()
        if (characteristic != dataChar && characteristic != timeChar) throw IOException("no such characteristic $characteristic")
        writes.add(Write(characteristic, value, withResponse))
    }
}
