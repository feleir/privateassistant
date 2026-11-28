package dev.privateassistant.assistant

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * The intent → tool call table shipped with the model as `intents.json`: data, not rules. Adding
 * an intent the model was retrained on means adding a row here; see docs/NLU.md.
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
        /** "lights": the target slot names lights, or, when absent, the target of the previous lights command is used. */
        val target: String? = null,
        /** With no target slot: when the previous command used this tool instead, make this call. */
        @kotlinx.serialization.SerialName("or_last") val orLast: Map<String, Alt> = emptyMap(),
        /** A target that is not a light but is a scene's name activates the scene. */
        @kotlinx.serialization.SerialName("or_scene") val orScene: Boolean = false,
        /** A device kind (core DeviceKind name) the home must have. */
        val needs: String? = null,
        /**
         * Instead of a tool: "undo", "repeat_with_target", "model" (hand to the language model),
         * "nothing" (do nothing and say [reply]), "ask" (ask [reply] back), or a correction of the
         * previous command: "correct_target", "correct_other", "correct_less" (see [CommandPlanner]).
         */
        val special: String? = null,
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
        @kotlinx.serialization.SerialName("as") val kind: String = "text",
        val required: Boolean = false,
        /** Value when the slot is absent. */
        val default: JsonElement? = null,
    )

    @Serializable
    data class Alt(val tool: String, val args: JsonObject = JsonObject(emptyMap()))

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        fun parse(text: String): IntentTable = json.decodeFromString(serializer(), text)
    }
}
