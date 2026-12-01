package dev.privateassistant.llmeval

import dev.privateassistant.assistant.Assistant
import dev.privateassistant.assistant.CompactFormat
import dev.privateassistant.core.Agenda
import dev.privateassistant.core.AlarmTool
import dev.privateassistant.core.ListBook
import dev.privateassistant.core.ListTool
import dev.privateassistant.core.ReminderTool
import dev.privateassistant.core.Routine
import dev.privateassistant.core.RoutineEngine
import dev.privateassistant.core.RunRoutineTool
import dev.privateassistant.assistant.LlmExchange
import dev.privateassistant.assistant.LlmPrompt
import dev.privateassistant.core.Capability
import dev.privateassistant.core.ClockFormat
import dev.privateassistant.core.ClockStyle
import dev.privateassistant.core.Command
import dev.privateassistant.core.ConvertUnitsTool
import dev.privateassistant.core.CookingTimeTool
import dev.privateassistant.core.FoodSafety
import dev.privateassistant.core.FoodSafetyTool
import dev.privateassistant.core.Ingredients
import dev.privateassistant.core.KitchenTools
import dev.privateassistant.core.Device
import dev.privateassistant.core.DeviceDriver
import dev.privateassistant.core.DeviceKind
import dev.privateassistant.core.EntityResolver
import dev.privateassistant.core.DeviceState
import dev.privateassistant.core.DriverStatus
import dev.privateassistant.core.HttpFetcher
import dev.privateassistant.core.Home
import dev.privateassistant.core.HomeConfig
import dev.privateassistant.core.LightsTool
import dev.privateassistant.core.NewsProvider
import dev.privateassistant.core.NewsTool
import dev.privateassistant.core.SceneTool
import dev.privateassistant.core.SearchTvTool
import dev.privateassistant.core.StatusTool
import dev.privateassistant.core.TimeTool
import dev.privateassistant.core.TimerManager
import dev.privateassistant.core.TimerTool
import dev.privateassistant.core.ToolCall
import dev.privateassistant.core.ToolRegistry
import dev.privateassistant.core.ToolResult
import dev.privateassistant.core.ToolSpec
import dev.privateassistant.core.TvAppCatalog
import dev.privateassistant.core.TvAppTool
import dev.privateassistant.core.TvStatusTool
import dev.privateassistant.core.TvTool
import dev.privateassistant.core.WeatherProvider
import dev.privateassistant.core.WeatherTool
import dev.privateassistant.core.WhatToWatchTool
import dev.privateassistant.core.jsonArgs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneOffset
import kotlin.random.Random

/**
 * Generates fine-tuning conversations from the tool schemas, on random homes with random names.
 *
 * Everything the model sees is produced by the app's own code: the instructions come from
 * [Assistant.systemPrompt], the tools from the real tool classes, the request from [LlmPrompt.firstTurn]
 * with the same time preamble, and tool results from running the real tools against the random home.
 * The phrasings are written for this generator; [decontaminate] drops any that equal an evaluation
 * template, so the evaluation cases stay held out.
 *
 * The generator is language-neutral (docs/I18N-PLAN.md, phase 0.7): it decides what each example asks for, which
 * calls answer it, how often, and in which homes. The words, the home's names and the spoken answers come from a
 * phrase set, [Phrases]: [PhrasesEn] by default; another language passes its own (`TrainingData(random, ::PhrasesEs)`).
 *
 * Output: one JSON object per line, `{"kind", "system", "tools", "messages": [...]}` with OpenAI-style
 * messages (`tool_calls` on assistant turns, `role: tool` results), which `finetune/train.py` renders
 * with the base model's own chat template.
 *
 * In the compact format ([render] with `compact`), the system turn is [CompactFormat.shortPrompt] (the
 * home's names only), there are no tools, and the one assistant turn is what [CompactFormat.write] makes
 * of the expected calls, or `none`, `ask(...)` or `chat` ([Example.compact]): exactly what
 * `CompactEngine` with `Style.SHORT` shows the model and parses back.
 */
class TrainingData(private val random: Random, phrases: (Draw) -> Phrases = ::PhrasesEn) {

    /** The words of the data, drawing from [random] as the generator does. */
    private val ph: Phrases = phrases(Draw(random))

    // ---- names --------------------------------------------------------------

    /** The household's routine names for one generated home. */
    fun routines(): List<String> {
        val base = if (random.nextInt(10) < 7) ph.builtInRoutines else ph.builtInRoutines.shuffled(random).take(random.nextInt(0, 3))
        return base + ph.ownRoutines.shuffled(random).take(random.nextInt(0, 3))
    }

    fun home(): Pair<List<Device>, HomeConfig> {
        val rooms = ph.roomPool.shuffled(random).take(random.nextInt(2, 8))
        val devices = ArrayList<Device>()
        var n = 0
        val usedNames = HashSet<String>()
        for (room in rooms) {
            repeat(random.nextInt(1, 4)) {
                var name: String
                var tries = 0
                do {
                    val prefix = ph.lightPrefixes.random(random)
                    val head = ph.lightHeads.random(random)
                    name = when (random.nextInt(4)) {
                        0 -> ph.roomLightName(room, head)
                        else -> ph.lightName(prefix, head)
                    }
                    tries++
                } while ((name.lowercase() in usedNames || name.lowercase() in ph.reserved || name.equals(room, true)) && tries < 20)
                if (name.lowercase() in usedNames) return@repeat
                usedNames += name.lowercase()
                val caps = when (random.nextInt(4)) {
                    0 -> setOf(Capability.ON_OFF)
                    1 -> setOf(Capability.ON_OFF, Capability.DIM)
                    2 -> setOf(Capability.ON_OFF, Capability.DIM, Capability.COLOR_TEMP)
                    else -> setOf(Capability.ON_OFF, Capability.DIM, Capability.COLOR_TEMP, Capability.COLOR)
                }
                val on = random.nextBoolean()
                devices += Device(
                    "gen:unit:${++n}", name, DeviceKind.LIGHT, caps,
                    DeviceState(on = on, level = if (Capability.DIM in caps) (if (on) random.nextInt(2, 11) / 10f else 0f) else null, colorTempK = if (Capability.COLOR_TEMP in caps) 2700 else null),
                    room = room, colorTempRangeK = if (Capability.COLOR_TEMP in caps) 2200..6000 else null,
                )
            }
        }
        val lights = devices.toList()
        ph.groupNames.shuffled(random).take(random.nextInt(0, 3)).forEachIndexed { i, g ->
            devices += Device("gen:group:$i", g, DeviceKind.LIGHT_GROUP, setOf(Capability.ON_OFF, Capability.DIM), memberIds = lights.shuffled(random).take(random.nextInt(1, lights.size + 1)).map { it.id })
        }
        ph.sceneNames.filter { it.lowercase() !in ph.reserved }.shuffled(random).take(random.nextInt(0, 5)).forEachIndexed { i, s ->
            devices += Device("gen:scene:$i", s, DeviceKind.SCENE, setOf(Capability.ACTIVATE))
        }
        // Data v6: in half the homes, a scene that shares a word with the bedtime and morning greetings ("Film Night",
        // "Morning Coffee"), so [dataV6]'s greetings are said where such a scene is in the prompt and still run the routine.
        if (random.nextBoolean()) {
            ph.greetingWordScenes.filter { s -> s.lowercase() !in ph.reserved && devices.none { it.name.equals(s, true) } }.randomOrNull(random)?.let { s ->
                devices += Device("gen:scene:word", s, DeviceKind.SCENE, setOf(Capability.ACTIVATE))
            }
        }
        if (random.nextInt(10) < 7) {
            devices += Device(
                "tv:main", "TV", DeviceKind.TV, setOf(Capability.ON_OFF, Capability.MEDIA_REMOTE, Capability.VOLUME, Capability.APP_LAUNCH, Capability.TEXT_INPUT),
                DeviceState(on = random.nextBoolean(), volume = 0.3f, currentApp = ph.apps.random(random)),
            )
        }
        val config = HomeConfig(defaultRoom = if (random.nextInt(3) == 0) rooms.random(random) else null, locationName = "home", latitude = 51.5, longitude = 0.0)
        homeRoutines = routines()
        // As the app does: the catalog's names for apps the TV has, the TV's own label for others; a third of
        // the homes with a TV have no list yet (the household has not added any), so there is no "TV apps:" line.
        homeApps = if (devices.any { it.kind == DeviceKind.TV } && random.nextInt(3) > 0) {
            (catalogApps.shuffled(random).take(random.nextInt(2, 10)) + otherApps.shuffled(random).take(random.nextInt(0, 4))).shuffled(random)
        } else emptyList()
        // Data v5: lights named like the TV, as in nlu/data/tv-names-quirks.json (a Casambi group and room "TV", the
        // lights around the TV, and a scene "TV"). Only [tvNamedLights] speaks of them, so no other example says "the tv" for a light.
        // A quarter of the homes with a TV in data v5; a third from data v6, with more requests for the TV alone ([dataV6]).
        if (devices.any { it.kind == DeviceKind.TV } && random.nextInt(3) == 0) {
            val name = ph.tvGroupNames.pick()
            val caps = setOf(Capability.ON_OFF, Capability.DIM)
            val units = (1..random.nextInt(1, 4)).map { i ->
                val on = random.nextBoolean()
                Device("gen:tvlight:$i", ph.tvLightName(name, i), DeviceKind.LIGHT, caps, DeviceState(on = on, level = if (on) 0.5f else 0f), room = name)
            }
            devices += units
            devices += Device("gen:group:tv", name, DeviceKind.LIGHT_GROUP, caps, room = name, memberIds = units.map { it.id })
            if (random.nextBoolean()) devices += Device("gen:scene:tv", name, DeviceKind.SCENE, setOf(Capability.ACTIVATE))
        }
        return devices to config
    }

    /** A light, group, room or scene named like the TV ("TV", "Telly"): data v5's [tvNamedLights] examples are the only ones about it. */
    private fun tvNamed(name: String?) = name != null && EntityResolver().isTvPhrase(name)

    private val catalogApps = TvAppCatalog.entries.map { it.name }
    private val otherApps = ph.apps.filter { TvAppCatalog.byName(it) == null }
    /** Streaming video services in [TvAppCatalog] for `what_to_watch` and What-to-watch streaming searches. */
    private val streamingApps = listOf(
        "Netflix", "Prime Video", "Disney+", "HBO Max", "Apple TV", "Paramount+", "SkyShowtime",
        "Crunchyroll", "BBC iPlayer", "Pluto TV", "Tubi", "Rakuten TV", "MUBI",
        "Movistar Plus+", "RTVE Play", "ATRESplayer", "Mitele", "Filmin", "Play Suisse", "RSI Play",
    )
    private val commonStreamingApps = listOf("Netflix", "Prime Video", "Disney+", "HBO Max", "Apple TV", "Paramount+", "BBC iPlayer")

    /** Spoken forms of [app]: its catalog aliases plus `"… plus"` for names ending in `+` ("disney plus", "paramount plus"). */
    private fun spokenApp(app: String): String {
        val base = TvAppCatalog.byName(app)?.takeIf { it.name.equals(app, true) }?.aliases.orEmpty()
        val plus = if (app.endsWith("+")) listOf(app.removeSuffix("+").lowercase() + " plus") else emptyList()
        val aliases = (base + plus).distinct()
        return if (aliases.isNotEmpty() && random.nextInt(5) < 2) aliases.pick() else lc(app)
    }

    /** TV apps of the home made by the last [home] call (empty without a TV, or when it has no list yet). */
    var homeApps: List<String> = emptyList()
        private set

    /**
     * The app's instructions for [devices], with the home's "TV apps:" line after the TV line, as the app
     * gives the models the TV's installed apps. The instructions are the language pack's (`command.system`), the labels
     * [CompactFormat.Labels], the same in every language.
     */
    fun systemPrompt(devices: List<Device>, tvApps: List<String>): String {
        val base = Assistant.systemPrompt(devices)
        val labels = CompactFormat.Labels
        if (tvApps.isEmpty() || labels.TV_APPS in base) return base
        return base.replace("${labels.ONE_TV}\n", "${labels.ONE_TV}\n${labels.TV_APPS} ${tvApps.joinToString(", ")}\n")
    }

    /** Routines of the home made by the last [home] call (routines live outside [Device]s). */
    var homeRoutines: List<String> = ph.builtInRoutines
        private set

    // ---- requests ------------------------------------------------------------

    /**
     * One request and what the model should do: [calls] (possibly empty) and, when nothing is called, [answer]
     * (native format) and [compact]: `none`, `ask(...)` or `chat` (compact format; see [compactNoCall]).
     */
    data class Example(
        val kind: String,
        val say: String,
        val calls: List<ToolCall>,
        val answer: String? = null,
        val history: List<LlmExchange> = emptyList(),
        val compact: String? = null,
    )

    private fun pct(): Pair<Int, String> {
        val n = listOf(5, 10, 15, 20, 25, 30, 35, 40, 45, 50, 55, 60, 65, 70, 75, 80, 85, 90, 95, 100).random(random)
        return n to ph.percent(n)
    }

    private fun <T> List<T>.pick() = random(random)

    private fun lc(s: String) = if (random.nextInt(3) == 0) s else s.lowercase()

    private fun lights(call: Map<String, Any?>) = ToolCall(LightsTool.NAME, jsonArgs(*call.toList().toTypedArray()))

