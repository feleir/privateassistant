package dev.privateassistant.assistant

import dev.privateassistant.assistant.eval.HomeFile
import dev.privateassistant.core.Command
import dev.privateassistant.core.Device
import dev.privateassistant.core.Home
import dev.privateassistant.core.HomeConfig
import dev.privateassistant.core.LightsTool
import dev.privateassistant.core.SceneTool
import dev.privateassistant.core.StatusTool
import dev.privateassistant.core.ToolCall
import dev.privateassistant.core.ToolRegistry
import dev.privateassistant.core.ToolResult
import dev.privateassistant.core.ToolSpec
import dev.privateassistant.core.TvApp
import dev.privateassistant.core.TvAppTool
import dev.privateassistant.core.TvTool
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * An acronym heard letter by letter. The owner said "Can you turn on the TV lights"; Parakeet wrote "Can you turn on
 * the T V lights", and with a light group called "TV" nothing matched "t v". [SpelledLetters] joins such letters back
 * into one word before the assistant reads the request. Home: nlu/data/tv-names-quirks.json (a light group, a scene and
 * the TV all called "TV"); fake drivers only.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SpelledLettersTest {
    // ---- the rule on its own --------------------------------------------------

    @Test
    fun capitalLettersSeparatedBySpacesBecomeOneWord() {
        assertEquals("Can you turn on the TV lights", SpelledLetters.join("Can you turn on the T V lights"))
        assertEquals("turn on the TV lights", SpelledLetters.join("turn on the T V lights"))
        assertEquals("put BBC on", SpelledLetters.join("put B B C on"))
        assertEquals("TV off", SpelledLetters.join("T V off"))
        assertEquals("is the TV on?", SpelledLetters.join("is the T V on?"))
        assertEquals("turn on the TV, please", SpelledLetters.join("turn on the T V, please"))
        assertEquals("put on a TV show", SpelledLetters.join("put on a T V show"))
    }

    @Test
    fun lettersWithDotsBecomeOneWord() {
        assertEquals("TV off", SpelledLetters.join("T.V. off"))
        assertEquals("TV off", SpelledLetters.join("T.V off"))
        assertEquals("TV off", SpelledLetters.join("T. V. off"))
        assertEquals("open BBC", SpelledLetters.join("open B.B.C."))
    }

    @Test
    fun ordinarySentencesAreLeftAlone() {
        for (text in listOf(
            "I want a light on in the kitchen",
            "can I have a timer for 5 minutes",
            "turn on the TV lights",
            "Is it a good day for a walk",
            "set a timer, I need it",
            "turn on light 5 and light 6",
            "add eggs to the shopping list",
            "",
        )) {
            assertEquals(text, SpelledLetters.join(text), text)
        }
        // Without a name of the home to match, small letters are words ("a"), not spelling.
        assertEquals("turn on the t v lights", SpelledLetters.join("turn on the t v lights"))
    }

    @Test
    fun smallLettersJoinOnlyIntoOneOfTheHomesNames() {
        val names = listOf("TV", "Bed light 1", "Kitchen")
        assertEquals("turn on the tv lights", SpelledLetters.join("turn on the t v lights", names))
        assertEquals("tv off", SpelledLetters.join("t. v. off", names))
        // The zipformer's capitals made small, and the first letter made capital again (Hotwords.sentence, Listening).
        assertEquals("Tv off", SpelledLetters.join("T v off", names))
        assertEquals("T v off", SpelledLetters.join("T v off"))
        // "a" before the spelled name stays a word.
        assertEquals("put on a tv", SpelledLetters.join("put on a t v", names))
        assertEquals("A TV off", SpelledLetters.join("A T V off", names))
        // Letters that spell none of the names stay as they are.
        assertEquals("is it a b c", SpelledLetters.join("is it a b c", names))
    }

    // ---- requests in a home with a light group "TV" ---------------------------

    private val dataDir = File(checkNotNull(ModelUnderstanding.findModelDir()) { "nlu/assets/nlu/en not found" }, "../../../data")
    private val quirks: Pair<List<Device>, HomeConfig> by lazy { HomeFile.load(File(dataDir, "tv-names-quirks.json")) }

    private class Rig(scope: TestScope, devices: List<Device>, config: HomeConfig, val llm: LlmEngine? = null) {
        val lights = FakeDriver("casambi", devices.filter { it.id.startsWith("casambi:") })
        val tv = FakeDriver("androidtv", devices.filter { it.id.startsWith("androidtv:") })
        val home = Home(scope.backgroundScope).also { it.addDriver(lights); it.addDriver(tv); it.updateConfig { config } }
        val tools = ToolRegistry(listOf(LightsTool(home), SceneTool(home), TvTool(home), TvAppTool(home), StatusTool(home)))
        val assistant = Assistant(home, tools, llm, understanding = commandModel)

        suspend fun say(text: String): Pair<AssistantReply, List<Pair<String, Command>>> {
            lights.log.clear()
            tv.log.clear()
            assistant.forgetContext()
            val reply = assistant.handle(text)
            return reply to (lights.log + tv.log)
        }
    }

    @Test
    fun theSpelledTvLightsAreTheLightGroup() = runTest {
        val rig = Rig(this, quirks.first, quirks.second)
        runCurrent()
        for (text in listOf("Can you turn on the T V lights", "turn on the T V lights", "turn on the T.V. lights", "turn on the t v lights")) {
            val (reply, sent) = rig.say(text)
            assertEquals(AssistantReply.Route.FAST_PATH, reply.route, "$text: ${reply.text}")
            assertEquals(listOf("casambi:group:2" to Command.SetPower(true)), sent, "$text: ${reply.text}")
        }
    }

    @Test
    fun theSpelledTvIsTheTv() = runTest {
        val rig = Rig(this, quirks.first, quirks.second)
        runCurrent()
        for (text in listOf("T.V. off", "T V off", "turn off the T V")) {
            val (reply, sent) = rig.say(text)
            assertEquals(listOf("androidtv:main" to Command.SetPower(false)), sent, "$text: ${reply.text}")
        }
    }

    @Test
    fun aSpelledAppIsOpened() = runTest {
        val config = quirks.second.copy(tvApps = quirks.second.tvApps + TvApp("uk.co.bbc.iplayer", "BBC iPlayer"))
        val rig = Rig(this, quirks.first, config)
        runCurrent()
        val (reply, sent) = rig.say("put B B C on")
        assertEquals(listOf("androidtv:main" to Command.LaunchApp("uk.co.bbc.iplayer")), sent, reply.text)
    }

    /** Records what the language model is asked. */
    private class Recorder : LlmEngine {
        override val isAvailable = true
        val asked = ArrayList<String>()
        override suspend fun newSession(systemPrompt: String, tools: List<ToolSpec>, history: List<LlmExchange>): LlmSession =
            object : LlmSession {
                override suspend fun send(userText: String, preamble: String?): LlmTurn {
                    asked += userText
                    return LlmTurn(text = "OK.")
                }
                override suspend fun sendToolResults(results: List<Pair<ToolCall, ToolResult>>): LlmTurn = LlmTurn(text = "OK.")
                override fun close() {}
            }
    }

    @Test
    fun theLanguageModelIsGivenTheJoinedWordAndEverythingElseAsSaid() = runTest {
        val llm = Recorder()
        val rig = Rig(this, quirks.first, quirks.second, llm)
        runCurrent()
        rig.say("what's the weather like in the U K tomorrow afternoon, roughly speaking")
        rig.say("what's the weather like in the north tomorrow afternoon, roughly speaking")
        assertEquals(
            listOf("what's the weather like in the UK tomorrow afternoon, roughly speaking", "what's the weather like in the north tomorrow afternoon, roughly speaking"),
            llm.asked,
        )
    }

    @Test
    fun anAlternativeIsReadWithItsLettersJoined() = runTest {
        val rig = Rig(this, quirks.first, quirks.second)
        runCurrent()
        // The top hypothesis is not a command; the spelled one is, once joined.
        val choice = rig.assistant.choose(listOf(Hypothesis("turn on the tea fee", 0.5f), Hypothesis("turn on the T V lights", 0.4f)), addressed = true)
        assertEquals(1, choice.index, choice.toString())
    }
}
