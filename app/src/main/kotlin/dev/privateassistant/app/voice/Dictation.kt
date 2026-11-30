package dev.privateassistant.app.voice

import dev.privateassistant.core.i18n.Say
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The steps of one dictated phrase. On the tablet they are the voice loop's ([VoiceController]: a take recorded as
 * "Teach it your voice" records them, recognised by the same recognisers as a request); a fake in tests.
 */
interface DictationSource {
    /** Readies the microphone for one take with the wake phrase not listened for; false when voice cannot run. */
    fun begin(): Boolean

    /** One take, from now until the speaker pauses or [finish]; null when nothing was said. */
    suspend fun record(): FloatArray?

    /** The second tap: the take ends now with what was said so far. */
    fun finish()

    /** The take ends with nothing (the panel closed). */
    fun cancel()

    /** The text of [audio], recognised on the tablet; null when nothing could be made out. */
    suspend fun recognise(audio: FloatArray): String?

    /** The wake phrase is listened for again. */
    fun end()

    /** Why voice cannot run, in words, when [begin] said so. */
    val problem: String?
}

/** What the mic in What to watch's search field is doing. */
enum class DictationPhase { IDLE, LISTENING, RECOGNISING }

/** How one dictation ended. */
sealed interface Dictated {
    /** What was said, tidied ([Dictation.clean]). */
    data class Text(val text: String) : Dictated

    /** Nothing said, or nothing the recogniser could make out. */
    data object Nothing : Dictated

    /** Voice cannot run (no microphone permission, no models): [problem] says why. */
    data class Unavailable(val problem: String) : Dictated
}

/**
 * Dictation for a search field (What to watch, docs/TV.md): tap the mic, say a title, and the words fill the field. One
 * take with the app's own microphone loop and recognisers, so the audio stays on the tablet as it does for the
 * assistant, and it is never a request: nothing here or in [DictationSource] hands the words to the assistant, says
 * anything or keeps them. While it listens the wake phrase is not listened for (the assistant cannot react to the
 * title), a request under way is cancelled, and the TV is turned down as for a request ([duck]). "Voice off" ([voiceOn]
 * false): the screen hides the mic, and [once] does nothing.
 */
class Dictation(
    source: DictationSource,
    private val voiceOn: () -> Boolean,
    private val duck: (Boolean) -> Unit = {},
) {
    /** The voice loop's steps; replaced by the screenshot tests, which have no microphone. */
    @Volatile
    internal var source: DictationSource = source

    private val _phase = MutableStateFlow(DictationPhase.IDLE)
    val phase: StateFlow<DictationPhase> = _phase.asStateFlow()

    /** Whether the mic is offered: Settings → Voice is on. */
    val available: Boolean get() = voiceOn()

    /** Listens for one phrase and returns its text. Only one at a time; another call while one runs gets [Dictated.Nothing]. */
    suspend fun once(): Dictated {
        if (!voiceOn()) return Dictated.Unavailable(Say.Voice.unavailable())
        if (!_phase.compareAndSet(DictationPhase.IDLE, DictationPhase.LISTENING)) return Dictated.Nothing
        val steps = source
        var ducked = false
        try {
            if (!steps.begin()) return Dictated.Unavailable(steps.problem ?: Say.Voice.unavailable())
            duck(true)
            ducked = true
            val audio = steps.record() ?: return Dictated.Nothing
            _phase.value = DictationPhase.RECOGNISING
            val text = withTimeoutOrNull(RECOGNISE_MILLIS) { steps.recognise(audio) }
            return clean(text)?.let { Dictated.Text(it) } ?: Dictated.Nothing
        } finally {
            steps.end()
            if (ducked) duck(false)
            _phase.value = DictationPhase.IDLE
        }
    }

    /** The second tap on the mic: the take ends now, with what was said. */
    fun finish() {
        if (_phase.value == DictationPhase.LISTENING) source.finish()
    }

    /** The field went away: the take ends with nothing. */
    fun cancel() {
        if (_phase.value == DictationPhase.LISTENING) source.cancel()
    }

    companion object {
        /** Recognising one short phrase takes well under this; a loop that stopped meanwhile never answers. */
        const val RECOGNISE_MILLIS = 15_000L

        /** The words as typed: spaces gathered, the full stop or other mark a recogniser ends a phrase with left off. */
        fun clean(text: String?): String? =
            text?.replace(Regex("\\s+"), " ")?.trim()?.trimEnd('.', '!', '?', ',', ';', ':', '…')?.trim()?.takeIf { it.isNotEmpty() }
    }
}
