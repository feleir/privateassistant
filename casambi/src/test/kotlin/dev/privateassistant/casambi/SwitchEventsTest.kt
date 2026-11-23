package dev.privateassistant.casambi

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Port of the reference's `test_switch_event_dedup.py`. Frame bytes are the ones from its real
 * captures; only origin handle and arrival time vary.
 */
class SwitchEventsTest {
    private fun frame(flags: Int, opcode: Int, origin: Int, target: Int, age: Int, payload: ByteArray): ByteArray {
        check(flags and 0x3F == payload.size)
        return bytes(flags shr 8, flags, opcode, origin shr 8, origin, target shr 8, target, age shr 8, age) + payload
    }

    // LEDsGO 4CHANNEL_SW EVO unit 32, button index 1 (label 1)
    private fun wirelessPress(handle: Int, age: Int = 4) = frame(0x0803, 0x1E, 0x2000 or handle, 0x2006, age, bytes(0x89, 0x00, 0x02))
    private fun wirelessRelease(handle: Int, age: Int = 15, ticks: Int = 0x0E) =
        frame(0x0803, 0x1E, 0x2000 or handle, 0x2006, age, bytes(0x09, ticks shr 8, ticks))

    // NotifyInput for a wireless switch, emitted by mains unit 2
    private fun notifyInput(handle: Int, code: Int, age: Int = 7, unit: Int = 0x20, index: Int = 1) =
        frame(0x1002, 0x40 + index, 0x0200 or handle, (unit shl 8) or 0x12, age, bytes(code, 0x08 or index))

    // Scemtec SC-TI-CAS unit 20, input 1
    private fun wiredInput(handle: Int, code: Int, age: Int = 5) = frame(0x1002, 0x41, 0x1400 or handle, 0x1412, age, bytes(code, 0x01))

    private val buttonTypes = setOf(SwitchEventType.BUTTON_PRESS, SwitchEventType.BUTTON_RELEASE, SwitchEventType.BUTTON_HOLD, SwitchEventType.BUTTON_RELEASE_AFTER_HOLD)
    private val P = SwitchEventType.BUTTON_PRESS
    private val R = SwitchEventType.BUTTON_RELEASE
    private val H = SwitchEventType.BUTTON_HOLD
    private val RH = SwitchEventType.BUTTON_RELEASE_AFTER_HOLD

    private inner class Replay {
        val dec = SwitchEventStreamDecoder()
        val events = ArrayList<SwitchEvent>()
        var copies = 0
        var paired = 0

        fun feed(timeline: List<Pair<Double, ByteArray>>): List<SwitchEventType> {
            for ((t, data) in timeline.sortedBy { it.first }) {
                val (evs, stats) = dec.decode(data, now = t)
                events += evs
                copies += stats.suppressedCopies
                paired += stats.suppressedPaired
            }
            return events.map { it.type }.filter { it in buttonTypes }
        }
    }

    private fun wirelessClick(t0: Double, beHandle: Int, niHandle: Int, ticks: Int = 0x0E): List<Pair<Double, ByteArray>> {
        val rel = (beHandle + 5) and 0xFF
        return listOf(
            t0 + 0.000 to wirelessPress(beHandle, age = 4),
            t0 + 0.263 to wirelessRelease(rel, age = 15, ticks = ticks),
            t0 + 0.375 to wirelessRelease(rel, age = 26, ticks = ticks),
            t0 + 0.412 to notifyInput(niHandle, 0x02, age = 7),
            t0 + 0.975 to notifyInput(niHandle, 0x02, age = 64),
        )
    }

    private fun wiredClick(t0: Double, handle: Int) = listOf(
        t0 + 0.000 to wiredInput(handle, 0x01, age = 5),
        t0 + 0.010 to wiredInput(handle, 0x01, age = 6),
        t0 + 0.140 to wiredInput((handle + 1) and 0xFF, 0x02, age = 19),
    )

    // ---- copy suppression

    @Test
    fun lifetimeLongerThanDefaultCopyWindow() {
        val payload = frame(0x2803, 30, 0x20B1, 0x2006, 4, bytes(0x89, 0x00, 0x02))
        val dec = SwitchEventStreamDecoder()
        assertEquals(listOf(P), dec.decode(payload, now = 0.0).first.map { it.type })
        val (copied, stats) = dec.decode(payload, now = 3.5)
        assertTrue(copied.isEmpty())
        assertEquals(1, stats.suppressedCopies)
        assertEquals(listOf(P), dec.decode(payload, now = 5.1).first.map { it.type })
    }

