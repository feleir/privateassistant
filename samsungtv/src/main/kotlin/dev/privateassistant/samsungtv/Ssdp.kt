package dev.privateassistant.samsungtv

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.DatagramPacket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.SocketTimeoutException

/** An answer to an M-SEARCH: who answered ([from], the datagram's source address) and its headers. */
class SsdpResponse(val from: String, private val headers: Map<String, String>) {
    fun header(name: String): String? = headers[name.lowercase()]

    /** The search target it answers for. */
    val st: String? get() = header("st")

    /** `uuid:…` from its USN (`uuid:…::urn:…`). */
    val uuid: String? get() = header("usn")?.substringBefore("::")?.trim()?.takeIf { it.startsWith("uuid:", ignoreCase = true) }

    /** Samsung's own search target, or Samsung in its SERVER header. */
    val looksLikeSamsung: Boolean
        get() = st?.startsWith("urn:samsung.com:", ignoreCase = true) == true || header("server")?.contains("Samsung", ignoreCase = true) == true
}

/** Someone on the home network who may be a Samsung TV; `/api/v2/` at [host] decides. */
data class Sighting(val host: String, val uuid: String? = null, val samsung: Boolean = false)

/**
 * SSDP (UPnP discovery): an M-SEARCH multicast to 239.255.255.250:1900, answered by unicast HTTP-like datagrams.
 * Samsung TVs answer for their remote's receiver, DIAL and the media renderer (docs/TV.md).
 */
object Ssdp {
    const val ADDRESS = "239.255.255.250"
    const val PORT = 1900

    val SAMSUNG_TARGETS = listOf(
        "urn:samsung.com:device:RemoteControlReceiver:1",
        "urn:dial-multiscreen-org:service:dial:1",
        "urn:schemas-upnp-org:device:MediaRenderer:1",
    )

    fun search(st: String, mxSeconds: Int): String =
        "M-SEARCH * HTTP/1.1\r\nHOST: $ADDRESS:$PORT\r\nMAN: \"ssdp:discover\"\r\nMX: $mxSeconds\r\nST: $st\r\n\r\n"

    /** An answer to a search (`HTTP/1.1 200 OK`), or null for anything else (announcements, errors, noise). */
    fun parse(text: String, from: String): SsdpResponse? {
        val lines = text.split('\n').map { it.trimEnd('\r') }
        val status = lines.firstOrNull()?.split(' ') ?: return null
        if (status.size < 2 || !status[0].startsWith("HTTP/1.", ignoreCase = true) || status[1] != "200") return null
        val headers = lines.drop(1).takeWhile { it.isNotEmpty() }.filter { ':' in it }
            .associate { it.substringBefore(':').trim().lowercase() to it.substringAfter(':').trim() }
        return SsdpResponse(from, headers)
    }

    /** One sighting per address on the home network, in the order they answered; the rest are dropped unasked. */
    fun sightings(answers: List<SsdpResponse>): List<Sighting> =
        answers.filter { Lan.isLocal(it.from) }.groupBy { it.from }.map { (host, from) ->
            val samsung = from.firstOrNull { it.looksLikeSamsung }
            Sighting(host, uuid = (samsung ?: from.first()).uuid, samsung = samsung != null)
        }
}

/** Addresses on the home network. Only literal IPv4 is taken: a name would need a lookup, which could leave it. */
object Lan {
    fun isLocal(host: String): Boolean {
        val parts = host.split('.')
        if (parts.size != 4) return false
        val b = parts.map { p -> p.takeIf { it.isNotEmpty() && it.length <= 3 && it.all(Char::isDigit) }?.toInt()?.takeIf { it <= 255 } ?: return false }
        return b[0] == 10 ||
            (b[0] == 172 && b[1] in 16..31) ||
            (b[0] == 192 && b[1] == 168) ||
            (b[0] == 169 && b[1] == 254) ||
            b[0] == 127
    }
}

/**
 * One SSDP search over UDP, sent from [local] (the tablet's Wi-Fi address, so it goes out on the home network only)
 * with a multicast TTL of 2. Each target is asked twice, since UDP may lose one. On Android the caller holds a
 * `WifiManager.MulticastLock` around [search]: some Wi-Fi chips drop multicast otherwise.
 *
 * @param target the multicast group; a unicast address in tests.
 */
class UdpSsdp(
    private val local: InetAddress?,
    private val target: InetSocketAddress = InetSocketAddress(InetAddress.getByName(Ssdp.ADDRESS), Ssdp.PORT),
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    /** Every answer within [millis]; nothing on errors (no network, the socket refused). */
    suspend fun search(targets: List<String>, millis: Long): List<SsdpResponse> = withContext(io) {
        val answers = mutableListOf<SsdpResponse>()
        val socket = try {
            MulticastSocket(InetSocketAddress(local, 0))
        } catch (e: IOException) {
            return@withContext answers
        }
        socket.use { s ->
            try {
                if (target.address.isMulticastAddress) {
                    s.timeToLive = MULTICAST_TTL
                    local?.let { NetworkInterface.getByInetAddress(it) }?.let { s.networkInterface = it }
                }
                val mx = (millis / 1000).coerceIn(1, 5).toInt()
                repeat(2) {
                    for (st in targets) {
                        val bytes = Ssdp.search(st, mx).toByteArray(Charsets.US_ASCII)
                        s.send(DatagramPacket(bytes, bytes.size, target))
                    }
                }
                val deadline = System.currentTimeMillis() + millis
                val buffer = ByteArray(MAX_DATAGRAM)
                while (true) {
                    val left = deadline - System.currentTimeMillis()
                    if (left <= 0) break
                    s.soTimeout = left.toInt().coerceAtLeast(1)
                    val packet = DatagramPacket(buffer, buffer.size)
                    try {
                        s.receive(packet)
                    } catch (e: SocketTimeoutException) {
                        break
                    }
                    val from = packet.address?.hostAddress ?: continue
                    Ssdp.parse(String(packet.data, packet.offset, packet.length, Charsets.UTF_8), from)?.let { answers += it }
                }
            } catch (e: IOException) {
                // No route, the interface went away: what came so far stands.
            }
        }
        answers
    }

    private companion object {
        /** UPnP 1.1's default for SSDP: the home network, not past it. */
        const val MULTICAST_TTL = 2
        const val MAX_DATAGRAM = 8 * 1024
    }
}
