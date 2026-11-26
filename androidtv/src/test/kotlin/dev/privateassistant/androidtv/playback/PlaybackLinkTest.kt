package dev.privateassistant.androidtv.playback

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** When the playback link reads the TV, how often, and what it says when it can't. Virtual time throughout. */
class PlaybackLinkTest {
    private val playing = javaClass.getResource("/media_session/android11-prime-playing.txt")!!.readText()

    /** A TV's debugging port as the link sees it: each read answers with [answer] or throws [failure]. */
    private inner class FakeTv {
        var failure: TvLinkFailure? = null
        var answer = playing
        val opened = ArrayList<Int>()
        var reads = 0
        var closed = 0
        var block: CountDownLatch? = null

        fun open(host: String, handshakeTimeoutMs: Int): TvShell {
            opened += handshakeTimeoutMs
            return object : TvShell {
                @Volatile var isClosed = false
                override fun read(command: TvReadCommand): String {
                    block?.let { latch ->
                        while (!isClosed && !latch.await(10, TimeUnit.MILLISECONDS)) Unit
                        if (isClosed) throw TvLinkException(TvLinkFailure.DROPPED)
                    }
                    reads++
                    failure?.let { throw TvLinkException(it) }
                    return answer
                }

                override fun close() {
                    isClosed = true
                    closed++
                }
            }
        }
    }

    private class Harness(val scope: TestScope, val tv: FakeTv, blockingIo: Boolean = false, approved: Boolean = true) {
        val conditions = MutableStateFlow(LinkConditions(enabled = true, approved = approved, host = "192.168.68.55", tvOn = true))
        val fast = MutableStateFlow(true)
        val approvals = ArrayList<Boolean>()
        val link = PlaybackLink(
            openShell = tv::open,
            io = if (blockingIo) Dispatchers.IO else StandardTestDispatcher(scope.testScheduler),
            clock = { scope.testScheduler.currentTime },
            onApproved = { approvals += it },
        )
        val job = scope.launch { link.run(conditions, fast) }
    }

    private fun TestScope.harness(tv: FakeTv = FakeTv(), blockingIo: Boolean = false, approved: Boolean = true) = Harness(this, tv, blockingIo, approved).also { runCurrent() }

    @Test
    fun readsEveryFewSecondsWhileTheTvIsOnAndStopsWhenItIsOff() = runTest {
        val h = harness()
        assertEquals(1, h.tv.reads)
        assertEquals(PlaybackLinkStatus.CONNECTED, h.link.status.value)
        assertEquals(MediaPlayback.PLAYING, h.link.sessions.value?.nowPlaying("com.amazon.amazonvideo.livingroom")?.playback)
        // A key the TV already allows: a short handshake.
        assertEquals(listOf(PlaybackLink.HANDSHAKE_MS), h.tv.opened)
        advanceTimeBy(PlaybackLink.FAST_MS * 4 + 1)
        assertEquals(5, h.tv.reads)
        assertEquals(1, h.tv.opened.size, "one connection, kept open")

        h.conditions.value = h.conditions.value.copy(tvOn = false)
        runCurrent()
        assertEquals(PlaybackLinkStatus.TV_OFF, h.link.status.value)
        assertNull(h.link.sessions.value)
        assertEquals(1, h.tv.closed)
        advanceTimeBy(60_000)
        assertEquals(5, h.tv.reads, "nothing is read while the TV is off")
        h.job.cancelAndJoin()
    }

    @Test
    fun slowerWhenNobodyIsLookingAndQuickAfterAKey() = runTest {
        val h = harness()
        h.fast.value = false
        runCurrent()
        val before = h.tv.reads
        advanceTimeBy(PlaybackLink.SLOW_MS - 1)
        assertTrue(h.tv.reads - before <= 1)
        advanceTimeBy(PlaybackLink.SLOW_MS + 2)
        assertTrue(h.tv.reads - before in 1..3)

        // Someone looks at the screen: a read at once.
        val beforeLook = h.tv.reads
        h.fast.value = true
        runCurrent()
        assertEquals(beforeLook + 1, h.tv.reads)

        // A play or pause key was sent: every half second for a few seconds, then the usual pace.
        val beforeKey = h.tv.reads
        h.link.burst()
        runCurrent()
        advanceTimeBy(PlaybackLink.BURST_FOR_MS)
        assertTrue(h.tv.reads - beforeKey >= (PlaybackLink.BURST_FOR_MS / PlaybackLink.BURST_MS).toInt(), "${h.tv.reads - beforeKey} reads in the burst")
        val afterBurst = h.tv.reads
        advanceTimeBy(PlaybackLink.FAST_MS - 600)
        assertTrue(h.tv.reads - afterBurst <= 1)
        h.job.cancelAndJoin()
    }

