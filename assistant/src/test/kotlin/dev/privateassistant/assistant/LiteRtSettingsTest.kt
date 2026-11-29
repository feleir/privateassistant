package dev.privateassistant.assistant

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals

class LiteRtSettingsTest {
    @Test
    fun toolCallArgumentsBecomeJson() {
        val args = mapOf(
            "target" to "Hall", "level" to 40, "on" to true, "none" to null,
            "names" to listOf("a", 1), "pair" to arrayOf<Any>(2.5, "b"), "other" to 'x',
        )
        assertEquals(
            JsonObject(
                mapOf(
                    "target" to JsonPrimitive("Hall"), "level" to JsonPrimitive(40), "on" to JsonPrimitive(true), "none" to JsonNull,
                    "names" to JsonArray(listOf(JsonPrimitive("a"), JsonPrimitive(1))),
                    "pair" to JsonArray(listOf(JsonPrimitive(2.5), JsonPrimitive("b"))), "other" to JsonPrimitive("x"),
                ),
            ),
            LiteRtSettings.toJson(args),
        )
    }
}
