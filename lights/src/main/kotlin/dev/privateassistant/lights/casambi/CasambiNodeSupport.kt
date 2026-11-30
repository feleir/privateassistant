package dev.privateassistant.lights.casambi

import android.content.res.Resources
import dev.privateassistant.casambi.CasambiAdvertisementParser
import dev.privateassistant.lights.R

data class FoundNetwork(val name: String, val address: String, val rssi: Int) {
    /**
     * Disambiguates nearby Casambi nodes that advertise the same Bluetooth name by appending
     * signal strength and the last four hex digits of the node address.
     */
    fun label(all: List<FoundNetwork>, resources: Resources): String {
        if (all.count { it.name == name } < 2) return name
        val signalRes = when {
            rssi >= -65 -> R.string.casambi_signal_strong
            rssi >= -80 -> R.string.casambi_signal_medium
            else -> R.string.casambi_signal_weak
        }
        return resources.getString(signalRes, name, address.filter { it != ':' }.takeLast(4))
    }
}

/** A Casambi node observed in a BLE scan. */
data class SeenNode(val address: String, val rssi: Int, val atMillis: Long)

/** Selects candidate Casambi gateway nodes in priority order (strongest network member first). */
object NodePicker {
    fun networkAddresses(
        setupAddress: String?,
        unitAddresses: Collection<String>,
        learned: Collection<String> = emptyList(),
    ): Set<String> =
        (listOfNotNull(setupAddress) + unitAddresses + learned)
            .mapNotNull { CasambiAdvertisementParser.normalizeMac(it) }
            .toSet()

    fun candidates(
        seen: Collection<SeenNode>,
        members: Set<String>,
        savedAddress: String,
        now: Long,
        maxAgeMs: Long = 30_000,
        maxUnknown: Int = 2,
        limit: Int = 4,
        rejected: Set<String> = emptySet(),
    ): List<String> {
        val fresh = seen.filter { now - it.atMillis <= maxAgeMs }.sortedByDescending { it.rssi }
        val saved = CasambiAdvertisementParser.normalizeMac(savedAddress) ?: savedAddress
        val ours = fresh.filter { it.address in members }.map { it.address }
        val unknown = fresh
            .filter { it.address !in members && it.address !in rejected }
            .map { it.address }
            .take(maxUnknown)
        return (ours + unknown + saved).distinct().take(limit)
    }
}

/** Keeps BLE scan starts below Android's 5-starts-per-30-seconds throttle. */
class ScanStartLimiter(
    private val maxStarts: Int = 4,
    private val windowMs: Long = 30_000,
    private val clock: () -> Long,
) {
    private val starts = ArrayDeque<Long>()

    @Synchronized
    fun tryStart(): Long {
        val now = clock()
        while (starts.isNotEmpty() && now - starts.first() >= windowMs) starts.removeFirst()
        if (starts.size < maxStarts) {
            starts.addLast(now)
            return 0
        }
        return windowMs - (now - starts.first())
    }
}
