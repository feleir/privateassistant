package dev.privateassistant.app.voice.pipeline

/**
 * When the voice loop's microphone records, from what the loop is doing this time round. The loop passes its phase as
 * flags (the phase type lives in the app); "primed" is an answer just said whose follow-up window is about to open
 * ([PreRoll]). Plain functions, so the rule is tested without a microphone (MicNeedTest).
 */
object MicNeed {
    /**
     * Whether the barge-in listeners hear this chunk ([Interruption]): the tablet is talking, no follow-up window is being
     * primed, nothing is being taught, and "Let me interrupt it" wants the microphone while it talks ([interruptWants],
     * from [Interruption.micNeeded]).
     */
    fun bargeIn(speaking: Boolean, primed: Boolean, teaching: Boolean, interruptWants: Boolean): Boolean =
        speaking && !primed && !teaching && interruptWants

    /**
     * Whether the microphone records: while listening; while waiting for the wake phrase when it is on ([wakeOn]) or
     * while teaching; once an answer has been said and its follow-up window is about to open ([primed]); and for
     * [bargeIn].
     */
    fun records(
        listening: Boolean,
        idle: Boolean,
        speaking: Boolean,
        primed: Boolean,
        wakeOn: Boolean,
        teaching: Boolean,
        bargeIn: Boolean,
    ): Boolean = listening || (idle && (wakeOn || teaching)) || (speaking && primed) || bargeIn
}