    fun examples(devices: List<Device>, config: HomeConfig, routines: List<String> = homeRoutines, tvApps: List<String> = homeApps): List<Example> {
        // Lights, rooms, groups and scenes named like the TV are left to tvNamedLights: the wordings below say a
        // room or group bare ("the tv"), which is the TV. Every room still counts where all of them are meant.
        val lights = devices.filter { it.kind == DeviceKind.LIGHT && !tvNamed(it.room) }
        val rooms = lights.mapNotNull { it.room }.distinct()
        val allRooms = devices.filter { it.kind == DeviceKind.LIGHT }.mapNotNull { it.room }.distinct()
        val groups = devices.filter { it.kind == DeviceKind.LIGHT_GROUP && !tvNamed(it.name) }
        val scenes = devices.filter { it.kind == DeviceKind.SCENE && !tvNamed(it.name) }
        val hasTv = devices.any { it.kind == DeviceKind.TV }
        val out = ArrayList<Example>()

        // A target: a room, a light or a group, said the way people say it.
        fun target(): Pair<String, String> {
            val r = random.nextInt(10)
            return when {
                r < 5 && rooms.isNotEmpty() -> rooms.pick().let { room -> room to ph.roomTarget(room).pick() }
                r < 9 || groups.isEmpty() -> lights.pick().name.let { name -> name to ph.lightTarget(name).pick() }
                else -> groups.pick().name.let { g -> g to ph.groupTarget(g).pick() }
            }
        }

        // On and off.
        repeat(6) {
            val (t, said) = target()
            val on = random.nextBoolean()
            val phr = if (on) ph.turnOn(said) else ph.turnOff(said)
            out += Example("lights_onoff", phr.pick(), listOf(lights(mapOf("target" to t, "action" to if (on) "on" else "off"))))
        }
        if (rooms.isNotEmpty()) {
            val room = rooms.pick()
            val on = random.nextBoolean()
            val r = lc(room)
            val say = (if (on) ph.roomOn(r) else ph.roomOff(r)).pick()
            out += Example("lights_onoff", say, listOf(lights(mapOf("target" to room, "action" to if (on) "on" else "off"))))
        }
        // Everything.
        run {
            val on = random.nextInt(3) == 0
            val say = (if (on) ph.allOn else ph.allOff).pick()
            out += Example("lights_all", say, listOf(lights(mapOf("target" to "all", "action" to if (on) "on" else "off"))))
            if (random.nextInt(4) == 0) {
                val (n, say2) = ph.allLevels.pick()
                out += Example("lights_all", say2, listOf(lights(mapOf("target" to "all", "brightness" to n))))
            }
        }
        // Brightness.
        repeat(3) {
            val (t, said) = target()
            val (n, text) = pct()
            val say = ph.setLevel(said, text).pick()
            out += Example("lights_level", say, listOf(lights(mapOf("target" to t, "brightness" to n))))
        }
        run {
            val (t, said) = target()
            val (n, say) = ph.levelWords(said).pick()
            out += Example("lights_level", say, listOf(lights(mapOf("target" to t, "brightness" to n))))
        }
        // Relative: dimming and brightening verbs, about 25 (10 for "a little"), as the tool describes.
        repeat(4) {
            val (t, said) = target()
            val up = random.nextBoolean()
            val (delta, say) = (if (up) ph.brighter(said) else ph.dimmer(said)).pick()
            out += Example("lights_relative", say, listOf(lights(mapOf("target" to t, "brightness_change" to delta))))
        }
        // White tone and colour.
        lights.filter { it.can(Capability.COLOR_TEMP) }.takeIf { it.isNotEmpty() }?.let { whites ->
            val l = whites.pick()
            val n = lc(l.name)
            val (white, say) = ph.whiteTones(n).pick()
            out += Example("lights_white", say, listOf(lights(mapOf("target" to l.name, "white" to white))))
            if (random.nextInt(3) == 0) {
                val k = listOf(2200, 2700, 3000, 3500, 4000, 5000, 6000).pick()
                out += Example("lights_white", ph.kelvin(n, k).pick(), listOf(lights(mapOf("target" to l.name, "kelvin" to k))))
            }
            l.room?.takeIf { random.nextInt(3) == 0 }?.let { room ->
                val (w, say2) = ph.roomWhite(room).pick()
                out += Example("lights_white", say2, listOf(lights(mapOf("target" to room, "white" to w))))
            }
        }
        lights.filter { it.can(Capability.COLOR) }.takeIf { it.isNotEmpty() }?.let { colours ->
            val l = colours.pick()
            val n = lc(l.name)
            val c = ph.colours.pick()
            val say = ph.colour(n, c).pick()
            out += Example("lights_color", say, listOf(lights(mapOf("target" to l.name, "color" to c))))
        }
        // Two things at once, the same or different actions.
        if (rooms.size >= 2) {
            val (a, b) = rooms.shuffled(random).take(2)
            val on = random.nextBoolean()
            val word = if (on) "on" else "off"
            out += Example(
                "lights_two", ph.twoRooms(a, b, word).pick(),
                listOf(lights(mapOf("target" to a, "action" to word)), lights(mapOf("target" to b, "action" to word))),
            )
            if (random.nextBoolean()) {
                val other = if (on) "off" else "on"
                out += Example(
                    "lights_two", ph.twoRoomsMixed(a, b, word, other).pick(),
                    listOf(lights(mapOf("target" to a, "action" to word)), lights(mapOf("target" to b, "action" to other))),
                )
            }
        }
        // Indirect: complaints and what the user is doing. Too dark means on or brighter, too bright means
        // dimmer (never off), leaving a room means off, as the app's instructions say.
        repeat(if (rooms.isEmpty()) 0 else 3) {
            val room = rooms.pick()
            val r = lc(room)
            val (call, say) = ph.indirect(r).pick()
            out += Example("lights_indirect", say, listOf(lights(mapOf("target" to room) + call)))
        }
        // Here, when the tablet knows its room.
        config.defaultRoom?.let {
            val (call, say) = ph.here().pick()
            out += Example("lights_here", say, listOf(lights(mapOf("target" to "here") + call)))
        }
        // Scenes.
        if (scenes.isNotEmpty()) {
            repeat(3) {
                val s = scenes.pick().name
                val n = lc(s)
                val say = ph.scene(n).pick()
                out += Example("scene", say, listOf(ToolCall(SceneTool.NAME, jsonArgs("scene" to s))))
            }
        }
        // TV.
        if (hasTv) {
            repeat(4) {
                val (action, say, amount) = ph.tvCommands.pick()
                out += Example("tv", say, listOf(ToolCall(TvTool.NAME, jsonArgs("action" to action, "amount" to amount))))
            }
            out += tvApps(tvApps)
        } else if (random.nextInt(3) == 0) {
            out += Example("no_tv", ph.noTv.pick(), emptyList(), ph.noTvAnswer)
        }
        // Timers.
        run {
            val (seconds, say) = ph.timers.pick()
            out += Example("timer", say, listOf(ToolCall(TimerTool.NAME, jsonArgs("action" to "start", "seconds" to seconds))))
            if (random.nextInt(2) == 0) {
                val label = ph.timerLabels.pick()
                val m = listOf(3, 5, 8, 10, 12, 20, 25, 4, 6, 15, 40).pick()
                out += Example("timer", ph.labelTimer(m, label).pick(), listOf(ToolCall(TimerTool.NAME, jsonArgs("action" to "start", "seconds" to m * 60, "label" to label))))
            }
            if (random.nextInt(3) == 0) out += Example("timer", ph.cancelTimer.pick(), listOf(ToolCall(TimerTool.NAME, jsonArgs("action" to "cancel"))))
            if (random.nextInt(3) == 0) out += Example("timer", ph.timerStatus.pick(), listOf(ToolCall(TimerTool.NAME, jsonArgs("action" to "status"))))
        }
        // Information.
        repeat(2) {
            val (call, say) = ph.info().pick()
            out += Example("info", say, listOf(call))
        }
        if (lights.isNotEmpty() && random.nextBoolean()) {
            val light = lights.pick().name
            val l = lc(light)
            out += Example("status", ph.lightStatus(l).pick(), listOf(ToolCall(StatusTool.NAME, jsonArgs("target" to light))))
        }
        // Nothing to do: questions, chat, things the home does not have, and "leave it".
        run {
            val (q, a) = ph.knowledge.pick()
            out += Example("knowledge", q, emptyList(), a)
            val (say, answer) = (ph.chat + if (routines.none { it.equals(ph.morningRoutine, true) }) listOf(ph.morningChat) else emptyList()).pick()
            out += Example("chat", say, emptyList(), answer)
            ph.dismiss.pick().let {
                out += Example("dismiss", it, emptyList(), ph.okay, compact = CompactFormat.NOTHING)
            }
            val missing = (ph.roomPool - rooms.toSet()).pick()
            out += Example(
                "missing_room", ph.missingRoom(missing).pick(),
                emptyList(), ph.noLightsIn(missing),
                compact = CompactFormat.ask(ph.askMissingRoom(missing)),
            )
            val (thing, verb) = ph.unsupported.pick()
            // Data v5: said back (ask) rather than looked up (chat, until v4); a number in it is never the TV's volume.
            val cannot = ph.cannotControl(thing)
            out += Example("unsupported", verb, emptyList(), cannot, compact = CompactFormat.ask(cannot))
            val (t, said) = target()
            out += Example("dont", ph.dont(said).pick(), emptyList(), ph.leaveIt)
            out += Example("no_context", ph.noContext.pick(), emptyList(), ph.whichLight)
            // "Undo" with nothing done before: the app has nothing to put back.
            if (random.nextInt(3) == 0) out += Example(
                "no_context", ph.undoNothing.pick(), emptyList(), ph.nothingToUndo,
                compact = CompactFormat.ask(ph.nothingToUndo),
            )
            // Two lights sharing a word: ask rather than guess.
            val heads = lights.groupBy { ph.head(it.name).lowercase() }.filter { it.key !in ph.genericHeads && it.value.size >= 2 && it.value.none { d -> d.name.equals(it.key, true) } }
            heads.entries.randomOrNull(random)?.let { (head, same) ->
                val question = ph.whichOne(same.map { it.name })
                // Several wordings: the plainest ones equal evaluation templates and are dropped.
                repeat(2) {
                    out += Example("ambiguous", ph.ambiguousHead(head).pick(), emptyList(), question)
                }
            }
            ph.ignoredAudio.pick().let { out += Example("noise", it, emptyList(), ph.didntCatch) }
        }
        // These calls, like everything above them, draw from the one [random] in turn, so their order fixes what a seed gives: a call
        // moved, added or dropped changes every draw after it, and a past round's seed no longer regenerates its training file.
        out += hardNegatives(lights, rooms, scenes, hasTv, ::target)
        out += missingNames(lights, scenes)
        out += statusQuestions(lights, rooms, hasTv)
        out += alarms()
        out += reminders()
        out += lists()
        out += routineRequests(routines, scenes)
        out += corrections(lights, rooms)
        // Data v3 (docs/MODEL-PLAN.md, "FunctionGemma data v3").
        out += otherLights(lights, rooms, allRooms)
        out += doNothingV3(lights, groups, scenes, hasTv)
        // Data v5 (docs/MODEL-PLAN.md, "FunctionGemma data v5").
        out += tvNamedLights(devices)
        out += foodSafety()
        out += dataV5(lights, rooms, allRooms, routines, hasTv)
        // Data v6 (docs/MODEL-PLAN.md, "FunctionGemma data v6").
        out += dataV6(devices, lights, rooms, scenes, routines)
        // Data v7 (docs/MODEL-PLAN.md, "FunctionGemma data v7").
        out += dataV7(devices, lights, rooms, scenes, routines, tvApps)
        // Data v8 (docs/MODEL-PLAN.md, "FunctionGemma data v8").
        out += dataV8(devices, tvApps)
        out += kitchen()
        out += generalQuestions()
        // Data v4 (docs/MODEL-PLAN.md, "FunctionGemma data v4").
        out += acknowledgements(lights, rooms, hasTv)
        // Follow-ups, with the earlier exchange as the app passes it.
        if (lights.isNotEmpty()) repeat(2) {
            val light = lights.pick()
            val l = light.name
            val earlier = ph.lightEarlier(l).pick()
            val options = ph.followups()
            if (light.can(Capability.COLOR_TEMP)) options += ph.followupWhite()
            if (light.can(Capability.COLOR)) options += ph.followupColour()
            val (call, say) = options.pick()
            out += Example("followup", say, listOf(lights(mapOf("target" to l) + call)), history = listOf(earlier))
        }
        if (rooms.size >= 2) {
            val (a, b) = rooms.shuffled(random).take(2)
            val word = if (random.nextBoolean()) "on" else "off"
            out += Example(
                "followup", ph.sameFor(b).pick(),
                listOf(lights(mapOf("target" to b, "action" to word))), history = listOf(ph.turnRoom(a, word)),
            )
        }
        // A new request after a light or TV command is its own request, not about the light.
        if (lights.isNotEmpty()) {
            val l = lights.pick().name
            val earlier = ph.lightEarlierShort(l).pick()
            val (calls, say, compact) = ph.newRequests().pick()
            val kind = when {
                calls.isNotEmpty() -> "followup"
                compact == CompactFormat.REPLY -> "thanks"
                else -> "chat"
            }
            out += Example(kind, say, calls, answer = if (calls.isEmpty()) ph.okay else null, history = listOf(earlier), compact = compact)
        }
        if (hasTv && random.nextInt(2) == 0) {
            val (history, call, say) = ph.tvFollowups().pick()
            out += Example("followup", say, listOf(ToolCall(TvTool.NAME, jsonArgs("action" to call))), history = listOf(history))
        }
        return out
    }

