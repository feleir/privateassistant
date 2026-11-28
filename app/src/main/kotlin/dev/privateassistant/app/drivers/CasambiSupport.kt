package dev.privateassistant.app.drivers

import dev.privateassistant.casambi.CasambiAdvertisementParser
import dev.privateassistant.casambi.SwitchEvent
import dev.privateassistant.casambi.SwitchEventType

/**
 * A wall-switch button event from the Casambi network (Evolution networks only).
 *
 * @property unitId id of the switch unit in the Casambi network.
 * @property unitName the switch's name from the network, or "Switch <id>" if it is unknown.
 * @property button button number as labelled on the switch (1–4 on a four-button switch; best effort).
 * @property action one of [PRESS], [RELEASE], [HOLD], [RELEASE_AFTER_HOLD] or [INPUT].
 * @property atMillis wall-clock time the tablet received it ([dev.privateassistant.app.AppClock.millis]).
 */
data class SwitchPress(val unitId: Int, val unitName: String, val button: Int, val action: String, val atMillis: Long) {
    companion object {
        /** The button went down. */
        const val PRESS = "press"

        /** The button came up after a short press (a "click"). */
        const val RELEASE = "release"

        /** The button is being held down (sent once the switch decides it is a long press). */
        const val HOLD = "hold"

        /** The button came up after being held. */
        const val RELEASE_AFTER_HOLD = "release_after_hold"

        /** Another input event the library cannot name; the raw details are not kept. */
        const val INPUT = "input"

        fun actionOf(type: SwitchEventType): String = when (type) {
            SwitchEventType.BUTTON_PRESS -> PRESS
            SwitchEventType.BUTTON_RELEASE -> RELEASE
            SwitchEventType.BUTTON_HOLD -> HOLD
            SwitchEventType.BUTTON_RELEASE_AFTER_HOLD -> RELEASE_AFTER_HOLD
            SwitchEventType.INPUT_EVENT -> INPUT
        }

        fun from(event: SwitchEvent, unitName: String?, atMillis: Long) =
            SwitchPress(event.unitId, unitName?.takeIf { it.isNotBlank() } ?: "Switch ${event.unitId}" /* i18n 0.3: left literal, a stand-in name kept with the press (plain JVM code) */, event.button, actionOf(event.type), atMillis)
    }
}

/** A Casambi node heard in a scan. [address] is upper case with colons. */
data class SeenNode(val address: String, val rssi: Int, val atMillis: Long)

/** Chooses which Casambi nodes to try, in order, when (re)connecting. Pure, so it can be tested. */
object CasambiNodePicker {
    /**
     * Every address that belongs to the saved network: the address it was set up with plus each
     * unit's own address from the network's configuration. Normalised to `AA:BB:CC:DD:EE:FF`.
     */
    fun networkAddresses(setupAddress: String?, unitAddresses: Collection<String>, learned: Collection<String> = emptyList()): Set<String> =
        (listOfNotNull(setupAddress) + unitAddresses + learned).mapNotNull { CasambiAdvertisementParser.normalizeMac(it) }.toSet()

    /**
     * Candidates for one connection round: nodes of the network heard within [maxAgeMs], strongest
     * first; then (in case the nodes use changing private addresses) other Casambi nodes heard,
     * strongest first, at most [maxUnknown]; finally the saved address itself if not tried yet.
     * At most [limit] addresses. Non-members in [rejected] (nodes that refused our key, i.e. of
     * another network) are left out; members never are.
     */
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
        val unknown = fresh.filter { it.address !in members && it.address !in rejected }.map { it.address }.take(maxUnknown)
        return (ours + unknown + saved).distinct().take(limit)
    }
}

/**
 * Android stops an app's scans for a while (silently) if it starts more than 5 within 30 s.
 * This keeps the app below that, counting every scan start it makes.
 */
class ScanStartLimiter(private val maxStarts: Int = 4, private val windowMs: Long = 30_000, private val clock: () -> Long) {
    private val starts = ArrayDeque<Long>()

    /** Records a start and returns 0 if one is allowed now; otherwise returns how long to wait and records nothing. */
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
