package dev.privateassistant.app.voice

import dev.privateassistant.app.voice.pipeline.WakeSeed
import dev.privateassistant.assistant.Hypothesis

/**
 * What the microphone loop does with what the recogniser made of an utterance ([of]): heard in a follow-up window
 * ([FollowUp.read]), or after the wake phrase or a tap. Only the decision; the loop logs it and acts on it. Plain Kotlin,
 * so the follow-up and wake-phrase rules are tested without a microphone (HeardTurnTest).
 */
sealed interface HeardTurn {
    /** In a follow-up window, background noise or nothing the recogniser could make out: the window closes quietly. */
    data object CloseWindow : HeardTurn

    /** In a follow-up window, only the wake phrase: an ordinary new request, with its tone. */
    data object ListenForRequest : HeardTurn

    /** Listening began with the wake phrase's audio and only the wake phrase was caught: it goes on for the command. */
    data object ResumeListening : HeardTurn

    /** After the wake phrase or a tap, nothing the recogniser could make out: the mishearing notice, and one more try. */
    data object Misheard : HeardTurn

    /**
     * A request said in a follow-up window: [candidates] are the alternatives with the wake phrase removed, best first.
     * [woke]: it was said after the wake phrase, so it begins a conversation and was addressed to the tablet.
     */
    data class FollowUpRequest(val candidates: List<Hypothesis>, val woke: Boolean) : HeardTurn

    /** A request after the wake phrase or a tap: [candidates] best first, the wake phrase removed when it was heard. */
    data class Request(val candidates: List<Hypothesis>) : HeardTurn

    companion object {
        /**
         * [raw] is the recogniser's best text and [alternatives] all of them, best first; [inWindow] when it was heard in
         * a follow-up window; [wakeSeeded] when listening began with the wake phrase's own audio, so the transcript
         * starts with the phrase.
         */
        fun of(raw: String, alternatives: List<Hypothesis>, wakePhrase: String, inWindow: Boolean, wakeSeeded: Boolean): HeardTurn {
            if (inWindow) {
                return when (val heard = FollowUp.read(raw, wakePhrase)) {
                    FollowUp.Heard.Nothing -> CloseWindow
                    FollowUp.Heard.WakeOnly -> ListenForRequest
                    // Each alternative with the wake phrase removed, as the top was.
                    is FollowUp.Heard.Request -> FollowUpRequest(Alternatives.requests(alternatives) { WakeSeed.strip(it, wakePhrase) }, woke = heard.woke)
                }
            }
            val text = if (wakeSeeded) WakeSeed.strip(raw, wakePhrase) else raw
            if (wakeSeeded && raw.isNotBlank() && text.isBlank()) return ResumeListening
            if (text.isBlank()) return Misheard
            return Request(Alternatives.requests(alternatives) { if (wakeSeeded) WakeSeed.strip(it, wakePhrase) else it })
        }
    }
}
