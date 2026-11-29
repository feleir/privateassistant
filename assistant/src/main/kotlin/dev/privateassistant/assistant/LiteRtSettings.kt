package dev.privateassistant.assistant

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * What the two LiteRT-LM engines share: the app's `LiteRtLlmEngine` (the command tier) and llmeval's
 * `JvmLiteRtLlmEngine` (the same library on the desktop). Kept here, beside both, so neither carries its own copy;
 * llmeval's EngineSettingsTest checks that the app's engine uses them.
 */
object LiteRtSettings {
    /**
     * The command tier's context window: its FunctionGemma file was converted with a 1,024-token KV cache, which holds
     * the short prompt, a request and its answer (docs/MODEL-PLAN.md, "In the app").
     */
    const val COMMAND_TIER_CONTEXT_TOKENS = 1024

    /** The command tier's longest answer: its answers are a few command lines (2-21 tokens), so this only stops a runaway one. */
    const val COMMAND_TIER_OUTPUT_TOKENS = 128

    /** A tool call's arguments as the library returns them (maps, lists and plain values) turned into JSON. */
    fun toJson(value: Any?): JsonElement = when (value) {
        null -> JsonNull
        is JsonElement -> value
        is Boolean -> JsonPrimitive(value)
        is Number -> JsonPrimitive(value)
        is String -> JsonPrimitive(value)
        is Map<*, *> -> JsonObject(value.entries.associate { (k, v) -> k.toString() to toJson(v) })
        is Iterable<*> -> JsonArray(value.map { toJson(it) })
        is Array<*> -> JsonArray(value.map { toJson(it) })
        else -> JsonPrimitive(value.toString())
    }
}
