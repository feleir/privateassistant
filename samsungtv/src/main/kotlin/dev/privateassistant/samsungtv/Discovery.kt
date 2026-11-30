package dev.privateassistant.samsungtv

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull

/** The home network as discovery sees it. The app's is SSDP (and mDNS) over Wi-Fi; tests use a fake one. */
interface SamsungNetwork {
    /**
     * Asks the home network who is there, for about [millis]: SSDP for [Ssdp.SAMSUNG_TARGETS]. Nothing is sent when
     * the tablet is not on a home network. Hosts off it may be in the answer; they are never contacted.
     */
    suspend fun look(millis: Long): List<Sighting>

    /**
     * `GET http://<host>:8001/api/v2/`.
     *
     * @throws SamsungUnreachableException when nothing answers, [SamsungProtocolException] when it is not a Samsung TV.
     */
    suspend fun info(host: String): SamsungTvInfo
}

/** A Samsung TV that answered on the network. */
data class FoundSamsungTv(val host: String, val info: SamsungTvInfo) {
    /** "Samsung Q60AA 85 · QE85Q60AAUXXN": what Settings lists. */
    val label: String get() = listOfNotNull(info.displayName, info.model?.takeIf { it.isNotBlank() }).joinToString(" · ")
}

/**
 * Lists the Samsung TVs on the home network: one search, then `/api/v2/` at each address that answered (on the home
 * network only, at most [maxProbes]), which says whether it is a Samsung TV and which one.
 */
class SamsungTvFinder(private val network: SamsungNetwork, private val maxProbes: Int = 16) {
    suspend fun find(millis: Long = SEARCH_MILLIS): List<FoundSamsungTv> = coroutineScope {
        val sightings = network.look(millis).filter { Lan.isLocal(it.host) }.distinctBy { it.host }
            // The ones that said Samsung are asked first if there are more than can be asked.
            .sortedByDescending { it.samsung }.take(maxProbes)
        sightings.map { s ->
            async {
                try {
                    FoundSamsungTv(s.host, network.info(s.host))
                } catch (e: SamsungTvException) {
                    null
                }
            }
        }.awaitAll().filterNotNull()
            // Wired and wireless at once: one TV.
            .distinctBy { it.info.id?.let(::normaliseId) ?: it.host }
            .sortedBy { it.info.displayName.lowercase() }
    }

    companion object {
        /** Long enough for a TV to answer (they answer within MX = 3 s), short enough to wait for in Settings. */
        const val SEARCH_MILLIS = 3_000L
    }
}

/** The paired TV as kept in settings: its last address and its id ([SamsungTvInfo.id]; null if paired before ids). */
data class PairedTv(val host: String, val id: String?, val name: String? = null, val model: String? = null)

/**
 * Where the paired TV is, as far as [SamsungTvFollower] knows.
 *
 * @param identified true while the device at [host] answered with the paired TV's id since the last failure: only
 *   then do keys go there. Null before the first check.
 * @param tokenRejected the TV, found at a new address, no longer takes the token: Connect again.
 * @param searching a search is under way.
 * @param wrongDevice something other than the paired TV answers at [host].
 */
data class Whereabouts(
    val host: String,
    val identified: Boolean?,
    val tokenRejected: Boolean = false,
    val searching: Boolean = false,
    val wrongDevice: Boolean = false,
)

/** Why the paired TV is checked. */
enum class Rediscovery {
    /** The app started, or the pairing changed. */
    START,
    /** It stopped answering at its address (a reading or a key failed). */
    FAILURE,
    /** It answers again: is it still the same TV? */
    RECOVERED,
    /** A volume request came while it was not reachable. */
    WANTED,
    /** Settings → TV opened. */
    SETTINGS,
    /** A while after a check that did not find it. */
    RETRY,
    /**
     * A sign it may be back: the box behind it answers again (the TV wakes with it), the box moved to a new address
     * (a new lease for the TV too, perhaps), or the tablet's network came back.
     */
    HINT,
}

/**
 * When a check may search the network (a check always first asks the saved address, which is one HTTP request).
 * Searches are short and rare: on start, when Settings opens, on a failure and on a [Rediscovery.HINT], never more
 * than once a minute ([minGapMillis]; Settings 10 s); while the TV is not found, again after 2, 4, 8, … minutes, at
 * most every 30.
 */
class RediscoverySchedule(
    val minGapMillis: Long = 60_000,
    val settingsGapMillis: Long = 10_000,
    val firstRetryMillis: Long = 2 * 60_000L,
    val maxRetryMillis: Long = 30 * 60_000L,
) {
    fun maySearch(reason: Rediscovery, now: Long, lastSearch: Long?): Boolean {
        if (lastSearch == null || reason == Rediscovery.START) return true
        val gap = now - lastSearch
        return if (reason == Rediscovery.SETTINGS) gap >= settingsGapMillis else gap >= minGapMillis
    }

    fun nextRetry(current: Long): Long = (current * 2).coerceAtMost(maxRetryMillis)
}

/**
 * Follows the paired TV when its address changes. On start, and on each failure, the saved address is asked
 * `/api/v2/`: the paired TV's id there means it is still there. Nothing, or another device, means a search, and the
 * TV found with the same id becomes the address ([onLearnt]; the app keeps it without asking). The token is then
 * checked there once ([tokenWorks]): Samsung tokens belong to the client, not the address, but a TV that no longer
 * takes it means Connect again ([Whereabouts.tokenRejected]).
 *
 * A pairing from before ids were kept takes the id of the Samsung TV of the same name at its saved address, or,
 * if that does not answer, of the one TV of that name and model found.
 *
 * @param tokenWorks true if the TV at that address takes the token, false if it refuses, null if it cannot tell.
 */
