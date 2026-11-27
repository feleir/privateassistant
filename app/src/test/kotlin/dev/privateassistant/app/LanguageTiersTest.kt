package dev.privateassistant.app

import dev.privateassistant.app.llm.AssistantLanguageModel
import dev.privateassistant.app.llm.AssistantLanguageModel.Tier
import dev.privateassistant.app.llm.ManagedEngine
import dev.privateassistant.assistant.ACKNOWLEDGEMENT_REPLY
import dev.privateassistant.assistant.Article
import dev.privateassistant.assistant.Assistant
import dev.privateassistant.assistant.AssistantReply
import dev.privateassistant.assistant.CompactFormat
import dev.privateassistant.assistant.GeneralQuestions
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
import kotlinx.coroutines.CancellationException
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
 * How the language model answers what the command model passes on (docs/MODEL-PLAN.md, "In the app"): FunctionGemma
 * with the short prompt when its file is installed, kept loaded; without it (or with a file that will not load) the
 * command model answers alone and the rest gets "didn't understand". There is no other language model.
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

        /** While set, a touch waits for it: the model's pages coming back from swap. */
        var touchGate: CompletableDeferred<Unit>? = null

        /** While set, an answer waits for it: a request in progress. */
        var sendGate: CompletableDeferred<Unit>? = null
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

        override suspend fun touch() {
            if (!loaded) return
            events += "$name touch"
            try {
                touchGate?.await()
            } catch (e: CancellationException) {
                events += "$name touch stopped"
                throw e
            }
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
                override suspend fun send(userText: String, preamble: String?): LlmTurn {
                    sendGate?.await()
                    return LlmTurn(answer(systemPrompt, userText))
                }
                override suspend fun sendToolResults(results: List<Pair<ToolCall, ToolResult>>) = LlmTurn(results.joinToString(" ") { it.second.message })
                override fun close() {
                    events += "$name close"
                }
            }
        }
    }

    private class Rig(scope: TestScope, commandInstalled: Boolean = true) {
        val events = ArrayList<String>()
        val resident = LinkedHashSet<String>()
        val violations = ArrayList<String>()
        val command = FakeModel("command", events, resident, violations, available = commandInstalled)
        var online = true
        var lookups = false
        val searched = ArrayList<String>()
        val questions = GeneralQuestions(
            online = { online }, lookupsOn = { lookups },
            search = { q -> searched += q; Article("Hamlet", "Hamlet is a tragedy written by William Shakespeare. It is set in Denmark.") },
        )
        /** The model's clock, in milliseconds. */
        var clockMillis = 1_000_000L
        val llm = AssistantLanguageModel(command, scope.backgroundScope, questions, clock = { clockMillis })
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

    private fun TestScope.rig(commandInstalled: Boolean = true) = Rig(this, commandInstalled).also { runCurrent() }

    @Test
    fun withoutTheCommandTierTheCommandModelAnswersAlone() = runTest {
        val rig = rig(commandInstalled = false)
        val reply = rig.say("make it cosy in here")
        assertEquals(Assistant.DIDNT_UNDERSTAND, reply.text)
        assertEquals(AssistantReply.Route.UNAVAILABLE, reply.route)
        assertFalse(rig.llm.isAvailable)
        assertEquals(emptyList<String>(), rig.events)
    }

    @Test
    fun theCommandTierAnswersWithTheShortPrompt() = runTest {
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
    fun aChatAnswerLoadsNothingElse() = runTest {
        val rig = rig()
        rig.llm.prepare(rig.systemPrompt, rig.tools.specs)
        rig.events.clear()
        rig.command.answer = { _, _ -> "chat" }
        rig.say("who wrote Hamlet")
        runCurrent()
        assertEquals(listOf("command open", "command close"), rig.events)
        assertTrue(rig.command.loaded)
    }

    /** The owner's table for a `chat` answer (GeneralQuestions), through the app's own route. */
    @Test
    fun aChatAnswerIsDeclinedOrLookedUpAsTheOwnerDecided() = runTest {
        val rig = rig()
        rig.command.answer = { _, _ -> "chat" }
        rig.online = false
        assertEquals("I need the internet to look that up.", rig.say("who wrote Hamlet").text)
        rig.online = true
        assertEquals(GeneralQuestions.SWITCHED_OFF_REPLY, rig.say("who wrote Hamlet").text)
        assertTrue("nothing was sent", rig.searched.isEmpty())
        rig.lookups = true
        assertEquals("Wikipedia says: Hamlet is a tragedy written by William Shakespeare. It is set in Denmark.", rig.say("who wrote Hamlet?").text)
        assertEquals(listOf("who wrote Hamlet"), rig.searched)
    }

    /**
     * "Thanks" (data v4): FunctionGemma answers `reply`, and a short reply is said with no tool and no lookup, whatever
     * the lookup settings (on the tablet, v3's `chat` for "thanks" said "Sorry, I couldn't find an answer to that.").
     */
    @Test
    fun anAcknowledgementIsAnsweredWithoutALookup() = runTest {
        val rig = rig()
        rig.command.answer = { _, _ -> CompactFormat.REPLY }
        rig.lookups = true
        val reply = rig.say("thanks")
        assertEquals(ACKNOWLEDGEMENT_REPLY, reply.text)
        assertEquals(AssistantReply.Outcome.REPLIED, reply.outcome)
        assertTrue("nothing was sent", rig.searched.isEmpty())
        assertTrue(rig.lights.log.isEmpty())
        assertEquals("Request: language model (FunctionGemma), replied, tools none, 5 ms", reply.logLine(5, rig.llm.lastTier?.label))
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
        assertEquals("nothing to load", emptyList<String>(), without.events)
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
    fun removingTheCommandTierFileLeavesTheCommandModelAlone() = runTest {
        val rig = rig()
        rig.llm.prepare(rig.systemPrompt, rig.tools.specs)
        rig.command.available = false
        rig.events.clear()
        assertEquals(Assistant.DIDNT_UNDERSTAND, rig.say("leave the kitchen").text)
        assertEquals(emptyList<String>(), rig.events)
    }

    /**
     * A FunctionGemma file with the right checksum that the runtime will not load: the command model answers alone,
     * and what it passes on gets "didn't understand", not "something went wrong". Nothing else is loaded instead, and
     * the broken file is not tried again on every request.
     */
    @Test
    fun aCommandTierThatWillNotLoadFallsBackToTheCommandModelAlone() = runTest {
        val rig = rig()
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
        val rig = rig()
        rig.command.failLoad = true
        val reply = rig.say("make it cosy in here")
        assertEquals(Assistant.DIDNT_UNDERSTAND, reply.text)
        rig.say("make it cosy in here")
        assertEquals(listOf("command load failed"), rig.events)
    }

    // ---- warming on the wake word -------------------------------------------------------

    /**
     * An idle FunctionGemma is swapped out after ~27 minutes and its first command then costs ~1.6 s instead of ~0.35 s:
     * the wake word touches it, so its pages come back while the user is still speaking.
     */
    @Test
    fun theWakeWordTouchesAnIdleCommandTier() = runTest {
        val rig = rig()
        rig.llm.prepare(rig.systemPrompt, rig.tools.specs)
        rig.events.clear()
        rig.clockMillis += 30 * 60_000L
        assertTrue(rig.llm.warm())
        runCurrent()
        assertEquals(listOf("command touch"), rig.events)
        assertFalse("touched a moment ago", rig.llm.warm())
        runCurrent()
        assertEquals(listOf("command touch"), rig.events)
    }

    @Test
    fun aModelUsedAMomentAgoIsNotTouched() = runTest {
        val rig = rig()
        rig.llm.prepare(rig.systemPrompt, rig.tools.specs)
        rig.command.answer = { _, _ -> "control_lights target=Kitchen action=off" }
        rig.clockMillis += 30 * 60_000L
        rig.say("kitchen off")
        rig.events.clear()
        rig.clockMillis += 20_000L
        assertFalse(rig.llm.warm())
        rig.clockMillis += AssistantLanguageModel.WARM_AFTER_IDLE_MILLIS
        assertTrue(rig.llm.warm())
        runCurrent()
        assertEquals(listOf("command touch"), rig.events)
    }

    @Test
    fun nothingIsTouchedWithoutAWorkingCommandTier() = runTest {
        val missing = rig(commandInstalled = false)
        assertFalse(missing.llm.warm())
        val broken = rig()
        broken.command.failLoad = true
        runCatching { broken.llm.prepare(broken.systemPrompt, broken.tools.specs) }
        broken.clockMillis += 30 * 60_000L
        assertFalse(broken.llm.warm())
        runCurrent()
        assertEquals(listOf("command load failed"), broken.events)
    }

    @Test
    fun aRequestHoldingTheModelIsLeftAlone() = runTest {
        val rig = rig()
        rig.llm.prepare(rig.systemPrompt, rig.tools.specs)
        rig.clockMillis += 30 * 60_000L
        val gate = CompletableDeferred<Unit>()
        rig.command.sendGate = gate
        val request = launch { rig.say("kitchen off") }
        runCurrent()
        assertFalse("the request is already using the model", rig.llm.warm())
        gate.complete(Unit)
        request.join()
        assertFalse(rig.events.any { "touch" in it })
    }

    /** A touch never delays a real request: the request stops it and goes ahead. */
    @Test
    fun aRequestDuringATouchStopsItAndIsNotHeldUp() = runTest {
        val rig = rig()
        rig.llm.prepare(rig.systemPrompt, rig.tools.specs)
        rig.events.clear()
        rig.clockMillis += 30 * 60_000L
        rig.command.touchGate = CompletableDeferred() // never finishes by itself
        assertTrue(rig.llm.warm())
        runCurrent()
        rig.command.answer = { _, _ -> "control_lights target=Kitchen action=off" }
        val reply = rig.say("kitchen off")
        assertEquals(1, rig.lights.log.size)
        assertEquals("Request: language model (FunctionGemma), done, tools control_lights, 1 ms", reply.logLine(1, rig.llm.lastTier?.label))
        assertEquals(listOf("command touch", "command touch stopped", "command open", "command close"), rig.events)
    }
}
