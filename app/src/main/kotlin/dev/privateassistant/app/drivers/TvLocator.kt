package dev.privateassistant.app.drivers

import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/** The paired box as the settings keep it: its last address (a hint), its service instance name and the TV's name. */
data class PairedBox(val host: String, val serviceName: String?, val name: String?)

/** How a look for the paired box ended. */
sealed interface Lookup {
    /** Announced at the saved address. */
    data object Here : Lookup

    /** Announced at [host], whose box accepted this tablet's certificate: followed there. */
    data class Moved(val host: String) : Lookup

    /** Announced under its name, but neither at a usable saved address nor anywhere that accepted this tablet. */
    data object Elsewhere : Lookup

    /** Not announced on the network: off, or not on this network. */
    data object NotFound : Lookup
}

/** A connection attempt's outcome: the box accepted this tablet's certificate, refused it, or did not answer. */
enum class Attempt { CONNECTED, REFUSED, NO_ANSWER }

/** The remote session's state as the finder needs it ([TvRules.reach]). */
enum class Reach { CONNECTED, AWAY, REFUSED }

/** Where a command stands after [TvLocator.beforeSend]. */
enum class SendCheck {
    READY,
    /** Not announced on the network, and nothing answered at the saved address. */
    NOT_FOUND,
    /** Announced, or once was, but its remote service did not answer. */
    NOT_ANSWERING,
    /** The box at the address refuses this tablet's certificate, and the paired one is nowhere else. */
    REFUSED,
}

/** The remote session as [TvLocator.beforeSend] uses it. */
interface TvLink {
    val isConnected: Boolean

    /** Tries the session's address now, not after the reconnect loop's wait, and says how that went. */
    suspend fun connectNow(): Attempt
}

/**
 * Finds the paired Android TV box by who it is, not by where it was (docs/TV.md, "Finding the box"). Its address is a
 * hint: the box is the one announcing `_androidtvremote2._tcp` under its saved service name (or the TV's name, or the
 * name mDNS gives a second box of that name, "Name (2)"), and is followed to a new address only after the box there
 * accepted this tablet's certificate ([accepts]: one TLS connection that sends nothing). So an unrelated box is never
 * taken for it: at most it is asked once whether it knows this tablet, and refuses.
 *
 * - [watch] keeps a browse running while a TV is paired (or Setup lists TVs): a new address the box announces is
 *   followed from that announcement.
 * - [keepLooking] looks the box up while it is away: at once when the session drops, then every [everyMillis], and
 *   at once when the network comes back.
 * - [beforeSend] gives a command sent while not connected one short look ([lookMillis]) and an attempt at the saved
 *   address, side by side, before it is refused.
 *
 * Each event and each look is logged on one line ([log]), with only the last part of an address ([TvRules.shortHost]).
 */
