package dev.privateassistant.app

import dev.privateassistant.androidtv.VolumeInfo
import dev.privateassistant.app.data.FileKeyValueStore
import dev.privateassistant.app.data.SettingsStore
import dev.privateassistant.app.drivers.DuckBox
import dev.privateassistant.app.drivers.SoundOp
import dev.privateassistant.app.drivers.SoundTarget
import dev.privateassistant.app.drivers.SoundUnavailable
import dev.privateassistant.app.drivers.TvDuck
import dev.privateassistant.app.drivers.TvDuckMemory
import dev.privateassistant.app.drivers.TvDuckStore
import dev.privateassistant.app.drivers.TvSoundRouter
import dev.privateassistant.core.CommandException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Ducking on the box's own volume, and where "TV volume" goes. */
class TvSoundTest {
    /** The box as the remote protocol shows it: VOLUME_* keys move its music volume one step, 0..[max]. */
    private class FakeBox(var level: Int = 15, val max: Int = 15, var muted: Boolean = false, var on: Boolean? = true) : DuckBox {
        /** False for a box whose keys do not move the level (fixed volume, CEC passthrough). */
        var keysMove = true
        var stepDelayMs = 0L
        val presses = CopyOnWriteArrayList<String>()
        /** Lets a test act while a step is under way. */
        var onStep: (() -> Unit)? = null

        override val isOn get() = on
        override val volume get() = if (max < 0) null else VolumeInfo(level, max, muted)

        override suspend fun stepTo(level: Int, keepGoing: () -> Boolean): Boolean {
            repeat(max + 2) {
                if (this.level == level) return true
                if (!keepGoing()) return false
                val up = this.level < level
                presses += if (up) "up" else "down"
                if (stepDelayMs > 0) delay(stepDelayMs)
                onStep?.invoke()
                if (!keysMove) return false
                this.level += if (up) 1 else -1
                muted = false // a volume key unmutes the stream on Android
            }
            return this.level == level
        }

        override suspend fun pressMute() {
            presses += "mute"
            muted = !muted
        }

        /** What TvController.boxSound sends for [op]: blind keys, the mute key, or an exact level. */
        fun send(op: SoundOp) {
            when (op) {
                is SoundOp.Adjust -> repeat(kotlin.math.abs(op.steps)) {
                    presses += if (op.steps > 0) "up" else "down"
                    level = (level + if (op.steps > 0) 1 else -1).coerceIn(0, max)
                    muted = false
                }
                SoundOp.Mute -> {
                    presses += "mute"
                    muted = !muted
                }
                is SoundOp.SetLevel -> {
                    level = Math.round(op.fraction * max)
                    muted = false
                }
            }
        }
    }

    @get:Rule val tmp = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var memory: TvDuckMemory? = null
    private val saved = CopyOnWriteArrayList<TvDuckMemory?>()

    private fun duck(box: () -> DuckBox?) = TvDuck(scope, box, load = { memory }, save = { memory = it; saved += it })

    @After
    fun tearDown() = scope.cancel()

    private fun test(block: suspend () -> Unit) = runBlocking { withTimeout(10_000) { block() } }

    @Test
    fun listeningLowersTheBoxToSixtyPercentAndRestoresExactlyWhatItWas() = test {
        val box = FakeBox(level = 15)
        val duck = duck { box }
        duck.set(true).join()
        assertEquals(9, box.level)
        assertFalse(box.muted)
        assertEquals(TvDuckMemory(before = 15, loweredTo = 9, settled = true), memory)
        // Written before the first key, so a crash while stepping still knows where it started.
        assertEquals(TvDuckMemory(before = 15, loweredTo = 9, settled = false), saved.first())
        duck.set(false).join()
        assertEquals(15, box.level)
        assertNull(memory)
        assertEquals(List(6) { "down" } + List(6) { "up" }, box.presses)
    }

    @Test
    fun aVolumeSomeoneChangedWhileDuckedIsLeftAlone() = test {
        val box = FakeBox(level = 12)
        val duck = duck { box }
        duck.set(true).join()
        assertEquals(7, box.level)
        box.level = 10 // the remote, or "volume up" on the box while listening
        duck.set(false).join()
        assertEquals(10, box.level)
        assertNull(memory)
    }

