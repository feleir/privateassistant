package dev.privateassistant.llmeval

import dev.privateassistant.assistant.CompactCalls
import dev.privateassistant.assistant.CompactFormat
import dev.privateassistant.core.ClockWords
import dev.privateassistant.core.ToolCall
import dev.privateassistant.core.str
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

class TrainingDataTest {
    @Test
    fun compactTargetsAreExactlyTheExpectedCallsOrAnOutcome() {
        val gen = TrainingData(Random(5))
        var checked = 0
        repeat(40) {
            val (devices, config) = gen.home()
            val routines = gen.homeRoutines
            for (ex in gen.examples(devices, config, routines)) {
                val row = gen.renderCompact(ex, devices, config, routines) ?: continue
                val messages = row["messages"]!!.jsonArray
                assertEquals(2, messages.size)
                assertEquals(0, row["tools"]!!.jsonArray.size, "no tool declarations")
                val system = row["system"]!!.jsonPrimitive.content
                assertTrue(system.startsWith(CompactFormat.SHORT_PROMPT_START), system)
                val target = messages[1].jsonObject["content"]!!.jsonPrimitive.content
                val parsed = CompactCalls.parse(target, CompactSpecs.all)
                when {
                    ex.calls.isNotEmpty() -> assertEquals(CompactCalls.Parsed.Calls(ex.calls), parsed, "${ex.say} -> $target")
                    target == CompactFormat.NOTHING -> assertEquals(CompactCalls.Parsed.Nothing, parsed)
                    target == CompactFormat.CHAT -> assertEquals(CompactCalls.Parsed.Chat, parsed)
                    // A question, or a sentence the app speaks as written ("There's nothing I can undo.").
                    else -> assertTrue(parsed is CompactCalls.Parsed.Ask && (parsed.question.endsWith("?") || parsed.question.endsWith(".")), "${ex.kind}: $target")
                }
                checked++
            }
        }
        assertTrue(checked > 1000, "checked $checked")
    }

    @Test
    fun clockTimesAndDelaysAreOnesTheToolsRead() {
        val gen = TrainingData(Random(9))
        repeat(60) {
            val (devices, config) = gen.home()
            for (ex in gen.examples(devices, config)) for (call in ex.calls) {
                if (call.name !in setOf("alarm", "reminder")) continue
                call.args.str("time")?.let { assertTrue(ClockWords.parseTime(it) != null, "time \"$it\" in \"${ex.say}\"") }
                call.args.str("in")?.let { assertTrue(ClockWords.parseDurationSeconds(it) != null, "in \"$it\" in \"${ex.say}\"") }
                call.args.str("repeat")?.let { assertTrue(ClockWords.parseDays(it) != null, "repeat \"$it\"") }
                if (call.name == "reminder" && call.args.str("action") == "add") assertTrue(call.args.str("text") != null)
            }
        }
    }

    @Test
    fun theShortPromptIsShortAndNamesTheHome() {
        val gen = TrainingData(Random(11))
        val lengths = ArrayList<Int>()
        repeat(50) {
            val (devices, config) = gen.home()
            val row = gen.renderCompact(gen.examples(devices, config).first(), devices, config)!!
            val system = row["system"]!!.jsonPrimitive.content
            for (light in devices.filter { it.kind == dev.privateassistant.core.DeviceKind.LIGHT }) assertTrue(light.name in system)
            for (r in gen.homeRoutines) assertTrue(r in system, "routine $r")
            if (gen.homeApps.isNotEmpty()) assertTrue("TV apps: ${gen.homeApps.joinToString(", ")}" in system, system)
            // Apps opened are the home's own, or the catalog's when the home has no list; others are asked about.
            for (ex in gen.examples(devices, config)) for (call in ex.calls) {
                if (call.name != "open_tv_app") continue
                val app = call.args.str("app")!!
                if (gen.homeApps.isEmpty()) assertTrue(dev.privateassistant.core.TvAppCatalog.byName(app)?.name == app, "$app is not a catalog name")
                else assertTrue(app in gen.homeApps, "${call.args} not in ${gen.homeApps}")
            }
            lengths += system.length
        }
        // ~4 characters a token: well under 300 tokens even for the largest generated home.
        assertTrue(lengths.max() < 1200, "longest prompt ${lengths.max()} characters")
    }

    @Test
    fun generatedFileCountsKindsAndDropsHeldOutRequests() {
        val out = File.createTempFile("compact", ".jsonl").apply { deleteOnExit() }
        val heldOut = listOf(TrainingData.pattern("goodnight"))
        val kinds = TrainingData.generate(400, 3, out, heldOut, compact = true)
        val rows = out.readLines().map { Json.parseToJsonElement(it).jsonObject }
        assertEquals(400, rows.size)
        // The request is the user turn's last line ("Request: …" after earlier exchanges).
        fun request(r: JsonObject) = ((r["messages"] as JsonArray)[0] as JsonObject)["content"]!!.jsonPrimitive.content.substringAfterLast('\n').removePrefix("Request: ")
        assertTrue(rows.none { request(it) == "goodnight" })
        assertTrue(rows.any { request(it).isNotEmpty() })
        assertTrue((kinds["(dropped as evaluation requests)"] ?: 0) >= 0)
        assertTrue(listOf("negation", "alarm", "reminder", "lists", "routine", "status").all { (kinds[it] ?: 0) > 0 }, kinds.toString())
    }

    @Test
    fun theNativeFormatStillRendersEveryKind() {
        val gen = TrainingData(Random(13))
        repeat(10) {
            val (devices, config) = gen.home()
            for (ex in gen.examples(devices, config)) {
                val row = gen.render(ex, devices, config)
                assertTrue(row["tools"]!!.jsonArray.size >= 13, "the evaluation's tools")
                if (ex.calls.isEmpty() && ex.answer == null) fail("no answer for ${ex.kind}")
            }
        }
    }
}

/** The tools as the generator's sandbox and the evaluation have them (routine names do not matter for parsing). */
private object CompactSpecs {
    val all by lazy {
        val gen = TrainingData(Random(1))
        val (devices, config) = gen.home()
        val row = gen.render(TrainingData.Example("x", "hello", listOf(ToolCall("home_status"))), devices, config)
        row["tools"]!!.jsonArray.map { t ->
            val o = t.jsonObject
            dev.privateassistant.core.ToolSpec(o["name"]!!.jsonPrimitive.content, o["description"]!!.jsonPrimitive.content, o["parameters"]!!.jsonObject)
        }
    }
}