    /**
     * Requests that name a real device or tool and must still change nothing: negation, reported speech,
     * talking to someone else, descriptions, hypotheticals and "I'll do it myself". The largest source of
     * wrong actions measured (docs/MODEL-PLAN.md): a word check cannot catch them, the model has to learn them.
     */
    private fun hardNegatives(lights: List<Device>, rooms: List<String>, scenes: List<Device>, hasTv: Boolean, target: () -> Pair<String, String>): List<Example> {
        if (lights.isEmpty()) return emptyList()
        val out = ArrayList<Example>()
        val people = ph.people
        fun none(kind: String, say: String) = Example(kind, say, emptyList(), ph.leaveIt, compact = CompactFormat.NOTHING)
        repeat(2) {
            val (_, said) = target()
            out += none("negation", ph.negation(said).pick())
        }
        run {
            val (_, said) = target()
            out += none("reported", ph.reported(said).pick())
        }
        run {
            val (_, said) = target()
            val who = people.pick()
            out += none("someone_else", ph.someoneElse(who, said).pick())
        }
        // Remarks about light in general: no request in them (a complaint about now is one, see "lights_indirect").
        if (rooms.isNotEmpty() && random.nextBoolean()) {
            val r = lc(rooms.pick())
            out += none("description", ph.roomDescription(r).pick())
        }
        if (random.nextInt(3) == 0) {
            out += none("description", ph.otherDescription.pick())
        }
        run {
            val (_, said) = target()
            out += none("description", ph.lightDescription(said).pick())
        }
        run {
            val (_, said) = target()
            out += none("hypothetical", ph.hypothetical(said).pick())
        }
        if (scenes.isNotEmpty() && random.nextBoolean()) {
            val sc = lc(scenes.pick().name)
            out += none("negation", ph.sceneNegation(sc).pick())
        }
        if (hasTv && random.nextBoolean()) {
            out += none("negation", ph.tvNegation.pick())
        }
        if (random.nextBoolean()) {
            out += none("negation", ph.otherNegation.pick())
        }
        return out
    }

    /**
     * Opening the home's TV apps by the name in its "TV apps:" line, or by the catalog's name when the home has
     * no list ([TvAppTool] opens a catalog app either way); an app it cannot open is a question, and a mention
     * that asks for nothing changes nothing.
     */
    private fun tvApps(installed: List<String>): List<Example> {
        val out = ArrayList<Example>()
        val installedKeys = installed.map { it.lowercase() }.toSet()
        fun wording(a: String) = ph.openApp(a).pick()
        // What the user may say for an app: its name, or one of the catalog's other names for it ("prime", "disney").
        fun spoken(app: String): String {
            val aliases = TvAppCatalog.byName(app)?.takeIf { it.name.equals(app, true) }?.aliases.orEmpty()
            return if (aliases.isNotEmpty() && random.nextInt(3) == 0) aliases.pick() else lc(app)
        }
        repeat(if (installed.isEmpty()) 2 else 3) {
            val app = if (installed.isEmpty()) catalogApps.pick() else installed.pick()
            out += Example("tv_app", wording(spoken(app)), listOf(ToolCall(TvAppTool.NAME, jsonArgs("app" to app))))
        }
        otherApps.filter { it.lowercase() !in installedKeys && installedKeys.none { k -> k.startsWith(it.lowercase()) || it.lowercase().startsWith(k) } }.randomOrNull(random)?.let { app ->
            if (random.nextBoolean()) out += Example(
                "missing_app", ph.missingApp(app).pick(), emptyList(),
                ph.appNotOnTv(app), compact = CompactFormat.ask(ph.askMissingApp(app)),
            )
        }
        if (random.nextBoolean()) {
            val a = lc(installed.ifEmpty { catalogApps }.pick())
            out += Example("mention", ph.appMention(a).pick(), emptyList(), ph.okay, compact = CompactFormat.NOTHING)
        }
        return out
    }

    /** A light or scene this home does not have: ask, never pick another one. */
    private fun missingNames(lights: List<Device>, scenes: List<Device>): List<Example> {
        val out = ArrayList<Example>()
        val have = lights.map { it.name.lowercase() }.toSet()
        val missing = (ph.lightHeads.map { ph.lightName(ph.lightPrefixes.filter { p -> p.isNotEmpty() }.pick(), it) } + ph.oddLights)
            .filter { it.lowercase() !in have && it.lowercase() !in ph.reserved && lights.none { d -> d.name.lowercase().endsWith(ph.head(it.lowercase())) } }
        if (missing.isNotEmpty() && lights.isNotEmpty()) {
            val m = missing.pick()
            out += Example(
                "missing_light", ph.missingLight(m).pick(),
                emptyList(), ph.unknownLight(m), compact = CompactFormat.ask(ph.askMissingLight(m)),
            )
        }
        val sceneNames = scenes.map { it.name.lowercase() }.toSet()
        ph.oddScenes.filter { it.lowercase() !in sceneNames }.randomOrNull(random)?.let { sc ->
            if (random.nextBoolean()) out += Example(
                "missing_scene", ph.missingScene(sc).pick(),
                emptyList(), ph.noScene(sc), compact = CompactFormat.ask(ph.askMissingScene(sc)),
            )
        }
        return out
    }

    /** Questions about the state are a lookup, not an action. */
    private fun statusQuestions(lights: List<Device>, rooms: List<String>, hasTv: Boolean): List<Example> {
        val out = ArrayList<Example>()
        if (rooms.isNotEmpty() && random.nextBoolean()) {
            val room = rooms.pick()
            val r = lc(room)
            out += Example("status", ph.roomStatus(r).pick(), listOf(ToolCall(StatusTool.NAME, jsonArgs("target" to room))))
        }
        if (lights.isNotEmpty() && random.nextInt(3) == 0) {
            val l = lights.pick().name
            out += Example("status", ph.lightStatusMore(l).pick(), listOf(ToolCall(StatusTool.NAME, jsonArgs("target" to l))))
        }
        // Data v7: what the TV is doing is `tv_status` (home_status on the TV until v6, which says the same sentence).
        if (hasTv && random.nextInt(3) == 0) {
            out += Example("tv_status", ph.tvStatus.pick(), listOf(ToolCall(TvStatusTool.NAME, jsonArgs())))
        }
        if (random.nextInt(3) == 0) {
            out += Example("status", ph.allStatus.pick(), listOf(ToolCall(StatusTool.NAME, jsonArgs())))
        }
        return out
    }

    /**
     * Alarms on this tablet: only the arguments the user said, the time as said; a question about them is a lookup.
     * Clock times ([Phrases.clockTimes]) are read by [dev.privateassistant.core.ClockWords.parseTime].
     */
    private fun alarms(): List<Example> {
        val out = ArrayList<Example>()
        fun alarm(vararg args: Pair<String, Any?>) = ToolCall(AlarmTool.NAME, jsonArgs(*args))
        val t = ph.clockTimes.pick()
        val r = random.nextInt(10)
        out += when {
            r < 4 -> Example("alarm", ph.alarmAt(t).pick(), listOf(alarm("action" to "set", "time" to t)))
            r < 6 -> ph.days.pick().let { d -> Example("alarm", ph.alarmOnDay(t, d).pick(), listOf(alarm("action" to "set", "time" to t, "day" to d))) }
            r < 8 -> ph.alarmRepeats.pick().let { (rep, said) ->
                Example("alarm", ph.alarmRepeat(t, said).pick(), listOf(alarm("action" to "set", "time" to t, "repeat" to rep)))
            }
            else -> ph.alarmLabels.pick().let { l -> Example("alarm", ph.alarmLabel(l, t).pick(), listOf(alarm("action" to "set", "time" to t, "label" to l))) }
        }
        val more = listOf(
            Example("alarm", ph.alarmCancelAt(t).pick(), listOf(alarm("action" to "cancel", "time" to t))),
            Example("alarm", ph.alarmCancel.pick(), listOf(alarm("action" to "cancel"))),
            Example("alarm", ph.alarmCancelAll.pick(), listOf(alarm("action" to "cancel_all"))),
            // Questions about alarms read them out; they never set one.
            Example("alarm", ph.alarmList(t).pick(), listOf(alarm("action" to "list"))),
            Example("alarm", ph.alarmStop.pick(), listOf(alarm("action" to "stop"))),
            Example("alarm", ph.alarmSnooze.pick(), listOf(alarm("action" to "snooze"))),
            listOf(5, 10, 15, 20).pick().let { m -> Example("alarm", ph.alarmSnoozeFor(m).pick(), listOf(alarm("action" to "snooze", "minutes" to m))) },
        )
        out += more.shuffled(random).take(if (random.nextInt(3) == 0) 2 else 1)
        return out
    }

    /** Reminders: "text" as said, and either a clock time (optionally a day) or a delay; a question about them is a lookup. */
    private fun reminders(): List<Example> {
        val out = ArrayList<Example>()
        fun rem(vararg args: Pair<String, Any?>) = ToolCall(ReminderTool.NAME, jsonArgs(*args))
        val text = ph.reminderTexts.pick()
        val r = random.nextInt(10)
        out += when {
            r < 4 -> ph.reminderTimes.pick().let { t -> Example("reminder", ph.remindAt(text, t).pick(), listOf(rem("action" to "add", "text" to text, "time" to t))) }
            r < 7 -> ph.durations.pick().let { d -> Example("reminder", ph.remindIn(text, d).pick(), listOf(rem("action" to "add", "text" to text, "in" to d))) }
            else -> ph.reminderTimes.pick().let { t -> ph.days.pick().let { d -> Example("reminder", ph.remindOnDay(text, t, d).pick(), listOf(rem("action" to "add", "text" to text, "time" to t, "day" to d))) } }
        }
        // A telling word of the reminder ("bins", "dentist"), not a filler such as "out".
        val about = ph.reminderTopic(text)
        val more = listOf(
            // Questions about reminders read them out; they never add one.
            Example("reminder", ph.reminderList(about, text).pick(), listOf(rem("action" to "list"))),
            Example("reminder", ph.reminderCancelAbout(about).pick(), listOf(rem("action" to "cancel", "about" to about))),
            Example("reminder", ph.reminderCancelText(text).pick(), listOf(rem("action" to "cancel", "about" to text))),
            Example("reminder", ph.reminderCancelAll.pick(), listOf(rem("action" to "cancel_all"))),
        )
        out += more.shuffled(random).take(if (random.nextInt(3) == 0) 2 else 1)
        return out
    }

    /** The shopping and to-do lists; `list` only when the user named one (the default is shopping). */
    private fun lists(): List<Example> {
        val out = ArrayList<Example>()
        fun list(vararg args: Pair<String, Any?>) = ToolCall(ListTool.NAME, jsonArgs(*args))
        val item = ph.shoppingItems.pick()
        val task = ph.todoItems.pick()
        val shop = ph.shoppingWords.pick()
        val todo = ph.todoWords.pick()
        val adds = listOf(
            Example("lists", ph.addShopping(item).pick(), listOf(list("action" to "add", "list" to "shopping", "items" to item))),
            Example("lists", ph.addDefault(item).pick(), listOf(list("action" to "add", "items" to item))),
            Example("lists", ph.addShop(item, shop).pick(), listOf(list("action" to "add", "list" to "shopping", "items" to item))),
            Example("lists", ph.addTodo(task).pick(), listOf(list("action" to "add", "list" to "todo", "items" to task))),
            Example("lists", ph.addTodoWord(task, todo).pick(), listOf(list("action" to "add", "list" to "todo", "items" to task))),
        )
        out += adds.pick()
        val more = listOf(
            Example("lists", ph.removeShopping(item).pick(), listOf(list("action" to "remove", "list" to "shopping", "items" to item))),
            Example("lists", ph.removeDefault(item).pick(), listOf(list("action" to "remove", "items" to item))),
            Example("lists", ph.removeTodo(task).pick(), listOf(list("action" to "remove", "list" to "todo", "items" to task))),
            Example("lists", ph.tickOff(task).pick(), listOf(list("action" to "remove", "items" to task))),
            // Questions about a list read it; they never add to it.
            Example("lists", ph.readShopping(shop).pick(), listOf(list("action" to "read", "list" to "shopping"))),
            Example("lists", ph.readDefault.pick(), listOf(list("action" to "read"))),
            Example("lists", ph.readTodo(todo).pick(), listOf(list("action" to "read", "list" to "todo"))),
            Example("lists", ph.clearShopping(shop).pick(), listOf(list("action" to "clear", "list" to "shopping"))),
            Example("lists", ph.clearDefault.pick(), listOf(list("action" to "clear"))),
            Example("lists", ph.clearTodo(todo).pick(), listOf(list("action" to "clear", "list" to "todo"))),
        )
        out += more.shuffled(random).take(if (random.nextBoolean()) 2 else 1)
        if (random.nextInt(3) == 0) {
            val other = lc(ph.otherLists.pick())
            out += Example(
                "missing_list", ph.missingList(item, other).pick(), emptyList(),
                ph.onlyTwoLists, compact = CompactFormat.ask(ph.askWhichList),
            )
        }
        return out
    }

