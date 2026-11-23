package dev.privateassistant.casambi

enum class SwitchEventType {
    BUTTON_PRESS,
    BUTTON_RELEASE,
    BUTTON_HOLD,
    BUTTON_RELEASE_AFTER_HOLD,

    /** A NotifyInput frame with an input code this module does not know. */
    INPUT_EVENT,
}

enum class SwitchEventSource {
    /** `ButtonEvent` invocation emitted by the (wireless) switch itself. */
    BUTTON_EVENT,

    /** `NotifyInput` invocation emitted by a mains powered unit. */
    NOTIFY_INPUT,
}

/**
 * A button / input event of a switch unit (Evolution only).
 *
 * @property unitId id of the switch unit.
 * @property button best-effort button number as shown in the Casambi app (1..4 on 4-gang switches).
 * @property buttonIndex raw event index 0..7 from the opcode.
 * @property pressDurationMs press duration carried by ButtonEvent release frames, otherwise `null`.
 * @property inputCode raw NotifyInput code (0x01 press, 0x02 release, 0x09 hold, 0x0c release after hold).
 * @property packetSequence the device's 32-bit packet counter of the packet that carried the frame.
 * @property eventId identifies the underlying invocation; identical for mesh re-flood copies.
 */
data class SwitchEvent(
    val unitId: Int,
    val button: Int,
    val buttonIndex: Int,
    val type: SwitchEventType,
    val source: SwitchEventSource,
    val held: Boolean,
    val pressDurationMs: Int?,
    val inputCode: Int?,
    val inputChannel: Int?,
    val inputValue16: Int?,
    val opcode: Int,
    val origin: Int,
    val target: Int,
    val age: Int,
    val invocationFlags: Int,
    val packetSequence: Long?,
    val eventId: String,
)

internal class SwitchDecoderStats(
    var framesTotal: Int = 0,
    var framesButton: Int = 0,
    var framesInput: Int = 0,
    var framesIgnored: Int = 0,
    var eventsEmitted: Int = 0,
    var suppressedCopies: Int = 0,
    var suppressedPaired: Int = 0,
)

/**
 * Decodes decrypted type-7 payloads into switch events. Port of `SwitchEventStreamDecoder`:
 *
 * 1. mesh re-flood copies are dropped, keyed by `(origin, opcode, target, payload)`;
 * 2. one physical press/release reported both as ButtonEvent and as NotifyInput is emitted once
 *    (first source wins, the mirror from the other source inside [PAIR_WINDOW_S] is consumed).
 *
 * @param clock monotonic seconds.
 */
internal class SwitchEventStreamDecoder(private val clock: () -> Double = { System.nanoTime() / 1e9 }) {
    private data class SeenKey(val origin: Int, val opcode: Int, val target: Int, val payloadHex: String)
    private data class PendingKey(val unitId: Int, val index: Int, val release: Boolean, val source: SwitchEventSource)

    private val seen = HashMap<SeenKey, Double>()
    private val pending = HashMap<PendingKey, ArrayDeque<Double>>()

    @Synchronized
    fun reset() {
        seen.clear()
        pending.clear()
    }

    @Synchronized
    fun decode(data: ByteArray, packetSeq: Long? = null, now: Double? = null): Pair<List<SwitchEvent>, SwitchDecoderStats> {
        val t = now ?: clock()
        expire(t)
        val frames = parseInvocationStream(data)
        val stats = SwitchDecoderStats(framesTotal = frames.size)
        val events = ArrayList<SwitchEvent>()
        for (frame in frames) {
            val ev = decodeFrame(frame, t, packetSeq, stats) ?: continue
            events.add(ev)
            stats.eventsEmitted += 1
        }
        return events to stats
    }

    private fun expire(now: Double) {
        seen.entries.removeAll { now > it.value }
        val it = pending.entries.iterator()
        while (it.hasNext()) {
            val times = it.next().value
            while (times.isNotEmpty() && now - times.first() > PAIR_WINDOW_S) times.removeFirst()
            if (times.isEmpty()) it.remove()
        }
    }

    private fun isCopy(frame: InvocationFrame, now: Double): Boolean {
        val key = SeenKey(frame.origin, frame.opcode, frame.target, frame.payload.toHex())
        if (seen.containsKey(key)) return true
        seen[key] = now + maxOf(COPY_WINDOW_S, ((frame.flags ushr 11) and 15).toDouble())
        return false
    }

    /** `true` if this press/release should be emitted; `false` if the other source already reported it. */
    private fun claim(unitId: Int, index: Int, release: Boolean, source: SwitchEventSource, now: Double): Boolean {
        val other = if (source == SwitchEventSource.BUTTON_EVENT) SwitchEventSource.NOTIFY_INPUT else SwitchEventSource.BUTTON_EVENT
        val otherKey = PendingKey(unitId, index, release, other)
        val waiting = pending[otherKey]
        if (!waiting.isNullOrEmpty()) {
            waiting.removeFirst()
            if (waiting.isEmpty()) pending.remove(otherKey)
            return false
        }
        pending.getOrPut(PendingKey(unitId, index, release, source)) { ArrayDeque() }.addLast(now)
        return true
    }

