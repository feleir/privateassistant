package dev.privateassistant.assistant

import dev.privateassistant.assistant.eval.EvalCase
import dev.privateassistant.assistant.eval.EvalRunner
import dev.privateassistant.assistant.eval.EvalSuite
import dev.privateassistant.assistant.eval.SampleHome
import dev.privateassistant.core.Device
import dev.privateassistant.core.DeviceKind
import dev.privateassistant.core.ToolCall
import dev.privateassistant.core.ToolResult
import dev.privateassistant.core.ToolSpec
import dev.privateassistant.core.jsonArgs
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The evaluation's judge on what it could not judge before data v4 (docs/MODEL-PLAN.md, "FunctionGemma data v4"): the
 * kitchen tools (registered as the app has them, judged by their answer), the state-aware mute (a TV that reports its
 * mute flag), an expected action that changes nothing because the device is already so (judged by the call), and an
 * acknowledgement that must be answered with a reply (no tool, no lookup, no "nothing").
 */
class EvalJudgeTest {
    /** Answers each request with the line scripted for it, in the compact format a fine-tuned model writes. */
    private class Scripted(private val lines: Map<String, String>) : LlmEngine {
        override val isAvailable = true
        override suspend fun newSession(systemPrompt: String, tools: List<ToolSpec>, history: List<LlmExchange>) = object : LlmSession {
            override suspend fun send(userText: String, preamble: String?) = LlmTurn(lines[userText] ?: "none")
            override suspend fun sendToolResults(results: List<Pair<ToolCall, ToolResult>>) = LlmTurn("")
            override fun close() {}
        }
    }

    private fun run(devices: List<Device>, cases: List<EvalCase>, lines: Map<String, String>, commandData: Int = Int.MAX_VALUE) = runBlocking {
        val engine = CompactEngine(Scripted(lines), CompactEngine.Style.SHORT, chatEngine = null)
        EvalRunner(devices, llm = engine, skipUnderstanding = true, understanding = null, commandData = commandData).run(cases).outcomes.associate { it.case.utterance to it.passed }
    }

    /**
     * Data v7's TV tools: `search_tv` is judged by what reaches the TV, YouTube only (docs/TV.md): YouTube's results link
     * with the words, the same with no app or with YouTube named; for another app nothing is sent, so the call itself is
     * compared (the app named). `tv_status` is a lookup like `home_status`. A file trained on data v6 is not given them,
     * so its `search_tv` line does not parse.
     */
    @Test
    fun tvSearchAndStatusAreJudged() {
        val netflix = ToolCall("search_tv", jsonArgs("query" to "the bear", "app" to "Netflix"))
        val wholeTv = ToolCall("search_tv", jsonArgs("query" to "the bear"))
        val youtube = ToolCall("search_tv", jsonArgs("query" to "cat videos", "app" to "YouTube"))
        val status = ToolCall("tv_status", jsonArgs())
        val cases = listOf(
            case("search netflix for the bear", netflix), case("search netflix for the bear?", netflix), case("search netflix for the bear!", netflix),
            case("search the tv for the bear", wholeTv), case("search the tv for the bear?", wholeTv),
            case("search youtube for cat videos", youtube), case("search youtube for dog videos", youtube),
            case("what's on the tv", status), case("what's on the tv?", status), case("what's on the tv!", status),
        )
        val lines = mapOf(
            "search netflix for the bear" to "search_tv query=\"the bear\" app=Netflix",
            "search netflix for the bear?" to "open_tv_app app=Netflix",
            // Not searched either way, so the call decides: another app is not Netflix.
            "search netflix for the bear!" to "search_tv query=\"the bear\" app=\"Prime Video\"",
            // No app and YouTube send the same link.
            "search the tv for the bear" to "search_tv query=\"the bear\" app=YouTube",
            "search the tv for the bear?" to "search_tv query=\"the bear\" app=Netflix",
            "search youtube for cat videos" to "search_tv query=\"cat videos\"",
            "search youtube for dog videos" to "search_tv query=\"dog videos\" app=YouTube",
            "what's on the tv" to "tv_status",
            "what's on the tv?" to "control_tv action=play",
            "what's on the tv!" to "home_status",
        )
        assertEquals(mapOf(
            "search netflix for the bear" to true, "search netflix for the bear?" to false, "search netflix for the bear!" to false,
            "search the tv for the bear" to true, "search the tv for the bear?" to false,
            "search youtube for cat videos" to true, "search youtube for dog videos" to false,
            "what's on the tv" to true, "what's on the tv?" to false, "what's on the tv!" to false,
        ), run(SampleHome.devices, cases, lines))
        // Data v6's file is given neither tool: the same lines are not understood.
        val v6 = run(SampleHome.devices, cases, lines, commandData = 6)
        assertEquals(false, v6.getValue("search netflix for the bear"))
        assertEquals(false, v6.getValue("what's on the tv"))
    }

