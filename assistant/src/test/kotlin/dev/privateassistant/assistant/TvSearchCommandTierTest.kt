package dev.privateassistant.assistant

import dev.privateassistant.core.Capability
import dev.privateassistant.core.Command
import dev.privateassistant.core.Device
import dev.privateassistant.core.DeviceKind
import dev.privateassistant.core.DeviceState
import dev.privateassistant.core.Home
import dev.privateassistant.core.LightsTool
import dev.privateassistant.core.SceneTool
import dev.privateassistant.core.SearchTvTool
import dev.privateassistant.core.StatusTool
import dev.privateassistant.core.ToolCall
import dev.privateassistant.core.ToolRegistry
import dev.privateassistant.core.ToolResult
import dev.privateassistant.core.ToolSpec
import dev.privateassistant.core.TvAppTool
import dev.privateassistant.core.TvStatusTool
import dev.privateassistant.core.TvTool
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * `search_tv` and `tv_status` and the language model (docs/TV.md, "Search on the TV"): a file trained before data v7
 * (the shipped FunctionGemma v6) is never given them and cannot call them; one trained on v7 can. And what the command
 * model does with such requests today: most reach FunctionGemma; the ones it grabs are listed in docs/TV.md.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TvSearchCommandTierTest {
    /** A FunctionGemma stand-in that answers every request with [line], and records the tools each session was given. */
    private class Gemma(private val line: String) : LlmEngine {
        override val isAvailable = true
        val given = ArrayList<List<String>>()
        val prompts = ArrayList<String>()
        override suspend fun newSession(systemPrompt: String, tools: List<ToolSpec>, history: List<LlmExchange>): LlmSession {
            prompts += systemPrompt
            return object : LlmSession {
                override suspend fun send(userText: String, preamble: String?) = LlmTurn(line)
                override suspend fun sendToolResults(results: List<Pair<ToolCall, ToolResult>>) = LlmTurn("")
                override fun close() {}
            }
        }
    }

    private val youtubeTheBear = "https://www.youtube.com/results?search_query=the+bear"

    private val tvWithText = listOf(
        Device(
            "androidtv:main", "TV", DeviceKind.TV,
            setOf(Capability.ON_OFF, Capability.MEDIA_REMOTE, Capability.VOLUME, Capability.APP_LAUNCH, Capability.TEXT_INPUT),
            DeviceState(on = true, currentApp = "Netflix"),
        ),
    )

    private inner class Rig(scope: TestScope, line: String, commandData: Int, understanding: Understanding? = null) {
        val tv = FakeDriver("androidtv", tvWithText)
        val home = Home(scope.backgroundScope).also {
            it.addDriver(FakeDriver("casambi", sampleLights()))
            it.addDriver(tv)
        }
        val tools = ToolRegistry(listOf(LightsTool(home), SceneTool(home), TvTool(home), TvAppTool(home), StatusTool(home), SearchTvTool(home), TvStatusTool(home)))
        val gemma = Gemma(line)

        /** As the app runs it: the short prompt and compact answers ([CompactEngine.Style.SHORT]). */
        val compact = object : LlmEngine {
            val engine = CompactEngine(gemma, CompactEngine.Style.SHORT, chatEngine = null)
            override val isAvailable = true
            override suspend fun newSession(systemPrompt: String, tools: List<ToolSpec>, history: List<LlmExchange>): LlmSession {
                gemma.given += tools.map { it.name }
                return engine.newSession(systemPrompt, tools, history)
            }
        }
        val assistant = Assistant(home, tools, compact, understanding = understanding, useUnderstanding = understanding != null, commandData = { commandData })
    }

    @Test
    fun theShippedFileIsNotGivenTheNewToolsAndCannotCallThem() = runTest {
        val rig = Rig(this, "search_tv query=\"the bear\"", commandData = 6)
        runCurrent()
        val reply = rig.assistant.handle("search the tv for the bear")
        assertFalse(rig.gemma.given.single().any { it == SearchTvTool.NAME || it == TvStatusTool.NAME }, "v6 was given ${rig.gemma.given}")
        // Its answer names a tool it was not given: not understood, and nothing reaches the TV.
        assertEquals(Assistant.DIDNT_UNDERSTAND, reply.text)
        assertTrue(reply.actions.isEmpty() && rig.tv.log.isEmpty())

        val status = Rig(this, "tv_status", commandData = 6)
        runCurrent()
        assertEquals(Assistant.DIDNT_UNDERSTAND, status.assistant.handle("what's on the tv").text)
    }

    @Test
    fun aFileTrainedOnDataV7CallsThem() = runTest {
        val rig = Rig(this, "search_tv query=\"the bear\"", commandData = 7)
        runCurrent()
        val reply = rig.assistant.handle("search the tv for the bear")
        assertTrue(SearchTvTool.NAME in rig.gemma.given.single() && TvStatusTool.NAME in rig.gemma.given.single())
        // YouTube only (docs/TV.md): its results link, once; no SEARCH key, no typing.
        assertEquals("Searching YouTube for the bear.", reply.text)
        assertEquals(listOf<Pair<String, Command>>("androidtv:main" to Command.LaunchApp(youtubeTheBear)), rig.tv.log)

        val status = Rig(this, "tv_status", commandData = 7)
        runCurrent()
        val said = status.assistant.handle("what's on the tv")
        assertEquals("The TV is on, showing Netflix.", said.text)
        assertTrue(status.tv.log.isEmpty(), "tv_status sent a key")
    }

    @Test
    fun anotherAppIsNotSearchedAndTheAnswerSaysHowToAsk() = runTest {
        // Netflix is in front; it is still not searched, and nothing reaches the TV.
        val netflix = Rig(this, "search_tv query=\"the bear\" app=Netflix", commandData = 7)
        runCurrent()
        val reply = netflix.assistant.handle("search netflix for the bear")
        assertEquals("I can only search YouTube on the TV. Say \"search YouTube for the bear\".", reply.text)
        assertTrue(netflix.tv.log.isEmpty(), "sent ${netflix.tv.log}")

        val youtube = Rig(this, "search_tv query=\"the bear\" app=YouTube", commandData = 7)
        runCurrent()
        assertEquals("Searching YouTube for the bear.", youtube.assistant.handle("search youtube for the bear").text)
        assertEquals(listOf<Pair<String, Command>>("androidtv:main" to Command.LaunchApp(youtubeTheBear)), youtube.tv.log)
    }

    @Test
    fun theShortPromptIsTheSameEitherWay() = runTest {
        val v6 = Rig(this, "none", commandData = 6)
        val v7 = Rig(this, "none", commandData = 7)
        runCurrent()
        v6.assistant.handle("hello")
        v7.assistant.handle("hello")
        // The short prompt names no tools: what v6 reads does not change with the tools beside it (PromptsGoldenTest).
        assertEquals(v6.gemma.prompts.single(), v7.gemma.prompts.single())
    }

    /**
     * What the shipped command model does with search and "what's on" requests (29 November 2026). These reach
     * FunctionGemma; no word list or intent rule was added to make them. The command model grabs three others (docs/TV.md,
     * "Search on the TV"): "search for the bear on the tv" (`tv_open_app`, app "bear"), "search on the tv" (`tv_on`), and
     * "what's on the tv" / "what's on tv" (`list_show`, read as a list). They are left for the command model's next
     * training round, not patched here.
     */
    @Test
    fun searchAndWhatsOnRequestsReachTheLanguageModel() = runTest {
        for (said in listOf(
            "search the tv for the bear", "search netflix for the bear", "search youtube for cat videos", "find the bear on netflix",
            "look for stranger things on the tv", "find the bear", "open netflix and search for the bear", "search prime video for the boys",
            "what's playing on the tv", "what's playing", "what am i watching", "what is the tv showing", "what app is on the tv",
            "what is the tv doing", "what's on netflix",
        )) {
            val rig = Rig(this, "none", commandData = 7, understanding = commandModel)
            runCurrent()
            val reply = rig.assistant.handle(said)
            assertEquals(AssistantReply.Route.MODEL, reply.route, said)
            assertEquals(1, rig.gemma.prompts.size, said)
        }
    }
}
