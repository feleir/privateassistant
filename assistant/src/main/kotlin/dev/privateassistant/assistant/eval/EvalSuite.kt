package dev.privateassistant.assistant.eval

import dev.privateassistant.core.Device
import dev.privateassistant.core.DeviceKind
import dev.privateassistant.core.ToolCall
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.random.Random

/** One line of `eval/templates.json`. `{room}`, `{light}`, `{group}` and `{scene}` are filled from the real home. */
@Serializable
data class EvalTemplate(
    val category: String,
    val say: String,
    /** Acceptable outcomes; each is a list of tool calls. Any one matching is a pass. */
    val expect: List<List<TemplateCall>> = emptyList(),
    /** True when the right behaviour is to change nothing. */
    val expectNothing: Boolean = false,
)

@Serializable
data class TemplateCall(val tool: String, val args: JsonObject = JsonObject(emptyMap()))

data class EvalCase(
    val category: String,
    val utterance: String,
    val acceptable: List<List<ToolCall>>,
    val expectNothing: Boolean,
)

object EvalSuite {
    private val json = Json { ignoreUnknownKeys = true }
    private val PLACEHOLDER = Regex("\\{(room|light|group|scene)}")

    fun loadTemplates(): List<EvalTemplate> {
        val text = EvalSuite::class.java.getResourceAsStream("/eval/templates.json")?.use { it.readBytes().decodeToString() }
            ?: error("eval/templates.json is missing")
        return parseTemplates(text)
    }

    fun parseTemplates(text: String): List<EvalTemplate> = json.decodeFromString(text)

    /**
     * Turns templates into concrete requests using the home's own names.
     *
     * Each placeholder is filled with up to [perPlaceholder] names, picked with a
     * fixed [seed] so two runs on the same home ask exactly the same questions.
     * Templates the home cannot support (a scene phrase with no scenes, TV
     * phrases with no TV) are skipped rather than counted as failures.
     */
    fun build(templates: List<EvalTemplate>, devices: List<Device>, perPlaceholder: Int = 3, seed: Int = 7): List<EvalCase> {
        val random = Random(seed)
        fun pick(names: List<String>) = names.distinct().filter { it.isNotBlank() }.shuffled(random).take(perPlaceholder)
        val names = mapOf(
            "room" to pick(devices.filter { it.kind == DeviceKind.LIGHT }.mapNotNull { it.room }),
            "light" to pick(devices.filter { it.kind == DeviceKind.LIGHT }.map { it.name }),
            "group" to pick(devices.filter { it.kind == DeviceKind.LIGHT_GROUP }.map { it.name }),
            "scene" to pick(devices.filter { it.kind == DeviceKind.SCENE }.map { it.name }),
        )
        val hasTv = devices.any { it.kind == DeviceKind.TV }
        val hasLights = devices.any { it.isLight }
        val out = ArrayList<EvalCase>()
        for (t in templates) {
            val tools = t.expect.flatten().map { it.tool }
            if (!hasTv && (t.category == "tv" || tools.any { it == "control_tv" || it == "open_tv_app" })) continue
            if (!hasLights && tools.any { it == "control_lights" }) continue
            val key = PLACEHOLDER.find(t.say)?.groupValues?.get(1)
            val values = if (key == null) listOf(null) else names.getValue(key)
            for (value in values) {
                fun fill(s: String) = if (key == null || value == null) s else s.replace("{$key}", value)
                out += EvalCase(
                    t.category,
                    fill(t.say),
                    t.expect.map { alt ->
                        alt.map { call ->
                            ToolCall(call.tool, JsonObject(call.args.mapValues { (_, v) -> if (v is JsonPrimitive && v.isString) JsonPrimitive(fill(v.content)) else v }))
                        }
                    },
                    t.expectNothing,
                )
            }
        }
        return out.distinctBy { it.utterance.lowercase() }
    }
}
