package dev.privateassistant.casambi

import java.util.UUID

/** A Casambi network endpoint found by a BLE scan. Pass [address] to [CasambiClient.setup]. */
data class DiscoveredCasambiNetwork(
    /** Bluetooth MAC address of the advertiser, upper case with colons. */
    val address: String,
    val name: String?,
    val rssi: Int?,
    /**
     * [CasambiProtocol.CLASSIC] when the device advertises the Classic-only CA5A service. `null` when
     * it advertises FE4D, which is used by Evolution *and* by "conformant" Classic firmware; the real
     * protocol is detected when connecting.
     */
    val protocolHint: CasambiProtocol?,
    /** Raw manufacturer specific data of company id 963 (without the company id). */
    val manufacturerData: ByteArray,
)

/**
 * Passive unit beacon broadcast by Classic units (company id 0x03C3). Only the MAC, the on bit and
 * the level byte are considered verified by the reference; the rest is exposed raw.
 */
data class ClassicBeacon(
    /** MAC built from the first six bytes in transmitted order. */
    val forwardMac: String,
    /** MAC built from the first six bytes in reversed order (what Classic nodes normally use). */
    val reversedMac: String,
    val addressByte: Int,
    val isOn: Boolean,
    val levelByte: Int,
    /** `levelByte / 255` rounded to three decimals. */
    val dimLevel: Double,
    val levelPercent: Int,
    val rawStatusByte: Int,
    val unverifiedStatusFlags: Int,
    val unverifiedTrailingBytes: ByteArray,
)

/**
 * Pure parsing of BLE advertisement data. The app runs the actual scan and feeds every result into
 * [parse] (or [parseScanRecord] with the raw advertisement bytes).
 */
object CasambiAdvertisementParser {
    /** Bluetooth SIG company identifier of Casambi (0x03C3). */
    const val CASAMBI_MANUFACTURER_ID: Int = 963

    /**
     * Returns a record if the advertisement belongs to a Casambi network endpoint: manufacturer data
     * of company 963 is present **and** the FE4D (Evolution / conformant Classic) or CA5A (Classic)
     * service UUID is advertised — the same filter as the reference's `discover()`.
     */
    fun parse(
        address: String,
        manufacturerData: Map<Int, ByteArray>,
        serviceUuids: Collection<UUID>,
        name: String? = null,
        rssi: Int? = null,
    ): DiscoveredCasambiNetwork? {
        val mfr = manufacturerData[CASAMBI_MANUFACTURER_ID] ?: return null
        val hint = when {
            CasambiUuids.SERVICE in serviceUuids -> null
            CasambiUuids.SERVICE_CLASSIC in serviceUuids -> CasambiProtocol.CLASSIC
            else -> return null
        }
        return DiscoveredCasambiNetwork(normalizeMac(address) ?: address, name, rssi, hint, mfr.copyOf())
    }

    /** Same as [parse], but takes the raw advertisement payload (sequence of length/type/value AD structures). */
    fun parseScanRecord(address: String, scanRecord: ByteArray, rssi: Int? = null): DiscoveredCasambiNetwork? {
        val mfr = HashMap<Int, ByteArray>()
        val uuids = ArrayList<UUID>()
        var name: String? = null
        var pos = 0
        while (pos < scanRecord.size) {
            val len = scanRecord[pos].toInt() and 0xFF
            if (len == 0 || pos + 1 + len > scanRecord.size) break
            val type = scanRecord[pos + 1].toInt() and 0xFF
            val start = pos + 2
            val end = pos + 1 + len
            when (type) {
                0x02, 0x03 -> for (i in start until end - 1 step 2) {
                    val short = (scanRecord[i].toInt() and 0xFF) or ((scanRecord[i + 1].toInt() and 0xFF) shl 8)
                    uuids.add(UUID.fromString("%08x-0000-1000-8000-00805f9b34fb".format(short)))
                }
                0x06, 0x07 -> for (i in start until end - 15 step 16) {
                    var msb = 0L
                    var lsb = 0L
                    for (j in 15 downTo 8) msb = (msb shl 8) or (scanRecord[i + j].toLong() and 0xFF)
                    for (j in 7 downTo 0) lsb = (lsb shl 8) or (scanRecord[i + j].toLong() and 0xFF)
                    uuids.add(UUID(msb, lsb))
                }
                0x08, 0x09 -> name = String(scanRecord, start, end - start, Charsets.UTF_8)
                0xFF -> if (end - start >= 2) {
                    val company = (scanRecord[start].toInt() and 0xFF) or ((scanRecord[start + 1].toInt() and 0xFF) shl 8)
                    mfr[company] = scanRecord.copyOfRange(start + 2, end)
                }
            }
            pos = end
        }
        return parse(address, mfr, uuids, name, rssi)
    }

    /** Parses a Classic unit beacon; `null` for foreign company ids or payloads shorter than 8 bytes. */
    fun parseClassicBeacon(manufacturerData: ByteArray, companyId: Int = CASAMBI_MANUFACTURER_ID): ClassicBeacon? {
        if (companyId != CASAMBI_MANUFACTURER_ID || manufacturerData.size < 8) return null
        val status = manufacturerData[6].toInt() and 0xFF
        val level = manufacturerData[7].toInt() and 0xFF
        return ClassicBeacon(
            forwardMac = (0..5).joinToString(":") { "%02X".format(manufacturerData[it].toInt() and 0xFF) },
            reversedMac = (5 downTo 0).joinToString(":") { "%02X".format(manufacturerData[it].toInt() and 0xFF) },
            addressByte = manufacturerData[0].toInt() and 0xFF,
            isOn = status and 0x01 != 0,
            levelByte = level,
            dimLevel = Math.rint(level / 255.0 * 1000) / 1000,
            levelPercent = Math.rint(level / 255.0 * 100).toInt(),
            rawStatusByte = status,
            unverifiedStatusFlags = (status shr 1) and 0x7F,
            unverifiedTrailingBytes = manufacturerData.copyOfRange(8, manufacturerData.size),
        )
    }

    /** Normalises `aa:bb:..`, `AA-BB-..` or `aabbcc..` into `AA:BB:CC:DD:EE:FF`; `null` if it is not a 6-byte MAC. */
    fun normalizeMac(address: String): String? {
        val cleaned = address.trim()
        fun isHex(s: String) = s.all { Character.digit(it, 16) >= 0 }
        if (':' in cleaned) {
            val parts = cleaned.split(":")
            if (parts.size != 6) return null
            if (parts.any { it.isEmpty() || it.length > 2 || !isHex(it) }) return null
            return parts.joinToString(":") { "%02X".format(it.toInt(16)) }
        }
        if ('-' in cleaned && cleaned.count { it == '-' } != 5) return null
        val hex = cleaned.replace("-", "")
        if (hex.length == 12 && isHex(hex)) return hex.uppercase().chunked(2).joinToString(":")
        return null
    }

    /** Whether a Classic beacon carries [targetAddress] (reversed byte order first, then forward if allowed). */
    fun matchesBeaconAddress(targetAddress: String, manufacturerData: ByteArray, allowForward: Boolean = true): Boolean {
        if (manufacturerData.size < 6) return false
        val target = normalizeMac(targetAddress) ?: return false
        val fwd = (0..5).joinToString(":") { "%02X".format(manufacturerData[it].toInt() and 0xFF) }
        val rev = (5 downTo 0).joinToString(":") { "%02X".format(manufacturerData[it].toInt() and 0xFF) }
        return target == rev || (allowForward && target == fwd)
    }
}
