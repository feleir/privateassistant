package dev.privateassistant.assistant

import dev.privateassistant.core.Agenda
import dev.privateassistant.core.AlarmTool
import dev.privateassistant.core.Home
import dev.privateassistant.core.HomeConfig
import dev.privateassistant.core.LightsTool
import dev.privateassistant.core.ListBook
import dev.privateassistant.core.ListTool
import dev.privateassistant.core.ReminderTool
import dev.privateassistant.core.Routine
import dev.privateassistant.core.RoutineEngine
import dev.privateassistant.core.RunRoutineTool
import dev.privateassistant.core.SceneTool
import dev.privateassistant.core.SearchTvTool
import dev.privateassistant.core.Tool
import dev.privateassistant.core.ToolRegistry
import dev.privateassistant.core.TvStatusTool
import kotlinx.serialization.json.JsonObject
import dev.privateassistant.core.TimerManager
import dev.privateassistant.core.TimerTool
import dev.privateassistant.core.ToolCall
import dev.privateassistant.core.ToolResult
import dev.privateassistant.core.ToolSpec
import dev.privateassistant.core.TvAppTool
import dev.privateassistant.core.TvTool
import dev.privateassistant.core.i18n.Languages
import dev.privateassistant.core.i18n.Prompts
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.runTest
import java.io.File
import java.time.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Every text the models are given, rendered for fixed inputs and compared byte for byte with a golden copy in
 * `src/test/resources/prompts/` (docs/I18N-PLAN.md, phase 0.6b). The models were trained on these exact texts
 * (FunctionGemma on the short prompt and the user turn, the talker on the reply and lookup prompts), so a change here is
 * a change to what the models read: it needs a new training round, not a new golden copy.
 *
 * The goldens were saved from the code before the prompts moved into `lang/en/prompts.properties`. Each run also
 * writes what it rendered to `build/prompts/`, to diff against the goldens when one fails.
 */
class PromptsGoldenTest {
    private val now = LocalDateTime.of(2026, 11, 28, 18, 25)
    private val apps = listOf("Netflix", "BBC iPlayer", "HBO Max")
    private val routines = listOf("Goodnight", "Good Morning", "Movie Night")

    private fun specs(scope: CoroutineScope, withRoutines: Boolean): List<ToolSpec> {
        val home = Home(scope, HomeConfig())
        val agenda = Agenda(scope, TimerManager(scope))
        val engine = RoutineEngine(scope) { ToolResult(true, "") }
        return listOfNotNull(
            LightsTool(home).spec, SceneTool(home).spec, TvTool(home).spec, TvAppTool(home).spec, TimerTool(TimerManager(scope)).spec,
            if (withRoutines) RunRoutineTool(engine) { routines.map { Routine(id = it.lowercase().replace(' ', '-'), name = it) } }.spec else null,
            AlarmTool(agenda).spec, ReminderTool(agenda).spec, ListTool(ListBook()).spec,
        )
    }

    /** Records the instructions and the requests a writer or answerer gives its engine. */
    private class Capture(private val answer: String) : LlmEngine {
        override val isAvailable = true
        val systems = ArrayList<String>()
        val requests = ArrayList<String>()
        override suspend fun newSession(systemPrompt: String, tools: List<ToolSpec>, history: List<LlmExchange>): LlmSession {
            systems += systemPrompt
            return object : LlmSession {
                override suspend fun send(userText: String, preamble: String?): LlmTurn {
                    requests += userText
                    return LlmTurn(answer)
                }
                override suspend fun sendToolResults(results: List<Pair<ToolCall, ToolResult>>) = error("not used")
                override fun close() {}
            }
        }
    }

    private val replyInput = ReplyInput(
        "  turn on the TV and the floor lamp and a timer for ten minutes ",
        listOf(
            ReplyStep(ToolCall("control_tv"), false, "The TV isn't reachable. "),
            ReplyStep(ToolCall("control_lights"), true, "Floor Lamp on."),
            ReplyStep(ToolCall("timer"), true, " Timer set for 10 minutes."),
        ),
    )

    /** Longer than [ModelLookupAnswerer.MAX_TEXT_CHARS], with runs of spaces and new lines, so the request shortens it. */
    private val article = Article(
        "Roux",
        (1..30).joinToString(" ") { "Roux is flour and fat cooked together,  sentence $it of the summary.\n" },
    )