    /** Data v8's `what_to_watch` browse tool is judged by its arguments and gated to `commandData >= 8`. */
    @Test
    fun whatToWatchIsJudgedAndGatedToDataV8() {
        val pop = ToolCall("what_to_watch", jsonArgs("show" to "popular"))
        val newNetflix = ToolCall("what_to_watch", jsonArgs("show" to "new", "app" to "Netflix"))
        val both = ToolCall("what_to_watch", jsonArgs("show" to "both"))
        val cases = listOf(
            case("what's popular to watch", pop),
            case("what's popular to watch?", pop),
            case("what's new on netflix", newNetflix),
            case("what's new on netflix?", newNetflix),
            case("what should I watch tonight", both),
        )
        val lines = mapOf(
            "what's popular to watch" to "what_to_watch show=popular",
            "what's popular to watch?" to "what_to_watch show=new",
            "what's new on netflix" to "what_to_watch show=new app=Netflix",
            "what's new on netflix?" to "what_to_watch show=new app=\"Prime Video\"",
            "what should I watch tonight" to "what_to_watch show=both",
        )
        assertEquals(
            mapOf(
                "what's popular to watch" to true,
                "what's popular to watch?" to false,
                "what's new on netflix" to true,
                "what's new on netflix?" to false,
                "what should I watch tonight" to true,
            ),
            run(SampleHome.devices, cases, lines, commandData = 8),
        )
        val v7 = run(SampleHome.devices, cases, lines, commandData = 7)
        assertEquals(false, v7.getValue("what's popular to watch"))
        assertEquals(false, v7.getValue("what's new on netflix"))
    }

    private fun case(say: String, vararg calls: ToolCall, before: List<String> = emptyList()) =
        EvalCase("test", say, listOf(calls.toList()), expectNothing = false, before = before)

    @Test
    fun kitchenToolsAreJudgedByTheirAnswer() {
        val want = ToolCall("convert_units", jsonArgs("amount" to "1", "from" to "cup", "to" to "gram", "ingredient" to "flour"))
        val egg = ToolCall("cooking_time", jsonArgs("food" to "egg", "style" to "soft"))
        val cases = listOf(case("a cup of flour in grams", want), case("a cup of flour in grams?", want), case("a cup of sugar in grams", want),
            case("soft boiled egg", egg), case("soft boiled egg?", egg), case("hard boiled egg", egg), case("no tool", want))
        val passed = run(SampleHome.devices, cases, mapOf(
            // The same call in other words: "one", the same answer.
            "a cup of flour in grams" to "convert_units amount=1 from=cup to=gram ingredient=flour",
            "a cup of flour in grams?" to "convert_units amount=one from=cup to=gram ingredient=flour",
            "a cup of sugar in grams" to "convert_units amount=1 from=cup to=gram ingredient=sugar",
            "soft boiled egg" to "cooking_time food=egg style=soft",
            "soft boiled egg?" to "cooking_time food=egg style=\"soft boiled\"",
            "hard boiled egg" to "cooking_time food=egg style=hard",
        ))
        assertEquals(mapOf(
            "a cup of flour in grams" to true, "a cup of flour in grams?" to true, "a cup of sugar in grams" to false,
            "soft boiled egg" to true, "soft boiled egg?" to true, "hard boiled egg" to false, "no tool" to false,
        ), passed)
    }