    /**
     * The household's routines, by the name in the prompt's "Routines:" line, with any verb; bedtime and
     * morning phrases run Goodnight and Good morning when the home has them (a scene of that kind otherwise,
     * else it is conversation). A name that is also a scene's is left out: either answer could be meant.
     */
    private fun routineRequests(routines: List<String>, scenes: List<Device>): List<Example> {
        val out = ArrayList<Example>()
        fun key(s: String) = s.lowercase().replace(Regex("[^a-z]"), "")
        val sceneKeys = scenes.map { key(it.name) }
        fun clashes(name: String) = sceneKeys.any { it.contains(key(name)) || key(name).contains(it) }
        fun run(name: String) = listOf(ToolCall(RunRoutineTool.NAME, jsonArgs("name" to name)))
        val usable = routines.filterNot(::clashes)
        repeat(minOf(3, usable.size)) {
            val name = usable.pick()
            val n = lc(name)
            // The built-in routines said without some of their words, as people do.
            val alias = ph.routineAliases(name, sceneKeys)
            val said = if (alias != null && random.nextBoolean()) alias.pick() else n
            out += Example("routine", ph.runRoutine(said).pick(), run(name))
        }
        val night = routines.firstOrNull { it.equals(ph.nightRoutine, true) }
        val nightScene = scenes.firstOrNull { it.name.lowercase() in ph.nightScenes }?.name
        if (random.nextBoolean()) {
            val say = ph.bedtime.pick()
            out += when {
                night != null -> Example("routine", say, run(night))
                nightScene != null -> Example("scene", say, listOf(ToolCall(SceneTool.NAME, jsonArgs("scene" to nightScene))))
                else -> Example("chat", say, emptyList(), ph.goodNight)
            }
        }
        val morning = routines.firstOrNull { it.equals(ph.morningRoutine, true) }
        val morningScene = scenes.firstOrNull { it.name.lowercase() in ph.morningScenes }?.name
        if (random.nextInt(3) == 0) {
            val say = ph.morningGreetings.pick()
            out += when {
                morning != null -> Example("routine", say, run(morning))
                morningScene != null -> Example("scene", say, listOf(ToolCall(SceneTool.NAME, jsonArgs("scene" to morningScene))))
                else -> Example("chat", say, emptyList(), ph.goodMorning)
            }
        }
        // A routine the home does not have: ask, never run another one.
        if (random.nextInt(4) == 0) {
            val missing = (ph.ownRoutines + ph.oddRoutines).filter { m -> routines.none { it.equals(m, true) } && !clashes(m) }.randomOrNull(random)
            if (missing != null) out += Example(
                "missing_routine", ph.missingRoutine(missing).pick(), emptyList(),
                ph.noRoutine(missing), compact = CompactFormat.ask(ph.askMissingRoutine(missing)),
            )
        }
        return out
    }

    /**
     * "No, the bedroom" and "undo that" after a light command, with the earlier exchange as the app passes it.
     * The model has no undo tool ([Assistant] puts lights back itself when the command model reads "undo"), so
     * undo is the command that reverses the last one: off after on, the opposite change after a dim.
     */
    private fun corrections(lights: List<Device>, rooms: List<String>): List<Example> {
        val out = ArrayList<Example>()
        if (rooms.size >= 2) {
            val (a, b) = rooms.shuffled(random).take(2)
            val word = if (random.nextBoolean()) "on" else "off"
            out += Example(
                "correction", ph.correction(a, b).pick(),
                listOf(lights(mapOf("target" to b, "action" to word))), history = listOf(ph.turnRoom(a, word)),
            )
        }
        val undo = ph.undo
        if (lights.isNotEmpty()) {
            val l = lights.pick().name
            val on = random.nextBoolean()
            out += Example(
                "correction", undo.pick(),
                listOf(lights(mapOf("target" to l, "action" to if (on) "off" else "on"))),
                history = listOf(ph.switched(l, if (on) "on" else "off")),
            )
        }
        if (lights.isNotEmpty() && random.nextBoolean()) {
            val (t, said) = listOf(lights.pick().name.let { it to lc(it) }).plus(rooms.map { it to ph.theRoom(it) }).pick()
            val dim = random.nextBoolean()
            out += Example(
                "correction", undo.pick(),
                listOf(lights(mapOf("target" to t, "brightness_change" to if (dim) 25 else -25))),
                history = listOf(if (dim) ph.dimmed(said, t) else ph.brightened(said, t)),
            )
        }
        if (rooms.size >= 2 && random.nextInt(3) == 0) {
            val (a, b) = rooms.shuffled(random).take(2)
            val on = random.nextBoolean()
            val word = if (on) "on" else "off"
            val back = if (on) "off" else "on"
            out += Example(
                "correction", undo.pick(),
                listOf(lights(mapOf("target" to a, "action" to back)), lights(mapOf("target" to b, "action" to back))),
                history = listOf(ph.twoRoomsEarlier(a, b, word)),
            )
        }
        return out
    }

    // ---- data v3 ---------------------------------------------------------------

    /**
     * "Everything except the X" and "the other lights". The prompt lists rooms and lights but not which light is in
     * which room, and not the tablet's own room, so:
     * - everything except a room is the other rooms, one call each (`except` is not in the tool's schema);
     * - "the other rooms" after a room command is the same;
     * - "the rest of the room" after a light is the whole room when the room is evident (the light is named after it,
     *   or the user said it), which also sends the first light its state again;
     * - otherwise, or relative to "here", the model cannot know the lights meant, so it asks.
     */
    private fun otherLights(lights: List<Device>, rooms: List<String>, allRooms: List<String> = rooms): List<Example> {
        val out = ArrayList<Example>()
        if (lights.isEmpty()) return out
        fun each(targets: List<String>, call: Map<String, Any?>) = targets.map { lights(mapOf("target" to it) + call) }
        // The app runs at most 6 calls a turn (Assistant.MAX_CALLS_PER_ROUND). Data v4: several per home, more of them in
        // homes with many rooms, one to three rooms kept, and more kinds of change (v3 dropped or repeated a room in long
        // answers). The answer is always the other rooms in the order of the prompt's "Rooms:" line.
        // Rooms named like the TV are never kept (said bare, "the tv" is the TV), but they are among the other rooms.
        if (rooms.size >= 2) repeat(if (rooms.size <= 3) 2 else rooms.size - 1) {
            exceptRooms(rooms, allRooms)?.let { out += it }
        }
        // "The other rooms" after a command for one or two rooms.
        if (rooms.size >= 2 && random.nextInt(4) < 3) {
            val earlierRooms = if (rooms.size >= 4 && random.nextInt(3) == 0) rooms.shuffled(random).take(2) else listOf(rooms.pick())
            val others = allRooms - earlierRooms.toSet()
            if (others.size <= 6) {
                val word = if (random.nextInt(3) == 0) "on" else "off"
                val said = ph.spokenRooms(earlierRooms)
                out += Example(
                    "other_lights", ph.otherRooms.pick(),
                    each(others, mapOf("action" to word)), history = listOf(ph.roomsEarlier(said, word, earlierRooms)),
                )
            }
        }
        // "The rest of the room" after one light, when the room is evident.
        val named = lights.filter { l -> l.room != null && ph.isNamedAfterRoom(l.name, l.room!!) }
        if (random.nextBoolean()) {
            val light = (if (named.isNotEmpty() && random.nextBoolean()) named.pick() else lights.pick())
            val room = light.room!!
            val roomSaid = random.nextBoolean()
            val evident = roomSaid || ph.isNamedAfterRoom(light.name, room)
            val word = if (random.nextBoolean()) "on" else "off"
            val earlier = if (roomSaid) ph.lightInRoomEarlier(light.name, room, word) else ph.lightEarlierWord(light.name, word)
            val say = if (evident && random.nextBoolean()) ph.restOfRoom(room).pick() else ph.restOfThatRoom.pick()
            out += if (evident) Example("other_lights", say, listOf(lights(mapOf("target" to room, "action" to word))), history = listOf(earlier))
            else Example("other_lights", say, emptyList(), ph.whichRoom, history = listOf(earlier), compact = CompactFormat.ask(ph.whichRoom))
        }
        // Relative to the tablet's room, or to nothing: the model cannot tell which lights are meant.
        if (random.nextInt(3) == 0) {
            out += Example("other_lights", ph.otherLightsVague.pick(), emptyList(), ph.whichLights, compact = CompactFormat.ask(ph.whichLights))
        }
        return out
    }

    /**
     * Data v4: "everything except the X (and the Y)": one call per other room, in the prompt's order, never one for a
     * kept room. Null when the other rooms would be more than the app's six calls a turn.
     */
    private fun exceptRooms(rooms: List<String>, allRooms: List<String> = rooms, keep: Int? = null): Example? {
        val count = keep?.coerceAtMost(rooms.size - 1) ?: when (random.nextInt(10)) {
            in 0..5 -> 1
            in 6..8 -> 2
            else -> 3
        }.coerceAtMost(minOf(3, rooms.size - 1))
        // The kept rooms in the order said, which need not be the prompt's.
        val kept = rooms.shuffled(random).take(count)
        val others = allRooms.filter { it !in kept }
        if (others.isEmpty() || others.size > 6) return null
        val k = ph.spokenRooms(kept)
        val (n, nText) = pct()
        val (call, say) = when (random.nextInt(20)) {
            in 0..8 -> mapOf("action" to "off") to ph.exceptOff(k).pick()
            in 9..13 -> mapOf("action" to "on") to ph.exceptOn(k).pick()
            in 14..15 -> mapOf("brightness_change" to -25) to ph.exceptDim(k).pick()
            16 -> mapOf("brightness_change" to 25) to ph.exceptBrighten(k).pick()
            else -> mapOf("brightness" to n) to ph.exceptLevel(k, nText).pick()
        }
        return Example("lights_except", say, others.map { lights(mapOf("target" to it) + call) })
    }

    // ---- data v5 ---------------------------------------------------------------

    /**
     * Data v5 (docs/MODEL-PLAN.md, "FunctionGemma data v5"): what fg-v4 got wrong, in other wordings than the built-in
     * cases (which stay held out). Each part has its own kind, so the dev split scores it on its own:
     * - `routine_words`: questions and statements with a routine's words ("get up", "morning", "bed", "a new day") that
     *   run no routine: alarms read out or stopped, a lookup, or nothing;
     * - `lights_except_long`: "everything except" in homes with five or more rooms, four to six calls;
     * - `schema_only`: timer, reminder and routine requests that tempt an action or argument the tools do not have
     *   (pause, move, snooze a reminder, a routine at a later time): the tools' own actions, or a question;
     * - `device_number`: a number for a device the home does not have (heating, thermostat, oven): said back, never the
     *   TV's volume;
     * - `remark_v5`: remarks, complaints and refused or reported wishes about the lights, the TV and other devices: nothing
     *   (the command model learns the same, docs/NLU.md iteration 13). A complaint about now with "too" stays a request
     *   ("lights_indirect").
     */
    private fun dataV5(lights: List<Device>, rooms: List<String>, allRooms: List<String>, routines: List<String>, hasTv: Boolean): List<Example> {
        val out = ArrayList<Example>()
        fun none(kind: String, say: String) = Example(kind, say, emptyList(), ph.okay, compact = CompactFormat.NOTHING)
        fun ask(kind: String, say: String, question: String) = Example(kind, say, emptyList(), question, compact = CompactFormat.ask(question))
        fun alarm(action: String) = listOf(ToolCall(AlarmTool.NAME, jsonArgs("action" to action)))

        // Routine words that ask for no routine: one or two a home in data v5, which pushed the bedtime and morning
        // greetings off their routine; one from data v6, beside [dataV6]'s greetings that do run it.
        run {
            out += when (random.nextInt(20)) {
                in 0..9 -> none("routine_words", ph.routineRemarks.pick())
                in 10..13 -> Example("routine_words", ph.wakeQuestions.pick(), alarm("list"))
                in 14..16 -> Example("routine_words", ph.imUp.pick(), alarm("stop"))
                else -> Example("routine_words", ph.sleepQuestions.pick(), emptyList(), ph.lookUp, compact = CompactFormat.CHAT)
            }
        }

        // Long "everything except" lists in big homes: one or two rooms kept, four to six calls.
        if (allRooms.size >= 5 && rooms.size >= 2) repeat(2) {
            exceptRooms(rooms, allRooms, keep = if (random.nextInt(3) == 0) 2 else 1)?.takeIf { it.calls.size >= 4 }?.let { out += it.copy(kind = "lights_except_long") }
        }

        // Only the tools' own actions and arguments.
        val routine = routines.firstOrNull { it.equals(ph.nightRoutine, true) || it.equals(ph.morningRoutine, true) } ?: routines.firstOrNull()
        val label = ph.timerLabels.pick()
        val m = listOf(5, 10, 15, 20, 25, 30, 8, 12).pick()
        val mins = ph.minutes(m)
        out += when (random.nextInt(if (routine != null) 13 else 11)) {
            0, 1 -> Example("schema_only", ph.stopTimer(label).pick(), listOf(ToolCall(TimerTool.NAME, jsonArgs("action" to "cancel"))))
            2 -> Example("schema_only", ph.labelTimerStatus(label).pick(), listOf(ToolCall(TimerTool.NAME, jsonArgs("action" to "status"))))
            3, 4 -> Example("schema_only", ph.resetTimer(mins, m).pick(), listOf(ToolCall(TimerTool.NAME, jsonArgs("action" to "cancel")), ToolCall(TimerTool.NAME, jsonArgs("action" to "start", "seconds" to m * 60))))
            5 -> ask("schema_only", ph.pauseTimer(label).pick(), ph.cantPauseTimer)
            6 -> ask("schema_only", ph.extendTimer(label, mins).pick(), ph.cantChangeTimer)
            7 -> Example("schema_only", ph.remindersWhen.pick(), listOf(ToolCall(ReminderTool.NAME, jsonArgs("action" to "list"))))
            8 -> ask("schema_only", ph.moveReminder.pick(), ph.cantMoveReminder)
            9 -> ask("schema_only", ph.snoozeReminder.pick(), ph.cantSnoozeReminder)
            10 -> Example("schema_only", ph.alarmsWhen.pick(), alarm("list"))
            else -> {
                val name = routine!!
                val r = lc(name)
                ask("schema_only", ph.routineLater(r).pick(), ph.onlyNow(name))
            }
        }

        // A number for a device the home does not have.
        run {
            val (thing, say) = ph.deviceNumbers.pick()
            out += ask("device_number", say, ph.cannotControl(thing))
        }

        // Remarks and refused or reported wishes: nothing.
        val people = ph.remarkPeople
        val colours = ph.remarkColours
        repeat(if (rooms.isNotEmpty()) 2 else 1) {
            val who = people.pick()
            val c = colours.pick()
            val room = rooms.randomOrNull(random)?.let(::lc)
            val light = lights.randomOrNull(random)?.name?.let(::lc)
            val things = ArrayList<String>()
            if (room != null) things += ph.roomRemarks(room, who, c)
            if (light != null) things += ph.lightRemarks(light, who, c)
            if (hasTv) things += ph.tvRemarks(who)
            things += ph.deviceRemarks(who)
            out += none("remark_v5", things.pick())
        }
        return out
    }

