package dev.privateassistant.app.voice.wake

import dev.privateassistant.app.voice.CuedRecorder
import dev.privateassistant.core.i18n.Say

/**
 * Teaching from where you stand: [TeachFlow]'s steps as [CuedRecorder]'s script. Each recording goes to
 * [TeachFlow.record] exactly as a tap's take does, with the same checks (nothing heard, far longer than the phrase, a
 * negative heard as the phrase, by [heardAsPhrase]); so scoring gets the same `takes()` and `others()` either way. Only
 * the words change for nothing heard: from across the room, "a little louder" helps more than "say it again".
 */
class CuedTeachScript(
    private val flow: TeachFlow,
    /** The wake model as a recogniser, for the clips meant to be anything but the phrase (WakeTraining.heardAsPhrase). */
    private val heardAsPhrase: suspend (FloatArray) -> Boolean,
) : CuedRecorder.Script {
    override val hasNext: Boolean get() = !flow.done

    override suspend fun take(audio: FloatArray?): String? {
        if (audio == null) return flow.record(null)?.let { Say.Teach.nothingHeardAway() }
        return flow.record(audio, flow.wantsOtherThanPhrase && heardAsPhrase(audio))
    }

    override fun giveUp() = flow.giveUp()
}