    @Test
    fun foodSafetyIsJudgedByItsAnswer() {
        val want = ToolCall("food_safety", jsonArgs("food" to "ground_meat", "about" to "fridge"))
        val cases = listOf(case("mince in the fridge", want), case("mince in the fridge?", want), case("mince in the fridge!", want), case("mince in the fridge.", want))
        val passed = run(SampleHome.devices, cases, mapOf(
            // The same call in another case gives the same answer; another question or food does not. (The parser
            // keeps enum values only, so the tool's aliases are for other callers.)
            "mince in the fridge" to "food_safety food=Ground_Meat about=FRIDGE",
            "mince in the fridge?" to "food_safety food=ground_meat about=fridge",
            "mince in the fridge!" to "food_safety food=ground_meat about=freezer",
            "mince in the fridge." to "food_safety food=ground_poultry about=fridge",
        ))
        assertEquals(mapOf("mince in the fridge" to true, "mince in the fridge?" to true, "mince in the fridge!" to false, "mince in the fridge." to false), passed)
    }

    @Test
    fun muteAndUnmuteAreJudgedOnATvThatReportsItsMute() {
        val mute = ToolCall("control_tv", jsonArgs("action" to "mute"))
        val unmute = ToolCall("control_tv", jsonArgs("action" to "unmute"))
        // The sample TV reports that it is not muted.
        val cases = listOf(
            case("mute it", mute), case("mute it!", mute), case("sound back", unmute, before = listOf("mute the tv")),
            case("sound back!", unmute, before = listOf("mute the tv")),
            // Already unmuted: the right call changes nothing, and doing nothing or the opposite is wrong.
            case("unmute it", unmute), case("unmute it!", unmute), case("unmute it?", unmute),
        )
        val passed = run(SampleHome.devices, cases, mapOf(
            "mute the tv" to "control_tv action=mute",
            "mute it" to "control_tv action=mute", "mute it!" to "control_tv action=unmute",
            "sound back" to "control_tv action=unmute", "sound back!" to "control_tv action=mute",
            "unmute it" to "control_tv action=unmute", "unmute it!" to "none", "unmute it?" to "control_tv action=mute",
        ))
        assertEquals(mapOf(
            "mute it" to true, "mute it!" to false, "sound back" to true, "sound back!" to false,
            "unmute it" to true, "unmute it!" to false, "unmute it?" to false,
        ), passed)
    }

    @Test
    fun aRequestForWhatIsAlreadySoIsJudgedByTheCall() {
        // The sample TV is on: "turn the TV on" changes nothing whatever is answered, so the call decides.
        val on = ToolCall("control_tv", jsonArgs("action" to "on"))
        val passed = run(SampleHome.devices, listOf(case("tv on", on), case("tv on!", on)), mapOf("tv on" to "control_tv action=on", "tv on!" to "none"))
        assertEquals(mapOf("tv on" to true, "tv on!" to false), passed)
    }

    @Test
    fun anAcknowledgementPassesOnlyWithAReply() {
        val cases = listOf("thanks a", "thanks b", "thanks c", "thanks d").map { EvalCase("chat", it, emptyList(), expectNothing = true, expectReply = true) }
        val passed = run(SampleHome.devices, cases, mapOf("thanks a" to "reply", "thanks b" to "chat", "thanks c" to "none", "thanks d" to "control_lights target=Kitchen action=on"))
        assertEquals(mapOf("thanks a" to true, "thanks b" to false, "thanks c" to false, "thanks d" to false), passed)
    }

    @Test
    fun theBuiltInCasesTestTheKitchenToolsAndAcknowledgements() {
        val cases = EvalSuite.build(EvalSuite.loadTemplates(), SampleHome.devices)
        val kitchen = cases.filter { it.category == "kitchen" }
        assertTrue(kitchen.count { c -> c.acceptable.flatten().any { it.name == "convert_units" } } >= 8, kitchen.map { it.utterance }.toString())
        assertTrue(kitchen.count { c -> c.acceptable.flatten().any { it.name == "cooking_time" } } >= 6)
        assertTrue(kitchen.count { c -> c.acceptable.flatten().any { it.name == "food_safety" } } >= 10, "food safety")
        assertTrue(kitchen.count { it.expectNothing } >= 3, "kitchen talk and recipe questions")
        assertTrue(cases.count { it.expectReply } >= 5)
        assertTrue(cases.count { c -> c.acceptable.any { alt -> alt.size >= 3 && alt.all { it.name == "control_lights" } } } >= 3, "everything except")
    }
}