    // ---- data v6 ---------------------------------------------------------------

    /**
     * Data v6 (docs/MODEL-PLAN.md, "FunctionGemma data v6"): what fg-v5 got newly wrong, in other wordings than the
     * evaluation cases (which stay held out), each part its own kind so the dev split scores it on its own:
     * - `routine_greeting`: bedtime and morning greetings ("night night", "put the house to bed", "morning, house"), two
     *   a home where a scene shares their words ([Phrases.greetingWordScenes], "Film Night"), one elsewhere: the Goodnight
     *   or Good morning routine when the home has it, else its bedtime or morning scene ([Phrases.nightScenes]), else
     *   chat. Never another scene, and never a scene the prompt does not list. fg-v5 ran "night night" as Movie Night;
     * - `tv_alone`: "the TV" alone, six a home with a light group named like the TV: always the TV (fg-v5 switched the
     *   group off for "switch the TV off"). [tvNamedLights] keeps the group with a light word;
     * - `comparison`: a light or room compared with another or with how it used to be ("brighter than the old one"):
     *   nothing (fg-v5 dimmed it). A complaint about now with "too" stays a request (`lights_indirect`).
     */
    private fun dataV6(devices: List<Device>, lights: List<Device>, rooms: List<String>, scenes: List<Device>, routines: List<String>): List<Example> {
        val out = ArrayList<Example>()
        fun run(name: String) = listOf(ToolCall(RunRoutineTool.NAME, jsonArgs("name" to name)))

        // Greetings, the routine's even where a scene shares their words.
        val night = routines.firstOrNull { it.equals(ph.nightRoutine, true) }
        val morning = routines.firstOrNull { it.equals(ph.morningRoutine, true) }
        val nightScene = scenes.firstOrNull { it.name.lowercase() in ph.nightScenes }?.name
        val morningScene = scenes.firstOrNull { it.name.lowercase() in ph.morningScenes }?.name
        val wordScene = scenes.any { s -> ph.greetingWordScenes.any { it.equals(s.name, true) } }
        repeat(if (wordScene) 2 else 1) {
            val bed = random.nextInt(5) < 3
            val say = if (bed) (ph.bedtime + ph.bedtimeMore).pick() else (ph.morningGreetings + ph.morningMore).pick()
            val routine = if (bed) night else morning
            val scene = if (bed) nightScene else morningScene
            out += when {
                routine != null -> Example("routine_greeting", say, run(routine))
                scene != null -> Example("routine_greeting", say, listOf(ToolCall(SceneTool.NAME, jsonArgs("scene" to scene))))
                else -> Example("routine_greeting", say, emptyList(), if (bed) ph.goodNight else ph.goodMorning, compact = CompactFormat.CHAT)
            }
        }

        // The TV alone, where a light group is named like it.
        if (devices.any { it.kind == DeviceKind.LIGHT_GROUP && tvNamed(it.name) } && devices.any { it.kind == DeviceKind.TV }) repeat(6) {
            val (action, say) = ph.tvAlone.pick()
            out += Example("tv_alone", say, listOf(ToolCall(TvTool.NAME, jsonArgs("action" to action))))
        }

        // Comparisons: remarks, nothing to do.
        if (lights.isNotEmpty()) repeat(if (random.nextBoolean()) 2 else 1) {
            val (a, b) = lights.shuffled(random).let { it[0] to it.getOrNull(1) }
            val (r1, r2) = rooms.shuffled(random).let { it.getOrNull(0) to it.getOrNull(1) }
            val say = if (devices.any { it.kind == DeviceKind.TV } && random.nextInt(8) == 0) ph.tvComparisons.pick()
            else ph.comparisons(lc(a.name), b?.name?.let(::lc), r1?.let(::lc), r2?.let(::lc)).pick()
            out += Example("comparison", say, emptyList(), ph.okay, compact = CompactFormat.NOTHING)
        }
        return out
    }

    // ---- data v7 ---------------------------------------------------------------

    /**
     * Data v7 (docs/MODEL-PLAN.md, "FunctionGemma data v7"): the two TV tools first taught in it ([SearchTvTool],
     * [TvStatusTool], `ToolSpec.firstCommandData = 7`) and fg-v6's readable mistakes, each part its own kind:
     * - `tv_search`: `search_tv query=… [app=…]`, the query in the user's words; `app` is the household's name for the
     *   app (its "TV apps:" line, or the catalog's name when the home has no list), said by name or by an alias
     *   ("prime", "disney"); no app for the whole TV. A search with no words asks [Phrases.tvSearchWhat]; an app the
     *   home does not have asks which app, as for opening one;
     * - `tv_status`: what the TV is doing ("what's on the tv", "what's playing", "is the tv on"): `tv_status`, never a
     *   key ([statusQuestions] has a few more);
     * - `tv_search_followup`: after a search, "play it" or "open the first one" is the OK key (`control_tv
     *   action=select`), "go down one" the arrow, "search YouTube instead" the same words in another app, "now search for
     *   X" a new search in the same place; after a status question, "pause it" and "turn it up" are the TV;
     * - `tv_near_miss`: one word from another tool: "what's on the shopping list" reads the list, "put Netflix on" opens
     *   it, "search the web for …" is `chat` (the lookup, never the TV), "find my phone" is nothing, and talk about
     *   searching or watching is nothing;
     * - `greeting_no_routine`: bedtime and morning greetings in a home without the matching routine: its bedtime or
     *   morning scene, else `chat`; never another routine, never an invented one (fg-v6 ran "Lights at sunset" and
     *   `run_routine name=sleep`). Where the routine exists the greeting runs it (the owner's decision of 29 November,
     *   [dataV6]'s `routine_greeting`);
     * - `refused_tone`: someone else's wish for a white tone or a colour that the speaker turned down: nothing (fg-v6 set
     *   the bedroom to warm white for "she'd like the Bedroom a warmer white but it's fine as it is");
     * - `undo_alone`: "undo" with nothing before it: there is nothing to undo, never a TV key (fg-v6 pressed rewind).
     */
    private fun dataV7(devices: List<Device>, lights: List<Device>, rooms: List<String>, scenes: List<Device>, routines: List<String>, installed: List<String>): List<Example> {
        val out = ArrayList<Example>()
        fun none(kind: String, say: String) = Example(kind, say, emptyList(), ph.okay, compact = CompactFormat.NOTHING)
        fun ask(kind: String, say: String, question: String) = Example(kind, say, emptyList(), question, compact = CompactFormat.ask(question))
        fun search(q: String, app: String?) = listOf(ToolCall(SearchTvTool.NAME, jsonArgs("query" to q, "app" to app)))
        fun tv(action: String) = listOf(ToolCall(TvTool.NAME, jsonArgs("action" to action)))
        val hasTv = devices.any { it.kind == DeviceKind.TV }
        if (hasTv) {
            val apps = installed.ifEmpty { catalogApps }
            fun spoken(app: String) = spokenApp(app)
            fun query() = ph.tvQueries.pick()
            // Searches, in an app or on the whole TV.
            repeat(if (random.nextBoolean()) 3 else 2) {
                val q = query()
                if (random.nextInt(5) < 3) {
                    val app = apps.pick()
                    out += Example("tv_search", ph.searchInApp(spoken(app), q).pick(), search(q, app))
                } else {
                    out += Example("tv_search", ph.searchWholeTv(q).pick(), search(q, null))
                }
            }
            // No words, or an app the home does not have: a question back.
            when (random.nextInt(4)) {
                0 -> out += ask("tv_search", ph.searchNoWords.pick(), ph.tvSearchWhat)
                1 -> out += ask("tv_search", ph.searchAppNoWords(spoken(apps.pick())).pick(), ph.tvSearchWhat)
                2 -> {
                    val keys = apps.map { it.lowercase() }.toSet()
                    otherApps.filter { a -> a.lowercase() !in keys && keys.none { k -> k.startsWith(a.lowercase()) || a.lowercase().startsWith(k) } }
                        .randomOrNull(random)?.takeIf { installed.isNotEmpty() }?.let { app ->
                            out += ask("tv_search", ph.searchMissingApp(lc(app), query()).pick(), ph.askMissingApp(app))
                        }
                }
                else -> {}
            }
            // What the TV is doing.
            repeat(if (random.nextBoolean()) 3 else 2) {
                out += Example("tv_status", ph.tvStatusQuestions.pick(), listOf(ToolCall(TvStatusTool.NAME, jsonArgs())))
            }
            // Follow-ups after a search or a status question.
            repeat(2) {
                val q = query()
                val app = if (random.nextBoolean()) apps.pick() else null
                val earlier = ph.searchEarlier(q, app)
                when (random.nextInt(6)) {
                    0, 1, 2 -> ph.afterSearchKeys.pick().let { (action, say) -> out += Example("tv_search_followup", say, tv(action), history = listOf(earlier)) }
                    3 -> (apps - setOfNotNull(app)).randomOrNull(random)?.let { other ->
                        out += Example("tv_search_followup", ph.searchInstead(spoken(other)).pick(), search(q, other), history = listOf(earlier))
                    }
                    else -> query().takeIf { it != q }?.let { q2 -> out += Example("tv_search_followup", ph.searchAgain(q2).pick(), search(q2, app), history = listOf(earlier)) }
                }
            }
            if (random.nextBoolean()) {
                val (action, say) = ph.afterStatusKeys.pick()
                out += Example("tv_search_followup", say, tv(action), history = listOf(ph.statusEarlier(apps.pick())))
            }
            // Near misses: another tool's words, or nothing for the TV.
            out += when (random.nextInt(10)) {
                0, 1, 2 -> ph.listNearMisses.pick().let { (list, say) ->
                    Example("tv_near_miss", say, listOf(ToolCall(ListTool.NAME, jsonArgs("action" to "read", "list" to list))))
                }
                3, 4 -> apps.pick().let { app -> Example("tv_near_miss", ph.openAppNearMisses(spoken(app)).pick(), listOf(ToolCall(TvAppTool.NAME, jsonArgs("app" to app)))) }
                5, 6 -> Example("tv_near_miss", ph.webSearches(query()).pick(), emptyList(), ph.lookUp, compact = CompactFormat.CHAT)
                7 -> none("tv_near_miss", ph.houseSearches.pick())
                else -> none("tv_near_miss", ph.searchRemarks(query(), lc(apps.pick())).pick())
            }
        } else if (random.nextInt(4) == 0) {
            // No TV: what is on it, or a search on it, has no answer here.
            out += Example("no_tv", (ph.tvStatusQuestions + ph.searchWholeTv(ph.tvQueries.pick())).pick(), emptyList(), ph.noTvAnswer)
        }

        // Greetings where the home has no matching routine: the scene of that kind, else chat; never another routine.
        val night = routines.firstOrNull { it.equals(ph.nightRoutine, true) }
        val morning = routines.firstOrNull { it.equals(ph.morningRoutine, true) }
        val nightScene = scenes.firstOrNull { it.name.lowercase() in ph.nightScenes }?.name
        val morningScene = scenes.firstOrNull { it.name.lowercase() in ph.morningScenes }?.name
        for (bed in listOf(true, false)) {
            if ((if (bed) night else morning) != null) continue
            repeat(if (routines.isNotEmpty()) 3 else 2) {
                val say = if (bed) (ph.bedtime + ph.bedtimeMore).pick() else (ph.morningGreetings + ph.morningMore).pick()
                val scene = if (bed) nightScene else morningScene
                out += if (scene != null) Example("greeting_no_routine", say, listOf(ToolCall(SceneTool.NAME, jsonArgs("scene" to scene))))
                else Example("greeting_no_routine", say, emptyList(), if (bed) ph.goodNight else ph.goodMorning, compact = CompactFormat.CHAT)
            }
        }

        // Refused wishes with a white tone or a colour.
        if (lights.isNotEmpty()) repeat(if (random.nextBoolean()) 2 else 1) {
            val target = if (rooms.isNotEmpty() && random.nextBoolean()) "the " + lc(rooms.pick()) else "the " + lc(lights.pick().name)
            out += none("refused_tone", ph.refusedTone(target, ph.remarkPeople.pick()).pick())
        }

        // "Undo" with nothing before it.
        if (random.nextBoolean()) out += ask("undo_alone", ph.undoAlone.pick(), ph.nothingToUndo)
        return out
    }

