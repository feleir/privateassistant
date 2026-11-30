package dev.privateassistant.app

import dev.privateassistant.app.drivers.Attempt
import dev.privateassistant.app.drivers.FoundTv
import dev.privateassistant.app.drivers.Lookup
import dev.privateassistant.app.drivers.MdnsEvent
import dev.privateassistant.app.drivers.PairedBox
import dev.privateassistant.app.drivers.Reach
import dev.privateassistant.app.drivers.SendCheck
import dev.privateassistant.app.drivers.ServiceBrowser
import dev.privateassistant.app.drivers.TvLink
import dev.privateassistant.app.drivers.TvLocator
import dev.privateassistant.app.drivers.TvRules
import dev.privateassistant.androidtv.ConnectionState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Finding the paired box by who it is, not where it was (docs/TV.md, "Finding the box"): a fake home network of boxes
 * announcing `_androidtvremote2._tcp`, a fake certificate check and a fake remote session, in virtual time. The
 * addresses are documentation ones (RFC 5737), and nothing here opens a socket.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TvLocatorTest {
    /** The boxes on the network by service name, and the browses watching it. */
    private inner class FakeLan : ServiceBrowser {
        val boxes = LinkedHashMap<String, String>()
        private val watching = CopyOnWriteArrayList<Pair<SendChannel<MdnsEvent>, (String) -> Boolean>>()

        /** Every name a browse resolved, as Android would be asked to. */
        val resolved = CopyOnWriteArrayList<String>()

        /** When each brief look (a lookup) started, in virtual time. */
        val looks = CopyOnWriteArrayList<Long>()
        var resolves = 0

        override fun browse(type: String, brief: Boolean, resolve: (String) -> Boolean): Flow<MdnsEvent> = callbackFlow {
            assertEquals("_androidtvremote2._tcp", type)
            if (brief) looks += now()
            for ((name, host) in boxes) {
                send(MdnsEvent.Found(name))
                if (resolve(name)) {
                    resolved += name
                    send(MdnsEvent.Resolved(name, listOf(host)))
                }
            }
            val me = channel to resolve
            watching += me
            awaitClose { watching -= me }
        }

        override fun resolve(type: String, name: String): Flow<MdnsEvent> = flow {
            resolves++
            boxes[name]?.let { emit(MdnsEvent.Resolved(name, listOf(it))) }
            awaitCancellation()
        }

        /** [name] announces itself at [host]: a box switched on, or given a new lease. */
        fun announce(name: String, host: String) {
            boxes[name] = host
            for ((out, resolve) in watching) {
                out.trySend(MdnsEvent.Found(name))
                if (resolve(name)) {
                    resolved += name
                    out.trySend(MdnsEvent.Resolved(name, listOf(host)))
                }
            }
        }

        fun off(name: String) {
            boxes.remove(name)
            watching.forEach { it.first.trySend(MdnsEvent.Lost(name)) }
        }
    }

    private val lan = FakeLan()
    private var now: () -> Long = { 0L }

    /** The pairing as the settings keep it. */
    private var paired = PairedBox(SAVED, "Xiaomi TV Box", "MiTV-AFKR0")

    /** Addresses whose box accepts this tablet's certificate: the paired box, wherever it is. */
    private val accepting = mutableSetOf<String>()
    private val checked = CopyOnWriteArrayList<String>()
    private val followed = CopyOnWriteArrayList<String>()
    private val learnt = CopyOnWriteArrayList<String>()
    private val log = CopyOnWriteArrayList<String>()

    /** The remote session: connected or not, at [paired]'s address. */
    private inner class FakeSession : TvLink {
        var connected = false
        var refused = false
        /** How long an attempt at an address where nothing answers takes (a connect timeout). */
        var deadMillis = 5_000L
        val attempts = CopyOnWriteArrayList<String>()

        override val isConnected: Boolean get() = connected

        override suspend fun connectNow(): Attempt {
            val host = paired.host
            attempts += host
            if (refused) return Attempt.REFUSED
            return if (host in accepting && host in lan.boxes.values) {
                delay(200)
                connected = true
                Attempt.CONNECTED
            } else {
                delay(deadMillis)
                Attempt.NO_ANSWER
            }
        }
    }

    private val session = FakeSession()

    private fun TestScope.locator(): TvLocator {
        now = { testScheduler.currentTime }
        return TvLocator(
            browser = lan,
            paired = { paired },
            accepts = { host ->
                checked += host
                when {
                    host in accepting && host in lan.boxes.values -> Attempt.CONNECTED
                    host in lan.boxes.values -> Attempt.REFUSED
                    else -> Attempt.NO_ANSWER
                }
            },
            follow = { host, name ->
                followed += host
                paired = paired.copy(host = host, serviceName = name)
                session.connected = false
            },
            learnName = { name ->
                learnt += name
                paired = paired.copy(serviceName = name)
            },
            connectedHost = { paired.host.takeIf { session.connected } },
            refusedAtSaved = { session.refused },
            log = { log += it },
        )
    }

    @Test
    fun anAddressChangeWhileConnectedIsFollowedFromTheAnnouncementItself() = runTest {
        lan.boxes["Xiaomi TV Box"] = SAVED
        lan.boxes["Bedroom TV"] = OTHER
        accepting += setOf(SAVED, NEW)
        session.connected = true
        val finder = locator()
        val watch = launch { finder.watch() }
        runCurrent()
        assertEquals(listOf(FoundTv("Xiaomi TV Box", SAVED)), finder.found.value)
        assertEquals("where it was: nothing checked", emptyList<String>(), checked)
        // Paired, with its name known: another box is seen, not resolved (Android allows an app few requests at once).
        assertEquals(listOf("Xiaomi TV Box"), lan.resolved)
        assertTrue(log.toString(), log.any { "found 'Bedroom TV'" in it })

        // The box renews its lease at another address and announces it.
        lan.announce("Xiaomi TV Box", NEW)
        runCurrent()
        assertEquals(listOf(NEW), followed)
        assertEquals(listOf(NEW), checked)
        assertEquals(NEW, paired.host)
        assertEquals("no timer was waited for", 0L, testScheduler.currentTime)
        assertEquals("no lookup needed", emptyList<Long>(), lan.looks)
        assertTrue(log.toString(), log.any { "'Xiaomi TV Box' at …58" in it })
        watch.cancel()
    }

    @Test
    fun aCommandWhileDisconnectedLooksTheTvUpAndThenGoesThere() = runTest {
        // Asleep, the box got a new address; the tablet missed the announcement.
        lan.boxes["Xiaomi TV Box"] = NEW
        accepting += NEW
        val finder = locator()
        val check = finder.beforeSend(session)
        assertEquals(SendCheck.READY, check)
        assertEquals(listOf(NEW), followed)
        assertEquals(NEW, paired.host)
        assertTrue(session.connected)
        // Not after the old address's connect timeout: as soon as it was found, checked and connected.
        assertEquals(200L, testScheduler.currentTime)
        assertEquals(listOf(SAVED, NEW), session.attempts)
        assertEquals(listOf(0L), lan.looks)
    }

    @Test
    fun aCommandToATvAtItsAddressConnectsAtOnceWithoutWaitingForTheReconnectLoop() = runTest {
        lan.boxes["Xiaomi TV Box"] = SAVED
        accepting += SAVED
        val finder = locator()
        assertEquals(SendCheck.READY, finder.beforeSend(session))
        assertEquals(200L, testScheduler.currentTime)
        assertEquals(emptyList<String>(), followed)
        assertEquals(emptyList<String>(), checked)
    }

    @Test
    fun aTvThatIsOffIsReportedAsNotFoundAfterTheShortLookup() = runTest {
        lan.boxes["Bedroom TV"] = OTHER
        session.deadMillis = 2_000
        val finder = locator()
        val check = finder.beforeSend(session)
        assertEquals(SendCheck.NOT_FOUND, check)
        assertEquals("the look's window, no more", TvLocator.LOOK_MILLIS, testScheduler.currentTime)
        assertEquals(Lookup.NotFound, finder.lastLook.value)
        assertEquals("an unrelated box is never checked", emptyList<String>(), checked)
        assertEquals(SAVED, paired.host)
        assertTrue(log.toString(), log.any { "not announced" in it && "Bedroom TV" in it })
    }

    @Test
    fun aTvAnnouncedButNotAnsweringIsNotReportedAsMissing() = runTest {
        lan.boxes["Xiaomi TV Box"] = SAVED
        // Announced at its address, but its remote service does not answer (still waking up).
        val finder = locator()
        assertEquals(SendCheck.NOT_ANSWERING, finder.beforeSend(session))
        assertEquals(5_000L, testScheduler.currentTime)
    }

    @Test
    fun ofTwoBoxesWithSimilarNamesThePairedOneIsFollowed() = runTest {
        // Another box took the name while ours was off; ours came back as "Xiaomi TV Box (2)", at a new address.
        lan.boxes["Xiaomi TV Box"] = OTHER
        lan.boxes["Xiaomi TV Box (2)"] = NEW
        lan.boxes["Kitchen TV"] = "192.0.2.70"
        accepting += NEW
        val finder = locator()
        val found = finder.look("test")
        assertEquals(Lookup.Moved(NEW), found)
        // The same name first, refused (another box); then the renamed one, which accepts this tablet.
        assertEquals(listOf(OTHER, NEW), checked)
        assertEquals(PairedBox(NEW, "Xiaomi TV Box (2)", "MiTV-AFKR0"), paired)
        assertTrue(log.toString(), log.any { "does not accept" in it })
    }

    @Test
    fun anotherBoxAtTheSavedAddressIsNotTakenForThePairedOne() = runTest {
        // The other box was given our box's old address and refuses the certificate there; ours is elsewhere.
        lan.boxes["Xiaomi TV Box"] = SAVED
        lan.boxes["Xiaomi TV Box (2)"] = NEW
        accepting += NEW
        session.refused = true
        val reach = MutableStateFlow(Reach.REFUSED)
        val finder = locator()
        val looking = launch { finder.keepLooking(reach, emptyFlow()) }
        runCurrent()
        assertEquals(listOf(NEW), followed)
        assertEquals(listOf(NEW), checked)
        looking.cancel()
    }

    @Test
    fun whileTheTvIsAwayItIsLookedForEvery45SecondsWithoutDrift() = runTest {
        // The old bug: each flip of the reconnect loop (CONNECTING, DISCONNECTED, every few seconds) restarted the wait,
        // so the lookup never ran. Both are "away" now, and the period runs from the first look.
        val connection = MutableStateFlow(ConnectionState.DISCONNECTED)
        val back = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        val finder = locator()
        val looking = launch { finder.keepLooking(connection.map { TvRules.reach(it) }, back) }
        val reconnectLoop = launch {
            while (true) {
                delay(2_000)
                connection.value = ConnectionState.CONNECTING
                delay(1_000)
                connection.value = ConnectionState.DISCONNECTED
            }
        }
        advanceTimeBy(181_000)
        assertEquals(listOf(0L, 45_000L, 90_000L, 135_000L, 180_000L), lan.looks)

        // The Wi-Fi comes back: a look at once (the one under way is started again), and the box is there.
        lan.boxes["Xiaomi TV Box"] = NEW
        accepting += NEW
        back.tryEmit(Unit)
        runCurrent()
        assertEquals(181_000L, lan.looks.last())
        assertEquals(listOf(NEW), followed)

        // Connected: no more looks.
        reconnectLoop.cancel()
        connection.value = ConnectionState.CONNECTED
        runCurrent()
        val before = lan.looks.size
        advanceTimeBy(300_000)
        assertEquals(before, lan.looks.size)
        looking.cancel()
    }

    @Test
    fun aLookUnderWayEndsWhenTheBoxConnects() = runTest {
        val state = MutableStateFlow(Reach.AWAY)
        val finder = locator()
        val looking = launch { finder.keepLooking(state, emptyFlow()) }
        runCurrent()
        assertEquals(listOf(0L), lan.looks)
        // Connected a second into the look: it stops there, and says nothing about the box afterwards.
        advanceTimeBy(1_000)
        state.value = Reach.CONNECTED
        runCurrent()
        advanceTimeBy(10_000)
        assertEquals(null, finder.lastLook.value)
        assertTrue(log.toString(), log.none { it.startsWith("Look (unreachable): 0 service(s)") })
        looking.cancel()
    }

    @Test
    fun aDropLooksAtOnce() = runTest {
        val state = MutableStateFlow(Reach.CONNECTED)
        val finder = locator()
        val looking = launch { finder.keepLooking(state, emptyFlow()) }
        advanceTimeBy(60_000)
        assertEquals(emptyList<Long>(), lan.looks)
        state.value = Reach.AWAY
        runCurrent()
        assertEquals(listOf(60_000L), lan.looks)
        looking.cancel()
    }

    @Test
    fun aPairingWithoutAServiceNameLearnsItFromTheBoxItIsConnectedTo() = runTest {
        // Paired by typing its address: the TV's name from its certificate is not its service name.
        paired = PairedBox(SAVED, null, "MiTV-AFKR0")
        lan.boxes["Xiaomi TV Box"] = SAVED
        lan.boxes["Bedroom TV"] = OTHER
        session.connected = true
        val finder = locator()
        val watch = launch { finder.watch() }
        runCurrent()
        assertEquals(listOf("Xiaomi TV Box"), learnt)
        assertEquals("Xiaomi TV Box", paired.serviceName)
        // Without a service name every box was resolved, to learn which one is at the connected address.
        assertEquals(listOf("Xiaomi TV Box", "Bedroom TV"), lan.resolved)
        assertEquals(emptyList<String>(), checked)
        watch.cancel()
    }

    @Test
    fun theWatchStartsAgainWhenTheNetworkComesBack() = runTest {
        lan.boxes["Xiaomi TV Box"] = SAVED
        val back = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        val finder = locator()
        val watch = launch { finder.watch(back) }
        runCurrent()
        assertEquals(1, log.count { "browsing" in it })
        back.tryEmit(Unit)
        runCurrent()
        assertEquals(2, log.count { "browsing" in it })
        assertEquals(listOf(FoundTv("Xiaomi TV Box", SAVED)), finder.found.value)
        lan.off("Xiaomi TV Box")
        runCurrent()
        assertEquals(emptyList<FoundTv>(), finder.found.value)
        watch.cancel()
    }

    @Test
    fun aSavedServiceNameIsAlsoResolvedDirectly() = runTest {
        lan.boxes["Xiaomi TV Box"] = NEW
        accepting += NEW
        val finder = locator()
        val look = async { finder.look("test") }
        runCurrent()
        assertEquals(Lookup.Moved(NEW), look.await())
        assertEquals(1, lan.resolves)
    }

    private companion object {
        const val SAVED = "192.0.2.55"
        const val NEW = "192.0.2.58"
        const val OTHER = "192.0.2.60"
    }
}
