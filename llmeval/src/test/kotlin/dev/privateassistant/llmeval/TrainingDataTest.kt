package dev.privateassistant.llmeval

import dev.privateassistant.assistant.CompactCalls
import dev.privateassistant.assistant.CompactFormat
import dev.privateassistant.core.ClockWords
import dev.privateassistant.core.DeviceKind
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
                    target == CompactFormat.REPLY -> assertEquals(CompactCalls.Parsed.Reply, parsed)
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
    fun heldOutSentencesAreDroppedAsEarlierTurnsToo() {
        val out = File.createTempFile("compact", ".jsonl").apply { deleteOnExit() }
        // Every earlier turn matches: no example with one is written.
        val kinds = TrainingData.generate(300, 3, out, emptyList(), compact = true, heldOutEarlier = listOf(Regex(".+")))
        val users = out.readLines().map { ((Json.parseToJsonElement(it).jsonObject["messages"] as JsonArray)[0] as JsonObject)["content"]!!.jsonPrimitive.content }
        assertEquals(300, users.size)
        assertTrue(users.none { u -> u.lines().any { it.startsWith("User: ") } })
        assertTrue((kinds["(dropped: an earlier turn is a held-out sentence)"] ?: 0) > 0, kinds.toString())
    }

    @Test
    fun kitchenCallsAreOnesTheToolsAnswer() {
        val gen = TrainingData(Random(17))
        val tools = dev.privateassistant.core.ToolRegistry(dev.privateassistant.core.KitchenTools.all())
        var checked = 0
        repeat(80) {
            val (devices, config) = gen.home()
            for (ex in gen.examples(devices, config)) for (call in ex.calls) {
                if (call.name !in setOf("convert_units", "cooking_time", "food_safety")) continue
                val result = kotlinx.coroutines.runBlocking { tools.invoke(call) }
                assertTrue(result.ok, "${ex.say} -> $call: ${result.message}")
                checked++
            }
        }
        assertTrue(checked > 200, "checked $checked")
    }

    /**
     * Data v5: `food_safety`, which no model knows yet. Every food of the table and every question (and none) is taught,
     * each call is one the tool answers, and the questions a tool now answers are no longer `chat`.
     */
    @Test
    fun foodSafetyTeachesEveryFoodAndQuestionAndTheToolAnswersThem() {
        val gen = TrainingData(Random(29))
        val tool = dev.privateassistant.core.FoodSafetyTool()
        val foods = HashSet<String>()
        val abouts = HashSet<String?>()
        var calls = 0
        repeat(300) {
            val (devices, config) = gen.home()
            for (ex in gen.examples(devices, config)) {
                if (ex.kind == "recipe" || ex.kind == "general" || ex.kind == "knowledge") {
                    assertTrue(listOf("reheat", "freeze", "fridge", "temperature should").none { it in ex.say }, "a tool answers \"${ex.say}\" now")
                }
                for (call in ex.calls) {
                    if (call.name != "food_safety") continue
                    assertEquals("food_safety", ex.kind)
                    val result = kotlinx.coroutines.runBlocking { tool.invoke(call.args) }
                    assertTrue(result.ok, "${ex.say} -> $call: ${result.message}")
                    foods += call.args.str("food")!!
                    abouts += call.args.str("about")
                    calls++
                }
            }
        }
        assertEquals(dev.privateassistant.core.FoodSafety.keys.toSet(), foods)
        assertEquals(dev.privateassistant.core.FoodSafety.QUESTIONS.toSet() + setOf(null), abouts)
        assertTrue(calls > 400, "checked $calls")
    }

    @Test
    fun everythingExceptIsTheOtherRoomsOneByOne() {
        val gen = TrainingData(Random(19))
        var checked = 0
        repeat(80) {
            val (devices, config) = gen.home()
            val rooms = devices.mapNotNull { it.room }.distinct()
            for (ex in gen.examples(devices, config)) {
                if (ex.kind != "lights_except" && !(ex.kind == "other_lights" && ex.calls.size > 1)) continue
                val targets = ex.calls.map { it.args.str("target")!! }
                assertTrue(ex.calls.size <= 6, "at most 6 calls a turn: ${ex.say}")
                assertEquals(targets.distinct(), targets)
                assertTrue(targets.all { it in rooms }, "$targets not rooms of $rooms")
                // The kept room is named in the request (or the earlier one) and gets no call.
                val kept = rooms - targets.toSet()
                assertTrue(kept.isNotEmpty() && kept.all { k -> (ex.history.map { it.user } + ex.say).any { k.lowercase() in it.lowercase() } }, "${ex.say}: kept $kept")
                checked++
            }
        }
        assertTrue(checked > 40, "checked $checked")
    }

    /** Data v4: long lists too, one to three rooms kept, every other room once, in the prompt's order. */
    @Test
    fun exceptListsVaryInLengthAndFollowThePromptsRoomOrder() {
        val gen = TrainingData(Random(29))
        val lengths = HashMap<Int, Int>()
        val keptCounts = HashMap<Int, Int>()
        repeat(150) {
            val (devices, config) = gen.home()
            val rooms = devices.mapNotNull { it.room }.distinct()
            for (ex in gen.examples(devices, config)) {
                if (ex.kind != "lights_except") continue
                val targets = ex.calls.map { it.args.str("target")!! }
                assertEquals(rooms.filter { it in targets }, targets, "prompt order: ${ex.say}")
                assertEquals(1, ex.calls.map { JsonObject(it.args - "target") }.distinct().size, "one change for every room: ${ex.say}")
                lengths.merge(targets.size, 1, Int::plus)
                keptCounts.merge(rooms.size - targets.size, 1, Int::plus)
            }
        }
        assertTrue((4..6).all { (lengths[it] ?: 0) >= 20 }, "long answers: $lengths")
        assertTrue((1..3).all { (keptCounts[it] ?: 0) >= 20 }, "rooms kept: $keptCounts")
    }

    /**
     * Data v4: acknowledgements are `reply` (a short spoken reply, no tool, no lookup), alone and after an exchange;
     * "no thanks" is `none`; thanks followed by a request is the request.
     */
    @Test
    fun acknowledgementsAreAReplyNeverChat() {
        val gen = TrainingData(Random(31))
        val seen = HashMap<String, Int>()
        repeat(80) {
            val (devices, config) = gen.home()
            for (ex in gen.examples(devices, config)) {
                if (ex.kind !in setOf("thanks", "thanks_request", "chat", "dismiss")) continue
                val words = TrainingData.normalise(ex.say)
                when (ex.kind) {
                    "thanks" -> {
                        assertTrue(ex.calls.isEmpty(), ex.say)
                        assertEquals(CompactFormat.REPLY, gen.compactNoCall(ex), ex.say)
                    }
                    "thanks_request" -> assertTrue(ex.calls.isNotEmpty(), ex.say)
                    // Chat is for questions and conversation, not thanks.
                    "chat" -> assertTrue(listOf("thank", "cheers").none { it in words }, "chat: ${ex.say}")
                    "dismiss" -> if ("thank" in words) assertEquals(CompactFormat.NOTHING, gen.compactNoCall(ex), ex.say)
                }
                seen.merge(if (ex.kind == "thanks" && ex.history.isNotEmpty()) "thanks after" else ex.kind, 1, Int::plus)
            }
        }
        assertTrue(listOf("thanks", "thanks after", "thanks_request").all { (seen[it] ?: 0) >= 10 }, seen.toString())
    }

    @Test
    fun generalQuestionsAndRecipesGoToChatAndMissingKitchenThingsAreSaid() {
        val gen = TrainingData(Random(23))
        val seen = HashSet<String>()
        repeat(60) {
            val (devices, config) = gen.home()
            for (ex in gen.examples(devices, config)) {
                if (ex.kind !in setOf("general", "recipe", "knowledge", "kitchen_missing", "kitchen_ask", "cutoff", "vague", "remark", "kitchen_remark", "fragment")) continue
                assertTrue(ex.calls.isEmpty(), "${ex.kind}: ${ex.say}")
                val target = gen.compactNoCall(ex)
                when (ex.kind) {
                    "general", "recipe", "knowledge" -> assertEquals(CompactFormat.CHAT, target, ex.say)
                    "remark", "kitchen_remark", "fragment" -> assertEquals(CompactFormat.NOTHING, target, ex.say)
                    else -> assertTrue(target.startsWith("ask(") && (target.endsWith("?)") || target.endsWith(".)")), target)
                }
                seen += ex.kind
            }
        }
        assertTrue(seen.containsAll(listOf("general", "recipe", "kitchen_missing", "cutoff", "vague", "remark", "kitchen_remark")), seen.toString())
    }

    /**
     * Data v5: homes with a light group and room named like the TV (as in nlu/data/tv-names-quirks.json). Only "the TV
     * lights", "the lights in the TV room" and the like are the group; "the TV" alone is the TV; the scene of that name
     * is said with "scene" or "mode". No other wording says the name bare for a light ("turn off the tv" must never be
     * lights).
     */
    @Test
    fun lightsNamedLikeTheTvAreSaidWithALightWordAndTheTvAloneIsTheTv() {
        val gen = TrainingData(Random(29))
        val resolver = dev.privateassistant.core.EntityResolver()
        // The plainest wordings equal evaluation templates and are dropped from the training file; most must stay.
        val heldOut = dev.privateassistant.assistant.eval.EvalSuite.loadTemplates().flatMap { listOf(it.say) + it.before }.distinct().map(TrainingData::pattern)
        var homes = 0
        var named = 0
        var kept = 0
        val seen = HashSet<String>()
        repeat(300) {
            val (devices, config) = gen.home()
            val group = devices.firstOrNull { it.kind == DeviceKind.LIGHT_GROUP && resolver.isTvPhrase(it.name) } ?: return@repeat
            homes++
            assertTrue(devices.any { it.kind == DeviceKind.TV })
            // The lights tool reaches the group by its name.
            assertEquals(listOf(group.id), resolver.resolveLights(group.name, devices)?.devices?.map { it.id })
            val name = group.name.lowercase()
            val withLightWord = Regex("\\b$name (lights?|room|area)\\b|\\blights? (on |off )?in the $name\\b")
            for (ex in gen.examples(devices, config)) {
                val said = TrainingData.normalise(ex.say)
                for (call in ex.calls) when (call.name) {
                    "control_lights" -> if (call.args.str("target") == group.name && ex.kind !in setOf("lights_except", "lights_except_long", "other_lights")) {
                        assertEquals("tv_named_lights", ex.kind, ex.say)
                        assertTrue(withLightWord.containsMatchIn(said), ex.say)
                    }
                    "control_tv" -> assertTrue(!withLightWord.containsMatchIn(said) && "light" !in said, "${ex.say} -> the TV")
                    "activate_scene" -> if (call.args.str("scene") == group.name) assertTrue(Regex("\\b(scene|mode)\\b").containsMatchIn(said), ex.say)
                }
                if (ex.kind != "tv_named_lights") continue
                seen += ex.calls.firstOrNull()?.name ?: "none"
                named++
                if (heldOut.none { it.matches(said) }) kept++
            }
        }
        assertTrue(homes >= 30, "$homes homes with lights named like the TV")
        assertEquals(setOf("control_lights", "control_tv", "activate_scene", "none"), seen)
        assertTrue(kept * 2 > named, "$kept of $named left after the evaluation requests are dropped")
    }

    @Test
    fun dataV5TeachesItsKindsWithTheToolsOwnActionsOnly() {
        val gen = TrainingData(Random(31))
        val specs = CompactSpecs.all.associateBy { it.name }
        val kinds = HashMap<String, Int>()
        val answers = HashMap<String, MutableSet<String>>()
        var calls = 0
        repeat(200) {
            val (devices, config) = gen.home()
            val routines = gen.homeRoutines
            for (ex in gen.examples(devices, config, routines)) {
                kinds.merge(ex.kind, 1, Int::plus)
                // Every call of every kind: arguments the tool declares, and one of its values where it lists them.
                for (call in ex.calls) {
                    val props = specs.getValue(call.name).parameters["properties"]!!.jsonObject
                    for ((k, v) in call.args) {
                        val prop = props[k]?.jsonObject ?: fail("${call.name} has no argument $k (\"${ex.say}\")")
                        prop["enum"]?.jsonArray?.map { it.jsonPrimitive.content }?.let { allowed ->
                            assertTrue(v.jsonPrimitive.content in allowed, "${call.name} $k=$v in \"${ex.say}\"")
                        }
                    }
                    calls++
                }
                val answer = ex.compact ?: ex.calls.joinToString(",") { it.name }
                answers.getOrPut(ex.kind) { HashSet() } += if (answer.startsWith("ask(")) "ask" else answer
                when (ex.kind) {
                    "routine_words" -> assertTrue(ex.calls.none { it.name == "run_routine" }, ex.say)
                    "device_number" -> assertTrue(ex.calls.isEmpty() && ex.compact!!.startsWith("ask("), ex.say)
                    "remark_v5" -> assertEquals(CompactFormat.NOTHING, ex.compact, ex.say)
                    "lights_except_long" -> assertTrue(ex.calls.size in 4..6 && ex.calls.all { it.name == "control_lights" }, ex.say)
                    "schema_only" -> assertTrue(ex.calls.none { it.name == "run_routine" }, ex.say)
                }
                // The thermostat and other missing devices are said back, never looked up or sent to the TV.
                if (ex.kind == "unsupported") assertTrue(ex.compact!!.startsWith("ask("), ex.say)
                if (Regex("(?i)\\b(heating|thermostat|degrees)\\b").containsMatchIn(ex.say)) assertTrue(ex.calls.none { it.name == "control_tv" }, ex.say)
            }
        }
        for (k in listOf("routine_words", "lights_except_long", "schema_only", "device_number", "remark_v5")) assertTrue((kinds[k] ?: 0) >= 100, "$k: ${kinds[k]}")
        assertEquals(setOf("none", "alarm", "chat"), answers.getValue("routine_words").toSet())
        assertTrue(answers["schema_only"]!!.containsAll(listOf("timer", "timer,timer", "reminder", "alarm", "ask")), "${answers["schema_only"]}")
        assertTrue(calls > 5000, "$calls calls")
    }

    @Test
    fun dataV6GreetingsRunTheRoutineTheTvAloneIsTheTvAndComparisonsDoNothing() {
        val gen = TrainingData(Random(37))
        val phrases = PhrasesEn(Draw(Random(0)))
        val kinds = HashMap<String, Int>()
        var wordSceneHomes = 0
        var greetingsBesideAWordScene = 0
        repeat(200) {
            val (devices, config) = gen.home()
            val routines = gen.homeRoutines
            val scenes = devices.filter { it.kind == DeviceKind.SCENE }.map { it.name }
            val wordScene = scenes.any { s -> phrases.greetingWordScenes.any { it.equals(s, true) } }
            if (wordScene) wordSceneHomes++
            for (ex in gen.examples(devices, config, routines)) {
                kinds.merge(ex.kind, 1, Int::plus)
                when (ex.kind) {
                    "routine_greeting" -> {
                        val night = ex.say in phrases.bedtime || ex.say in phrases.bedtimeMore
                        val routine = routines.firstOrNull { it.equals(if (night) "Goodnight" else "Good morning", true) }
                        val call = ex.calls.singleOrNull()
                        when {
                            routine != null -> assertEquals(ToolCall("run_routine", dev.privateassistant.core.jsonArgs("name" to routine)), call, ex.say)
                            call != null -> {
                                // Only the home's own bedtime or morning scene, never a scene that merely shares a word.
                                assertEquals("activate_scene", call.name, ex.say)
                                val scene = call.args.str("scene")!!
                                assertTrue(scene in scenes, "$scene is in the prompt")
                                assertTrue(scene.lowercase() in (if (night) phrases.nightScenes else phrases.morningScenes), "${ex.say} -> $scene")
                            }
                            else -> assertEquals(CompactFormat.CHAT, ex.compact, ex.say)
                        }
                        if (wordScene) greetingsBesideAWordScene++
                    }
                    "tv_alone" -> {
                        assertEquals(listOf("control_tv"), ex.calls.map { it.name }, ex.say)
                        assertTrue("light" !in ex.say && " room" !in ex.say && "area" !in ex.say, ex.say)
                    }
                    "comparison" -> {
                        assertEquals(CompactFormat.NOTHING, ex.compact, ex.say)
                        assertTrue(Regex("\\b(than|as bright as|since we)\\b").containsMatchIn(ex.say), ex.say)
                    }
                    "routine_words" -> assertTrue(ex.calls.none { it.name == "run_routine" }, ex.say)
                }
            }
        }
        assertTrue(wordSceneHomes in 70..130, "$wordSceneHomes of 200 homes with a scene that shares a greeting's words")
        assertTrue(greetingsBesideAWordScene >= 120, "$greetingsBesideAWordScene greetings beside such a scene")
        for (k in listOf("routine_greeting", "tv_alone", "comparison")) assertTrue((kinds[k] ?: 0) >= 100, "$k: ${kinds[k]}")
        // Rebalanced: the greetings that run a routine now outnumber the routine words that run none.
        assertTrue(kinds.getValue("routine_greeting") > kinds.getValue("routine_words"), "$kinds")
    }

    @Test
    fun dataV8TeachesWhatToWatchStreamingSearchesAndNearMisses() {
        val gen = TrainingData(Random(43))
        val shows = HashSet<String>()
        var withApp = 0
        var withoutApp = 0
        var streamingWhere = 0
        var streamingIsOn = 0
        val nearMissTools = HashSet<String>()
        var greetingNoRoutine = 0
        repeat(200) {
            val (devices, config) = gen.home()
            val routines = gen.homeRoutines
            val tvApps = gen.homeApps
            for (ex in gen.examples(devices, config, routines, tvApps)) {
                when (ex.kind) {
                    "what_to_watch" -> {
                        val call = ex.calls.single()
                        assertEquals("what_to_watch", call.name, ex.say)
                        val show = call.args.str("show")!!
                        assertTrue(show in setOf("popular", "new", "both"), ex.say)
                        shows += show
                        val app = call.args.str("app")
                        if (app != null) withApp++ else withoutApp++
                    }
                    "tv_search" -> {
                        val s = ex.say.lowercase()
                        val call = ex.calls.singleOrNull()
                        if (call != null) {
                            if (s.startsWith("where ") || s.startsWith("what app has ") || s.startsWith("which app has ")) streamingWhere++
                            if ((s.startsWith("is ") && " on " in s) || s.startsWith("can i watch ") || s.startsWith("does ")) streamingIsOn++
                        }
                    }
                    "tv_near_miss" -> nearMissTools += ex.calls.firstOrNull()?.name ?: ex.compact ?: "none"
                    "greeting_no_routine" -> greetingNoRoutine++
                }
            }
        }
        assertEquals(setOf("popular", "new", "both"), shows)
        assertTrue(withApp >= 100 && withoutApp >= 150, "withApp=$withApp withoutApp=$withoutApp")
        assertTrue(streamingWhere >= 40 && streamingIsOn >= 40, "where=$streamingWhere isOn=$streamingIsOn")
        assertTrue(nearMissTools.containsAll(listOf("get_news", "tv_status", "lists", "open_tv_app", "none", "chat")), nearMissTools.toString())
        assertTrue(greetingNoRoutine >= 150, "greeting_no_routine=$greetingNoRoutine")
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
