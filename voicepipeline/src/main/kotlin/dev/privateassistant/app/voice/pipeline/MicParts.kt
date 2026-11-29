package dev.privateassistant.app.voice.pipeline

import java.util.EnumMap

/**
 * What the voice loop's microphone thread holds, let go of in one fixed order ([Part]'s) whatever was opened, in
 * whatever order, and whatever failed: each release is tried on its own, so one that throws never keeps the rest held.
 * The app's MicResources opens the parts; this keeps the order, plain Kotlin so it is tested (MicPartsTest).
 */
class MicParts : AutoCloseable {
    /** In the order they are let go of. */
    enum class Part {
        /** Android's callback for another app silencing the microphone: unregistered first. */
        SILENCE_WATCH,

        /** The recorder stopped, */
        RECORDING,

        /** then released. */
        RECORDER,

        /** The wake phrase spotter. */
        WAKE,

        /** The stricter spotter for interrupting by the wake phrase, unhooked from [BargeIn] first ([WakeSpotterHook]). */
        STRICT_WAKE,

        /** The voice detector for interrupting by speaking, unhooked first ([SpeechSegmenterHook]). */
        SPEECH_OVER,

        /** The voice detector for listening. */
        VAD,

        /** The offline recogniser. */
        RECOGNISER,
    }

    private val held = EnumMap<Part, () -> Unit>(Part::class.java)

    /** [value] is held as [part] until [release] or [close], which call [let] with it. */
    fun <T> hold(part: Part, value: T, let: (T) -> Unit): T {
        held[part] = { let(value) }
        return value
    }

    fun holds(part: Part): Boolean = part in held

    /** Lets go of [part] now, if it is held. */
    fun release(part: Part) {
        val let = held.remove(part) ?: return
        runCatching { let() }
    }

    override fun close() {
        for (part in Part.entries) release(part)
    }
}

/**
 * The stricter wake spotter as [BargeIn] is made with it: the loop attaches the detector it makes the first time one is
 * needed, and detaches it before releasing it. Read on the microphone thread; a newer loop may attach its own.
 */
class WakeSpotterHook : WakeSpotter {
    @Volatile var detector: WakeSpotter? = null
        private set

    fun attach(d: WakeSpotter) {
        detector = d
    }

    /** Lets go of [d], unless another detector has been attached since. */
    fun detach(d: WakeSpotter) {
        if (detector === d) detector = null
    }

    override fun accept(samples: FloatArray): WakeHit? = detector?.accept(samples)

    override fun reset() {
        detector?.reset()
    }
}

/** The voice detector for interrupting by speaking as [BargeIn] is made with it; as [WakeSpotterHook]. */
class SpeechSegmenterHook : SpeechSegmenter {
    @Volatile var detector: SpeechSegmenter? = null
        private set

    fun attach(d: SpeechSegmenter) {
        detector = d
    }

    /** Lets go of [d], unless another detector has been attached since. */
    fun detach(d: SpeechSegmenter) {
        if (detector === d) detector = null
    }

    override fun accept(samples: FloatArray) {
        detector?.accept(samples)
    }

    override fun flush() {
        detector?.flush()
    }

    override val speaking: Boolean get() = detector?.speaking == true

    override fun drain(): List<IntRange> = detector?.drain() ?: emptyList()

    override fun reset() {
        detector?.reset()
    }
}
