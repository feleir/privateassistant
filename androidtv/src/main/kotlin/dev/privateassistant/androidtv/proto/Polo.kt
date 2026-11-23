package dev.privateassistant.androidtv.proto

// Pairing ("polo") messages, see androidtv/proto/polo.proto (proto2).

data class PoloEncoding(val type: Int, val symbolLength: Int) {
    fun encode(): ByteArray = ProtoWriter().apply {
        int32(1, type)
        uint32(2, symbolLength)
    }.toByteArray()

    companion object {
        const val TYPE_UNKNOWN = 0
        const val TYPE_ALPHANUMERIC = 1
        const val TYPE_NUMERIC = 2
        const val TYPE_HEXADECIMAL = 3
        const val TYPE_QRCODE = 4

        fun decode(bytes: ByteArray): PoloEncoding {
            val r = ProtoReader(bytes)
            var type = 0
            var len = 0
            while (true) {
                when (r.nextField()) {
                    0 -> break
                    1 -> type = r.readInt32()
                    2 -> len = r.readInt32()
                    else -> r.skip()
                }
            }
            return PoloEncoding(type, len)
        }
    }
}

data class PoloOptions(
    val inputEncodings: List<PoloEncoding> = emptyList(),
    val outputEncodings: List<PoloEncoding> = emptyList(),
    val preferredRole: Int? = null,
) {
    fun encode(): ByteArray = ProtoWriter().apply {
        inputEncodings.forEach { message(1, it.encode()) }
        outputEncodings.forEach { message(2, it.encode()) }
        preferredRole?.let { int32(3, it) }
    }.toByteArray()

    companion object {
        const val ROLE_UNKNOWN = 0
        const val ROLE_INPUT = 1
        const val ROLE_OUTPUT = 2

        fun decode(bytes: ByteArray): PoloOptions {
            val r = ProtoReader(bytes)
            val input = ArrayList<PoloEncoding>()
            val output = ArrayList<PoloEncoding>()
            var role: Int? = null
            while (true) {
                when (r.nextField()) {
                    0 -> break
                    1 -> input += PoloEncoding.decode(r.readBytes())
                    2 -> output += PoloEncoding.decode(r.readBytes())
                    3 -> role = r.readInt32()
                    else -> r.skip()
                }
            }
            return PoloOptions(input, output, role)
        }
    }
}

data class PoloConfiguration(val encoding: PoloEncoding, val clientRole: Int) {
    fun encode(): ByteArray = ProtoWriter().apply {
        message(1, encoding.encode())
        int32(2, clientRole)
    }.toByteArray()

    companion object {
        fun decode(bytes: ByteArray): PoloConfiguration {
            val r = ProtoReader(bytes)
            var enc = PoloEncoding(0, 0)
            var role = 0
            while (true) {
                when (r.nextField()) {
                    0 -> break
                    1 -> enc = PoloEncoding.decode(r.readBytes())
                    2 -> role = r.readInt32()
                    else -> r.skip()
                }
            }
            return PoloConfiguration(enc, role)
        }
    }
}

data class PoloPairingRequest(val serviceName: String, val clientName: String? = null) {
    fun encode(): ByteArray = ProtoWriter().apply {
        string(1, serviceName)
        clientName?.let { string(2, it) }
    }.toByteArray()

    companion object {
        fun decode(bytes: ByteArray): PoloPairingRequest {
            val r = ProtoReader(bytes)
            var service = ""
            var client: String? = null
            while (true) {
                when (r.nextField()) {
                    0 -> break
                    1 -> service = r.readString()
                    2 -> client = r.readString()
                    else -> r.skip()
                }
            }
            return PoloPairingRequest(service, client)
        }
    }
}

data class PoloPairingRequestAck(val serverName: String? = null) {
    fun encode(): ByteArray = ProtoWriter().apply { serverName?.let { string(1, it) } }.toByteArray()

    companion object {
        fun decode(bytes: ByteArray): PoloPairingRequestAck {
            val r = ProtoReader(bytes)
            var name: String? = null
            while (true) {
                when (r.nextField()) {
                    0 -> break
                    1 -> name = r.readString()
                    else -> r.skip()
                }
            }
            return PoloPairingRequestAck(name)
        }
    }
}

/** Secret and SecretAck both carry a single `bytes secret = 1`. */
class PoloSecret(val secret: ByteArray) {
    fun encode(): ByteArray = ProtoWriter().apply { bytes(1, secret) }.toByteArray()
    override fun equals(other: Any?) = other is PoloSecret && secret.contentEquals(other.secret)
    override fun hashCode() = secret.contentHashCode()
    override fun toString() = "PoloSecret(${secret.size} bytes)"

    companion object {
        fun decode(bytes: ByteArray): PoloSecret {
            val r = ProtoReader(bytes)
            var s = ByteArray(0)
            while (true) {
                when (r.nextField()) {
                    0 -> break
                    1 -> s = r.readBytes()
                    else -> r.skip()
                }
            }
            return PoloSecret(s)
        }
    }
}

/**
 * The envelope of every pairing message. The defaults match the reference's `_create_message()`:
 * protocol version 2 and STATUS_OK.
 */
data class OuterMessage(
    val protocolVersion: Int = 2,
    val status: Int = STATUS_OK,
    val pairingRequest: PoloPairingRequest? = null,
    val pairingRequestAck: PoloPairingRequestAck? = null,
    val options: PoloOptions? = null,
    val configuration: PoloConfiguration? = null,
    /** ConfigurationAck is an empty message; only its presence matters. */
    val configurationAck: Boolean = false,
    val secret: PoloSecret? = null,
    val secretAck: PoloSecret? = null,
) {
    fun encode(): ByteArray = ProtoWriter().apply {
        uint32(1, protocolVersion)
        int32(2, status)
        pairingRequest?.let { message(10, it.encode()) }
        pairingRequestAck?.let { message(11, it.encode()) }
        options?.let { message(20, it.encode()) }
        configuration?.let { message(30, it.encode()) }
        if (configurationAck) message(31, ByteArray(0))
        secret?.let { message(40, it.encode()) }
        secretAck?.let { message(41, it.encode()) }
    }.toByteArray()

    companion object {
        const val STATUS_OK = 200
        const val STATUS_ERROR = 400
        const val STATUS_BAD_CONFIGURATION = 401
        const val STATUS_BAD_SECRET = 402

        fun decode(bytes: ByteArray): OuterMessage {
            val r = ProtoReader(bytes)
            var m = OuterMessage(protocolVersion = 1, status = STATUS_OK)
            while (true) {
                when (r.nextField()) {
                    0 -> break
                    1 -> m = m.copy(protocolVersion = r.readInt32())
                    2 -> m = m.copy(status = r.readInt32())
                    10 -> m = m.copy(pairingRequest = PoloPairingRequest.decode(r.readBytes()))
                    11 -> m = m.copy(pairingRequestAck = PoloPairingRequestAck.decode(r.readBytes()))
                    20 -> m = m.copy(options = PoloOptions.decode(r.readBytes()))
                    30 -> m = m.copy(configuration = PoloConfiguration.decode(r.readBytes()))
                    31 -> { r.readBytes(); m = m.copy(configurationAck = true) }
                    40 -> m = m.copy(secret = PoloSecret.decode(r.readBytes()))
                    41 -> m = m.copy(secretAck = PoloSecret.decode(r.readBytes()))
                    else -> r.skip()
                }
            }
            return m
        }
    }
}
