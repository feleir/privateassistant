package dev.privateassistant.app

import dev.privateassistant.app.llm.AssistantLanguageModel
import dev.privateassistant.app.llm.AssistantLanguageModel.Tier
import dev.privateassistant.app.llm.ManagedEngine
import dev.privateassistant.assistant.Assistant
import dev.privateassistant.assistant.AssistantReply
import dev.privateassistant.assistant.CompactEngine
import dev.privateassistant.assistant.CompactFormat
import dev.privateassistant.assistant.LlmExchange
import dev.privateassistant.assistant.LlmSession
import dev.privateassistant.assistant.LlmTurn
import dev.privateassistant.core.Capability
import dev.privateassistant.core.Command
import dev.privateassistant.core.Device
import dev.privateassistant.core.DeviceDriver
import dev.privateassistant.core.DeviceKind
import dev.privateassistant.core.DeviceState
import dev.privateassistant.core.DriverStatus
import dev.privateassistant.core.Home
import dev.privateassistant.core.HomeConfig
import dev.privateassistant.core.LightsTool
import dev.privateassistant.core.SceneTool
import dev.privateassistant.core.ToolCall
import dev.privateassistant.core.ToolRegistry
import dev.privateassistant.core.ToolResult
import dev.privateassistant.core.ToolSpec
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Which language model answers what the command model passes on, and when each is in memory (docs/MODEL-PLAN.md,
 * "In the app"): FunctionGemma with the short prompt when its file is installed, kept loaded; Gemma 4 only for a
 * `chat` answer with general questions on, with FunctionGemma released first and reloaded right after; Gemma 4
 * compact for everything, as before, when FunctionGemma's file is missing. The two are never loaded together.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LanguageTiersTest {
    private class FakeDriver(list: List<Device>) : DeviceDriver {
        override val id = "casambi"
        override val devices = MutableStateFlow(list)
        override val status = MutableStateFlow(DriverStatus.CONNECTED)
        val log = ArrayList<Pair<String, Command>>()
        override suspend fun execute(deviceId: String, command: Command) {
            log += deviceId to command
        }
    }

    /** A model that records what happens to it in [events] and answers with [answer]. */
    private class FakeModel(
        val name: String,
        val events: MutableList<String>,
        private val resident: MutableSet<String>,
        private val violations: MutableList<String>,
        var available: Boolean = true,
        var answer: (prompt: String, user: String) -> String = { _, _ -> "none" },
    ) : ManagedEngine {
        override val isAvailable get() = available
        val prompts = ArrayList<String>()
        private val _loading = MutableStateFlow(false)
        override val loading: StateFlow<Boolean> = _loading

        /** True: the file is there but the runtime refuses it (a good checksum, a bad conversion). */
        var failLoad = false

        /** While set, a load waits for it: the model is "loading". */
        var gate: CompletableDeferred<Unit>? = null
        var loaded = false
            private set

        override suspend fun load() {
            if (loaded) return
            check(available) { "$name is not installed" }
            if (failLoad) {
                events += "$name load failed"
                throw IllegalStateException("Could not load the language model")
            }
            _loading.value = true
            events += "$name load"
            gate?.await()
            if (resident.isNotEmpty()) violations += "$name loaded beside $resident"
            resident += name
            loaded = true
            _loading.value = false
        }

        override suspend fun unload() {
            if (!loaded) return
            events += "$name unload"
            resident -= name
            loaded = false
        }

        override suspend fun newSession(systemPrompt: String, tools: List<ToolSpec>, history: List<LlmExchange>): LlmSession {
            load()
            events += "$name open"
            prompts += systemPrompt
            return object : LlmSession {
                override suspend fun send(userText: String, preamble: String?) = LlmTurn(answer(systemPrompt, userText))
                override suspend fun sendToolResults(results: List<Pair<ToolCall, ToolResult>>) = LlmTurn(results.joinToString(" ") { it.second.message })
                override fun close() {
                    events += "$name close"
                }
            }
        }
    }

    private class Rig(scope: TestScope, commandInstalled: Boolean = true, gemmaInstalled: Boolean = true) {
        val events = ArrayList<String>()
        val resident = LinkedHashSet<String>()
        val violations = ArrayList<String>()
        val command = FakeModel("command", events, resident, violations, available = commandInstalled)
        val gemma = FakeModel("gemma", events, resident, violations, available = gemmaInstalled)
        var native = false
        var general = false
        val llm = AssistantLanguageModel(gemma, command, scope.backgroundScope, nativeTools = { native }, answerGeneralQuestions = { general })
        private val dim = setOf(Capability.ON_OFF, Capability.DIM)
        val lights = FakeDriver(
            listOf(
                Device("casambi:unit:1", "Kitchen Island", DeviceKind.LIGHT, dim, DeviceState(on = true, level = 0.8f), room = "Kitchen"),
                Device("casambi:unit:2", "Floor Lamp", DeviceKind.LIGHT, dim, DeviceState(on = false), room = "Living Room"),
                Device("casambi:scene:1", "Relax", DeviceKind.SCENE, setOf(Capability.ACTIVATE)),
            ),
        )
        val home = Home(scope.backgroundScope, HomeConfig()).also { it.addDriver(lights) }
        val tools = ToolRegistry(listOf(LightsTool(home), SceneTool(home)))
        val assistant = Assistant(home, tools, llm, useUnderstanding = false)
        val systemPrompt get() = Assistant.systemPrompt(home.devices.value)

        suspend fun say(text: String): AssistantReply = assistant.handle(text)
    }

    private fun TestScope.rig(commandInstalled: Boolean = true, gemmaInstalled: Boolean = true) =
        Rig(this, commandInstalled, gemmaInstalled).also { runCurrent() }

    @Test
    fun withoutTheCommandTierGemmaCompactAnswersAsBefore() = runTest {
        val rig = rig(commandInstalled = false)
        rig.gemma.answer = { _, _ -> "control_lights target=Kitchen action=off" }
        val reply = rig.say("kitchen off")
        // The reload runs in the app's scope (here the background scope), at once.
        runCurrent()
        assertEquals(1, rig.lights.log.size)
        assertTrue(CompactEngine.isCommandPrompt(rig.gemma.prompts.single()))
        assertFalse(rig.gemma.prompts.single().startsWith(CompactFormat.SHORT_PROMPT_START))
        assertEquals(listOf("gemma load", "gemma open", "gemma close"), rig.events)
        assertEquals(Tier.GEMMA_COMPACT, rig.llm.lastTier)
        assertEquals("Request: language model (Gemma 4 compact), done, tools control_lights, 5 ms", reply.logLine(5, rig.llm.lastTier?.label))
    }

    @Test
    fun withoutTheCommandTierAGeneralQuestionStaysOnGemmaWhenSwitchedOn() = runTest {
        val rig = rig(commandInstalled = false)
        rig.general = true
        rig.gemma.answer = { prompt, _ -> if (CompactEngine.isCommandPrompt(prompt)) "chat" else "Paris." }
        assertEquals("Paris.", rig.say("what is the capital of France").text)
        assertFalse(rig.command.events.any { it.startsWith("command") })
    }

    @Test
    fun theCommandTierAnswersWithTheShortPromptAndGemmaStaysOut() = runTest {
        val rig = rig()
        rig.command.answer = { _, _ -> "control_lights target=Kitchen action=off" }
        val reply = rig.say("kitchen off")
        runCurrent()
        assertEquals(1, rig.lights.log.size)
        assertTrue(rig.command.prompts.single().startsWith(CompactFormat.SHORT_PROMPT_START))
        assertEquals(CompactFormat.shortPrompt(rig.systemPrompt, rig.tools.specs), rig.command.prompts.single())
        assertEquals(listOf("command load", "command open", "command close"), rig.events)
        assertTrue("stays loaded", rig.command.loaded)
        assertEquals(Tier.COMMAND, rig.llm.lastTier)
        assertEquals("Request: language model (FunctionGemma), done, tools control_lights, 9 ms", reply.logLine(9, rig.llm.lastTier?.label))
    }

    @Test
    fun chatWithGeneralQuestionsOffIsThePoliteReplyAndLoadsNothing() = runTest {
        val rig = rig()
        rig.command.answer = { _, _ -> "chat" }
        val reply = rig.say("who wrote Hamlet")
        runCurrent()
        assertEquals(CompactEngine.GENERAL_QUESTIONS_OFF_REPLY, reply.text)
        assertEquals(listOf("command load", "command open", "command close"), rig.events)
        assertTrue(rig.command.loaded)
    }

    @Test
    fun chatWithGeneralQuestionsOnSwapsGemmaInAndTheCommandTierBack() = runTest {
        val rig = rig()
        rig.general = true
        rig.command.answer = { _, _ -> "chat" }
        rig.gemma.answer = { _, _ -> "Shakespeare." }
        rig.llm.prepare(rig.systemPrompt, rig.tools.specs)
        rig.events.clear()
        val reply = rig.say("who wrote Hamlet")
        assertEquals("Shakespeare.", reply.text)
        assertEquals(Tier.GEMMA_CHAT, rig.llm.lastTier)
        runCurrent()
        assertEquals(
            listOf(
                "command open", "command close",
                // FunctionGemma is released before Gemma loads...
                "command unload", "gemma load", "gemma open", "gemma close",
                // ...and Gemma right after its reply, so FunctionGemma is back with its instructions read.
                "gemma unload", "command load", "command open", "command close",
            ),
            rig.events,
        )
        assertEquals(emptyList<String>(), rig.violations)
        assertTrue(rig.command.loaded)
        assertFalse(rig.gemma.loaded)
        assertEquals(CompactFormat.shortPrompt(rig.systemPrompt, rig.tools.specs), rig.command.prompts.last())
    }

    @Test
    fun chatWithGeneralQuestionsOnButNoGemmaSaysWhatIsMissing() = runTest {
        val rig = rig(gemmaInstalled = false)
        rig.general = true
        rig.command.answer = { _, _ -> "chat" }
        val reply = rig.say("who wrote Hamlet")
        assertEquals(AssistantLanguageModel.NO_GEMMA_FOR_CHAT_REPLY, reply.text)
        assertFalse(rig.events.any { it.startsWith("gemma") })
    }

    @Test
    fun aQuestionBackFromTheCommandTierIsAskedAndNothingChanges() = runTest {
        val rig = rig()
        rig.command.answer = { _, _ -> "ask(Which lamp do you mean?)" }
        val reply = rig.say("turn on the lamp")
        assertEquals("Which lamp do you mean?", reply.text)
        assertEquals(AssistantReply.Outcome.ASKED, reply.outcome)
        assertTrue(rig.lights.log.isEmpty())
        // The answer to it goes back to the command tier with the question in the history.
        rig.command.answer = { _, _ -> "control_lights target=\"Floor Lamp\" action=on" }
        rig.say("the floor lamp")
        assertEquals(listOf("casambi:unit:2" to Command.SetPower(true)), rig.lights.log.toList())
    }

    @Test
    fun theCommandTiersCallsStillPassTheVeto() = runTest {
        val rig = rig()
        rig.command.answer = { _, _ -> "control_lights target=Kitchen action=off" }
        val reply = rig.say("switch it off")
        assertTrue("vetoed: nobody said the kitchen", rig.lights.log.isEmpty())
        assertTrue(reply.text, "say the name" in reply.text)
    }

    @Test
    fun anInventedActionIsRefusedNotRewritten() = runTest {
        val rig = rig()
        rig.command.answer = { _, _ -> "control_lights target=Kitchen action=dim" }
        rig.say("dim the kitchen")
        assertTrue(rig.lights.log.isEmpty())
    }

    @Test
    fun prepareLoadsTheCommandTierAndReadsItsInstructionsOnly() = runTest {
        val rig = rig()
        rig.llm.prepare(rig.systemPrompt, rig.tools.specs)
        assertEquals(listOf("command load", "command open", "command close"), rig.events)
        assertEquals(CompactFormat.shortPrompt(rig.systemPrompt, rig.tools.specs), rig.command.prompts.single())

        val without = rig(commandInstalled = false)
        without.llm.prepare(without.systemPrompt, without.tools.specs)
        assertEquals("Gemma is never loaded ahead", emptyList<String>(), without.events)
    }

    @Test
    fun gettingReadyShowsOnlyWhileARequestWaitsForALoad() = runTest {
        val rig = rig()
        val gate = CompletableDeferred<Unit>()
        rig.command.gate = gate
        rig.command.answer = { _, _ -> "control_lights target=Kitchen action=off" }
        launch { rig.llm.prepare(rig.systemPrompt, rig.tools.specs) }
        runCurrent()
        assertTrue(rig.command.loading.value)
        assertFalse("loading at start-up with nobody waiting", rig.llm.loading.value)
        val request = launch { rig.say("kitchen off") }
        runCurrent()
        assertTrue("a request waits for the load", rig.llm.loading.value)
        gate.complete(Unit)
        request.join()
        runCurrent()
        assertFalse(rig.llm.loading.value)
        assertEquals(1, rig.lights.log.size)
    }

    @Test
    fun theOlderFormatForDiagnosisUsesGemmaWithTheCommandTierReleased() = runTest {
        val rig = rig()
        rig.native = true
        rig.llm.prepare(rig.systemPrompt, rig.tools.specs)
        rig.events.clear()
        rig.gemma.answer = { _, _ -> "Okay." }
        rig.say("kitchen off")
        runCurrent()
        assertEquals(rig.systemPrompt, rig.gemma.prompts.single())
        assertEquals(listOf("command unload", "gemma load", "gemma open", "gemma close", "gemma unload", "command load", "command open", "command close"), rig.events)
        assertEquals(emptyList<String>(), rig.violations)
        assertEquals(Tier.GEMMA_NATIVE, rig.llm.lastTier)
    }

    @Test
    fun removingTheCommandTierFileFallsBackWithoutBothLoaded() = runTest {
        val rig = rig()
        rig.llm.prepare(rig.systemPrompt, rig.tools.specs)
        rig.command.available = false
        rig.gemma.answer = { _, _ -> "none" }
        rig.say("leave the kitchen")
        runCurrent()
        assertEquals(emptyList<String>(), rig.violations)
        assertFalse(rig.command.loaded)
        assertEquals(Tier.GEMMA_COMPACT, rig.llm.lastTier)
    }

    /**
     * A FunctionGemma file with the right checksum that the runtime will not load: the command model answers alone,
     * and what it passes on gets "didn't understand", not "something went wrong". Nothing else is loaded instead, and
     * the broken file is not tried again on every request.
     */
    @Test
    fun aCommandTierThatWillNotLoadFallsBackToTheCommandModelAlone() = runTest {
        val rig = rig(gemmaInstalled = false)
        rig.command.failLoad = true
        runCatching { rig.llm.prepare(rig.systemPrompt, rig.tools.specs) }
        val first = rig.say("make it cosy in here")
        assertEquals(Assistant.DIDNT_UNDERSTAND, first.text)
        assertEquals(AssistantReply.Route.UNAVAILABLE, first.route)
        val second = rig.say("make it cosy in here")
        assertEquals(Assistant.DIDNT_UNDERSTAND, second.text)
        assertEquals(listOf("command load failed"), rig.events)
        assertTrue(rig.lights.log.isEmpty())
    }

    /** The same when the first load happens for a request (no load at start): that request is not "something went wrong" either. */
    @Test
    fun aCommandTierThatFailsOnItsFirstRequestSaysItDidNotUnderstand() = runTest {
        val rig = rig(gemmaInstalled = false)
        rig.command.failLoad = true
        val reply = rig.say("make it cosy in here")
        assertEquals(Assistant.DIDNT_UNDERSTAND, reply.text)
        rig.say("make it cosy in here")
        assertEquals(listOf("command load failed"), rig.events)
    }

    @Test
    fun unloadReleasesGemmaAndKeepsTheCommandTier() = runTest {
        val rig = rig()
        rig.llm.prepare(rig.systemPrompt, rig.tools.specs)
        rig.llm.unload()
        assertTrue(rig.command.loaded)
    }
}
