package dev.privateassistant.core

import dev.privateassistant.core.i18n.Say
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * Description of a tool in the JSON-schema form language models are trained on.
 *
 * [untrustedOutput] marks tools whose result carries text from outside the home (news headlines,
 * place names from a weather service). That text is spoken to the user but never handed back to
 * the language model, so a hostile feed cannot steer it into acting on the home.
 *
 * [firstCommandData] is the FunctionGemma training data version (docs/MODEL-PLAN.md, "FunctionGemma rounds") that first
 * teaches the tool; 0 for the tools every shipped file knows. The command tier is given only the tools its file was
 * trained on ([ToolRegistry.specsFor]), so it can never call one it was not taught: the shipped v6 file never sees
 * `search_tv` or `tv_status` (data v7), and the touch UI still calls them through the registry. It is not part of
 * [toJson]: what a model reads of a tool does not change.
 */
data class ToolSpec(
    val name: String,
    val description: String,
    val parameters: JsonObject,
    val untrustedOutput: Boolean = false,
    val firstCommandData: Int = 0,
) {
    fun toJson(): JsonObject = buildJsonObject {
        put("name", name)
        put("description", description)
        put("parameters", parameters)
    }
}

data class ToolCall(val name: String, val args: JsonObject = JsonObject(emptyMap()))

/**
 * What a tool did. [message] is always a complete sentence that can be spoken to the user as-is.
 *
 * [ok] false means "not done": [message] explains why or asks back ("I'm not sure which lights or scene you mean.
 * Please say the name."). It is not only an error: a question back and a blocked call are `ok = false` too.
 *
 * [notApplicable] marks a request for something this home does not have (for example "TV off" with no
 * TV): not a failure worth reporting when it is one step of a routine.
 */
data class ToolResult(val ok: Boolean, val message: String, val notApplicable: Boolean = false) {
    fun toJson(): JsonObject = buildJsonObject {
        put("ok", ok)
        put("message", message)
    }
}

interface Tool {
    val spec: ToolSpec
    suspend fun invoke(args: JsonObject): ToolResult
}

/** The only way the UI, the fast path and the language model act on the home. */
class ToolRegistry(private val tools: List<Tool>) {
    private val byName = tools.associateBy { it.spec.name }

    /**
     * The tools' specs as they are now, read again on every use: a description can name the household's own data (the
     * routines tool's description names the routines), so a copy taken when the registry was built would go stale.
     */
    val specs: List<ToolSpec> get() = tools.map { it.spec }

    /**
     * The tools a command tier trained on FunctionGemma data [commandData] may be given: those whose
     * [ToolSpec.firstCommandData] it has. Its session parses its answers against this list only, so a call to any other
     * tool is not understood ([ToolSpec.firstCommandData]).
     */
    fun specsFor(commandData: Int): List<ToolSpec> = specs.filter { it.firstCommandData <= commandData }

    fun has(name: String): Boolean = name in byName

    /** True when the tool's output is external text that must not reach the language model. */
    fun isUntrusted(name: String): Boolean = byName[name]?.spec?.untrustedOutput == true

    suspend fun invoke(call: ToolCall): ToolResult {
        val tool = byName[call.name] ?: return ToolResult(false, Say.Tool.unknown(call.name))
        return try {
            tool.invoke(call.args)
        } catch (e: CancellationException) {
            throw e
        } catch (e: CommandException) {
            ToolResult(false, e.message ?: Say.Tool.didntWork())
        } catch (e: Exception) {
            ToolResult(false, Say.Tool.failed(e.message ?: e.javaClass.simpleName))
        }
    }
}

/** Small DSL for the flat object schemas tools use. */
class SchemaBuilder {
    private val props = LinkedHashMap<String, JsonObject>()
    private val required = ArrayList<String>()

    fun string(name: String, description: String, required: Boolean = false, enum: List<String>? = null) =
        add(name, "string", description, required, enum)

    fun integer(name: String, description: String, required: Boolean = false) =
        add(name, "integer", description, required, null)

    private fun add(name: String, type: String, description: String, req: Boolean, enum: List<String>?) {
        props[name] = buildJsonObject {
            put("type", type)
            put("description", description)
            if (enum != null) putJsonArray("enum") { enum.forEach { add(JsonPrimitive(it)) } }
        }
        if (req) required += name
    }

    fun build(): JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") { props.forEach { (k, v) -> put(k, v) } }
        put("required", JsonArray(required.map { JsonPrimitive(it) }))
    }
}

fun schema(block: SchemaBuilder.() -> Unit): JsonObject = SchemaBuilder().apply(block).build()

// Lenient accessors: small models often send numbers as strings and vice versa.
fun JsonObject.str(key: String): String? =
    (this[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() && it != "null" }

fun JsonObject.num(key: String): Double? {
    val p = this[key] as? JsonPrimitive ?: return null
    return p.doubleOrNull ?: p.contentOrNull?.let { Regex("-?\\d+(\\.\\d+)?").find(it)?.value?.toDoubleOrNull() }
}

fun JsonObject.int(key: String): Int? = num(key)?.let { Math.round(it).toInt() }

fun jsonArgs(vararg pairs: Pair<String, Any?>): JsonObject = buildJsonObject {
    for ((k, v) in pairs) when (v) {
        null -> {}
        is Number -> put(k, v)
        is Boolean -> put(k, v)
        is JsonElement -> put(k, v)
        else -> put(k, v.toString())
    }
}

@Suppress("unused")
private fun JsonElement.asText(): String? = runCatching { jsonPrimitive.contentOrNull }.getOrNull()