class TvLocator(
    private val browser: ServiceBrowser,
    private val paired: () -> PairedBox?,
    private val accepts: suspend (host: String) -> Attempt,
    private val follow: (host: String, serviceName: String) -> Unit,
    private val learnName: (serviceName: String) -> Unit,
    /** The address of the session while it is connected (so its box is the paired one), else null. */
    private val connectedHost: () -> String?,
    /** True while the box at the saved address refuses this tablet's certificate. */
    private val refusedAtSaved: () -> Boolean,
    private val log: (String) -> Unit,
    private val lookMillis: Long = LOOK_MILLIS,
    private val everyMillis: Long = EVERY_MILLIS,
) {
    /** One decision at a time: a look and the watch both may check and follow. */
    private val deciding = Mutex()

    /** What the watch sees: service name → IPv4 addresses (empty until resolved). */
    private val seen = MutableStateFlow<Map<String, List<String>>>(emptyMap())

    private val _found = MutableStateFlow<List<FoundTv>>(emptyList())

    /** Every box announcing the remote service, resolved, by name: what Setup lists to pair with. */
    val found: StateFlow<List<FoundTv>> = _found.asStateFlow()

    private val _lastLook = MutableStateFlow<Lookup?>(null)

    /** How the last look while the TV was away ended; null while connected or before any. */
    val lastLook: StateFlow<Lookup?> = _lastLook.asStateFlow()

    /** Browses until cancelled, following the paired box's announcements; starts over when [networkBack] signals. */
    suspend fun watch(networkBack: Flow<Unit> = emptyFlow()): Unit = coroutineScope {
        val again = Channel<Unit>(Channel.CONFLATED)
        launch { networkBack.collect { again.trySend(Unit) } }
        while (true) {
            val browsing = launch {
                log("Watch: browsing $SERVICE_TYPE")
                browser.browse(SERVICE_TYPE, resolve = ::worthResolving).collect { e ->
                    log("Watch: ${describe(e)}")
                    record(e)
                    if (e is MdnsEvent.Resolved) consider(e)
                }
            }
            val networkCameBack = select<Boolean> {
                browsing.onJoin { false }
                again.onReceive { true }
            }
            if (networkCameBack) {
                log("Watch: the network came back; starting over")
                browsing.cancelAndJoin()
            } else {
                log("Watch: the browse ended; again in ${WATCH_RETRY_MILLIS / 1000} s or when the network comes back")
                withTimeoutOrNull(WATCH_RETRY_MILLIS) { again.receive() }
            }
            seen.value = emptyMap()
            publish()
        }
    }

    /**
     * Looks the paired box up once: a fresh browse (Android sends queries for it) and, with a saved service name, a
     * resolve of that name, for at most [lookMillis]. A new address is checked and followed at once; with several
     * boxes under the name, each is checked, best name first.
     */
    suspend fun look(why: String): Lookup = coroutineScope {
        val p = paired() ?: return@coroutineScope Lookup.NotFound
        val events = Channel<MdnsEvent>(Channel.UNLIMITED)
        val listening = launch {
            val sources = listOfNotNull(
                browser.browse(SERVICE_TYPE, brief = true, resolve = ::worthResolving),
                p.serviceName?.let { browser.resolve(SERVICE_TYPE, it) },
            )
            withTimeoutOrNull(lookMillis) { sources.merge().collect { events.send(it) } }
            events.close()
        }
        val local = LinkedHashMap<String, List<String>>()
        val tried = HashSet<String>()
        var outcome: Lookup? = null
        for (e in events) {
            log("Look ($why): ${describe(e)}")
            apply(local, e)
            if (e !is MdnsEvent.Resolved) continue
            record(e)
            val now = paired() ?: p
            val found = foundIn(local)
            // One box under its name, or the saved address announced: decide now. Several boxes under one name: wait
            // out the window to see them all.
            val sure = TvRules.rediscoveredHost(found, now.serviceName, now.name)
            val atSaved = TvRules.pairedCandidates(found, now.serviceName, now.name).any { it.host == now.host }
            if (sure == null && !atSaved) continue
            val d = deciding.withLock { decide(paired() ?: p, found, "Look ($why)", tried) }
            if (d is Lookup.Here || d is Lookup.Moved) {
                outcome = d
                break
            }
        }
        listening.cancel()
        val result = outcome ?: deciding.withLock { decide(paired() ?: p, foundIn(local), "Look ($why)", tried) }
        val names = local.keys.joinToString { "'$it'" }
        log("Look ($why): ${local.size} service(s) seen${if (names.isEmpty()) "" else " ($names)"}; the paired box ${describe(result)} (saved ${TvRules.shortHost(p.host)})")
        _lastLook.value = result
        result
    }

    /**
     * Looks for the box while [reach] says it is away: at once, then every [everyMillis] from that first look (a
     * steady period, whatever the reconnect loop does meanwhile), and at once when [networkBack] signals. Once, when
     * the box at the saved address refuses this tablet (another box may have its address). Until cancelled.
     */
    suspend fun keepLooking(reach: Flow<Reach>, networkBack: Flow<Unit>): Unit = coroutineScope {
        val nudge = Channel<Unit>(Channel.CONFLATED)
        launch { networkBack.collect { nudge.trySend(Unit) } }
        // CONNECTING and DISCONNECTED flip with every attempt of the reconnect loop; both are AWAY, so they do not
        // restart the period (they did, and the lookup never ran: 30 November 2026).
        reach.distinctUntilChanged().collectLatest { r ->
            when (r) {
                Reach.CONNECTED -> {
                    _lastLook.value = null
                }
                Reach.REFUSED -> {
                    look("refused at its address")
                }
                // Its own scope: a look under way ends with the block when the box connects.
                Reach.AWAY -> coroutineScope {
                    nudge.tryReceive()
                    var why = "unreachable"
                    while (true) {
                        val current: Job = launch { look(why) }
                        val nudged = withTimeoutOrNull(everyMillis) { nudge.receive() } != null
                        // The network came back: a look under way may have gone out before it, so it starts again.
                        if (nudged) current.cancelAndJoin() else current.join()
                        why = if (nudged) "network back" else "still unreachable"
                    }
                }
            }
        }
    }

    /**
     * Before a command while not connected: an attempt at the saved address and a look ([look]), side by side. Ready
     * as soon as either connects; if the look finds the box elsewhere, it is followed and connected there. Otherwise
     * not found (nothing announced it), refused, or not answering. Takes at most the look's window or one connection
     * attempt, whichever is longer.
     */
    suspend fun beforeSend(link: TvLink): SendCheck = coroutineScope {
        if (link.isConnected) return@coroutineScope SendCheck.READY
        val atSaved = async { link.connectNow() }
        val looking = async { look("send") }
        select<Unit> {
            atSaved.onAwait {}
            looking.onAwait {}
        }
        if (atSaved.isCompleted && atSaved.await() == Attempt.CONNECTED) {
            looking.cancel()
            return@coroutineScope SendCheck.READY
        }
        val found = looking.await()
        if (found is Lookup.Moved) {
            atSaved.cancel()
            return@coroutineScope when (link.connectNow()) {
                Attempt.CONNECTED -> SendCheck.READY
                Attempt.REFUSED -> SendCheck.REFUSED
                Attempt.NO_ANSWER -> SendCheck.NOT_ANSWERING
            }
        }
        val attempt = atSaved.await()
        when {
            attempt == Attempt.CONNECTED -> SendCheck.READY
            found == Lookup.NotFound -> SendCheck.NOT_FOUND
            attempt == Attempt.REFUSED -> SendCheck.REFUSED
            else -> SendCheck.NOT_ANSWERING
        }
    }

    /**
     * Which services a browse resolves: every one while no TV is paired (Setup lists them) or the paired box's service
     * name is not known yet (it is learnt from the one at the connected address); otherwise only those under the paired
     * box's names. Each resolve is a request Android counts against the app.
     */
    private fun worthResolving(name: String): Boolean {
        val p = paired() ?: return true
        return p.serviceName == null || TvRules.pairedCandidates(listOf(FoundTv(name, "")), p.serviceName, p.name).isNotEmpty()
    }

    /** The TV was forgotten: nothing to report about it. */
    fun forget() {
        _lastLook.value = null
    }

    /** A box the watch resolved: the paired one at a new address is checked and followed; its name is learnt. */
    private suspend fun consider(e: MdnsEvent.Resolved) = deciding.withLock {
        val p = paired() ?: return@withLock
        // The session's box is the paired one: a pairing by typed address learns its service name here, and a box
        // renamed since is known by its new name.
        val at = connectedHost()
        if (at != null && at in e.hosts) {
            if (p.serviceName != e.name) {
                log("Watch: '${e.name}' is the paired box (connected at ${TvRules.shortHost(at)}); its name is kept")
                learnName(e.name)
            }
            return@withLock
        }
        if (TvRules.pairedCandidates(listOf(FoundTv(e.name, "")), p.serviceName, p.name).isEmpty()) return@withLock
        decide(p, foundIn(seen.value), "Watch", HashSet())
    }

    /**
     * Where the paired box is among [found]. The saved address announced under one of its names, and not refusing
     * this tablet, is enough. Otherwise each other address under its names is checked (best name first, each once:
     * [tried]), and the first whose box accepts this tablet's certificate is followed.
     */
    private suspend fun decide(p: PairedBox, found: List<FoundTv>, why: String, tried: MutableSet<String>): Lookup {
        val candidates = TvRules.pairedCandidates(found, p.serviceName, p.name)
        if (candidates.isEmpty()) return Lookup.NotFound
        val savedUsable = !refusedAtSaved()
        if (savedUsable && candidates.any { it.host == p.host }) return Lookup.Here
        for (c in candidates) {
            if (c.host == p.host || !tried.add(c.host)) continue
            when (accepts(c.host)) {
                Attempt.CONNECTED -> {
                    log("$why: '${c.name}' at ${TvRules.shortHost(c.host)} accepts this tablet: followed there from ${TvRules.shortHost(p.host)}")
                    follow(c.host, c.name)
                    return Lookup.Moved(c.host)
                }
                Attempt.REFUSED -> log("$why: '${c.name}' at ${TvRules.shortHost(c.host)} does not accept this tablet's certificate: another box, not followed")
                Attempt.NO_ANSWER -> log("$why: '${c.name}' at ${TvRules.shortHost(c.host)} did not answer the check: not followed for now")
            }
        }
        return if (savedUsable && candidates.any { it.host == p.host }) Lookup.Here else Lookup.Elsewhere
    }

    private fun record(e: MdnsEvent) {
        seen.update { apply(LinkedHashMap(it), e) }
        publish()
    }

    private fun publish() {
        _found.value = foundIn(seen.value).distinctBy { it.name }.sortedBy { it.name }
    }

    /** [services] after [e]. */
    private fun apply(services: MutableMap<String, List<String>>, e: MdnsEvent): MutableMap<String, List<String>> {
        when (e) {
            is MdnsEvent.Found -> if (e.name !in services) services[e.name] = emptyList()
            is MdnsEvent.Resolved -> services[e.name] = e.hosts
            is MdnsEvent.Lost -> services.remove(e.name)
            is MdnsEvent.Failed -> {}
        }
        return services
    }

    private fun foundIn(services: Map<String, List<String>>): List<FoundTv> =
        services.flatMap { (name, hosts) -> hosts.map { FoundTv(name, it) } }

    /** One event, for the log: the paired box's names are marked. */
    private fun describe(e: MdnsEvent): String {
        val p = paired()
        fun mark(name: String) = if (p != null && TvRules.pairedCandidates(listOf(FoundTv(name, "")), p.serviceName, p.name).isNotEmpty()) " (the paired box's name)" else ""
        return when (e) {
            is MdnsEvent.Found -> "found '${e.name}'${mark(e.name)}"
            is MdnsEvent.Resolved ->
                if (e.hosts.isEmpty()) "'${e.name}' resolved without an IPv4 address${mark(e.name)}"
                else "'${e.name}' at ${e.hosts.joinToString { TvRules.shortHost(it) }}${mark(e.name)}"
            is MdnsEvent.Lost -> "'${e.name}' lost${mark(e.name)}"
            is MdnsEvent.Failed -> "${e.what} failed (code ${e.code})"
        }
    }

    private fun describe(l: Lookup): String = when (l) {
        Lookup.Here -> "is at its address"
        is Lookup.Moved -> "moved to ${TvRules.shortHost(l.host)}"
        Lookup.Elsewhere -> "is announced, but nowhere that accepts this tablet"
        Lookup.NotFound -> "is not announced"
    }

    companion object {
        /** The Android TV Remote service (protocol v2) every Android TV and Google TV box announces. */
        const val SERVICE_TYPE = "_androidtvremote2._tcp"

        /** A look's window: the box answers a query in well under a second; a command waits no longer than this. */
        const val LOOK_MILLIS = 3_000L

        /** How often the box is looked for while away: a few packets a time, so cheap, and soon enough. */
        const val EVERY_MILLIS = 45_000L

        /** A browse Android refused or ended is started again after this, or when the network comes back. */
        const val WATCH_RETRY_MILLIS = 60_000L
    }
}
