package dev.privateassistant.app.voice.pipeline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * When the voice loop's microphone records ([MicNeed]), pinned against the expression it was lifted from, for every
 * combination of the loop's inputs, and a few cases spelled out.
 */
class MicNeedTest {
    private enum class Phase { OFF, IDLE, LISTENING, THINKING, SPEAKING }

    @Test
    fun everyCombinationMatchesTheLoopsOwnRule() {
        for (phase in Phase.entries) for (primed in listOf(false, true)) for (teaching in listOf(false, true))
            for (wakeOn in listOf(false, true)) for (wants in listOf(false, true)) {
                // The voice loop's expressions before they were lifted out, word for word.
                val oldBargeIn = phase == Phase.SPEAKING && !primed && !teaching && wants
                val oldNeedMic = phase == Phase.LISTENING || (phase == Phase.IDLE && (wakeOn || teaching)) ||
                    (phase == Phase.SPEAKING && primed) || oldBargeIn
                val bargeIn = MicNeed.bargeIn(speaking = phase == Phase.SPEAKING, primed = primed, teaching = teaching, interruptWants = wants)
                val needMic = MicNeed.records(
                    listening = phase == Phase.LISTENING, idle = phase == Phase.IDLE, speaking = phase == Phase.SPEAKING,
                    primed = primed, wakeOn = wakeOn, teaching = teaching, bargeIn = bargeIn,
                )
                val case = "$phase primed=$primed teaching=$teaching wakeOn=$wakeOn wants=$wants"
                assertEquals(case, oldBargeIn, bargeIn)
                assertEquals(case, oldNeedMic, needMic)
            }
    }

    @Test
    fun thinkingAndOffNeverRecord() {
        for (wakeOn in listOf(false, true)) for (teaching in listOf(false, true)) {
            assertFalse(MicNeed.records(listening = false, idle = false, speaking = false, primed = false, wakeOn = wakeOn, teaching = teaching, bargeIn = false))
        }
    }

    @Test
    fun waitingForTheWakePhraseRecordsOnlyWhenItIsOnOrWhileTeaching() {
        assertTrue(MicNeed.records(listening = false, idle = true, speaking = false, primed = false, wakeOn = true, teaching = false, bargeIn = false))
        assertTrue(MicNeed.records(listening = false, idle = true, speaking = false, primed = false, wakeOn = false, teaching = true, bargeIn = false))
        assertFalse(MicNeed.records(listening = false, idle = true, speaking = false, primed = false, wakeOn = false, teaching = false, bargeIn = false))
    }

    @Test
    fun whileTalkingItRecordsForTheFollowUpOrForInterruptingOnly() {
        // An answer just said, its window about to open: recorded for the pre-roll, never heard by the barge-in listeners.
        assertFalse(MicNeed.bargeIn(speaking = true, primed = true, teaching = false, interruptWants = true))
        assertTrue(MicNeed.records(listening = false, idle = false, speaking = true, primed = true, wakeOn = false, teaching = false, bargeIn = false))
        // Talking, "Let me interrupt it" on.
        assertTrue(MicNeed.bargeIn(speaking = true, primed = false, teaching = false, interruptWants = true))
        // Teaching, or interrupting off: the microphone is off while it talks.
        assertFalse(MicNeed.bargeIn(speaking = true, primed = false, teaching = true, interruptWants = true))
        assertFalse(MicNeed.bargeIn(speaking = true, primed = false, teaching = false, interruptWants = false))
        assertFalse(MicNeed.records(listening = false, idle = false, speaking = true, primed = false, wakeOn = true, teaching = false, bargeIn = false))
    }
}