    private fun decodeFrame(frame: InvocationFrame, now: Double, packetSeq: Long?, stats: SwitchDecoderStats): SwitchEvent? {
        val targetType = frame.target and 0xFF
        if (targetType == TARGET_TYPE_BUTTON && frame.opcode in BUTTON_EVENT_MIN..BUTTON_EVENT_MAX && frame.payload.size >= 3) {
            stats.framesButton += 1
            return decodeButton(frame, now, packetSeq, stats)
        }
        if (targetType == TARGET_TYPE_INPUT && frame.opcode in INPUT_EVENT_MIN..INPUT_EVENT_MAX && frame.payload.size >= 2) {
            stats.framesInput += 1
            return decodeInput(frame, now, packetSeq, stats)
        }
        stats.framesIgnored += 1
        return null
    }

    private fun decodeButton(frame: InvocationFrame, now: Double, packetSeq: Long?, stats: SwitchDecoderStats): SwitchEvent? {
        val unitId = (frame.target ushr 8) and 0xFF
        val index = frame.opcode - BUTTON_EVENT_MIN
        val b0 = frame.payload[0].toInt() and 0xFF
        val pressed = b0 and 0x80 != 0
        val durationMs: Int? =
            if (!pressed) (((frame.payload[1].toInt() and 0xFF) shl 8) or (frame.payload[2].toInt() and 0xFF)) * 10 else null

        if (isCopy(frame, now)) {
            stats.suppressedCopies += 1
            return null
        }
        if (!claim(unitId, index, !pressed, SwitchEventSource.BUTTON_EVENT, now)) {
            stats.suppressedPaired += 1
            return null
        }
        val held = !pressed && durationMs != null && durationMs >= LONG_PRESS_MS
        val type = when {
            pressed -> SwitchEventType.BUTTON_PRESS
            held -> SwitchEventType.BUTTON_RELEASE_AFTER_HOLD
            else -> SwitchEventType.BUTTON_RELEASE
        }
        return event(frame, unitId, index, type, SwitchEventSource.BUTTON_EVENT, held, durationMs, null, null, null, packetSeq)
    }

    private fun decodeInput(frame: InvocationFrame, now: Double, packetSeq: Long?, stats: SwitchDecoderStats): SwitchEvent? {
        val unitId = (frame.target ushr 8) and 0xFF
        val index = frame.opcode - INPUT_EVENT_MIN
        val code = frame.payload[0].toInt() and 0xFF
        val b1 = frame.payload[1].toInt() and 0xFF
        val value16: Int? =
            if (frame.payload.size >= 4) (frame.payload[2].toInt() and 0xFF) or ((frame.payload[3].toInt() and 0xFF) shl 8) else null

        if (isCopy(frame, now)) {
            stats.suppressedCopies += 1
            return null
        }
        var held = false
        val release: Boolean? // null: not a press/release, no pairing
        val type: SwitchEventType
        when (code) {
            INPUT_CODE_PRESS -> { release = false; type = SwitchEventType.BUTTON_PRESS }
            INPUT_CODE_RELEASE -> { release = true; type = SwitchEventType.BUTTON_RELEASE }
            INPUT_CODE_RELEASE_AFTER_HOLD -> { release = true; type = SwitchEventType.BUTTON_RELEASE_AFTER_HOLD; held = true }
            INPUT_CODE_HOLD -> { release = null; type = SwitchEventType.BUTTON_HOLD; held = true }
            else -> { release = null; type = SwitchEventType.INPUT_EVENT }
        }
        if (release != null && !claim(unitId, index, release, SwitchEventSource.NOTIFY_INPUT, now)) {
            stats.suppressedPaired += 1
            return null
        }
        return event(frame, unitId, index, type, SwitchEventSource.NOTIFY_INPUT, held, null, code, b1 and 0x07, value16, packetSeq)
    }

    private fun event(
        frame: InvocationFrame, unitId: Int, index: Int, type: SwitchEventType, source: SwitchEventSource,
        held: Boolean, durationMs: Int?, inputCode: Int?, inputChannel: Int?, inputValue16: Int?, packetSeq: Long?,
    ) = SwitchEvent(
        unitId = unitId,
        button = guessButtonLabel4Gang(index),
        buttonIndex = index,
        type = type,
        source = source,
        held = held,
        pressDurationMs = durationMs,
        inputCode = inputCode,
        inputChannel = inputChannel,
        inputValue16 = inputValue16,
        opcode = frame.opcode,
        origin = frame.origin,
        target = frame.target,
        age = frame.age,
        invocationFlags = frame.flags,
        packetSequence = packetSeq,
        eventId = "invoke:%04x:%02x:%04x:%s".format(frame.origin, frame.opcode, frame.target, frame.payload.toHex()),
    )

    companion object {
        const val BUTTON_EVENT_MIN = 29
        const val BUTTON_EVENT_MAX = 36
        const val INPUT_EVENT_MIN = 64
        const val INPUT_EVENT_MAX = 71
        const val TARGET_TYPE_BUTTON = 0x06
        const val TARGET_TYPE_INPUT = 0x12
        const val INPUT_CODE_PRESS = 0x01
        const val INPUT_CODE_RELEASE = 0x02
        const val INPUT_CODE_HOLD = 0x09
        const val INPUT_CODE_RELEASE_AFTER_HOLD = 0x0C
        const val COPY_WINDOW_S = 3.0
        const val PAIR_WINDOW_S = 3.0
        const val LONG_PRESS_MS = 500

        /** ButtonEvent1..3 -> label 1..3, ButtonEvent0 -> label 4 (observed on 4-gang switches). */
        fun guessButtonLabel4Gang(index: Int): Int = if (index in 0..3) ((index + 3) % 4) + 1 else index
    }
}
