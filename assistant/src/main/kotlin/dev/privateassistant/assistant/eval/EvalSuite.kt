package dev.privateassistant.assistant.eval

import dev.privateassistant.core.Device
import dev.privateassistant.core.DeviceKind
import dev.privateassistant.core.ToolCall
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.random.Random

/**
 * One line of `eval/templates.json`. `{room}`, `{room2}` (a different room), `{light}`, `{group}`
 * and `{scene}` are filled from the real home.
 */
@Serializable
data class EvalTemplate(
    val category: String,
    val say: String,
    /** Acceptable outcomes; each is a list of tool calls. Any one matching is a pass. */
    val expect: List<List<TemplateCall>> = emptyList(),
    /** True when the right behaviour is to change nothing. */
    val expectNothing: Boolean = false,
    /** Said first, in order, for follow-ups such as "turn it off"; what they do is not judged. */
    val before: List<String> = emptyList(),
    /** True when [say] should put every light back the way it was before [before] was said ("undo"). */
    val expectRestored: Boolean = false,
    /**
     * True for an acknowledgement ("thanks"): nothing may change, and the answer must be a short reply
     * ([dev.privateassistant.assistant.AssistantReply.Outcome.REPLIED]), not a lookup, a question back or a "nothing".
     * Implies [expectNothing].
     */
    val expectReply: Boolean = false,
)

@Serializable
data class TemplateCall(val tool: String, val args: JsonObject = JsonObject(emptyMap()))

data class EvalCase(
    val category: String,
    val utterance: String,
    val acceptable: List<List<ToolCall>>,
    val expectNothing: Boolean,
    val before: List<String> = emptyList(),
    val expectRestored: Boolean = false,
    /** See [EvalTemplate.expectReply]; such a case also has [expectNothing]. */
    val expectReply: Boolean = false,
)

object EvalSuite {
    private val json = Json { ignoreUnknownKeys = true }
    /** Templates that need a TV: skipped in a home without one. */
    private val TV_CATEGORIES = setOf("tv", "tvsearch", "tvstatus", "whattowatch")
    private val TV_TOOLS = setOf("control_tv", "open_tv_app", "search_tv", "tv_status", "what_to_watch")
    private val PLACEHOLDER = Regex("\\{(room2|room|light|group|scene)\\}") // Both braces escaped: Android's ICU regex rejects a bare "}".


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
        val allRooms = devices.filter { it.kind == DeviceKind.LIGHT }.mapNotNull { it.room }.distinct().filter { it.isNotBlank() }
        val rooms = pick(allRooms)
        // The second room is another room of the home, paired with each first room.
        val otherRooms = rooms.map { r -> if (allRooms.size < 2) null else allRooms[(allRooms.indexOf(r) + 1) % allRooms.size] }
        val names = mapOf(
            "room" to rooms,
            "light" to pick(devices.filter { it.kind == DeviceKind.LIGHT }.map { it.name }),
            "group" to pick(devices.filter { it.kind == DeviceKind.LIGHT_GROUP }.map { it.name }),
            "scene" to pick(devices.filter { it.kind == DeviceKind.SCENE }.map { it.name }),
        )
        val hasTv = devices.any { it.kind == DeviceKind.TV }
        val hasLights = devices.any { it.isLight }
        val out = ArrayList<EvalCase>()
        for (t in templates) {
            val tools = t.expect.flatten().map { it.tool }
            if (!hasTv && (t.category in TV_CATEGORIES || tools.any { it in TV_TOOLS })) continue
            if (!hasLights && (tools.any { it == "control_lights" } || t.expectRestored)) continue
            val texts = listOf(t.say) + t.before
            val keys = texts.flatMap { s -> PLACEHOLDER.findAll(s).map { it.groupValues[1] } }.distinct()
            val primary = keys.firstOrNull { it != "room2" } ?: keys.firstOrNull()
            val count = if (primary == null) 1 else names.getValue(if (primary == "room2") "room" else primary).size
            for (i in 0 until count) {
                val values = HashMap<String, String>()
                for (key in keys) {
                    val value = if (key == "room2") otherRooms.getOrNull(i) else names.getValue(key).getOrNull(i)
                    if (value != null) values[key] = value
                }
                if (values.size != keys.size) continue
                fun fill(s: String) = values.entries.fold(s) { acc, (k, v) -> acc.replace("{$k}", v) }
                out += EvalCase(
                    t.category,
                    fill(t.say),
                    t.expect.map { alt ->
                        alt.map { call ->
                            ToolCall(call.tool, JsonObject(call.args.mapValues { (_, v) -> if (v is JsonPrimitive && v.isString) JsonPrimitive(fill(v.content)) else v }))
                        }
                    },
                    t.expectNothing || t.expectReply,
                    t.before.map(::fill),
                    t.expectRestored,
                    t.expectReply,
                )
            }
        }
        // Follow-ups are told apart by what was said before them, not only by the words themselves.
        return out.distinctBy { (it.before + it.utterance).joinToString("|").lowercase() }
    }
}