    @Test
    fun shortButtonPayloadIsNotAPress() {
        for (payload in listOf(bytes(0x80), bytes(0x80, 0x00))) {
            assertTrue(SwitchEventStreamDecoder().decode(frame(0x0800 or payload.size, 29, 0x2001, 0x2006, 0, payload)).first.isEmpty())
        }
    }

    @Test
    fun refloodCopiesShareOriginAndAreDropped() {
        val r = Replay()
        assertEquals(listOf(P), r.feed(listOf(0.00 to wirelessPress(0xB1, 4), 0.03 to wirelessPress(0xB1, 7), 0.12 to wirelessPress(0xB1, 16))))
        assertEquals(2, r.copies)
    }

    @Test
    fun samePayloadNewHandleIsANewPress() {
        val r = Replay()
        assertEquals(listOf(P, P), r.feed(listOf(0.0 to wirelessPress(0xB1), 0.2 to wirelessPress(0xB9))))
        assertEquals(0, r.copies)
    }

    @Test
    fun identicalKeyAfterWindowIsEmittedAgain() {
        val r = Replay()
        assertEquals(listOf(P, P), r.feed(listOf(0.0 to wirelessPress(0xB1), SwitchEventStreamDecoder.COPY_WINDOW_S + 0.5 to wirelessPress(0xB1))))
    }

    @Test
    fun eventIdIsStableAcrossCopies() {
        val first = SwitchEventStreamDecoder().decode(wirelessPress(0xB1, age = 4), now = 0.0).first
        val copy = SwitchEventStreamDecoder().decode(wirelessPress(0xB1, age = 16), now = 0.0).first
        assertEquals(first[0].eventId, copy[0].eventId)
        assertEquals("invoke:20b1:1e:2006:890002", first[0].eventId)
    }

    // ---- cross source pairing

    @Test
    fun buttonReleaseThenNotifyInputReleaseEmitsOnce() {
        val r = Replay()
        assertEquals(listOf(P, R), r.feed(wirelessClick(0.0, 0xB1, 0xFF)))
        assertEquals(1, r.paired)
        val release = r.events.first { it.type == R }
        assertEquals(SwitchEventSource.BUTTON_EVENT, release.source)
        assertEquals(140, release.pressDurationMs)
        assertFalse(release.held)
    }

    @Test
    fun notifyInputReleaseBeforeButtonReleaseEmitsOnce() {
        val r = Replay()
        val out = r.feed(
            listOf(
                0.000 to wirelessPress(0xC3, age = 5),
                0.300 to notifyInput(0x6A, 0x02, age = 10),
                0.520 to wirelessRelease(0xCB, age = 32, ticks = 0x16),
                0.600 to notifyInput(0x6A, 0x02, age = 19),
            ),
        )
        assertEquals(listOf(P, R), out)
        assertEquals(1, r.paired)
        assertEquals(1, r.copies)
        assertEquals(SwitchEventSource.NOTIFY_INPUT, r.events[1].source)
        assertEquals(0x02, r.events[1].inputCode)
        assertEquals(1, r.events[1].inputChannel)
        assertNull(r.events[1].inputValue16)
    }

    @Test
    fun longPressIsPressHoldReleaseAfterHold() {
        val r = Replay()
        val out = r.feed(
            listOf(
                0.000 to wirelessPress(0xC0, age = 5),
                0.155 to wirelessPress(0xC0, age = 15),
                0.788 to notifyInput(0x02, 0x09, age = 13),
                0.862 to notifyInput(0x02, 0x09, age = 18),
                2.404 to wirelessRelease(0xEC, age = 2, ticks = 0xF2),
                4.350 to notifyInput(0x5B, 0x0C, age = 188),
            ),
        )
        assertEquals(listOf(P, H, RH), out)
        assertEquals(2420, r.events.last().pressDurationMs)
        assertTrue(r.events.last().held)
        assertEquals(1, r.paired)
    }

    @Test
    fun notifyInput0cFirstClassifiesReleaseAsAfterHold() {
        val r = Replay()
        val out = r.feed(
            listOf(
                0.0 to wirelessPress(0x10),
                0.7 to notifyInput(0x20, 0x09),
                2.0 to notifyInput(0x21, 0x0C),
                2.1 to wirelessRelease(0x30, ticks = 0xC8),
            ),
        )
        assertEquals(listOf(P, H, RH), out)
        assertEquals(1, r.paired)
    }

    // ---- fast clicks

    @Test
    fun wirelessDoubleClick() {
        assertEquals(listOf(P, R, P, R), Replay().feed(wirelessClick(0.0, 0xB1, 0xFF) + wirelessClick(0.35, 0xB9, 0x00)))
    }