    private fun rendered(): Map<String, String> = buildMap {
        val home = sampleLights() + sampleTv()
        val system = Assistant.systemPrompt(home, apps)
        put("command-system", system)
        put("command-system-no-tv", Assistant.systemPrompt(sampleLights(), apps))
        put("command-system-empty", Assistant.systemPrompt(emptyList()))
        put("command-time", Assistant.timePreamble(now))
        val history = listOf(LlmExchange("turn off the kitchen", "Kitchen off."), LlmExchange("what's the time", "It's 18:20."))
        put("command-turn", LlmPrompt.firstTurn("and the bedroom", Assistant.timePreamble(now), history))
        put("command-turn-time", LlmPrompt.firstTurn("lights on", Assistant.timePreamble(now), emptyList()))
        put("command-turn-bare", LlmPrompt.firstTurn("hello", null, emptyList()))
        put("command-chat", CompactEngine.CHAT_PROMPT)
        put("reply-system", ModelReplyWriter.SYSTEM_PROMPT)
        put("reply-request", ModelReplyWriter.render(replyInput))
        put("reply-request-ack", ModelReplyWriter.render(ReplyInput("thanks", emptyList())))
        put("reply-plain", ModelReplyWriter.plain(replyInput))
        put("lookup-system", ModelLookupAnswerer.INSTRUCTIONS)
        put("lookup-request", ModelLookupAnswerer.request("  what is a roux ", article))
    }

    @Test
    fun everyPromptIsByteForByteItsGoldenCopy() = runTest {
        val all = rendered().toMutableMap()
        val system = all.getValue("command-system")
        all["command-short"] = CompactFormat.shortPrompt(system, specs(backgroundScope, withRoutines = true))
        all["command-short-no-tv"] = CompactFormat.shortPrompt(all.getValue("command-system-no-tv"), specs(backgroundScope, withRoutines = false))
        all["command-short-empty"] = CompactFormat.shortPrompt(all.getValue("command-system-empty"), specs(backgroundScope, withRoutines = false))
        // What the reply writer and the lookup answerer send their engine, in each way of prompting.
        for (prompting in ModelReplyWriter.Prompting.entries) {
            val engine = Capture("The Floor Lamp is on.")
            ModelReplyWriter(engine, budgetMillis = 60_000, prompting = prompting).draft(replyInput)
            all["reply-session-${prompting.name.lowercase()}"] = engine.systems.single() + "\n---\n" + engine.requests.single()
        }
        val talker = Capture("Roux is flour and fat cooked together.")
        ModelLookupAnswerer(talker, budgetMillis = 60_000).draft("  what is a roux ", article)
        all["lookup-session"] = talker.systems.single() + "\n---\n" + talker.requests.single()

        val out = File("build/prompts").apply { mkdirs() }
        for ((name, text) in all) File(out, "$name.txt").writeText(text)
        val missing = all.keys.filter { javaClass.getResource("/prompts/$it.txt") == null }
        assertTrue(missing.isEmpty(), "no golden copy for $missing in src/test/resources/prompts/ (rendered into ${out.absolutePath})")
        for ((name, text) in all) {
            val golden = javaClass.getResource("/prompts/$name.txt")!!.readBytes().toString(Charsets.UTF_8)
            assertEquals(golden, text, "$name differs from its golden copy (rendered into ${out.absolutePath}/$name.txt)")
        }
    }

    /**
     * `search_tv` and `tv_status` (data v7) beside the tools v6 was trained on leave its short prompt byte for byte as it
     * was, and a command tier trained on data v6 is not given them at all ([ToolRegistry.specsFor]).
     */
    @Test
    fun theToolsOfALaterRoundLeaveTheShortPromptAsItWas() = runTest {
        val home = Home(backgroundScope, HomeConfig())
        val later = listOf(SearchTvTool(home).spec, TvStatusTool(home).spec)
        val system = Assistant.systemPrompt(sampleLights() + sampleTv(), apps)
        val golden = javaClass.getResource("/prompts/command-short.txt")!!.readBytes().toString(Charsets.UTF_8)
        val v6 = specs(backgroundScope, withRoutines = true)
        assertEquals(golden, CompactFormat.shortPrompt(system, v6 + later))
        val registry = ToolRegistry(v6.map { s -> object : Tool { override val spec = s; override suspend fun invoke(args: JsonObject) = ToolResult(true, "") } } +
            listOf(SearchTvTool(home), TvStatusTool(home)))
        assertEquals(v6.map { it.name }, registry.specsFor(6).map { it.name })
        assertEquals(golden, CompactFormat.shortPrompt(system, registry.specsFor(6)))
    }

    /**
     * The labels the code writes and reads back are the same in every language (not in the pack), so a translated
     * `reply.system` must show its examples with them, as the requests the talker then reads are written.
     */
    @Test
    fun everyPacksReplyExamplesUseTheFixedLabels() {
        val labels = ModelReplyWriter.Labels
        for (pack in Languages.all) {
            val system = Prompts.of(pack).replySystem()
            for (label in listOf(labels.EXAMPLE, labels.REQUEST, labels.RESULTS, labels.DONE, labels.FAILED, labels.REPLY)) {
                assertTrue(system.lines().any { it.startsWith(label) }, "${pack.tag}: reply.system's examples have no line starting \"$label\"")
            }
        }
    }
}
