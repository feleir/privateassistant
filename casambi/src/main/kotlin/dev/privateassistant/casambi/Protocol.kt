package dev.privateassistant.casambi

import java.time.ZonedDateTime

/** One record of an Evolution type-6 (unit state) packet or of a Classic state stream. */
internal class UnitStateRecord(
    val unitId: Int,
    val online: Boolean,
    val on: Boolean,
    val state: ByteArray,
    val flags: Int,
    val priority: Int,
    val con: Int? = null,
    val sid: Int? = null,
    val extraByte: Int = 0,
)

internal object EvolutionPackets {
    const val TYPE_UNIT_STATE = 6
    const val TYPE_SWITCH_EVENT = 7
    const val TYPE_NETWORK_CONFIG = 9

    class NodeInfo(val protocolVersion: Int, val mtu: Int, val unitId: Int, val flags: Int, val nonce: ByteArray)

    /** `01 | version | mtu:u8 | unit:u16 BE | flags:u16 BE | nonce[16]`. */
    fun parseNodeInfo(data: ByteArray): NodeInfo {
        if (data.size < 2 || data[0].toInt() != 0x01) {
            throw ProtocolException("Unexpected NodeInfo response while starting key exchange.")
        }
        if (data.size < 23) throw ProtocolException("NodeInfo response too short while starting key exchange.")
        return NodeInfo(
            protocolVersion = data[1].toInt() and 0xFF,
            mtu = data[2].toInt() and 0xFF,
            unitId = ((data[3].toInt() and 0xFF) shl 8) or (data[4].toInt() and 0xFF),
            flags = ((data[5].toInt() and 0xFF) shl 8) or (data[6].toInt() and 0xFF),
            nonce = data.copyOfRange(7, 23),
        )
    }

    /** `02 | x[32] LE | y[32] LE | 0d 01` — the client's half of the key exchange. */
    fun keyExchangeResponse(encodedPublicKey: ByteArray): ByteArray =
        byteArrayOf(0x02) + encodedPublicKey + byteArrayOf(0x0D, 0x01)

    /** `counter:u32 LE (=1) | 04 | key id | SHA-256(key || nonce || transportKey)` (before encryption). */
    fun authPacket(keyId: Int, key: ByteArray, nonce: ByteArray, transportKey: ByteArray): ByteArray =
        byteArrayOf(1, 0, 0, 0, 0x04, keyId.toByte()) + sha256(key, nonce, transportKey)

    /**
     * Whether the decrypted answer to [authPacket] grants access: `05 | level | …` with a level
     * above 0 (3 for an admin key, followed by 32 more bytes). A node that does not know the key
     * answers `05 00`.
     */
    fun isAuthAccepted(plain: ByteArray): Boolean =
        plain.size >= 2 && plain[0].toInt() == 0x05 && plain[1].toInt() != 0

    /** Nonce for packets we send: device nonce with bytes 4..7 replaced by the little-endian packet counter. */
    fun outgoingNonce(nonce: ByteArray, counter: Int): ByteArray {
        val n = nonce.copyOf()
        n[4] = counter.toByte()
        n[5] = (counter ushr 8).toByte()
        n[6] = (counter ushr 16).toByte()
        n[7] = (counter ushr 24).toByte()
        return n
    }

    /** Nonce for packets we receive: device nonce with bytes 0..3 replaced by the packet's clear header. */
    fun incomingNonce(nonce: ByteArray, packet: ByteArray): ByteArray {
        val n = nonce.copyOf()
        System.arraycopy(packet, 0, n, 0, 4)
        return n
    }

    /** Clear-text operation packet: `counter:u32 LE | 07 | operation`. */
    fun operationPacket(counter: Int, operation: ByteArray): ByteArray =
        byteArrayOf(counter.toByte(), (counter ushr 8).toByte(), (counter ushr 16).toByte(), (counter ushr 24).toByte(), 0x07) + operation

    /**
     * Parses the payload of a decrypted type-6 packet (without the type byte):
     * `id | flags | (stateLen-1)<<4 | prio`, optional `con` (flags&4), `sid` (flags&8), extra byte
     * (flags&0x10), `state[stateLen]`, `padding[flags>>6]`.
     */
    fun parseUnitStates(data: ByteArray): List<UnitStateRecord> {
        val out = ArrayList<UnitStateRecord>()
        var pos = 0
        while (pos <= data.size - 4) {
            val unitId = data[pos].toInt() and 0xFF
            val flags = data[pos + 1].toInt() and 0xFF
            val b8 = data[pos + 2].toInt() and 0xFF
            val stateLen = ((b8 shr 4) and 0x0F) + 1
            val prio = b8 and 0x0F
            pos += 3

            var con: Int? = null
            var sid: Int? = null
            if (flags and 0x04 != 0) {
                if (pos >= data.size) break
                con = data[pos++].toInt() and 0xFF
            }
            if (flags and 0x08 != 0) {
                if (pos >= data.size) break
                sid = data[pos++].toInt() and 0xFF
            }
            var extra = 0xFF
            if (flags and 0x10 != 0) {
                if (pos >= data.size) break
                extra = data[pos++].toInt() and 0xFF
            }
            val state = data.copyOfRange(minOf(pos, data.size), minOf(pos + stateLen, data.size))
            pos += stateLen
            pos += (flags shr 6) and 0x03

            out.add(UnitStateRecord(unitId, online = flags and 0x02 != 0, on = flags and 0x01 != 0, state = state, flags = flags, priority = prio, con = con, sid = sid, extraByte = extra))
        }
        return out
    }
}