    @Test
    fun wirelessTripleClickWithReorderedRelease() {
        val out = Replay().feed(wirelessClick(0.0, 0xB1, 0xFF) + wirelessClick(0.25, 0xB9, 0x00) + wirelessClick(0.50, 0xC1, 0x01))
        assertEquals(3, out.count { it == P })
        assertEquals(3, out.count { it == R })
        assertEquals(6, out.size)
    }

    @Test
    fun fiveWirelessClicksInsideCopyWindow() {
        val timeline = (0 until 5).flatMap { wirelessClick(it * 0.6, (0xB1 + 8 * it) and 0xFF, (0xFF + it) and 0xFF) }
        assertEquals(List(5) { listOf(P, R) }.flatten(), Replay().feed(timeline))
    }

    @Test
    fun wiredTripleClick() {
        assertEquals(List(3) { listOf(P, R) }.flatten(), Replay().feed(wiredClick(0.0, 0x03) + wiredClick(0.2, 0x0B) + wiredClick(0.4, 0x13)))
    }

    // ---- frame loss

    private fun isButtonFrame(f: ByteArray) = f[2].toInt() == 0x1E
    private fun isPressed(f: ByteArray) = f[9].toInt() and 0x80 != 0

    @Test
    fun lostWirelessReleaseIsRecoveredFromNotifyInput() {
        val click2 = wirelessClick(5.0, 0xB9, 0x00).filter { !isButtonFrame(it.second) || isPressed(it.second) }
        assertEquals(List(3) { listOf(P, R) }.flatten(), Replay().feed(wirelessClick(0.0, 0xB1, 0xFF) + click2 + wirelessClick(10.0, 0xC1, 0x01)))
    }

    @Test
    fun lostWirelessPressKeepsNextClickIntact() {
        val click2 = wirelessClick(5.0, 0xB9, 0x00).filter { !(isButtonFrame(it.second) && isPressed(it.second)) }
        assertEquals(listOf(P, R, R, P, R), Replay().feed(wirelessClick(0.0, 0xB1, 0xFF) + click2 + wirelessClick(10.0, 0xC1, 0x01)))
    }

    @Test
    fun lostWiredReleaseKeepsNextPress() {
        val click2 = wiredClick(5.0, 0x0B).filter { it.second[9].toInt() != 0x02 }
        assertEquals(listOf(P, R, P, P, R), Replay().feed(wiredClick(0.0, 0x03) + click2 + wiredClick(10.0, 0x13)))
    }

    @Test
    fun lostWiredPressKeepsRelease() {
        val click2 = wiredClick(5.0, 0x0B).filter { it.second[9].toInt() != 0x01 }
        assertEquals(listOf(P, R, R), Replay().feed(wiredClick(0.0, 0x03) + click2))
    }

    // ---- labels and fields

    @Test
    fun buttonEventIndexToLabel() {
        val dec = SwitchEventStreamDecoder()
        val labels = (0 until 4).associateWith { index ->
            dec.decode(frame(0x0803, 0x1D + index, 0x2000 or (0x10 + index), 0x2006, 4, bytes(0x80 or (index shl 3) or 1, 0, 2)), now = 0.0).first[0].button
        }
        assertEquals(mapOf(0 to 4, 1 to 1, 2 to 2, 3 to 3), labels)
    }

    @Test
    fun wiredInputEventFields() {
        val ev = SwitchEventStreamDecoder().decode(wiredInput(0x03, 0x01), packetSeq = 77, now = 0.0).first[0]
        assertEquals(20, ev.unitId)
        assertEquals(1, ev.button)
        assertEquals(SwitchEventSource.NOTIFY_INPUT, ev.source)
        assertEquals(0x01, ev.inputCode)
        assertEquals(1, ev.inputChannel)
        assertEquals(20, (ev.origin shr 8) and 0xFF)
        assertEquals(77L, ev.packetSequence)
    }

    @Test
    fun unknownInputCodeIsExposedAsInputEvent() {
        val ev = SwitchEventStreamDecoder().decode(wiredInput(0x03, 0x77), now = 0.0).first[0]
        assertEquals(SwitchEventType.INPUT_EVENT, ev.type)
        assertEquals(0x77, ev.inputCode)
    }

    @Test
    fun resetForgetsSeenFrames() {
        val dec = SwitchEventStreamDecoder()
        assertEquals(1, dec.decode(wirelessPress(0xB1), now = 0.0).first.size)
        assertEquals(0, dec.decode(wirelessPress(0xB1), now = 0.1).first.size)
        dec.reset()
        assertEquals(1, dec.decode(wirelessPress(0xB1), now = 0.2).first.size)
    }
}