class SamsungTvFollower(
    paired: PairedTv,
    private val network: SamsungNetwork,
    private val tokenWorks: suspend (host: String) -> Boolean?,
    private val onLearnt: (PairedTv) -> Unit = {},
    private val schedule: RediscoverySchedule = RediscoverySchedule(),
    private val now: () -> Long = System::currentTimeMillis,
    private val searchMillis: Long = SamsungTvFinder.SEARCH_MILLIS,
    private val log: (String) -> Unit = {},
) {
    private val finder = SamsungTvFinder(network)
    private val events = Channel<Rediscovery>(Channel.UNLIMITED)
    private val _state = MutableStateFlow(Whereabouts(paired.host, identified = null))
    private var lastSearch: Long? = null

    /** The pairing as last learnt (address, id, name, model). */
    @Volatile var paired: PairedTv = paired
        private set

    val state: StateFlow<Whereabouts> = _state.asStateFlow()

    /** It stopped answering: no keys go to the address until it is confirmed again. */
    fun failed() {
        _state.update { if (it.identified == true) it.copy(identified = false) else it }
        events.trySend(Rediscovery.FAILURE)
    }

    fun recovered() {
        events.trySend(Rediscovery.RECOVERED)
    }

    fun wanted() {
        events.trySend(Rediscovery.WANTED)
    }

    /** It may be back, perhaps elsewhere ([Rediscovery.HINT]): checked now rather than at the next retry. */
    fun hint() {
        events.trySend(Rediscovery.HINT)
    }

    /** Settings → TV opened. */
    fun look() {
        events.trySend(Rediscovery.SETTINGS)
    }

    /** Checks on start, then on each event and retry, until cancelled. */
    suspend fun run() {
        var reason = Rediscovery.START
        var retryIn = schedule.firstRetryMillis
        var retryAt: Long? = null
        while (true) {
            if (check(reason)) {
                retryIn = schedule.firstRetryMillis
                retryAt = null
            } else if (retryAt == null || reason == Rediscovery.RETRY) {
                if (reason == Rediscovery.RETRY) retryIn = schedule.nextRetry(retryIn)
                retryAt = now() + retryIn
            }
            val at = retryAt
            reason = if (at == null) events.receive()
            else withTimeoutOrNull((at - now()).coerceAtLeast(0)) { events.receive() } ?: Rediscovery.RETRY
        }
    }

    private sealed interface Answer {
        data class Same(val info: SamsungTvInfo) : Answer
        data object Other : Answer
        data object Nobody : Answer
    }

    /** True when the paired TV is at [Whereabouts.host] afterwards. */
    private suspend fun check(reason: Rediscovery): Boolean {
        val tv = paired
        val atSaved = ask(tv)
        if (atSaved is Answer.Same) {
            settle(tv.host, atSaved.info, _state.value.tokenRejected)
            return true
        }
        val wrong = atSaved is Answer.Other
        if (!schedule.maySearch(reason, now(), lastSearch)) {
            _state.update { Whereabouts(tv.host, identified = false, tokenRejected = it.tokenRejected, wrongDevice = wrong) }
            return false
        }
        lastSearch = now()
        _state.update { it.copy(identified = false, searching = true, wrongDevice = wrong) }
        val found = try {
            finder.find(searchMillis)
        } finally {
            _state.update { it.copy(searching = false) }
        }
        val match = pick(found, tv)
        if (match == null) {
            log("Searched ($reason): ${found.size} Samsung TV(s), not the paired one" + if (wrong) "; another device has its address" else "")
            _state.update { Whereabouts(tv.host, identified = false, tokenRejected = it.tokenRejected, wrongDevice = wrong) }
            return false
        }
        if (match.host == tv.host) {
            settle(tv.host, match.info, _state.value.tokenRejected)
            return true
        }
        val accepted = try {
            tokenWorks(match.host)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
        log("The TV moved to a new address ($reason); the token " + when (accepted) { true -> "works"; false -> "was refused"; null -> "could not be checked" })
        settle(match.host, match.info, _state.value.tokenRejected || accepted == false)
        return true
    }

    private suspend fun ask(tv: PairedTv): Answer = try {
        val info = network.info(tv.host)
        when {
            tv.id != null -> if (info.isTv(tv.id)) Answer.Same(info) else Answer.Other
            // Paired before ids were kept: the Samsung of that name at the saved address is the one.
            tv.name == null || info.displayName == tv.name -> Answer.Same(info)
            else -> Answer.Other
        }
    } catch (e: SamsungUnreachableException) {
        Answer.Nobody
    } catch (e: SamsungTvException) {
        Answer.Other
    }

    private fun pick(found: List<FoundSamsungTv>, tv: PairedTv): FoundSamsungTv? {
        if (tv.id != null) return found.firstOrNull { it.info.isTv(tv.id) }
        if (tv.name == null) return null
        return found.singleOrNull { it.info.displayName == tv.name && (tv.model == null || it.info.model == tv.model) }
    }

    private fun settle(host: String, info: SamsungTvInfo, tokenRejected: Boolean) {
        val tv = paired
        val next = PairedTv(host, id = tv.id ?: info.id, name = info.displayName, model = info.model ?: tv.model)
        if (next != tv) {
            paired = next
            onLearnt(next)
        }
        _state.value = Whereabouts(host, identified = true, tokenRejected = tokenRejected)
    }
}