    @Test
    fun aRestartMidDuckRestoresOnTheNextConnect() = test {
        // The app died while ducked: the memory survived in settings, the box is still at the lowered level.
        memory = TvDuckMemory(before = 15, loweredTo = 9, settled = true)
        val box = FakeBox(level = 9)
        val duck = duck { box }
        duck.resume().join()
        assertEquals(15, box.level)
        assertNull(memory)
    }

    @Test
    fun aCrashWhileSteppingDownStillRestores() = test {
        // Died after three of six steps: the level is between where it was and where it was going.
        memory = TvDuckMemory(before = 15, loweredTo = 9, settled = false)
        val box = FakeBox(level = 12)
        duck { box }.resume().join()
        assertEquals(15, box.level)
        assertNull(memory)
    }

    @Test
    fun whileTheBoxIsAwayTheMemoryWaitsForIt() = test {
        memory = TvDuckMemory(before = 15, loweredTo = 9, settled = true)
        var box: FakeBox? = null
        val duck = duck { box }
        duck.set(false).join()
        assertEquals(TvDuckMemory(before = 15, loweredTo = 9, settled = true), memory)
        box = FakeBox(level = 9, on = false)
        duck.resume().join()
        assertEquals(9, box.level)
        assertTrue("an asleep box is not stepped", box.presses.isEmpty())
        box.on = true
        duck.resume().join()
        assertEquals(15, box.level)
    }

    @Test
    fun listeningAgainDoesNotLowerTwice() = test {
        memory = TvDuckMemory(before = 15, loweredTo = 9, settled = true)
        val box = FakeBox(level = 9)
        val duck = duck { box }
        duck.set(true).join()
        assertEquals(9, box.level)
        duck.set(false).join()
        assertEquals(15, box.level)
    }

    @Test
    fun onlyTheLatestCallCounts() = test {
        val box = FakeBox(level = 15).apply { stepDelayMs = 30 }
        val duck = duck { box }
        // Stops listening two steps into the lowering: the lowering stops and the restore goes back from there.
        val started = CompletableDeferred<Unit>()
        box.onStep = { if (box.presses.size == 2) started.complete(Unit) }
        val down = duck.set(true)
        started.await()
        val up = duck.set(false)
        down.join()
        up.join()
        assertEquals(15, box.level)
        assertNull(memory)
        assertTrue(box.presses.count { it == "down" } < 6)

        // A burst of calls ends as the last one says.
        repeat(5) { duck.set(it % 2 == 0) }
        duck.set(true).join()
        assertEquals(9, box.level)
        duck.set(false).join()
        assertEquals(15, box.level)
    }

    @Test
    fun muteIsTheFallbackWhenTheLevelIsNotUsable() = test {
        // Reports mute, but no usable level.
        val noLevel = FakeBox(level = 0, max = 0)
        val duck = duck { noLevel }
        duck.set(true).join()
        assertTrue(noLevel.muted)
        assertEquals(TvDuckMemory(muted = true), memory)
        duck.set(false).join()
        assertFalse(noLevel.muted)
        assertNull(memory)

        // Keys that do not move the level: muted instead.
        val fixed = FakeBox(level = 15).apply { keysMove = false }
        val d2 = duck { fixed }
        d2.set(true).join()
        assertTrue(fixed.muted)
        assertEquals(15, fixed.level)
        d2.set(false).join()
        assertFalse(fixed.muted)
    }

    @Test
    fun nothingIsTouchedThatCannotBeUndone() = test {
        for (box in listOf(
            FakeBox(level = 15, muted = true), // muted by someone: already silent
            FakeBox(level = 0), // already silent
            FakeBox(level = 15, on = false), // asleep
            FakeBox(level = 15, on = null), // not known
            FakeBox(level = 0, max = -1), // no volume reported: the mute key toggles blind
        )) {
            memory = null
            val duck = duck { box }
            duck.set(true).join()
            duck.set(false).join()
            assertTrue("$box", box.presses.isEmpty())
            assertNull(memory)
        }
    }

    @Test
    fun unmutingAfterAMuteDuckLeavesAnUnmuteBySomeoneElse() = test {
        val box = FakeBox(level = 0, max = 0)
        val duck = duck { box }
        duck.set(true).join()
        box.muted = false // "unmute the TV" while listening
        duck.set(false).join()
        assertEquals(listOf("mute"), box.presses)
    }

