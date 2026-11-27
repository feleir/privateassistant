package dev.privateassistant.app.voice

import dev.privateassistant.app.voice.pipeline.WakeSeed
import dev.privateassistant.assistant.Assistant
import dev.privateassistant.assistant.AssistantReply

/**
 * "Listen for a follow-up" (Settings → Voice): once a spoken answer has been said, the microphone reopens for
 * [WINDOW_MS] without the wake phrase while the answer stays on screen. Speech that starts in time is an ordinary
 * request, and its answer opens the window again, up to [MAX_FOLLOW_UPS] times. Silence closes the window
 * quietly; so does a follow-up the models say was not a request ([isRequest]). Whether something was a request
 * is left to the models' own outcome: there are no phrase lists here.
 */
object FollowUp {
    /** How long someone has to start speaking once the answer has been said. Speech already started may run on (up to the usual limit). */
    const val WINDOW_MS = 7_000L

    /** A pause after the tablet stops talking, so the room's echo of its own voice is not heard as a follow-up. */
    const val ECHO_MS = 300L

    /** Follow-up windows in one conversation; the wake phrase or a tap starts a new one. */
    const val MAX_FOLLOW_UPS = 4

    /**
     * False when the models found nothing to do: the command model's or the language model's "nothing"
     * ([AssistantReply.Outcome.DECLINED], e.g. "no thanks", or talk not meant for the tablet), no model to hand the
     * sentence to ([AssistantReply.Route.UNAVAILABLE]), or a model answer that made no sense
     * ([Assistant.DIDNT_UNDERSTAND], the assistant's own reply for it). A question back counts as a request.
     */
    fun isRequest(reply: AssistantReply): Boolean =
        reply.outcome != AssistantReply.Outcome.DECLINED &&
            reply.route != AssistantReply.Route.UNAVAILABLE &&
            reply.text != Assistant.DIDNT_UNDERSTAND

    sealed interface Heard {
        /** Nothing usable was said: the window closes quietly. */
        data object Nothing : Heard

        /** Only the wake phrase: listening goes on as after any wake phrase, for the request still to come. */
        data object WakeOnly : Heard

        /** A request; [woke] when it was said after the wake phrase, so it was addressed to the tablet. */
        data class Request(val text: String, val woke: Boolean) : Heard
    }

    /** What a transcript heard in the window is. The wake phrase said again is removed, as after a wake. */
    fun read(transcript: String, wakePhrase: String): Heard {
        val raw = transcript.trim()
        if (raw.isEmpty()) return Heard.Nothing
        val text = WakeSeed.strip(raw, wakePhrase)
        if (text.isBlank()) return Heard.WakeOnly
        return Heard.Request(text, woke = text != raw)
    }
}

/**
 * One spoken conversation: from a request after the wake phrase (or a tap) through its follow-ups. Called from
 * the microphone thread and from the controller's coroutines, so every method is synchronised.
 */
class Conversation(private val maxFollowUps: Int = FollowUp.MAX_FOLLOW_UPS) {
    /** A spoken request is being handled with follow-ups switched on: the TV stays turned down until it ends. */
    private var engaged = false

    /** The request in hand was said in a follow-up window, without the wake phrase. */
    private var followUpTurn = false
    private var windows = 0

    /** Listening began after the wake phrase or a tap: a new conversation. */
    @Synchronized
    fun begin(enabled: Boolean) {
        engaged = enabled
        followUpTurn = false
        windows = 0
    }

    /**
     * Whether the microphone reopens once [reply] has been said; null is a request that failed. An acknowledgement
     * ("thanks", the models' [AssistantReply.Outcome.REPLIED]) is answered and ends the conversation.
     */
    @Synchronized
    fun opensWindow(spoken: Boolean, reply: AssistantReply?): Boolean =
        engaged && spoken && reply != null && !endsQuietly(reply) && reply.outcome != AssistantReply.Outcome.REPLIED && windows < maxFollowUps

    @Synchronized
    fun openWindow() {
        windows++
    }

    /** Something was said in the window; with the wake phrase ([woke]) it is as if it began a request. */
    @Synchronized
    fun heard(woke: Boolean) {
        followUpTurn = !woke
    }

    /** A follow-up the models found nothing to do for: nothing is said or shown, and the conversation ends. */
    @Synchronized
    fun endsQuietly(reply: AssistantReply): Boolean = followUpTurn && !FollowUp.isRequest(reply)

    /** Back to waiting for the wake phrase (cancelled, typed, timed out, failed, or simply finished). */
    @Synchronized
    fun end() {
        engaged = false
        followUpTurn = false
        windows = 0
    }

    /**
     * Whether the listening hook (a playing TV muted) is on in [phase]: while listening, and in a conversation
     * also while it works on and says the answer, so the TV is not unmuted between turns or heard as a follow-up.
     */
    @Synchronized
    fun hookOn(phase: VoicePhase): Boolean =
        phase == VoicePhase.LISTENING || (engaged && (phase == VoicePhase.THINKING || phase == VoicePhase.SPEAKING))
}
