package dev.privateassistant.assistant

import dev.privateassistant.core.DeviceKind
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * The intent → tool call table shipped with the model as `intents.json`: data, not rules. Adding
 * an intent the model was retrained on means adding a row here; see docs/NLU.md.
 *
 * [parse] is strict about values: a `special`, `target` or `needs` this app does not know fails the whole table
 * (an unknown key is still ignored), so a table written for a newer app is not half-read.
 */
@Serializable
data class IntentTable(
    /** Readings less confident than this go to the language model. */
    val threshold: Float,
    val intents: Map<String, Row>,
) {
    @Serializable
    data class Row(
        /** Tool to call; the row is skipped (the sentence goes to the language model) if the app has no such tool. */
        val tool: String? = null,
        /** Fixed arguments. */
        val args: JsonObject = JsonObject(emptyMap()),
        /** Slot name → how it fills an argument. A slot the model found that is not listed here sends the sentence to the language model. */
        val slots: Map<String, SlotRule> = emptyMap(),
        /** [TargetKind.LIGHTS]: the target slot names lights, or, when absent, the target of the previous lights command is used. */
        val target: TargetKind? = null,
        /** With no target slot: when the previous command used this tool instead, make this call. */
        @SerialName("or_last") val orLast: Map<String, Alt> = emptyMap(),
        /** A target that is not a light but is a scene's name activates the scene. */
        @SerialName("or_scene") val orScene: Boolean = false,
        /** A device kind the home must have, by its [DeviceKind] name (`"TV"`). */
        val needs: DeviceKind? = null,
        /** Instead of a tool: see [Special]. */
        val special: Special? = null,
        /**
         * What to say for "nothing" and "ask": a key of the replies catalogue (`planner.decline`, in
         * `lang/<tag>/replies.properties`), so it is said in the household's language ([CommandPlanner.spoken]).
         */
        val reply: String? = null,
    )

    @Serializable
    data class SlotRule(
        /** Argument the converted value goes into; null for slots that are accepted but not used. */
        val arg: String? = null,
        /** Converter name, see [CommandPlanner.convert]. */
        @SerialName("as") val kind: String = "text",
        val required: Boolean = false,
        /** Value when the slot is absent. */
        val default: JsonElement? = null,
    )

    /** What a row's `target` names. */
    @Serializable
    enum class TargetKind {
        @SerialName("lights") LIGHTS,
    }

    /** A row's `special`: what it does instead of a tool call (see [CommandPlanner]). */
    @Serializable
    enum class Special {
        /** Put back what the previous command changed. */
        @SerialName("undo") UNDO,

        /** "And the bedroom?": the previous lights call again, with the new target. */
        @SerialName("repeat_with_target") REPEAT_WITH_TARGET,

        /** Hand the sentence to the language model. */
        @SerialName("model") MODEL,

        /** Do nothing and say the row's `reply`. */
        @SerialName("nothing") NOTHING,

        /** Ask the row's `reply` back. */
        @SerialName("ask") ASK,

        /** "I meant the bedroom": undo the previous command, then repeat it with the new target. */
        @SerialName("correct_target") CORRECT_TARGET,

        /** "No, the other one": undo the previous command and ask which one. */
        @SerialName("correct_other") CORRECT_OTHER,

        /** "Not that much": take back half the previous brightness change. */
        @SerialName("correct_less") CORRECT_LESS,
    }

    @Serializable
    data class Alt(val tool: String, val args: JsonObject = JsonObject(emptyMap()))

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        fun parse(text: String): IntentTable = json.decodeFromString(serializer(), text)
    }
}