    @Test
    fun aBoxErrorLeavesTheMemoryForTheNextTry() = test {
        val box = object : DuckBox {
            override val isOn = true
            override val volume = VolumeInfo(15, 15, false)
            override suspend fun stepTo(level: Int, keepGoing: () -> Boolean): Boolean = throw IOException("lost")
            override suspend fun pressMute() = throw IOException("lost")
        }
        val duck = duck { box }
        duck.set(true).join()
        assertEquals(TvDuckMemory(before = 15, loweredTo = 9, settled = false), memory)
    }

    @Test
    fun theBoxsOwnVolumeCommandsWaitForARestore() = test {
        val box = FakeBox(level = 12).apply { stepDelayMs = 20 }
        val duck = duck { box }
        duck.set(true).join()
        val restore = duck.set(false)
        delay(30)
        // "Volume up" on the box right after listening: applied after the restore, from the household's level.
        duck.command(SoundOp.Adjust(1)) { box.send(SoundOp.Adjust(1)) }
        restore.join()
        assertEquals(13, box.level)
    }

    // ------------------------------------------------------------ volume commands while ducked

    private suspend fun TvDuck.say(box: FakeBox, op: SoundOp) = command(op) { box.send(op) }

    /** The owner's report: "volume up" while ducked went up, and the restore then put the old level back. */
    @Test
    fun volumeUpWhileDuckedCountsFromTheLevelBefore() = test {
        val box = FakeBox(level = 12)
        val duck = duck { box }
        duck.set(true).join()
        assertEquals(7, box.level)
        duck.say(box, SoundOp.Adjust(2)) // "turn the volume up", with follow-up on: still listening
        assertEquals("heard at once, from the lowered level", 9, box.level)
        assertEquals(TvDuckMemory(before = 14, loweredTo = 9, settled = true), memory)
        duck.set(false).join()
        assertEquals("the level from before, plus the two steps", 14, box.level)
        assertNull(memory)
    }

    @Test
    fun volumeDownWhileDuckedCountsFromTheLevelBefore() = test {
        val box = FakeBox(level = 12)
        val duck = duck { box }
        duck.set(true).join()
        duck.say(box, SoundOp.Adjust(-3))
        assertEquals(4, box.level)
        duck.set(false).join()
        assertEquals(9, box.level)
        assertNull(memory)
    }

    @Test
    fun volumeUpWhileDuckedStopsAtTheTop() = test {
        val box = FakeBox(level = 14)
        val duck = duck { box }
        duck.set(true).join()
        duck.say(box, SoundOp.Adjust(3))
        duck.set(false).join()
        assertEquals(15, box.level)
        // Down to nothing: stays at nothing.
        duck.set(true).join()
        duck.say(box, SoundOp.Adjust(-20))
        duck.set(false).join()
        assertEquals(0, box.level)
        assertNull(memory)
    }

    /** The remote panel's volume keys are one step each, and go the same way. */
    @Test
    fun thePanelsVolumeKeysWhileDuckedCountFromTheLevelBefore() = test {
        val box = FakeBox(level = 15)
        val duck = duck { box }
        duck.set(true).join()
        repeat(3) { duck.say(box, SoundOp.Adjust(1)) }
        duck.say(box, SoundOp.Adjust(-1))
        duck.set(false).join()
        assertEquals("as the keys would have gone from 15: up three (still 15), down one", 14, box.level)
        box.level = 10
        duck.set(true).join()
        repeat(2) { duck.say(box, SoundOp.Adjust(1)) }
        duck.set(false).join()
        assertEquals(12, box.level)
    }

    @Test
    fun anExactLevelWhileDuckedStands() = test {
        val box = FakeBox(level = 15)
        val duck = duck { box }
        duck.set(true).join()
        duck.say(box, SoundOp.SetLevel(1f / 3)) // "set the volume to 33"
        assertEquals(5, box.level)
        assertNull("nothing left to restore, even after a crash", memory)
        duck.set(false).join()
        assertEquals(5, box.level)

        // Even when it is the level ducking had lowered it to.
        box.level = 15
        duck.set(true).join()
        assertEquals(9, box.level)
        duck.say(box, SoundOp.SetLevel(0.6f))
        duck.set(false).join()
        assertEquals(9, box.level)
        assertNull(memory)
    }