internal object ClassicPackets {
    /** Sent right after connecting; Classic devices stay silent until they have seen it. */
    val VERSION = byteArrayOf(0x00, 0x01, 0x0B)

    class ConnectionInfo(val connHash8: ByteArray, val unitId: Int?, val flags: Int?, val mtu: Int?, val protocolVersion: Int?)

    /** `hash[8] | unit | flags lo | mtu | protocol version | flags hi` (the last five are optional). */
    fun parseConnectionHash(data: ByteArray): ConnectionInfo {
        if (data.size < 8) throw ClassicHandshakeException("Classic connection hash read failed/too short (len=${data.size}).")
        val ext = data.size >= 13
        return ConnectionInfo(
            connHash8 = data.copyOfRange(0, 8),
            unitId = if (ext) data[8].toInt() and 0xFF else null,
            flags = if (ext) ((data[12].toInt() and 0xFF) shl 8) or (data[9].toInt() and 0xFF) else null,
            mtu = if (ext) data[10].toInt() and 0xFF else null,
            protocolVersion = if (ext) data[11].toInt() and 0xFF else null,
        )
    }

    /**
     * Time-sync payload: `cmd | year:u16 | month | day | hour | min | sec | utc offset minutes:i16 |
     * dst transition:u32 (0) | dst change (0) | lon:u24 | lat:u24 | 0:u16 | millis:u24 | lon>>24`
     * (big endian, lon/lat as 16.16 fixed point). [cmd] is 7 on conformant and 10 on legacy Classic.
     */
    fun timeSync(cmd: Int, now: ZonedDateTime, longitude: Double?, latitude: Double?): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        fun u8(v: Int) = out.write(v and 0xFF)
        fun u16(v: Int) { u8(v shr 8); u8(v) }
        fun u24(v: Int) { u8(v shr 16); u8(v shr 8); u8(v) }
        val lon = longitude?.let { Math.rint(it * 65536.0).toInt() } ?: 0
        val lat = latitude?.let { Math.rint(it * 65536.0).toInt() } ?: 0
        u8(cmd)
        u16(now.year)
        u8(now.monthValue)
        u8(now.dayOfMonth)
        u8(now.hour)
        u8(now.minute)
        u8(now.second)
        u16(Math.floorDiv(now.offset.totalSeconds, 60))
        u16(0); u16(0) // DST transition (none)
        u8(0) // DST change minutes
        u24(lon)
        u24(lat)
        u16(0)
        u24(now.nano / 1_000_000 * 1000) // as the reference: milliseconds * 1000
        u8(lon shr 24)
        return out.toByteArray()
    }

    /**
     * Classic unit state stream: records of `id | flags | [extra1 if flags&0x20] | [extra2 if flags&0x40] |
     * state[flags&0x0f]`; flags bit 7 = online, bit 4 = priority. Id 0xF0 marks a command response.
     */
    fun parseUnitStates(data: ByteArray): List<UnitStateRecord> {
        val out = ArrayList<UnitStateRecord>()
        var pos = 0
        while (pos + 3 <= data.size) {
            val unitId = data[pos].toInt() and 0xFF
            val flags = data[pos + 1].toInt() and 0xFF
            pos += 2
            val stateLen = flags and 0x0F
            if (unitId == 0xF0) {
                pos += stateLen
                continue
            }
            var extra1 = 0
            if (flags and 0x20 != 0) {
                if (pos >= data.size) break
                extra1 = data[pos++].toInt() and 0xFF
            }
            if (flags and 0x40 != 0) {
                if (pos >= data.size) break
                pos++
            }
            if (pos + stateLen > data.size) break
            val state = data.copyOfRange(pos, pos + stateLen)
            pos += stateLen
            // "on" is derived from the state bytes (dimmer / on-off control) by CasambiUnit.isOn.
            out.add(UnitStateRecord(unitId, online = flags and 0x80 != 0, on = true, state = state, flags = flags, priority = if (flags and 0x10 != 0) 14 else 0, extraByte = extra1))
        }
        return out
    }

    private fun walkRecords(data: ByteArray): Boolean {
        var pos = 0
        var count = 0
        while (pos + 3 <= data.size) {
            val unitId = data[pos].toInt() and 0xFF
            val flags = data[pos + 1].toInt() and 0xFF
            val stateLen = flags and 0x0F
            if (unitId == 0 || unitId == 255) return false
            pos += 2
            if (unitId == 0xF0) {
                if (stateLen < 2) return false
                pos += stateLen
            } else {
                pos += (if (flags and 0x20 != 0) 1 else 0) + (if (flags and 0x40 != 0) 1 else 0) + stateLen
            }
            if (pos > data.size) return false
            count++
        }
        return count >= 1 && pos == data.size
    }

    private fun plausible(payload: ByteArray): Boolean {
        if (payload.isEmpty()) return false
        val first = payload[0].toInt() and 0xFF
        if (first == 6 || first == 7 || first == 9) return true
        if (payload.size >= 2) {
            val recLen = (first - 239) and 0xFF
            if (recLen in 2..payload.size) return true
        }
        if (first == 0 || first == 255) return true
        return walkRecords(payload)
    }

    enum class RxMode { CONFORMANT, LEGACY, RAW }

    class RxFrame(val mode: RxMode, val sigLen: Int, val seq: Int?, val verified: Boolean?, val payload: ByteArray, val score: Int)

    /**
     * Port of the reference's Classic receive heuristic. A notification may be signed with a
     * conformant header, a legacy header, or (commonly) not signed at all; every interpretation is
     * scored (verified signature 100, plausible but unverifiable 50, plausible with bad signature 20)
     * and the best one wins. Returns `null` if no interpretation is plausible.
     */
    fun parseNotification(raw: ByteArray, connHash8: ByteArray, visitorKey: ByteArray?, managerKey: ByteArray?, preferred: ClassicHeaderMode): RxFrame? {
        fun score(verified: Boolean?, payload: ByteArray): Int {
            val p = plausible(payload)
            return when {
                verified == true -> 100
                p && verified == null -> 50
                p && verified == false -> 20
                else -> 0
            }
        }

        fun conformant(): RxFrame? {
            if (raw.size < 1 + 4 + 2) return null
            val auth = raw[0].toInt() and 0xFF
            val (sigLen, key) = when (auth) {
                0x02 -> 4 to visitorKey
                0x03 -> 16 to managerKey
                else -> return null
            }
            if (raw.size < 1 + sigLen + 2) return null
            val sig = raw.copyOfRange(1, 1 + sigLen)
            val cmacInput = raw.copyOfRange(1 + sigLen, raw.size)
            val seq = ((cmacInput[0].toInt() and 0xFF) shl 8) or (cmacInput[1].toInt() and 0xFF)
            val payload = cmacInput.copyOfRange(2, cmacInput.size)
            val verified: Boolean? = if (key == null) null else runCatching { ClassicCrypto.verify(key, connHash8, cmacInput, sig) }.getOrDefault(false)
            return RxFrame(RxMode.CONFORMANT, sigLen, seq, verified, payload, score(verified, payload))
        }

        fun legacy(sigLen: Int): RxFrame? {
            if (raw.size < sigLen + 1) return null
            val sig = raw.copyOfRange(0, sigLen)
            val payload = raw.copyOfRange(sigLen, raw.size)
            var verified: Boolean? = null
            if (visitorKey != null || managerKey != null) {
                verified = listOfNotNull(visitorKey, managerKey).any { runCatching { ClassicCrypto.verify(it, connHash8, payload, sig) }.getOrDefault(false) }
            }
            return RxFrame(RxMode.LEGACY, sigLen, null, verified, payload, score(verified, payload))
        }

        val candidates = ArrayList<RxFrame>()
        if (preferred == ClassicHeaderMode.LEGACY) {
            legacy(4)?.let(candidates::add)
            legacy(16)?.let(candidates::add)
            conformant()?.let(candidates::add)
        } else {
            conformant()?.let(candidates::add)
            legacy(4)?.let(candidates::add)
            legacy(16)?.let(candidates::add)
        }
        if (raw.isNotEmpty()) candidates.add(RxFrame(RxMode.RAW, 0, null, null, raw, score(null, raw)))
        if (candidates.isEmpty()) return null

        val preferredRx = if (preferred == ClassicHeaderMode.LEGACY) RxMode.LEGACY else RxMode.CONFORMANT
        val best = candidates.sortedWith(
            compareByDescending<RxFrame> { it.score }.thenByDescending { if (it.mode == preferredRx) 1 else 0 }.thenBy { it.sigLen },
        ).first()
        return if (best.score == 0) null else best
    }
}