    @Test
    fun offUntilSwitchedOnAndNoConnectionWithoutConnect() = runTest {
        val h = harness()
        h.conditions.value = h.conditions.value.copy(enabled = false)
        runCurrent()
        assertEquals(PlaybackLinkStatus.OFF, h.link.status.value)

        // Switched on but never allowed on the TV: nothing is opened until Connect is pressed, so the TV never asks by surprise.
        h.tv.opened.clear()
        h.conditions.value = h.conditions.value.copy(enabled = true, approved = false)
        runCurrent()
        advanceTimeBy(60_000)
        assertEquals(PlaybackLinkStatus.NEEDS_CONNECT, h.link.status.value)
        assertTrue(h.tv.opened.isEmpty())

        h.link.connect()
        runCurrent()
        // The user walks to the TV: a long wait for the handshake.
        assertEquals(listOf(PlaybackLink.APPROVAL_WAIT_MS), h.tv.opened)
        assertEquals(PlaybackLinkStatus.CONNECTED, h.link.status.value)
        assertEquals(listOf(true), h.approvals)
        h.job.cancelAndJoin()
    }

    @Test
    fun saysItIsWaitingWhileTheTvAsks() = runTest {
        val tv = FakeTv().apply { block = CountDownLatch(1) }
        val h = harness(tv, blockingIo = true, approved = false)
        assertEquals(PlaybackLinkStatus.NEEDS_CONNECT, h.link.status.value)
        h.link.connect()
        h.link.status.first { it == PlaybackLinkStatus.WAITING_FOR_APPROVAL }
        tv.block!!.countDown()
        h.link.status.first { it == PlaybackLinkStatus.CONNECTED }
        assertEquals(listOf(true), h.approvals)
        h.job.cancelAndJoin()
    }

    @Test
    fun networkDebuggingOffIsNotAvailableAndTriedAgainLater() = runTest {
        val tv = FakeTv().apply { failure = TvLinkFailure.UNREACHABLE }
        val h = harness(tv)
        assertEquals(PlaybackLinkStatus.NOT_AVAILABLE, h.link.status.value)
        assertNull(h.link.sessions.value)
        advanceTimeBy(PlaybackLink.UNREACHABLE_RETRY_MS - 1)
        assertEquals(1, tv.reads)
        tv.failure = null
        advanceTimeBy(2)
        assertEquals(PlaybackLinkStatus.CONNECTED, h.link.status.value)
        assertNotNull(h.link.sessions.value)
        h.job.cancelAndJoin()
    }

    @Test
    fun aKeyTheTvNoLongerAllowsWaitsForConnect() = runTest {
        val tv = FakeTv().apply { failure = TvLinkFailure.REFUSED }
        val h = harness(tv)
        assertEquals(PlaybackLinkStatus.REFUSED, h.link.status.value)
        assertEquals(listOf(false), h.approvals)
        advanceTimeBy(10 * 60_000)
        assertEquals(1, tv.opened.size, "no retry by itself: each try makes the TV ask")

        // The approval wait ran out (no answer on the TV): also needs Connect again.
        tv.failure = TvLinkFailure.NOT_ALLOWED_YET
        h.link.connect()
        runCurrent()
        assertEquals(PlaybackLinkStatus.REFUSED, h.link.status.value)
        tv.failure = null
        h.link.connect()
        runCurrent()
        assertEquals(PlaybackLinkStatus.CONNECTED, h.link.status.value)
        h.job.cancelAndJoin()
    }

    @Test
    fun aDroppedConnectionIsReopenedQuietly() = runTest {
        val tv = FakeTv()
        val h = harness(tv)
        tv.failure = TvLinkFailure.DROPPED
        advanceTimeBy(PlaybackLink.FAST_MS + 1)
        assertEquals(PlaybackLinkStatus.LOST, h.link.status.value)
        assertNull(h.link.sessions.value)
        tv.failure = null
        advanceTimeBy(PlaybackLink.RETRY_MS + 1)
        assertEquals(PlaybackLinkStatus.CONNECTED, h.link.status.value)
        assertEquals(2, tv.opened.size)
        assertEquals(PlaybackLink.HANDSHAKE_MS, tv.opened.last())
        h.job.cancelAndJoin()
    }

    @Test
    fun aReadThatHangsIsCutOff() = runTest {
        val tv = FakeTv()
        val h = harness(tv, blockingIo = true)
        h.link.status.first { it == PlaybackLinkStatus.CONNECTED }
        tv.block = CountDownLatch(1) // the TV stops answering mid-read
        h.link.status.first { it == PlaybackLinkStatus.LOST }
        assertTrue(tv.closed >= 1)
        tv.block = null
        h.link.status.first { it == PlaybackLinkStatus.CONNECTED }
        h.job.cancelAndJoin()
    }
}