    @Test
    fun muteWhileDuckedStaysMutedAndUnmutingBringsBackTheLevelBefore() = test {
        val box = FakeBox(level = 15)
        val duck = duck { box }
        duck.set(true).join()
        duck.say(box, SoundOp.Mute) // "mute the TV"
        duck.set(false).join()
        assertTrue("the restore's keys would unmute it", box.muted)
        assertEquals(9, box.level)
        assertEquals("kept until it is unmuted", 15, memory?.before)
        // "Unmute the TV" afterwards: the level from before, not the lowered one.
        duck.say(box, SoundOp.Mute)
        assertFalse(box.muted)
        assertEquals(15, box.level)
        assertNull(memory)
    }

    @Test
    fun unmutedOnTheTvsOwnRemoteAfterAMuteWhileDuckedBringsBackTheLevelBefore() = test {
        val box = FakeBox(level = 15)
        val duck = duck { box }
        duck.set(true).join()
        duck.say(box, SoundOp.Mute)
        duck.set(false).join()
        box.muted = false // the TV's remote; the box reports it, and TvController calls resume()
        duck.resume().join()
        assertEquals(15, box.level)
        assertNull(memory)
    }

    @Test
    fun muteAndUnmuteInOneTurnRestoresTheLevelBefore() = test {
        val box = FakeBox(level = 15)
        val duck = duck { box }
        duck.set(true).join()
        duck.say(box, SoundOp.Mute)
        duck.say(box, SoundOp.Mute)
        assertFalse(box.muted)
        duck.set(false).join()
        assertEquals(15, box.level)
        assertNull(memory)
    }

    /** What is kept follows the command, so a crash after "volume up" restores the new level, not the stale one. */
    @Test
    fun aCrashAfterAVolumeCommandRestoresTheNewLevel() = test {
        val box = FakeBox(level = 12)
        duck { box }.apply {
            set(true).join()
            say(box, SoundOp.Adjust(2))
        }
        assertEquals(TvDuckMemory(before = 14, loweredTo = 9, settled = true), memory)
        // The app died; it starts again and the box reconnects.
        duck { box }.resume().join()
        assertEquals(14, box.level)
        assertNull(memory)
    }

    @Test
    fun aVolumeCommandAfterTheRemoteMovedItLeavesTheirsAndTheCommandStanding() = test {
        val box = FakeBox(level = 15)
        val duck = duck { box }
        duck.set(true).join()
        box.level = 11 // the TV's remote, while listening: not ours, so not counted from before
        duck.say(box, SoundOp.Adjust(1))
        duck.set(false).join()
        assertEquals(12, box.level)
        assertNull(memory)
    }

    @Test
    fun theNextTurnDucksFromTheNewLevel() = test {
        val box = FakeBox(level = 12)
        val duck = duck { box }
        duck.set(true).join()
        duck.say(box, SoundOp.Adjust(3))
        duck.set(true).join() // still listening (a follow-up): not lowered again
        assertEquals(10, box.level)
        duck.set(false).join()
        assertEquals(15, box.level)
        duck.set(true).join()
        assertEquals(9, box.level)
        duck.set(false).join()
        assertEquals(15, box.level)
        assertNull(memory)
    }

    @Test
    fun withNothingDuckedACommandIsJustSent() = test {
        val box = FakeBox(level = 12)
        val duck = duck { box }
        duck.say(box, SoundOp.Adjust(2))
        duck.say(box, SoundOp.Mute)
        assertEquals(14, box.level)
        assertTrue(box.muted)
        assertTrue(saved.isEmpty())
    }

    // ------------------------------------------------------------ where the memory is kept

    private fun settingsFile() = File(tmp.root, "settings.json")
    private fun drivers() = FileKeyValueStore(File(tmp.root, "drivers"))

    /** A duck and its restore write the drivers' store only: the settings, and everything watching them, stay still. */
    @Test
    fun duckingNoLongerTouchesTheSettings() = test {
        val settings = SettingsStore(settingsFile(), warn = {})
        settings.update { it.copy(tvName = "Living room") }
        val before = settings.value
        val written = settingsFile().readText()
        val store = TvDuckStore(drivers(), settings)
        val box = FakeBox(level = 15)
        val duck = TvDuck(scope, { box }, load = store::load, save = store::save)
        duck.set(true).join()
        assertEquals(TvDuckMemory(before = 15, loweredTo = 9, settled = true), store.load())
        duck.set(false).join()
        assertEquals(15, box.level)
        assertNull(store.load())
        assertSame("no new settings value was emitted", before, settings.value)
        assertEquals(written, settingsFile().readText())
        assertFalse("the settings were not saved again", File(tmp.root, "settings.json.bak").exists())
    }