    // ---- data v8 ---------------------------------------------------------------

    /**
     * Data v8: adds [WhatToWatchTool] (`what_to_watch`, `ToolSpec.firstCommandData = 8`), natural What-to-watch
     * streaming search phrasings for [SearchTvTool] ("where can I watch …", "is … on Netflix"), stronger YouTube
     * search representation, and What-to-watch near-misses in `tv_near_miss`.
     */
    private fun dataV8(devices: List<Device>, installed: List<String>): List<Example> {
        val out = ArrayList<Example>()
        fun none(kind: String, say: String) = Example(kind, say, emptyList(), ph.okay, compact = CompactFormat.NOTHING)
        fun watch(show: String, app: String? = null) = listOf(ToolCall(WhatToWatchTool.NAME, jsonArgs("show" to show, "app" to app)))
        fun search(q: String, app: String?) = listOf(ToolCall(SearchTvTool.NAME, jsonArgs("query" to q, "app" to app)))
        val hasTv = devices.any { it.kind == DeviceKind.TV }
        val installedStreaming = installed.filter { a -> streamingApps.any { it.equals(a, true) } }
        fun streamingApp(): String = when {
            installedStreaming.isNotEmpty() -> {
                val common = installedStreaming.filter { a -> commonStreamingApps.any { it.equals(a, true) } }
                if (common.isNotEmpty() && random.nextBoolean()) common.pick() else installedStreaming.pick()
            }
            else -> if (random.nextInt(3) < 2) commonStreamingApps.pick() else streamingApps.pick()
        }

        if (hasTv) {
            val apps = installed.ifEmpty { catalogApps }
            // Browse popular titles, new releases, new on an app, or general "what should I watch".
            repeat(if (random.nextBoolean()) 4 else 3) {
                val r = random.nextInt(100)
                out += when {
                    r < 24 -> Example("what_to_watch", ph.watchPopular.pick(), watch("popular"))
                    r < 44 -> Example("what_to_watch", ph.watchNew.pick(), watch("new"))
                    r < 74 -> streamingApp().let { app -> Example("what_to_watch", ph.watchNewOnApp(spokenApp(app)).pick(), watch("new", app)) }
                    r < 92 -> Example("what_to_watch", ph.watchBoth.pick(), watch("both"))
                    r < 96 -> streamingApp().let { app -> Example("what_to_watch", ph.watchPopularOnApp(spokenApp(app)).pick(), watch("popular", app)) }
                    else -> streamingApp().let { app -> Example("what_to_watch", ph.watchBothOnApp(spokenApp(app)).pick(), watch("both", app)) }
                }
            }
            // Natural What-to-watch streaming phrasings for search_tv ("where can I watch …", "is … on Netflix").
            repeat(2) {
                val title = ph.watchTitles.pick()
                if (random.nextBoolean()) {
                    out += Example("tv_search", ph.watchWhereToWatch(title).pick(), search(title, null))
                } else {
                    val app = streamingApp()
                    out += Example("tv_search", ph.watchIsOnApp(spokenApp(app), title).pick(), search(title, app))
                }
            }
            // Explicit YouTube searches so `app=YouTube` stays solid even when the home has no "TV apps:" line.
            if (random.nextInt(3) == 0 && (installed.isEmpty() || installed.any { it.equals("YouTube", true) })) {
                val q = ph.youtubeQueries.pick()
                out += Example("tv_search", ph.searchInApp(lc("YouTube"), q).pick(), search(q, "YouTube"))
            }
            // What-to-watch near-misses: news, TV status, lists, opening an app, watch remarks, and non-TV recommendations.
            repeat(2) {
                out += when (random.nextInt(12)) {
                    0, 1 -> Example("tv_near_miss", ph.watchNewsNearMisses.pick(), listOf(ToolCall(NewsTool.NAME, jsonArgs())))
                    2, 3 -> Example("tv_near_miss", ph.tvStatusQuestions.pick(), listOf(ToolCall(TvStatusTool.NAME, jsonArgs())))
                    4 -> ph.listNearMisses.pick().let { (list, say) ->
                        Example("tv_near_miss", say, listOf(ToolCall(ListTool.NAME, jsonArgs("action" to "read", "list" to list))))
                    }
                    5, 6 -> apps.pick().let { app ->
                        Example("tv_near_miss", ph.openAppNearMisses(spokenApp(app)).pick(), listOf(ToolCall(TvAppTool.NAME, jsonArgs("app" to app))))
                    }
                    7, 8, 9 -> none("tv_near_miss", ph.watchRemarksNearMisses(spokenApp(streamingApp()), ph.watchTitles.pick()).pick())
                    else -> Example("tv_near_miss", ph.watchChatNearMisses.pick(), emptyList(), ph.lookUp, compact = CompactFormat.CHAT)
                }
            }
        } else {
            if (random.nextInt(4) == 0) {
                out += Example("no_tv", (ph.watchPopular + ph.watchNew + ph.watchBoth).pick(), emptyList(), ph.noTvAnswer)
            }
            if (random.nextBoolean()) {
                out += when (random.nextInt(3)) {
                    0 -> Example("tv_near_miss", ph.watchNewsNearMisses.pick(), listOf(ToolCall(NewsTool.NAME, jsonArgs())))
                    1 -> ph.listNearMisses.pick().let { (list, say) ->
                        Example("tv_near_miss", say, listOf(ToolCall(ListTool.NAME, jsonArgs("action" to "read", "list" to list))))
                    }
                    else -> Example("tv_near_miss", ph.watchChatNearMisses.pick(), emptyList(), ph.lookUp, compact = CompactFormat.CHAT)
                }
            }
        }
        return out
    }

    /**
     * A light group and room named like the TV, with the TV in the same home (as in nlu/data/tv-names-quirks.json,
     * from a real report: "TV" is the lights around the TV, a scene and the TV). Said with a light or room word ("the TV lights", "the lights in the TV room")
     * it is the group; "the TV" alone is the TV; with "scene" it is the scene of that name. Reported: "turn off the TV
     * lights" turned off the TV.
     */
    private fun tvNamedLights(devices: List<Device>): List<Example> {
        val group = devices.firstOrNull { it.kind == DeviceKind.LIGHT_GROUP && tvNamed(it.name) } ?: return emptyList()
        if (devices.none { it.kind == DeviceKind.TV }) return emptyList()
        val g = group.name
        val scene = devices.firstOrNull { it.kind == DeviceKind.SCENE && tvNamed(it.name) }
        val out = ArrayList<Example>()
        fun w() = if (random.nextInt(4) == 0) g else g.lowercase()
        repeat(3) {
            val on = random.nextBoolean()
            val n = w()
            val say = (if (on) ph.tvLightsOn(n) else ph.tvLightsOff(n)).pick()
            out += Example("tv_named_lights", say, listOf(lights(mapOf("target" to g, "action" to if (on) "on" else "off"))))
        }
        run {
            val n = w()
            val (call, say) = ph.tvLightsLevel(n).pick()
            out += Example("tv_named_lights", say, listOf(lights(mapOf("target" to g) + call)))
        }
        // The TV itself, in the same home.
        run {
            val (action, say) = ph.tvItself.pick()
            out += Example("tv_named_lights", say, listOf(ToolCall(TvTool.NAME, jsonArgs("action" to action))))
        }
        scene?.let { s ->
            val n = if (random.nextInt(4) == 0) s.name else s.name.lowercase()
            val say = ph.tvScene(n).pick()
            out += Example("tv_named_lights", say, listOf(ToolCall(SceneTool.NAME, jsonArgs("scene" to s.name))))
        }
        if (random.nextInt(3) == 0) {
            val n = w()
            out += Example("tv_named_lights", ph.tvLightsLeave(n).pick(), emptyList(), ph.leaveThem, compact = CompactFormat.NOTHING)
        }
        return out
    }

    /**
     * Do-nothing and unclear requests, in a share closer to real use: remarks and chit-chat that ask for nothing,
     * kitchen talk, half-sentences, and requests missing the one thing the tool needs (ask).
     */
    private fun doNothingV3(lights: List<Device>, groups: List<Device>, scenes: List<Device>, hasTv: Boolean): List<Example> {
        val out = ArrayList<Example>()
        fun none(kind: String, say: String) = Example(kind, say, emptyList(), ph.okay, compact = CompactFormat.NOTHING)
        fun ask(kind: String, say: String, question: String) = Example(kind, say, emptyList(), question, compact = CompactFormat.ask(question))
        out += none("remark", ph.remarks.pick())
        out += none("kitchen_remark", ph.kitchenRemarks.pick())
        if (random.nextBoolean()) out += none("fragment", ph.fragments.pick())
        // Cut off before the one thing the tool needs.
        out += when (random.nextInt(8)) {
            0, 1 -> ask("cutoff", ph.cutLight.pick(), ph.whichLight)
            2 -> ask("cutoff", ph.cutTimer.pick(), ph.howLongTimer)
            3 -> ask("cutoff", ph.cutAlarm.pick(), ph.whatTimeAlarm)
            4 -> ask("cutoff", ph.cutReminder.pick(), ph.whatRemind)
            5 -> ask("cutoff", ph.cutList.pick(), ph.whatAdd)
            6 -> if (hasTv) ask("cutoff", ph.cutVolume.pick(), ph.whatVolume)
            else ask("cutoff", ph.cutLightNoTv.pick(), ph.whichLight)
            else -> if (scenes.isNotEmpty()) ask("cutoff", ph.cutScene.pick(), ph.whichScene)
            else ask("cutoff", ph.cutLightNoScene.pick(), ph.whichLight)
        }
        // A request missing its one argument.
        out += when (random.nextInt(7)) {
            0 -> ask("vague", ph.vagueTimer.pick(), ph.howLongTimer)
            1 -> ask("vague", ph.vagueAlarm.pick(), ph.whatTimeAlarm)
            2 -> ask("vague", ph.vagueReminder.pick(), ph.whatRemind)
            3 -> if (hasTv) ask("vague", ph.vagueApp.pick(), ph.whichApp)
            else ask("vague", ph.vagueTimerNoTv.pick(), ph.howLongTimer)
            4 -> ask("vague", ph.vagueColour.pick(), ph.whichLight)
            5 -> ask("vague", ph.vagueLevel.pick(), ph.whichLight)
            else -> if (scenes.isNotEmpty()) ask("vague", ph.vagueScene.pick(), ph.whichScene)
            else ask("vague", ph.vagueAlarmNoScene.pick(), ph.whatTimeAlarm)
        }
        // Two lights that begin with the same word, said by that word: ask, never pick one.
        // Not a room's or a group's first word: "the kitchen light" is the Kitchen.
        val taken = (lights.mapNotNull { it.room } + groups.map { it.name }).map { ph.modifier(it).lowercase() }.toSet()
        val prefixes = lights.groupBy { ph.modifier(it.name).lowercase() }
            .filter { (p, same) -> same.size >= 2 && same.all { ' ' in it.name } && lights.none { it.name.equals(p, true) } && p !in ph.genericHeads && p !in taken }
        prefixes.entries.randomOrNull(random)?.takeIf { random.nextBoolean() }?.let { (p, same) ->
            val question = ph.whichOne(same.map { it.name })
            out += ask("ambiguous", ph.ambiguousPrefix(p).pick(), question)
        }
        return out
    }

    /** Amounts per unit key ([SaidUnit.key]) for the kitchen's conversions, as the tool takes them. */
    private val amounts = mapOf(
        "teaspoon" to listOf("1", "2", "3", "1/2", "1/4", "1.5"), "tablespoon" to listOf("1", "2", "3", "4", "1/2", "1.5"),
        "cup" to listOf("1", "2", "3", "1/2", "1/4", "3/4", "1.5", "4"), "fluid_ounce" to listOf("1", "4", "8", "12"),
        "millilitre" to listOf("50", "100", "200", "250", "300", "500", "750"), "litre" to listOf("1", "2", "1/2", "1.5"),
        "gram" to listOf("25", "50", "100", "125", "200", "250", "300", "450", "500"), "kilogram" to listOf("1", "2", "1/2", "1.5"),
        "ounce" to listOf("1", "2", "4", "8", "12", "16"), "pound" to listOf("1", "2", "3", "1/2", "1.5"),
    )

