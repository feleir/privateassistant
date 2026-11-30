package dev.privateassistant.app.voice

import dev.privateassistant.app.watch.WatchVoice
import dev.privateassistant.assistant.AssistantReply
import dev.privateassistant.core.AlarmTool
import dev.privateassistant.core.ListTool
import dev.privateassistant.core.LightsTool
import dev.privateassistant.core.ReminderTool
import dev.privateassistant.core.RunRoutineTool
import dev.privateassistant.core.SceneTool
import dev.privateassistant.core.TimerTool
import dev.privateassistant.core.TvAppTool
import dev.privateassistant.core.TvTool
import dev.privateassistant.core.str

/**
 * What a request changed, when it changed something: the screen confirms an action ("Kitchen off" with the
 * room's bulb) differently from an answer ("It's ten past six"). Taken from the tool calls the assistant made,
 * so nothing is guessed from the spoken words. Null for answers, questions back and anything that failed.
 */
data class VoiceDone(
    val kind: Kind,
    /** The light, room or scene named ("kitchen", "all"), when there is one. */
    val target: String? = null,
    /** For lights: on or off; null when only the level or colour changed. */
    val on: Boolean? = null,
) {
    enum class Kind { LIGHTS, SCENE, TIMER, ALARM, REMINDER, LIST, TV, ROUTINE }

    companion object {
        fun of(reply: AssistantReply): VoiceDone? {
            if (reply.outcome != AssistantReply.Outcome.DONE || reply.actions.isEmpty()) return null
            if (reply.actions.any { (_, result) -> !result.ok }) return null
            // The first change is the one the request was about; a status check alongside it does not matter.
            for ((call, _) in reply.actions) {
                val action = call.args.str("action")?.lowercase()
                val done = when (call.name) {
                    LightsTool.NAME -> VoiceDone(Kind.LIGHTS, call.args.str("target"), when (action) { "on" -> true; "off" -> false; else -> null })
                    SceneTool.NAME -> VoiceDone(Kind.SCENE, call.args.str("name") ?: call.args.str("scene"))
                    TimerTool.NAME -> if (action == "status") null else VoiceDone(Kind.TIMER, on = action != "cancel")
                    AlarmTool.NAME -> if (action == "list") null else VoiceDone(Kind.ALARM, on = action != "cancel" && action != "cancel_all")
                    ReminderTool.NAME -> if (action == "list") null else VoiceDone(Kind.REMINDER, on = action != "cancel" && action != "cancel_all")
                    ListTool.NAME -> if (action == "read") null else VoiceDone(Kind.LIST)
                    TvTool.NAME, TvAppTool.NAME, WatchVoice.PLAY_ACTION -> VoiceDone(Kind.TV, on = when (action) { "on" -> true; "off" -> false; else -> null })
                    RunRoutineTool.NAME -> VoiceDone(Kind.ROUTINE, call.args.str("name"))
                    else -> null
                }
                if (done != null) return done
            }
            return null
        }
    }
}
