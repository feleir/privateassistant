package dev.privateassistant.samsungtv

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Finding Samsung TVs, and following the paired one when its address changes, against [FakeLan]: a home network of
 * fake devices that answer SSDP with the recorded answers and `/api/v2/` with the fixture (fake uuids).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DiscoveryTest {
    /** A home network. Each device answers the search with [ssdp] (fixture names) and `/api/v2/` with [api]. */
    class FakeLan : SamsungNetwork {
        class Device(val api: String?, val ssdp: List<String>)

        val devices = mutableMapOf<String, Device>()
        val looks = CopyOnWriteArrayList<Long>()
        val asked = CopyOnWriteArrayList<String>()
        /** For the follower: when a search was made, in virtual time. */
        var clock: () -> Long = { 0L }

        fun tv(host: String, id: String = OUR_ID, name: String = "[TV] Samsung Q60AA 85", model: String = "QE85Q60AAUXXN") {
            devices[host] = Device(
                api = FakeSamsungTv.fixture("api-v2.json").replace(OUR_ID, id).replace("[TV] Samsung Q60AA 85", name)
                    .replace("QE85Q60AAUXXN", model).replace("192.0.2.54", host),
                ssdp = listOf("ssdp-remote-control-receiver.txt", "ssdp-dial.txt", "ssdp-media-renderer.txt"),
            )
        }

        /** The Android TV box: it answers DIAL, and nothing on 8001. */
        fun box(host: String) {
            devices[host] = Device(api = null, ssdp = listOf("ssdp-android-tv-box-dial.txt"))
        }

        override suspend fun look(millis: Long): List<Sighting> {
            looks += clock()
            delay(millis)
            return Ssdp.sightings(devices.flatMap { (host, d) -> d.ssdp.mapNotNull { Ssdp.parse(FakeSamsungTv.fixture(it), from = host) } })
        }

        override suspend fun info(host: String): SamsungTvInfo {
            asked += host
            val text = devices[host]?.api ?: throw SamsungUnreachableException("nothing at $host")
            return SamsungTvInfo.parse(text)
        }
    }

    private val lan = FakeLan()

    // ------------------------------------------------------------ listing TVs (Settings → TV → TV sound)

    @Test
    fun theSamsungTvsOnTheNetworkAreListedByNameAndModel() = runTest {
        lan.tv("192.168.1.54")
        lan.box("192.168.1.40")
        lan.tv("192.168.1.61", id = OTHER_ID, name = "[TV] Bedroom", model = "UE43AU7100")
        val found = SamsungTvFinder(lan).find(millis = 3_000)
        assertEquals(listOf("Bedroom", "Samsung Q60AA 85"), found.map { it.info.displayName })
        assertEquals(listOf("UE43AU7100", "QE85Q60AAUXXN"), found.map { it.info.model })
        assertEquals(listOf("192.168.1.61", "192.168.1.54"), found.map { it.host })
        assertEquals("uuid:$OUR_UUID", found.last().info.id)
        // Each address asked once, however many answers it sent; the box was asked too, and is not a Samsung.
        assertEquals(listOf("192.168.1.40", "192.168.1.54", "192.168.1.61"), lan.asked.sorted())
        assertEquals(1, lan.looks.size)
    }

    @Test
    fun aTvReachedAtTwoAddressesIsListedOnce() = runTest {
        // Wired and wireless at once: the same id at both.
        lan.tv("192.168.1.54")
        lan.tv("192.168.1.55")
        assertEquals(listOf("192.168.1.54"), SamsungTvFinder(lan).find(1_000).map { it.host })
    }

    @Test
    fun nothingOnTheNetworkIsAnEmptyList() = runTest {
        lan.box("192.168.1.40")
        assertEquals(emptyList(), SamsungTvFinder(lan).find(1_000))
    }

    @Test
    fun theIdIsTheTvsUuidAndMatchesWhicheverFieldItIsIn() {
        val info = SamsungTvInfo.parse(FakeSamsungTv.fixture("api-v2.json"))
        assertEquals("uuid:$OUR_UUID", info.id)
        assertTrue(info.isTv("uuid:$OUR_UUID"))
        assertTrue(info.isTv(OUR_UUID.uppercase()), "with or without uuid:, any case")
        assertFalse(info.isTv("uuid:$OTHER_UUID"))
        assertFalse(info.isTv(null))
        assertFalse(info.isTv(""))
        // Only the UPnP udn matching.
        val udnOnly = FakeSamsungTv.fixture("api-v2.json").replace("\"duid\":\"uuid:$OUR_UUID\"", "\"duid\":\"uuid:$OTHER_UUID\"")
            .replace("\"id\":\"uuid:$OUR_UUID\"", "\"id\":\"uuid:$OTHER_UUID\"")
        assertTrue(SamsungTvInfo.parse(udnOnly).isTv("uuid:$OUR_UUID"))
    }

    // ------------------------------------------------------------ following the paired TV

    private fun TestScope.follower(
        paired: PairedTv = PairedTv("192.168.1.54", id = OUR_ID, name = "Samsung Q60AA 85", model = "QE85Q60AAUXXN"),
        token: (String) -> Boolean? = { true },
    ): Pair<SamsungTvFollower, MutableList<PairedTv>> {
        lan.clock = { testScheduler.currentTime }
        val learnt = CopyOnWriteArrayList<PairedTv>()
        val tokenChecks = CopyOnWriteArrayList<String>()
        val f = SamsungTvFollower(
            paired, lan,
            tokenWorks = { host -> tokenChecks += host; token(host) },
            onLearnt = { learnt += it },
            now = { testScheduler.currentTime },
        )
        checkedTokens = tokenChecks
        return f to learnt
    }

    private var checkedTokens: List<String> = emptyList()

    @Test
    fun theTvAtItsAddressIsUsedWithoutASearch() = runTest {
        lan.tv("192.168.1.54")
        val (f, learnt) = follower()
        assertNull(f.state.value.identified, "not known before the first check")
        val job = launch { f.run() }
        runCurrent()
        assertEquals(Whereabouts("192.168.1.54", identified = true), f.state.value)
        assertEquals(0, lan.looks.size)
        assertEquals(listOf("192.168.1.54"), lan.asked)
        assertEquals(emptyList(), learnt, "nothing new to keep")
        assertEquals(emptyList(), checkedTokens)
        job.cancel()
    }

    @Test
    fun aNewAddressIsFoundByTheTvsIdAndKeptWithoutAsking() = runTest {
        // The router gave the TV another address overnight; something else, or nothing, is at the old one.
        lan.tv("192.168.1.77")
        lan.box("192.168.1.40")
        val (f, learnt) = follower()
        val job = launch { f.run() }
        runCurrent()
        assertTrue(f.state.value.searching)
        advanceTimeBy(3_001)
        runCurrent()
        assertEquals(Whereabouts("192.168.1.77", identified = true), f.state.value)
        assertEquals(listOf(PairedTv("192.168.1.77", OUR_ID, "Samsung Q60AA 85", "QE85Q60AAUXXN")), learnt)
        assertEquals(1, lan.looks.size)
        // The token is checked once at the new address; it is the client's, not the address's.
        assertEquals(listOf("192.168.1.77"), checkedTokens)
        assertEquals("192.168.1.77", f.paired.host)
        job.cancel()
    }

    @Test
    fun anotherDeviceOnTheOldAddressGetsNoKeysAndTheTvIsLookedFor() = runTest {
        // Another Samsung took the address; ours is not on the network (off at the wall).
        lan.tv("192.168.1.54", id = OTHER_ID, name = "[TV] Bedroom")
        val (f, learnt) = follower()
        val job = launch { f.run() }
        advanceTimeBy(3_001)
        runCurrent()
        assertEquals(Whereabouts("192.168.1.54", identified = false, wrongDevice = true), f.state.value)
        assertEquals(emptyList(), learnt)
        assertEquals(1, lan.looks.size)
        // Ours comes back at another address: the next look, a couple of minutes later, finds it.
        lan.tv("192.168.1.80")
        advanceTimeBy(RediscoverySchedule().firstRetryMillis + 6_000)
        runCurrent()
        assertEquals(Whereabouts("192.168.1.80", identified = true), f.state.value)
        assertEquals("192.168.1.80", learnt.single().host)
        assertEquals(2, lan.looks.size)
        job.cancel()
    }

    @Test
    fun aTokenTheTvRejectsAtTheNewAddressAsksToConnectAgain() = runTest {
        lan.tv("192.168.1.77")
        val (f, learnt) = follower(token = { false })
        val job = launch { f.run() }
        advanceTimeBy(3_001)
        runCurrent()
        // Found and kept, but volume does not go there until Connect is pressed again.
        assertEquals(Whereabouts("192.168.1.77", identified = true, tokenRejected = true), f.state.value)
        assertEquals("192.168.1.77", learnt.single().host)
        // Later checks do not clear it: only connecting again does.
        f.look()
        runCurrent()
        assertTrue(f.state.value.tokenRejected)
        job.cancel()
    }

    @Test
    fun aTokenThatCannotBeCheckedIsNotTakenAsRejected() = runTest {
        lan.tv("192.168.1.77")
        val (f, _) = follower(token = { null })
        val job = launch { f.run() }
        advanceTimeBy(3_001)
        runCurrent()
        assertEquals(Whereabouts("192.168.1.77", identified = true), f.state.value)
        job.cancel()
    }

    @Test
    fun aTvThatIsOffIsSearchedForOnceThenRarely() = runTest {
        lan.tv("192.168.1.54")
        val (f, _) = follower()
        val job = launch { f.run() }
        runCurrent()
        assertEquals(true, f.state.value.identified)
        // Switched off for the night: UPnP stops answering, and so does everything else.
        lan.devices.clear()
        f.failed()
        assertEquals(false, f.state.value.identified, "no keys until it is confirmed again")
        runCurrent()
        advanceTimeBy(3_001)
        runCurrent()
        assertEquals(1, lan.looks.size)
        // More failures soon after (every poll, a key) do not search again.
        repeat(5) { f.failed(); f.wanted() }
        advanceTimeBy(30_000)
        assertEquals(1, lan.looks.size)
        // Then again after 2, 4, 8, … minutes, at most every 30 minutes.
        advanceTimeBy(8 * 60 * 60_000L)
        val gaps = lan.looks.zipWithNext { a, b -> b - a }
        assertTrue(gaps.all { it >= 2 * 60_000L }, "$gaps")
        assertTrue(gaps.zipWithNext().all { (a, b) -> b >= a }, "backs off: $gaps")
        assertTrue(gaps.last() <= 30 * 60_000L + 3_001, "$gaps")
        assertTrue(lan.looks.size in 15..25, "${lan.looks.size} searches in a night")
        // Back on at the same address: UPnP answers, one /api/v2/ confirms it, no search.
        val before = lan.looks.size
        lan.tv("192.168.1.54")
        f.recovered()
        runCurrent()
        assertEquals(Whereabouts("192.168.1.54", identified = true), f.state.value)
        assertEquals(before, lan.looks.size)
        advanceTimeBy(60 * 60_000L)
        assertEquals(before, lan.looks.size, "no searches while it answers")
        job.cancel()
    }

    @Test
    fun openingSettingsLooksSoonerThanAFailureWould() = runTest {
        val (f, _) = follower()
        val job = launch { f.run() }
        advanceTimeBy(3_001)
        runCurrent()
        assertEquals(1, lan.looks.size)
        lan.tv("192.168.1.90")
        advanceTimeBy(15_000)
        f.look()
        runCurrent()
        advanceTimeBy(3_001)
        runCurrent()
        assertEquals(2, lan.looks.size)
        assertEquals("192.168.1.90", f.state.value.host)
        job.cancel()
    }

    @Test
    fun aHintThatTheTvMayBeBackLooksAtOnceNotAtTheNextRetry() = runTest {
        // Off for the night: the retries are many minutes apart by morning.
        val (f, _) = follower()
        val job = launch { f.run() }
        advanceTimeBy(60 * 60_000L)
        val searches = lan.looks.size
        // The box wakes the TV with it, at a new address: the box answering again is the hint.
        lan.tv("192.168.1.91")
        f.hint()
        runCurrent()
        advanceTimeBy(3_001)
        runCurrent()
        assertEquals(searches + 1, lan.looks.size)
        assertEquals(Whereabouts("192.168.1.91", identified = true), f.state.value)
        // Hints search like failures: at most one a minute.
        lan.devices.clear()
        f.failed()
        runCurrent()
        repeat(3) { f.hint() }
        advanceTimeBy(30_000)
        assertEquals(searches + 1, lan.looks.size, "not within a minute of the last search")
        advanceTimeBy(31_000)
        f.hint()
        runCurrent()
        assertEquals(searches + 2, lan.looks.size)
        job.cancel()
    }

    @Test
    fun aRestartAfterAnUpdateLearnsTheIdOfTheTvItWasPairedWith() = runTest {
        // Paired before ids were kept: the TV at the saved address is taken as the one.
        lan.tv("192.168.1.54")
        val (f, learnt) = follower(PairedTv("192.168.1.54", id = null, name = "Samsung Q60AA 85", model = null))
        val job = launch { f.run() }
        runCurrent()
        assertEquals(true, f.state.value.identified)
        assertEquals(listOf(PairedTv("192.168.1.54", OUR_ID, "Samsung Q60AA 85", "QE85Q60AAUXXN")), learnt)
        job.cancel()
    }

    @Test
    fun withoutAnIdOnlyAnUnmistakableTvIsFollowed() = runTest {
        lan.tv("192.168.1.77")
        val (f, learnt) = follower(PairedTv("192.168.1.54", id = null, name = "Samsung Q60AA 85", model = null))
        val job = launch { f.run() }
        advanceTimeBy(3_001)
        runCurrent()
        assertEquals("192.168.1.77", f.state.value.host)
        assertEquals(OUR_ID, learnt.single().id)
        job.cancel()

        // Two TVs of that name: neither is taken.
        val lan2 = FakeLan().apply { clock = { testScheduler.currentTime }; tv("192.168.1.77"); tv("192.168.1.78", id = OTHER_ID) }
        val g = SamsungTvFollower(PairedTv("192.168.1.54", null, "Samsung Q60AA 85"), lan2, tokenWorks = { true }, now = { testScheduler.currentTime })
        val job2 = launch { g.run() }
        advanceTimeBy(3_001)
        runCurrent()
        assertEquals(Whereabouts("192.168.1.54", identified = false), g.state.value)
        job2.cancel()
    }

    @Test
    fun theSchedule() {
        val s = RediscoverySchedule()
        assertTrue(s.maySearch(Rediscovery.START, now = 0, lastSearch = null))
        assertTrue(s.maySearch(Rediscovery.FAILURE, now = 0, lastSearch = null))
        assertFalse(s.maySearch(Rediscovery.FAILURE, now = 59_000, lastSearch = 0))
        assertTrue(s.maySearch(Rediscovery.FAILURE, now = 60_000, lastSearch = 0))
        assertFalse(s.maySearch(Rediscovery.SETTINGS, now = 5_000, lastSearch = 0))
        assertTrue(s.maySearch(Rediscovery.SETTINGS, now = 10_000, lastSearch = 0))
        assertEquals(2 * 60_000L, s.firstRetryMillis)
        assertEquals(4 * 60_000L, s.nextRetry(2 * 60_000L))
        assertEquals(30 * 60_000L, s.nextRetry(20 * 60_000L))
        assertEquals(3_000L, SamsungTvFinder.SEARCH_MILLIS)
    }

    companion object {
        const val OUR_UUID = "00000000-0000-0000-0000-000000000000"
        const val OUR_ID = "uuid:$OUR_UUID"
        const val OTHER_UUID = "11111111-1111-1111-1111-111111111111"
        const val OTHER_ID = "uuid:$OTHER_UUID"
    }
}