    /** The two kitchen tools ([dev.privateassistant.core.ConvertUnitsTool], [dev.privateassistant.core.CookingTimeTool]), and what they cannot do. */
    private fun kitchen(): List<Example> {
        val out = ArrayList<Example>()
        val volume = ph.volumeUnits
        val weight = ph.weightUnits
        fun conv(amount: String, from: String, to: String, ingredient: String? = null) =
            listOf(ToolCall(ConvertUnitsTool.NAME, jsonArgs("amount" to amount, "from" to from, "to" to to, "ingredient" to ingredient)))
        // Volume and weight, the same kind: no ingredient.
        repeat(2) {
            val group = if (random.nextBoolean()) volume else weight
            val (from, to) = group.shuffled(random).take(2)
            val amount = amounts.getValue(from.key).pick()
            out += Example("convert_units", ph.convert(ph.amount(amount, from), to.many.first()).pick(), conv(amount, from.key, to.key))
        }
        // Between weight and volume: only for the tool's ingredients.
        run {
            val ing = Ingredients.keys.pick()
            val said = ph.ingredientWords.getValue(ing).pick()
            val toWeight = random.nextBoolean()
            val from = if (toWeight) volume.filter { it.key in setOf("cup", "tablespoon", "millilitre", "teaspoon") }.pick() else weight.filter { it.key != "kilogram" }.pick()
            val to = if (toWeight) weight.filter { it.key in setOf("gram", "ounce") }.pick() else volume.filter { it.key in setOf("cup", "tablespoon") }.pick()
            val amount = amounts.getValue(from.key).pick()
            val a = ph.amount(amount, from)
            val weigh = toWeight && amount == "1" && random.nextInt(4) == 0
            val unitTo = if (weigh) weight.first() else to
            val say = if (weigh) ph.weigh(from.one, said).pick()
            else ph.convert(ph.amountOf(a, said), to.many.first()).pick()
            out += Example("convert_units", say, conv(amount, from.key, unitTo.key, ing))
        }
        // Oven temperatures and gas marks.
        run {
            val r = random.nextInt(6)
            val c = listOf("140", "150", "160", "170", "180", "190", "200", "210", "220", "230", "240").pick()
            val f = listOf("275", "300", "325", "350", "375", "400", "425", "450", "475").pick()
            val g = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9").pick()
            val cWord = ph.celsiusWords.pick()
            val fWord = ph.fahrenheitWords.pick()
            val (call, say) = when (r) {
                0 -> conv(c, "celsius", "fahrenheit") to ph.celsiusToFahrenheit(c, cWord).pick()
                1 -> conv(f, "fahrenheit", "celsius") to ph.fahrenheitToCelsius(f, fWord).pick()
                2 -> conv(g, "gas_mark", "celsius") to ph.gasMarkToCelsius(g).pick()
                3 -> conv(g, "gas_mark", "fahrenheit") to ph.gasMarkToFahrenheit(g).pick()
                4 -> conv(c, "celsius", "gas_mark") to ph.celsiusToGasMark(c, cWord).pick()
                else -> conv(f, "fahrenheit", "gas_mark") to ph.fahrenheitToGasMark(f, fWord).pick()
            }
            out += Example("convert_units", say, call)
        }
        // No unit asked for: leave `to` out, and the tool answers in the household's own units (its Units setting).
        if (random.nextBoolean()) {
            val (amount, from, say) = when (random.nextInt(4)) {
                0 -> listOf("325", "350", "375", "400", "425").pick().let { f -> Triple(f, "fahrenheit", ph.bareFahrenheit(f).pick()) }
                1 -> listOf("160", "180", "200", "220").pick().let { c -> Triple(c, "celsius", ph.bareCelsius(c).pick()) }
                2 -> listOf("3", "4", "5", "6", "7").pick().let { g -> Triple(g, "gas_mark", ph.bareGasMark(g).pick()) }
                else -> (volume + weight).filter { it.key != "millilitre" && it.key != "gram" }.pick().let { u ->
                    val amt = amounts.getValue(u.key).pick()
                    val a = ph.amount(amt, u)
                    Triple(amt, u.key, ph.bareAmount(a).pick())
                }
            }
            out += Example("convert_units", say, listOf(ToolCall(ConvertUnitsTool.NAME, jsonArgs("amount" to amount, "from" to from))))
        }
        // Weight to volume with no ingredient said: ask which, then the follow-up answers it.
        if (random.nextInt(4) == 0) {
            val question = ph.whichIngredient
            val (say, call) = ph.weightVolumeAsks.pick()
            if (random.nextBoolean()) out += Example("kitchen_ask", say, emptyList(), question, compact = CompactFormat.ask(question))
            else {
                val ing = Ingredients.keys.pick()
                val said = ph.ingredientWords.getValue(ing).pick()
                out += Example("kitchen_followup", ph.ingredientAnswer(said).pick(), conv(call.first, call.second, call.third, ing), history = listOf(LlmExchange(say, question)))
            }
        }
        // An ingredient the table lacks: the tool cannot answer, so say so (spoken as written).
        if (random.nextInt(4) == 0) {
            val ing = ph.unknownIngredients.pick()
            out += Example("kitchen_missing", ph.missingIngredient(ing).pick(), emptyList(),
                ph.missingIngredientAnswer, compact = CompactFormat.ask(ph.missingIngredientAnswer))
        }
        // Cooking times.
        repeat(if (random.nextBoolean()) 2 else 1) {
            val (food, style, said) = ph.cookingFoods.pick()
            out += Example("cooking_time", ph.cookingTime(said).pick(), listOf(ToolCall(CookingTimeTool.NAME, jsonArgs("food" to food, "style" to style))))
        }
        if (random.nextInt(3) == 0) {
            val (food, style, say) = ph.cookingQuestions.pick()
            out += Example("cooking_time", say, listOf(ToolCall(CookingTimeTool.NAME, jsonArgs("food" to food, "style" to style))))
        }
        // A food the table lacks: say so (spoken as written), never pick another food.
        if (random.nextInt(4) == 0) {
            val food = ph.unknownFoods.pick()
            out += Example("kitchen_missing", ph.missingFood(food).pick(), emptyList(),
                ph.missingFoodAnswer, compact = CompactFormat.ask(ph.missingFoodAnswer))
        }
        return out
    }

    // ---- data v5: food safety ------------------------------------------------------

    /**
     * Data v5: [FoodSafetyTool] (`food_safety`), first called by a shipped file in v6. The food is the table's key whatever it is
     * called ("mince", "ground beef" and "burgers" are `ground_meat`; bare "chicken" is raw chicken, "rice" cooked rice);
     * `about` only when the words say it: how hot to cook or reheat (`temperature`, also "is it safe to eat pink pork",
     * "how do I know when chicken is cooked"), the fridge, the freezer, or out of the fridge (`left_out`). "How long do
     * leftovers keep" with no place is the fridge. Asked for "food safety tips" with nothing more, `about` is left out
     * and the tool says all it knows. Next to them: a food the table lacks gets a spoken `ask(...)` sentence, never
     * another food; remarks about the fridge are `none`; "how long does chicken take" stays `cooking_time`.
     */
    private fun foodSafety(): List<Example> {
        val out = ArrayList<Example>()
        fun call(food: String, about: String?) = listOf(ToolCall(FoodSafetyTool.NAME, jsonArgs("food" to food, "about" to about)))
        repeat(if (random.nextBoolean()) 3 else 2) {
            val r = random.nextInt(100)
            val about = when {
                r < 30 -> "temperature"
                r < 60 -> "fridge"
                r < 80 -> "freezer"
                r < 92 -> "left_out"
                else -> null
            }
            val candidates = ph.safetyFoods.filter { (key, _) ->
                val food = FoodSafety.find(key)!!
                when (about) {
                    "temperature" -> food.temperature != null
                    "fridge" -> food.fridge != null
                    "freezer" -> food.freezer != null
                    "left_out" -> food.leftOut != null && key != "bread"
                    else -> true
                }
            }
            val (key, forms) = candidates.pick()
            val f = forms.pick()
            val cooked = key.startsWith("cooked_") || key in setOf("leftovers", "soup", "casserole", "pizza", "ham")
            val canBePink = key in setOf("chicken", "pork", "ground_meat", "ground_poultry", "sausages", "turkey")
            val say = ph.foodSafety(f, about, cooked, canBePink, keptInTheFridge = key != "bread" && key != "butter").pick()
            out += Example("food_safety", say, call(key, about))
        }
        // Everyday wordings, several of which were `chat` until v5.
        if (random.nextInt(3) == 0) {
            val (food, about, say) = ph.everydaySafety.pick()
            out += Example("food_safety", say, call(food, about))
        }
        // A food the table lacks: say so (spoken as written), never pick another food.
        if (random.nextInt(4) == 0) {
            out += Example("kitchen_missing", ph.unknownSafety.pick(), emptyList(), ph.missingSafety, compact = CompactFormat.ask(ph.missingSafety))
        }
        // Talk about the fridge and freezer that asks for nothing.
        if (random.nextInt(4) == 0) {
            out += Example("kitchen_remark", ph.fridgeRemarks.pick(), emptyList(), ph.okay, compact = CompactFormat.NOTHING)
        }
        return out
    }

    /**
     * General questions go to `chat` (in the app, the Wikipedia lookup), including ones that use a tool's words
     * ("how long is a marathon", "what's 20 pounds in euros", "how do LED bulbs work") and recipes.
     */
    private fun generalQuestions(): List<Example> {
        val out = ArrayList<Example>()
        out += Example("general", ph.general.pick(), emptyList(), ph.lookUp, compact = CompactFormat.CHAT)
        if (random.nextBoolean()) out += Example("general", ph.generalToolWords.pick(), emptyList(), ph.lookUp, compact = CompactFormat.CHAT)
        if (random.nextBoolean()) out += Example("recipe", ph.recipes.pick(), emptyList(), ph.lookUp, compact = CompactFormat.CHAT)
        return out
    }

    // ---- data v4 ---------------------------------------------------------------

    /**
     * Acknowledgements ("thanks", "cheers", "great, thanks", "perfect"): `reply`, a short spoken reply with no tool and
     * no lookup (the owner's decision, 27 November 2026). Until v4 they trained to `chat`, which the app now looks up
     * on Wikipedia ("Sorry, I couldn't find an answer to that."). Alone, and after a command, a question back or a
     * lookup. Next to them: "no thanks" is `none`, and thanks followed by a request is the request.
     */
    private fun acknowledgements(lights: List<Device>, rooms: List<String>, hasTv: Boolean): List<Example> {
        val out = ArrayList<Example>()
        fun reply(say: String, history: List<LlmExchange> = emptyList()) =
            Example("thanks", say, emptyList(), ph.welcome, history = history, compact = CompactFormat.REPLY)
        out += reply(ph.thanks())
        // After something the assistant did or said.
        val earlier = ph.ackEarlier(lights, rooms, hasTv)
        if (random.nextInt(4) < 3) out += reply(ph.thanks(), listOf(earlier.pick()))
        // "No thanks" turns something down: nothing to do.
        if (random.nextInt(4) == 0) out += Example(
            "dismiss", ph.noThanks.pick(),
            emptyList(), ph.okay, compact = CompactFormat.NOTHING,
        )
        // Thanks, then a request: the request.
        if (random.nextInt(3) == 0) {
            val opener = ph.thanksOpeners.pick()
            val (calls, rest) = when (random.nextInt(4)) {
                0 -> rooms.randomOrNull(random)?.let { r -> listOf(lights(mapOf("target" to r, "action" to "off"))) to ph.thenRoomOff(r).pick() }
                1 -> listOf(ToolCall(TimerTool.NAME, jsonArgs("action" to "start", "seconds" to 300))) to ph.thenTimer.pick()
                2 -> listOf(ToolCall(WeatherTool.NAME, jsonArgs("day" to "tomorrow"))) to ph.thenWeather.pick()
                else -> listOf(ToolCall(ListTool.NAME, jsonArgs("action" to "add", "items" to "bread"))) to ph.thenBread.pick()
            } ?: (listOf(ToolCall(TimeTool.NAME, jsonArgs("what" to "time"))) to ph.timeQuestion)
            out += Example("thanks_request", ph.thanksThen(opener, rest), calls)
        }
        return out
    }

    // ---- rendering -----------------------------------------------------------

    /** Runs the real tools on a copy of [devices] to get the results the model would be handed. */
    private class Sandbox(devices: List<Device>, config: HomeConfig, private val routines: List<String> = emptyList()) : AutoCloseable {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        private val drivers = devices.groupBy { it.id.substringBefore(':') }.map { (id, list) -> Driver(id, list) }
        val home = Home(scope, config).also { h -> drivers.forEach(h::addDriver) }
        private var registry: ToolRegistry? = null
        private val routineEngine = RoutineEngine(scope) { call -> registry?.invoke(call) ?: ToolResult(false, "Not ready.") }

        // Timers, alarms and reminders run on the sandbox's fixed clock (SANDBOX_NOW, in UTC), the moment its time tool
        // says, so a timer's time left and a reminder's clock time are the same on every run (they read the wall clock
        // and the Mac's time zone until 28 November 2026).
        private val agenda = Agenda(scope, TimerManager(scope, clock = { SANDBOX_MILLIS }), clock = { SANDBOX_MILLIS }, zone = { ZoneOffset.UTC })

