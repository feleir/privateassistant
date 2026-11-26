package dev.privateassistant.llmeval

import dev.privateassistant.assistant.CompactEngine
import dev.privateassistant.assistant.LlmExchange
import dev.privateassistant.core.ToolSpec
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LlamaServerEngineTest {
    private val lights = ToolSpec(
        "control_lights", "Control lights.",
        buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject { put("target", buildJsonObject { put("type", "string") }) })
        },
    )

    @Test
    fun requestUsesTheAppsSamplerAndTurnsThinkingOff() {
        val body = LlamaServerEngine.requestBody(listOf(LlamaServerEngine.message("system", "S"), LlamaServerEngine.message("user", "U")), emptyList(), 256)
        assertEquals(0.3, body["temperature"]!!.jsonPrimitive.content.toDouble())
        assertEquals(40, body["top_k"]!!.jsonPrimitive.int)
        assertEquals(0.95, body["top_p"]!!.jsonPrimitive.content.toDouble())
        assertEquals(256, body["max_tokens"]!!.jsonPrimitive.int)
        assertEquals(JsonPrimitive(true), body["cache_prompt"])
        assertEquals(JsonPrimitive(false), body["chat_template_kwargs"]!!.jsonObject["enable_thinking"])
        assertNull(body["tools"], "the compact format sends no tool declarations")
        assertEquals(listOf("system", "user"), body["messages"]!!.jsonArray.map { it.jsonObject["role"]!!.jsonPrimitive.content })
    }

    @Test
    fun nativeToolsGoAsFunctionDeclarations() {
        val body = LlamaServerEngine.requestBody(emptyList(), listOf(lights), 256)
        val fn = body["tools"]!!.jsonArray.single().jsonObject
        assertEquals("function", fn["type"]!!.jsonPrimitive.content)
        assertEquals("control_lights", fn["function"]!!.jsonObject["name"]!!.jsonPrimitive.content)
        assertEquals(lights.parameters, fn["function"]!!.jsonObject["parameters"])
    }

    @Test
    fun readsTextTimingsAndTokenCount() {
        val response = Json.parseToJsonElement(
            """{"choices":[{"message":{"role":"assistant","content":"control_lights target=Hall"}}],
               "usage":{"prompt_tokens":160,"completion_tokens":9,"total_tokens":169},
               "timings":{"prompt_n":40,"prompt_ms":250.0,"prompt_per_second":160.0,"predicted_n":9,"predicted_per_second":30.5}}""",
        ).jsonObject
        val parsed = LlamaServerEngine.parseResponse(response)
        assertEquals("control_lights target=Hall", parsed.text)
        assertTrue(parsed.calls.isEmpty())
        assertEquals(169, parsed.totalTokens)
        val stats = assertNotNull(parsed.stats)
        assertEquals(40, stats.prefillTokens)
        assertEquals(0.25, stats.timeToFirstTokenSeconds, 1e-9)
        assertEquals(30.5, stats.decodeTokensPerSecond, 1e-9)
    }

    @Test
    fun readsToolCallsWithStringOrObjectArguments() {
        val response = Json.parseToJsonElement(
            """{"choices":[{"message":{"role":"assistant","content":null,"tool_calls":[
                 {"id":"a","type":"function","function":{"name":"control_lights","arguments":"{\"target\":\"Hall\"}"}},
                 {"type":"function","function":{"name":"get_time","arguments":{}}}]}}]}""",
        ).jsonObject
        val parsed = LlamaServerEngine.parseResponse(response)
        assertEquals("", parsed.text)
        assertEquals(listOf("a", "call_1"), parsed.calls.map { it.first })
        assertEquals("Hall", parsed.calls[0].second.args["target"]!!.jsonPrimitive.content)
        assertEquals("get_time", parsed.calls[1].second.name)
        assertNull(parsed.stats)
        assertNotNull(parsed.assistantMessage["tool_calls"], "the calls are kept for the tool results that follow")
    }

    @Test
    fun serverRunsOnTheCpuWithOneSlotUnlessAskedOtherwise() {
        val cpu = LlamaServerEngine.serverCommand(File("/bin/llama-server"), File("m.gguf"), 1234, 3072, 4, emptyList())
        assertEquals(listOf("-ngl", "0"), cpu.subList(cpu.indexOf("-ngl"), cpu.indexOf("-ngl") + 2))
        assertEquals("1", cpu[cpu.indexOf("-np") + 1])
        assertEquals("3072", cpu[cpu.indexOf("-c") + 1])
        assertEquals("4", cpu[cpu.indexOf("-t") + 1])
        assertTrue("--jinja" in cpu)
        val gpu = LlamaServerEngine.serverCommand(File("/bin/llama-server"), File("m.gguf"), 1234, 3072, null, listOf("-ngl", "99"))
        assertEquals(1, gpu.count { it == "-ngl" })
        assertFalse("-t" in gpu)
    }

    @Test
    fun ggufFilesGoToTheBridgeAndOthersToLiteRt() {
        val tmp = File(System.getProperty("java.io.tmpdir"))
        assertTrue(EvalEngine.forModel(File("x.gguf"), tmp, null, "/bin/llama-server", null) is LlamaServerEngine)
        assertTrue(EvalEngine.forModel(File("x.litertlm"), tmp, null, null, null) is JvmLiteRtLlmEngine)
    }

    @Test
    fun aRunningServerGetsTheAppsTurnsAndToolResults() {
        val bodies = java.util.Collections.synchronizedList(ArrayList<kotlinx.serialization.json.JsonObject>())
        val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/health") { ex -> ex.sendResponseHeaders(200, 0); ex.responseBody.use { it.write("""{"status":"ok"}""".toByteArray()) } }
        server.createContext("/v1/chat/completions") { ex ->
            val body = Json.parseToJsonElement(ex.requestBody.readBytes().decodeToString()).jsonObject
            bodies += body
            val answer = if (body["messages"]!!.jsonArray.size == 2) {
                """{"choices":[{"message":{"role":"assistant","content":"","tool_calls":[{"id":"c1","type":"function","function":{"name":"control_lights","arguments":"{\"target\":\"Hall\"}"}}]}}],"usage":{"total_tokens":120}}"""
            } else {
                """{"choices":[{"message":{"role":"assistant","content":"The Hall is on."}}],"usage":{"total_tokens":140}}"""
            }
            val bytes = answer.toByteArray()
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.start()
        val engine = LlamaServerEngine(File("unused.gguf"), File("/nonexistent/llama-server"), url = "http://127.0.0.1:${server.address.port}/")
        try {
            assertTrue(engine.isAvailable)
            val (first, second) = runBlocking {
                engine.newSession("Instructions", listOf(lights), listOf(LlmExchange("turn off the kitchen", "Kitchen off."))).use { s ->
                    val t1 = s.send("and the hall on", "Now: Thursday")
                    val t2 = s.sendToolResults(listOf(t1.toolCalls.single() to dev.privateassistant.core.ToolResult(true, "Hall on.")))
                    t1 to t2
                }
            }
            assertEquals("control_lights", first.toolCalls.single().name)
            assertEquals("The Hall is on.", second.text)
            val user = bodies[0]["messages"]!!.jsonArray[1].jsonObject["content"]!!.jsonPrimitive.content
            assertEquals("Earlier in this conversation:\nUser: turn off the kitchen\nYou: Kitchen off.\n\nNow: Thursday\nRequest: and the hall on", user)
            val toolTurn = bodies[1]["messages"]!!.jsonArray.last().jsonObject
            assertEquals("tool", toolTurn["role"]!!.jsonPrimitive.content)
            assertEquals("c1", toolTurn["tool_call_id"]!!.jsonPrimitive.content)
            assertEquals("""{"ok":true,"message":"Hall on."}""", toolTurn["content"]!!.jsonPrimitive.content)
            assertEquals(140, engine.peakTokens["Instructions"])
        } finally {
            engine.close()
            server.stop(0)
        }
    }

    /**
     * End to end with a real server and model, only when both are given:
     * `-Pllmeval.gguf=/path/model.gguf -Pllmeval.llamaServer=/path/llama-server`.
     */
    @Test
    fun answersThroughTheCompactFormatWithARealServer() {
        val model = System.getProperty("llmeval.gguf")?.let(::File) ?: return
        val server = System.getProperty("llmeval.llamaServer")?.let(::File) ?: return
        val engine = LlamaServerEngine(model, server, threads = 4)
        try {
            val compact = CompactEngine(engine, CompactEngine.Style.SHORT, chatEngine = null)
            val turn = runBlocking {
                val session = compact.newSession("Lights: Hall\nRooms: Hall\n", listOf(lights), listOf(LlmExchange("hello", "Hi.")))
                try { session.send("turn on the hall", "Now: Thursday 26 November 2026, 07:20") } finally { session.close() }
            }
            assertTrue(turn.text.isNotBlank() || turn.toolCalls.isNotEmpty())
            assertTrue(engine.loadSeconds > 0)
            assertTrue(engine.peakTokens.values.single() > 10)
        } finally {
            engine.close()
        }
    }
}
