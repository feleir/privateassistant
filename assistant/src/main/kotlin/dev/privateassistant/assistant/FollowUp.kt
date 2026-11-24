package dev.privateassistant.assistant

import dev.privateassistant.core.Device
import dev.privateassistant.core.EntityResolver
import dev.privateassistant.core.HomeConfig
import dev.privateassistant.core.LightsTool
import dev.privateassistant.core.ToolCall
import dev.privateassistant.core.TvTool
import dev.privateassistant.core.jsonArgs
import dev.privateassistant.core.str
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Short commands that only make sense right after another one: "turn it off", "a bit brighter",
 * "and the bedroom?", "undo".
 *
 * Like [FastPath] it never guesses: each pattern is a whole sentence that means nothing on its own,
 * and anything else returns null. Without a recent command ([last] is null) only "undo" is
 * recognised, so the assistant can say there is nothing to undo.
 */
class FollowUp(config: HomeConfig = HomeConfig()) {
    private val resolver = EntityResolver(config)

    sealed interface Intent {
        /** Run this call; it is the last one adjusted to the new sentence. */
        data class Repeat(val call: ToolCall) : Intent

        /** Put the devices back the way they were before the last command. */
        data object Undo : Intent
    }

    /** [last] is the most recent light or TV command still in context, or null. */
    fun parse(utterance: String, last: ToolCall?, devices: List<Device>): Intent? {
        val text = FastPath.clean(utterance)
        if (text.isEmpty()) return null
        if (UNDO.matches(text)) return Intent.Undo
        last ?: return null
        val lights = last.name == LightsTool.NAME
        val tv = last.name == TvTool.NAME
        if (!lights && !tv) return null

        // "turn it off", "switch them on", "turn off those", and a bare "off" after a lights command.
        val onOff = PRONOUN_ON_OFF.matchEntire(text)?.groupValues?.get(1)
            ?: PRONOUN_ON_OFF_FIRST.matchEntire(text)?.groupValues?.get(1)
            ?: BARE_ON_OFF.matchEntire(text)?.groupValues?.get(1)?.takeIf { lights }
        if (onOff != null) {
            val action = if (onOff == "on") "on" else "off"
            return Intent.Repeat(
                if (lights) ToolCall(LightsTool.NAME, jsonArgs("target" to target(last), "action" to action))
                else ToolCall(TvTool.NAME, jsonArgs("action" to action)),
            )
        }
        if (!lights) return null

        // "a bit brighter", "dimmer", "make them darker", "dim it a little"
        RELATIVE.matchEntire(text)?.let { m ->
            val change = size(m.groupValues[1]) * if (m.groupValues[2] in DOWN_WORDS) -1 else 1
            return Intent.Repeat(ToolCall(LightsTool.NAME, jsonArgs("target" to target(last), "brightness_change" to change)))
        }
        RELATIVE_VERB.matchEntire(text)?.let { m ->
            val change = size(m.groupValues[2]) * if (m.groupValues[1] == "brighten") 1 else -1
            return Intent.Repeat(ToolCall(LightsTool.NAME, jsonArgs("target" to target(last), "brightness_change" to change)))
        }

        // "and the bedroom?", "the bedroom too", "what about the hall": same action, new place.
        val place = (NEW_TARGET_FIRST.matchEntire(text) ?: NEW_TARGET_LAST.matchEntire(text))?.groupValues?.get(1)?.trim()
        if (!place.isNullOrEmpty() && !resolver.isTvPhrase(place) && EntityResolver.normalize(place).isNotEmpty()) {
            resolver.resolveLights(place, devices) ?: return null
            val args = last.args.toMutableMap()
            args["target"] = JsonPrimitive(place)
            return Intent.Repeat(ToolCall(LightsTool.NAME, JsonObject(args)))
        }
        return null
    }

    private fun target(last: ToolCall) = last.args.str("target") ?: "all"

    private fun size(amount: String) = when {
        "lot" in amount || "much" in amount || "way" in amount -> 40
        "bit" in amount || "little" in amount || "slightly" in amount || "tad" in amount -> 10
        else -> 25
    }

    companion object {
        private const val THEM = "(?:it|them|those|that|these|they)"
        private const val THEM_BACK = "(?:it|them|those|that|these|they|the lights?|the lamps?|everything)"
        private val UNDO = Regex(
            "(?:undo|revert|reverse)(?: (?:that|it|this|the last (?:one|thing|change)))?" +
                "|(?:put|change|set|turn|switch) $THEM_BACK back(?: (?:the way (?:it|they) w(?:as|ere)|how (?:it|they) w(?:as|ere)|to how (?:it|they) w(?:as|ere)|as (?:it|they) w(?:as|ere)))?" +
                "|put (?:it|them|everything) back|go back to how it was|as you were",
        )
        private val PRONOUN_ON_OFF = Regex("(?:(?:turn|switch|put|power) )?(?:it|them|those|that|these) (?:back )?(on|off)(?: again)?")
        private val PRONOUN_ON_OFF_FIRST = Regex("(?:turn|switch|power) (?:back )?(on|off) (?:it|them|those|that|these)(?: again)?")
        private val BARE_ON_OFF = Regex("(?:and )?(?:back )?(on|off)(?: again)?")
        private const val AMOUNT = "((?:a (?:little )?bit|a little|a tad|slightly|a lot|much|way|bit|even|little)?)"
        private val RELATIVE = Regex("(?:(?:make|turn|set|go) )?(?:$THEM )?$AMOUNT ?(brighter|dimmer|darker|lighter)(?: still| again| please)?")
        private val RELATIVE_VERB = Regex("(dim|brighten|darken)(?: $THEM)?(?: up| down)? ?$AMOUNT(?: more)?")
        private val DOWN_WORDS = setOf("dimmer", "darker")
        private val NEW_TARGET_FIRST = Regex("(?:and|also|and also|and now|what about|how about|same for|same in|same with|now) (?:in )?(.+?)(?: too| as well| also)?")
        private val NEW_TARGET_LAST = Regex("(.+?) (?:too|as well)")
    }
}