        // The same tools, in the same order, as the evaluation's (assistant/.../eval/EvalRunner.kt), then the kitchen
        // tools as the app adds them (AppGraph); the evaluation has none of those, and none of its cases needs them.
        val tools = ToolRegistry(
            listOf(
                LightsTool(home), SceneTool(home), TvTool(home), TvAppTool(home), SearchTvTool(home),
                WhatToWatchTool(home) { show, app -> ToolResult(true, "Showing ${show ?: "popular"} titles${app?.let { " on $it" } ?: ""}.") },
                StatusTool(home), TvStatusTool(home),
                TimerTool(TimerManager(scope, clock = { SANDBOX_MILLIS })),
                // 12-hour, as the data was made before the Clock setting (core/ClockFormat.kt); the tablet says what Settings chose.
                TimeTool({ ClockFormat(ClockStyle.H12) }) { SANDBOX_NOW },
                WeatherTool(home, WeatherProvider(HttpFetcher { "" })), NewsTool(home, NewsProvider(HttpFetcher { "" })),
                RunRoutineTool(routineEngine) { routines.map { Routine(id = it.lowercase().replace(' ', '-'), name = it) } },
                AlarmTool(agenda), ReminderTool(agenda), ListTool(ListBook()),
            ) + KitchenTools.all(),
        ).also { registry = it }

        init {
            runBlocking { withTimeout(5000) { home.devices.first { it.size == devices.size } } }
        }

        override fun close() = scope.cancel()

        private class Driver(override val id: String, list: List<Device>) : DeviceDriver {
            override val devices = MutableStateFlow(list)
            override val status = MutableStateFlow(DriverStatus.CONNECTED)
            override suspend fun execute(deviceId: String, command: Command) {}
        }

        companion object {
            /** The sandbox's moment: what its time tool says, and its timers', alarms' and reminders' clock (UTC). */
            val SANDBOX_NOW: LocalDateTime = LocalDateTime.of(2026, 3, 14, 18, 25)
            val SANDBOX_MILLIS: Long = SANDBOX_NOW.toInstant(ZoneOffset.UTC).toEpochMilli()
        }
    }

    /**
     * The target of an example with no calls in the compact format: its own [Example.compact], else by kind.
     * Questions, chat and things no tool does go to the chat model; nothing-to-do is `none`; unclear is `ask`.
     */
    fun compactNoCall(example: Example): String = example.compact ?: when (example.kind) {
        "knowledge", "chat", "unsupported", "no_tv" -> CompactFormat.CHAT
        "dont", "noise" -> CompactFormat.NOTHING
        "no_context", "ambiguous" -> CompactFormat.ask(example.answer ?: ph.whichOneVague)
        else -> error("No compact answer for an example of kind ${example.kind} with no calls")
    }

    /** One example in the compact format, or null when its calls cannot be written as lines that parse back. */
    fun renderCompact(example: Example, devices: List<Device>, config: HomeConfig, routines: List<String> = homeRoutines, sandbox: Any? = null, tvApps: List<String> = homeApps): JsonObject? {
        val time = LocalDateTime.of(2026, random.nextInt(1, 13), random.nextInt(1, 29), random.nextInt(0, 24), random.nextInt(0, 60))
        val specs = compactSpecs(routines, sandbox)
        val target = if (example.calls.isEmpty()) compactNoCall(example) else CompactFormat.write(example.calls, specs) ?: return null
        val user = LlmPrompt.firstTurn(example.say, Assistant.timePreamble(time), example.history)
        return buildJsonObject {
            put("kind", example.kind)
            put("system", CompactFormat.shortPrompt(systemPrompt(devices, tvApps), specs))
            put("tools", JsonArray(emptyList()))
            put("messages", buildJsonArray {
                add(buildJsonObject { put("role", "user"); put("content", user) })
                add(buildJsonObject { put("role", "assistant"); put("content", target) })
            })
        }
    }

    private fun compactSpecs(routines: List<String>, sandbox: Any?): List<ToolSpec> {
        (sandbox as? Sandbox)?.let { return it.tools.specs }
        val routineSuffix = RunRoutineTool.describe(routines)
        return BASE_COMPACT_SPECS.map { spec ->
            if (spec.name == RunRoutineTool.NAME) spec.copy(description = spec.description + routineSuffix) else spec
        }
    }

    fun render(example: Example, devices: List<Device>, config: HomeConfig, sandbox: Any? = null, routines: List<String> = homeRoutines): JsonObject {
        val time = LocalDateTime.of(2026, random.nextInt(1, 13), random.nextInt(1, 29), random.nextInt(0, 24), random.nextInt(0, 60))
        val box = sandbox as? Sandbox ?: Sandbox(devices, config, routines)
        try {
            val user = LlmPrompt.firstTurn(example.say, Assistant.timePreamble(time), example.history)
            val messages = buildJsonArray {
                add(buildJsonObject { put("role", "user"); put("content", user) })
                if (example.calls.isEmpty()) {
                    add(buildJsonObject { put("role", "assistant"); put("content", example.answer ?: ph.okay) })
                    return@buildJsonArray
                }
                add(buildJsonObject {
                    put("role", "assistant")
                    put("content", "")
                    put("tool_calls", JsonArray(example.calls.map { c -> buildJsonObject { put("name", c.name); put("arguments", c.args) } }))
                })
                // News and weather results are spoken by the app and never handed back to the model.
                if (example.calls.any { box.tools.isUntrusted(it.name) }) return@buildJsonArray
                val results = example.calls.map { c -> c to runBlocking { box.tools.invoke(c) } }
                for ((c, r) in results) add(buildJsonObject { put("role", "tool"); put("name", c.name); put("content", r.toJson()) })
                add(buildJsonObject { put("role", "assistant"); put("content", spoken(results)) })
            }
            return buildJsonObject {
                put("kind", example.kind)
                put("system", Assistant.systemPrompt(devices))
                put("tools", JsonArray(box.tools.specs.map(ToolSpec::toJson)))
                put("messages", messages)
            }
        } finally {
            if (sandbox == null) box.close()
        }
    }

    private fun spoken(results: List<Pair<ToolCall, ToolResult>>): String {
        results.firstOrNull { (_, result) -> !result.ok }?.let { (_, failed) -> return ph.sorry(failed.message) }
        return results.joinToString(" ") { (_, result) -> result.message }
    }

    companion object {
        private val BASE_COMPACT_SPECS: List<ToolSpec> by lazy {
            Sandbox(emptyList(), HomeConfig(), emptyList()).use { it.tools.specs }
        }

        /**
         * The phrase sets by language pack tag (docs/I18N-PLAN.md, phase 0.7): a language adds its [Phrases] subclass
         * here, and `--language <tag>` picks it (finetune/generate_data.sh passes no tag: English).
         */
        val PHRASES: Map<String, (Draw) -> Phrases> = mapOf("en" to ::PhrasesEn)

        /** The phrase set of [tag]; throws for a language with none. */
        fun phrases(tag: String): (Draw) -> Phrases =
            PHRASES[tag] ?: throw IllegalArgumentException("No training phrases for \"$tag\" (TrainingData.PHRASES has ${PHRASES.keys})")

        /**
         * Writes a development set in the evaluation's own formats: one generated home ([HomeFile]) and up
         * to [count] distinct requests on it as evaluation templates. Used to tune prompts without looking
         * at the blind set, and with a seed different from the training data's.
         */
        fun generateDev(count: Int, seed: Int, dir: File, heldOut: List<Regex>, phrases: (Draw) -> Phrases = ::PhrasesEn): Int {
            val random = Random(seed)
            val gen = TrainingData(random, phrases)
            var home: Pair<List<Device>, HomeConfig>
            do {
                home = gen.home()
                val d = home.first
            } while (d.none { it.kind == DeviceKind.TV } || d.none { it.kind == DeviceKind.SCENE } || d.count { it.kind == DeviceKind.LIGHT } < 6 || d.mapNotNull { it.room }.distinct().size < 3)
            val (devices, config) = home
            val seen = HashSet<String>()
            val cases = ArrayList<JsonObject>()
            var rounds = 0
            while (cases.size < count && rounds++ < 500) {
                for (ex in gen.examples(devices, config)) {
                    val key = normalise((ex.history.map { it.user } + ex.say).joinToString("|"))
                    if (cases.size >= count || key in seen || heldOut.any { it.matches(normalise(ex.say)) }) continue
                    // Ambiguous wording and requests for missing things must change nothing; so must chat.
                    seen += key
                    cases += buildJsonObject {
                        put("category", ex.kind)
                        put("say", ex.say)
                        put("expectNothing", ex.calls.isEmpty())
                        put("before", JsonArray(ex.history.map { kotlinx.serialization.json.JsonPrimitive(it.user) }))
                        put("expect", if (ex.calls.isEmpty()) JsonArray(emptyList()) else JsonArray(listOf(JsonArray(ex.calls.map { c -> buildJsonObject { put("tool", c.name); put("args", c.args) } }))))
                    }
                }
            }
            dir.mkdirs()
            File(dir, "dev-cases.json").writeText(JsonArray(cases).toString())
            File(dir, "dev-home.json").writeText(homeJson(devices, config).toString())
            return cases.size
        }

        fun homeJson(devices: List<Device>, config: HomeConfig): JsonObject = buildJsonObject {
            put("config", buildJsonObject {
                config.defaultRoom?.let { put("defaultRoom", it) }
                config.locationName?.let { put("locationName", it) }
                config.latitude?.let { put("latitude", it) }
                config.longitude?.let { put("longitude", it) }
            })
            put("devices", JsonArray(devices.map { d ->
                buildJsonObject {
                    put("id", d.id); put("name", d.name); put("kind", d.kind.name)
                    put("capabilities", JsonArray(d.capabilities.map { kotlinx.serialization.json.JsonPrimitive(it.name) }))
                    d.room?.let { put("room", it) }
                    put("state", buildJsonObject {
                        put("online", d.state.online)
                        d.state.on?.let { put("on", it) }
                        d.state.level?.let { put("level", it) }
                        d.state.colorTempK?.let { put("colorTempK", it) }
                        d.state.volume?.let { put("volume", it) }
                        d.state.currentApp?.let { put("currentApp", it) }
                    })
                    if (d.memberIds.isNotEmpty()) put("memberIds", JsonArray(d.memberIds.map { kotlinx.serialization.json.JsonPrimitive(it) }))
                }
            }))
        }

        /** Normalised form for comparing generated requests with evaluation templates. */
        fun normalise(s: String) = s.lowercase().replace(Regex("[^a-z0-9 ]"), " ").replace(Regex("\\s+"), " ").trim()

        /** A held-out request pattern: an evaluation template with each `{placeholder}` matching any words. */
        fun pattern(template: String): Regex {
            val parts = normalise(template.replace(Regex("\\{[a-z0-9]+}"), " placeholder ")).split("placeholder").map { it.trim() }
            return Regex("^" + parts.joinToString(" ?(?:[a-z0-9']+ ){0,2}[a-z0-9']+ ?") { Regex.escape(it) } + "$")
        }

        /**
         * Writes [count] conversations to [out], dropping any request that matches a [heldOut] evaluation
         * pattern (see [pattern]), so no evaluation request is trained on even with other names filled in.
         * [heldOutEarlier] (from data v6: the blind sets' sentences) also drops an example whose earlier turns match
         * one, so no blind sentence is in the file at all; the built-in templates are not applied to earlier turns,
         * since their patterns ("turn on the {room} lights") would drop most follow-ups.
         * [phrases] is the language's phrase set ([PhrasesEn] by default).
         */
        fun generate(
            count: Int, seed: Int, out: File, heldOut: List<Regex>, compact: Boolean = false, phrases: (Draw) -> Phrases = ::PhrasesEn,
            heldOutEarlier: List<Regex> = emptyList(),
        ): Map<String, Int> {
            val random = Random(seed)
            val gen = TrainingData(random, phrases)
            val kinds = HashMap<String, Int>()
            var dropped = 0
            var droppedEarlier = 0
            var unwritable = 0
            out.parentFile?.mkdirs()
            out.bufferedWriter().use { w ->
                var written = 0
                while (written < count) {
                    val (devices, config) = gen.home()
                    val routines = gen.homeRoutines
                    val tvApps = gen.homeApps
                    Sandbox(devices, config, routines).use { box ->
                        for (ex in gen.examples(devices, config, routines, tvApps).shuffled(random)) {
                            if (written >= count) break
                            val said = normalise(ex.say)
                            if (heldOut.any { it.matches(said) }) {
                                dropped++
                                continue
                            }
                            if (heldOutEarlier.isNotEmpty() && ex.history.any { h -> normalise(h.user).let { u -> heldOutEarlier.any { it.matches(u) } } }) {
                                droppedEarlier++
                                continue
                            }
                            val row = if (compact) gen.renderCompact(ex, devices, config, routines, box, tvApps) else gen.render(ex, devices, config, box, routines)
                            if (row == null) {
                                unwritable++
                                continue
                            }
                            w.write(row.toString())
                            w.newLine()
                            kinds.merge(ex.kind, 1, Int::plus)
                            written++
                        }
                    }
                }
            }
            kinds["(dropped as evaluation requests)"] = dropped
            if (heldOutEarlier.isNotEmpty()) kinds["(dropped: an earlier turn is a held-out sentence)"] = droppedEarlier
            if (compact) kinds["(dropped: no compact line parses back)"] = unwritable
            return kinds
        }
    }
}