    /** What a crash mid-duck leaves is read back after the restart, from the drivers' store. */
    @Test
    fun theMemorySurvivesARestart() {
        val settings = SettingsStore(settingsFile(), warn = {})
        TvDuckStore(drivers(), settings).save(TvDuckMemory(before = 12, loweredTo = 7, settled = false))
        assertEquals(TvDuckMemory(before = 12, loweredTo = 7, settled = false), TvDuckStore(drivers(), settings).load())
        TvDuckStore(drivers(), settings).save(null)
        assertNull(TvDuckStore(drivers(), settings).load())
        assertFalse(settingsFile().exists())
    }

    /** A duck an older version kept in settings is moved to the drivers' store once, and cleared from settings. */
    @Test
    fun aDuckKeptInSettingsByAnOlderVersionIsMovedOnce() {
        val old = TvDuckMemory(before = 15, loweredTo = 9, settled = true)
        SettingsStore(settingsFile(), warn = {}).update { it.copy(tvDuck = old) }
        val settings = SettingsStore(settingsFile(), warn = {})
        val store = TvDuckStore(drivers(), settings)
        assertEquals(old, store.load())
        assertNull(settings.value.tvDuck)
        assertNull(SettingsStore(settingsFile(), warn = {}).value.tvDuck)
        assertEquals(old, TvDuckStore(drivers(), SettingsStore(settingsFile(), warn = {})).load())
    }

    /** Forgetting the TV clears what is kept. */
    @Test
    fun clearingRemovesTheEntry() {
        val store = TvDuckStore(drivers(), SettingsStore(settingsFile(), warn = {}))
        store.save(TvDuckMemory(muted = true))
        store.save(null)
        assertNull(drivers().get(TvDuckStore.KEY))
    }

    @Test
    fun aDamagedEntryReadsAsNothingDucked() {
        drivers().put(TvDuckStore.KEY, "{not json")
        val logged = CopyOnWriteArrayList<String>()
        assertNull(TvDuckStore(drivers(), SettingsStore(settingsFile(), warn = {}), log = { m, _ -> logged += m }).load())
        assertEquals(1, logged.size)
    }

    // ------------------------------------------------------------ routing

    private class FakeTarget(private val fail: Exception? = null) : SoundTarget {
        val ran = CopyOnWriteArrayList<SoundOp>()
        override suspend fun run(op: SoundOp) {
            fail?.let { throw it }
            ran += op
        }
    }

    @Test
    fun volumeGoesToTheSamsungWhenItIsThere() = test {
        val samsung = FakeTarget()
        val box = FakeTarget()
        val router = TvSoundRouter({ samsung }, box)
        router.run(SoundOp.Adjust(3))
        router.run(SoundOp.Mute)
        router.run(SoundOp.SetLevel(0.2f))
        assertEquals(listOf(SoundOp.Adjust(3), SoundOp.Mute, SoundOp.SetLevel(0.2f)), samsung.ran)
        assertTrue(box.ran.isEmpty())
    }

    @Test
    fun andToTheBoxWhenTheSamsungIsNotThere() = test {
        val box = FakeTarget()
        TvSoundRouter({ null }, box).run(SoundOp.Adjust(-2))
        assertEquals(listOf(SoundOp.Adjust(-2)), box.ran)
        // Paired but not answering at the moment of the command: nothing went out to it, so the box takes it.
        val gone = FakeTarget(SoundUnavailable("not answering"))
        TvSoundRouter({ gone }, box).run(SoundOp.Mute)
        assertEquals(SoundOp.Mute, box.ran.last())
    }

    @Test
    fun aSamsungThatFailedHalfwayIsNotRepeatedOnTheBox() = test {
        val box = FakeTarget()
        val broken = FakeTarget(CommandException("The TV didn't respond."))
        val e = runCatching { TvSoundRouter({ broken }, box).run(SoundOp.Adjust(3)) }.exceptionOrNull()
        assertTrue(e is CommandException)
        assertTrue(box.ran.isEmpty())
    }
}
