package dev.privateassistant.samsungtv

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Volume and mute through the Samsung, and what is learnt about whether UPnP sees what the keys change. */
class SamsungSoundTest {
    private val tv = FakeSamsungTv().apply { acceptedTokens += "12345678" }
    private val tokens = InMemoryTokenStore("12345678")
    private val learnt = CopyOnWriteArrayList<SoundTracking>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private fun sound(tracking: SoundTracking = SoundTracking()) = SamsungSound(
        SamsungTvRemote("127.0.0.1", tokens, config = tv.config()),
        RenderingControl("127.0.0.1", tv.config()),
        tracking = tracking,
        onTracking = { learnt += it },
        settleMillis = 50,
    )

    @AfterTest
    fun tearDown() {
        scope.cancel()
        tv.close()
    }

    private fun test(block: suspend () -> Unit) = runBlocking { withTimeout(30_000) { block() } }

    @Test
    fun keysThatMoveTheReadingTeachThatUpnpFollowsThem() = test {
        val s = sound()
        assertEquals(SoundReading(32, false), s.refresh())
        assertTrue(s.reachable.value)
        s.adjust(3)
        assertEquals(listOf("KEY_VOLUP", "KEY_VOLUP", "KEY_VOLUP"), tv.keys)
        assertEquals(35, s.reading.value?.volume)
        assertEquals(true, s.tracking.value.volumeFollowsKeys)
        s.adjust(-2)
        assertEquals(33, tv.volume)
        s.pressMute()
        assertEquals(SoundReading(33, true), s.reading.value)
        assertEquals(SoundTracking(volumeFollowsKeys = true, muteFollowsKeys = true), s.tracking.value)
        assertEquals(learnt.last(), s.tracking.value)
        assertEquals(SoundShown(0.33f, true), SoundRules.shown(s.reading.value, s.tracking.value))
    }

    @Test
    fun aSoundbarUpnpDoesNotSeeIsLearntAndItsReadingIsNotShown() = test {
        tv.upnpSeesKeys = false
        val s = sound()
        s.adjust(2)
        assertEquals(22, tv.soundbarVolume)
        assertEquals(false, s.tracking.value.volumeFollowsKeys)
        s.pressMute()
        assertTrue(tv.soundbarMuted)
        assertEquals(false, s.tracking.value.muteFollowsKeys)
        // The TV's own reading would be wrong for what the room hears: unknown instead.
        assertEquals(SoundShown(null, null), SoundRules.shown(s.reading.value, s.tracking.value))
        // And an exact level is not offered: SetVolume would change a speaker nobody hears.
        assertFalse(s.setVolume(20))
        assertFalse("SetVolume" in tv.soapActions)
    }

    @Test
    fun anExactLevelGoesOverUpnp() = test {
        val s = sound(SoundTracking(volumeFollowsKeys = true))
        assertTrue(s.setVolume(20))
        assertEquals(20, tv.volume)
        assertEquals(20, s.reading.value?.volume)
        assertTrue(tv.keys.isEmpty())
        // Before anything is learnt it is tried too (docs/TV.md: the on-device check decides).
        assertTrue(sound().setVolume(150))
        assertEquals(100, tv.volume, "clamped to the TV's range")
    }

    @Test
    fun atTheLimitNothingIsLearnt() = test {
        tv.volume = 100
        val s = sound()
        s.adjust(1)
        assertNull(s.tracking.value.volumeFollowsKeys)
        assertTrue(learnt.isEmpty())
    }

    @Test
    fun aTvThatStoppedAnsweringIsNotReachable() = test {
        val s = sound()
        s.refresh()
        assertTrue(s.reachable.value)
        tv.unplug()
        assertNull(s.refresh())
        assertFalse(s.reachable.value)
        assertNull(s.reading.value)
        assertFailsWith<SamsungUnreachableException> { s.adjust(1) }
    }

    @Test
    fun aTvThatNoLongerAllowsTheTabletIsMarked() = test {
        tv.acceptedTokens.clear()
        tv.answer = FakeSamsungTv.Answer.DENY
        val s = sound()
        assertFailsWith<SamsungNotAllowedException> { s.pressMute() }
        assertFalse(s.allowed.value)
        tv.acceptedTokens += "12345678"
        s.pressMute()
        assertTrue(s.allowed.value)
    }

    @Test
    fun pollingReadsAtOnceWhenSomeoneStartsLooking() = test {
        val s = sound()
        val fast = MutableStateFlow(false)
        scope.launch { s.poll(fast, fastMillis = 100, slowMillis = 60_000) }
        s.reading.first { it?.volume == 32 }
        tv.volume = 40
        fast.value = true
        withTimeout(2_000) { s.reading.first { it?.volume == 40 } }
        tv.volume = 41
        withTimeout(2_000) { s.reading.first { it?.volume == 41 } }
    }

    @Test
    fun followedIsKnownOnlyWhenTheKeysCouldHaveMovedIt() {
        assertEquals(true, SoundRules.followed(before = 32, after = 35, steps = 3))
        assertEquals(true, SoundRules.followed(before = 32, after = 31, steps = -1))
        assertEquals(false, SoundRules.followed(before = 32, after = 32, steps = 3))
        assertEquals(false, SoundRules.followed(before = 32, after = 30, steps = 3))
        assertNull(SoundRules.followed(before = 100, after = 100, steps = 2))
        assertNull(SoundRules.followed(before = 0, after = 0, steps = -2))
        assertNull(SoundRules.followed(before = 10, after = 10, steps = 0))
    }

    @Test
    fun shownRespectsWhatWasLearnt() {
        val r = SoundReading(32, true)
        assertEquals(SoundShown(0.32f, true), SoundRules.shown(r, SoundTracking()))
        assertEquals(SoundShown(null, true), SoundRules.shown(r, SoundTracking(volumeFollowsKeys = false)))
        assertEquals(SoundShown(0.32f, null), SoundRules.shown(r, SoundTracking(muteFollowsKeys = false)))
        assertEquals(SoundShown(null, null), SoundRules.shown(null, SoundTracking()))
    }

    @Test
    fun theTokenFileSurvivesARestart() {
        val dir = kotlin.io.path.createTempDirectory("samsung").toFile()
        try {
            val file = java.io.File(dir, "samsung/token")
            assertNull(FileTokenStore(file).load())
            FileTokenStore(file).save("12345678")
            assertEquals("12345678", FileTokenStore(file).load())
            FileTokenStore(file).save(null)
            assertNull(FileTokenStore(file).load())
            assertFalse(file.exists())
        } finally {
            dir.deleteRecursively()
        }
    }
}
