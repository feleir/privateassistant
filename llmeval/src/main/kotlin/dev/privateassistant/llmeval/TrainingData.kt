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
import dev.privateassistant.core.Command
import dev.privateassistant.core.Device
import dev.privateassistant.core.DeviceDriver
import dev.privateassistant.core.DeviceKind
import dev.privateassistant.core.DeviceState
import dev.privateassistant.core.DriverStatus
import dev.privateassistant.core.HttpFetcher
import dev.privateassistant.core.Home
import dev.privateassistant.core.HomeConfig
import dev.privateassistant.core.LightsTool
import dev.privateassistant.core.NewsProvider
import dev.privateassistant.core.NewsTool
import dev.privateassistant.core.SceneTool
import dev.privateassistant.core.StatusTool
import dev.privateassistant.core.TimeTool
import dev.privateassistant.core.TimerManager
import dev.privateassistant.core.TimerTool
import dev.privateassistant.core.ToolCall
import dev.privateassistant.core.ToolRegistry
import dev.privateassistant.core.ToolResult
import dev.privateassistant.core.ToolSpec
import dev.privateassistant.core.TvAppTool
import dev.privateassistant.core.TvTool
import dev.privateassistant.core.WeatherProvider
import dev.privateassistant.core.WeatherTool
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
 * Output: one JSON object per line, `{"kind", "system", "tools", "messages": [...]}` with OpenAI-style
 * messages (`tool_calls` on assistant turns, `role: tool` results), which `finetune/train.py` renders
 * with the base model's own chat template.
 *
 * In the compact format ([render] with `compact`), the system turn is [CompactFormat.shortPrompt] (the
 * home's names only), there are no tools, and the one assistant turn is what [CompactFormat.write] makes
 * of the expected calls, or `none`, `ask(...)` or `chat` ([Example.compact]): exactly what
 * `CompactEngine` with `Style.SHORT` shows the model and parses back.
 */
class TrainingData(private val random: Random) {

    // ---- names --------------------------------------------------------------

    private val roomPool = listOf(
        "Kitchen", "Living Room", "Lounge", "Dining Room", "Bedroom", "Master Bedroom", "Guest Room", "Kids Room", "Nursery",
        "Office", "Study", "Hall", "Hallway", "Landing", "Bathroom", "Ensuite", "Utility", "Laundry", "Porch", "Conservatory",
        "Playroom", "Den", "Library", "Attic", "Basement", "Cellar", "Garage", "Workshop", "Patio", "Garden", "Balcony",
        "Front Room", "Back Room", "Family Room", "Music Room", "Gym", "Pantry", "Sun Room", "Loft", "Annex", "Stairs",
        "Emma's Room", "Leo's Room", "Mia's Bedroom", "Guest Suite", "Hobby Room", "Sewing Room", "Games Room", "Cinema Room",
    )
    private val lightHeads = listOf(
        "Ceiling", "Pendant", "Spots", "Downlights", "Lamp", "Floor Lamp", "Table Lamp", "Desk Lamp", "Strip", "LED Strip",
        "Wall Light", "Sconce", "Chandelier", "Lantern", "Uplight", "Spotlight", "Bulb", "Globe", "Track Lights", "Cove Lights",
        "Mirror Light", "Bedside Lamp", "Reading Light", "Plinth Lights", "Night Light", "Shelf Light", "Arc Lamp", "Cabinet Lights",
    )
    private val lightPrefixes = listOf("", "", "Big", "Small", "Left", "Right", "Corner", "Window", "Island", "Bar", "Piano", "Sofa", "Bookcase", "Stair", "Bay", "Hob", "Sink", "Vanity", "Bunk")
    private val groupNames = listOf("Downstairs", "Upstairs", "Ground Floor", "First Floor", "Outside", "Garden Lights", "Ambient", "Accent Lights", "Main Lights", "Evening Lights", "Front of House", "Back of House", "Kids Lights", "Living Areas")
    private val sceneNames = listOf(
        "Movie Time", "Cinema", "Dinner Party", "Breakfast Time", "Bedtime", "Wake Up", "Romantic", "Reading", "Focus", "Party",
        "Cosy Evening", "Chill", "Good Night", "Morning", "Homework", "Gaming", "Sunset", "Bright", "Nightlight", "Away", "Concentrate", "Energise",
    )
    /** TV apps a home may have installed; each home's own list goes in the prompt's "TV apps:" line. */
    private val apps = listOf(
        "Netflix", "YouTube", "Prime Video", "Disney Plus", "Spotify", "Plex", "Kodi", "BBC iPlayer", "Apple TV", "Twitch", "ITVX", "Paramount Plus",
        "Crunchyroll", "Hulu", "Peacock", "Channel 4", "My5", "Pluto TV", "Tubi", "Vimeo", "YouTube Music", "Amazon Music", "Deezer", "Tidal",
        "Apple Music", "Jellyfin", "Emby", "VLC", "Mubi", "BritBox", "Rakuten TV", "Sky Go", "Discovery Plus", "DAZN", "Red Bull TV", "TED",
        "YouTube Kids", "Steam Link", "Moonlight", "Xbox Cloud Gaming", "Plex Music", "SoundCloud", "Curiosity Stream", "Shudder", "Viki",
    )
    private val cities = listOf("London", "Berlin", "Madrid", "Rome", "New York", "Tokyo", "Dublin", "Edinburgh", "Lisbon", "Oslo", "Vienna", "Chicago", "Sydney", "Toronto", "Prague", "Athens", "Manchester", "Bristol", "Leeds", "Cardiff")
    private val timerLabels = listOf("pasta", "rice", "pizza", "tea", "laundry", "cake", "bread", "potatoes", "nap", "homework", "workout", "chicken")

    /** The app creates Goodnight, Good morning, Lights at sunset and Wake-up light; owners add their own. */
    private val builtInRoutines = listOf("Goodnight", "Good morning", "Lights at sunset", "Wake-up light")
    private val ownRoutines = listOf("Leaving Home", "Coming Home", "School Run", "Bath Time", "Story Time", "Lazy Sunday", "Date Night", "Workout", "Holiday Mode", "Quiet Time", "Tidy Up", "Lunch Break")

    /** The household's routine names for one generated home. */
    fun routines(): List<String> {
        val base = if (random.nextInt(10) < 8) builtInRoutines else builtInRoutines.shuffled(random).take(random.nextInt(0, 3))
        return base + ownRoutines.shuffled(random).take(random.nextInt(0, 3))
    }

    /** Names held out: the sample home the evaluation uses. */
    private val reserved = setOf("kitchen island", "kitchen ceiling", "floor lamp", "sofa spots", "dining pendant", "bedside lamp", "wardrobe", "movie night", "dinner", "relax")

    fun home(): Pair<List<Device>, HomeConfig> {
        val rooms = roomPool.shuffled(random).take(random.nextInt(2, 8))
        val devices = ArrayList<Device>()
        var n = 0
        val usedNames = HashSet<String>()
        for (room in rooms) {
            repeat(random.nextInt(1, 4)) {
                var name: String
                var tries = 0
                do {
                    val prefix = lightPrefixes.random(random)
                    val head = lightHeads.random(random)
                    name = when (random.nextInt(4)) {
                        0 -> "$room $head"
                        else -> listOf(prefix, head).filter { it.isNotEmpty() }.joinToString(" ")
                    }
                    tries++
                } while ((name.lowercase() in usedNames || name.lowercase() in reserved || name.equals(room, true)) && tries < 20)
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
        groupNames.shuffled(random).take(random.nextInt(0, 3)).forEachIndexed { i, g ->
            devices += Device("gen:group:$i", g, DeviceKind.LIGHT_GROUP, setOf(Capability.ON_OFF, Capability.DIM), memberIds = lights.shuffled(random).take(random.nextInt(1, lights.size + 1)).map { it.id })
        }
        sceneNames.filter { it.lowercase() !in reserved }.shuffled(random).take(random.nextInt(0, 5)).forEachIndexed { i, s ->
            devices += Device("gen:scene:$i", s, DeviceKind.SCENE, setOf(Capability.ACTIVATE))
        }
        if (random.nextInt(10) < 7) {
            devices += Device(
                "tv:main", "TV", DeviceKind.TV, setOf(Capability.ON_OFF, Capability.MEDIA_REMOTE, Capability.VOLUME, Capability.APP_LAUNCH),
                DeviceState(on = random.nextBoolean(), volume = 0.3f, currentApp = apps.random(random)),
            )
        }
        val config = HomeConfig(defaultRoom = if (random.nextInt(3) == 0) rooms.random(random) else null, locationName = "home", latitude = 51.5, longitude = 0.0)
        homeRoutines = routines()
        homeApps = if (devices.any { it.kind == DeviceKind.TV }) apps.shuffled(random).take(random.nextInt(3, 13)) else emptyList()
        return devices to config
    }

    /** TV apps of the home made by the last [home] call (empty without a TV). */
    var homeApps: List<String> = emptyList()
        private set

    /**
     * The app's instructions for [devices], with the home's "TV apps:" line after the TV line, as the app
     * gives the models the TV's installed apps.
     */
    fun systemPrompt(devices: List<Device>, tvApps: List<String>): String {
        val base = Assistant.systemPrompt(devices)
        if (tvApps.isEmpty() || "TV apps:" in base) return base
        return base.replace("There is one TV.\n", "There is one TV.\nTV apps: ${tvApps.joinToString(", ")}\n")
    }

    /** Routines of the home made by the last [home] call (routines live outside [Device]s). */
    var homeRoutines: List<String> = builtInRoutines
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

    private val numberWords = mapOf(10 to "ten", 20 to "twenty", 25 to "twenty five", 30 to "thirty", 40 to "forty", 50 to "fifty", 60 to "sixty", 70 to "seventy", 75 to "seventy five", 80 to "eighty", 90 to "ninety", 100 to "a hundred")

    private fun pct(): Pair<Int, String> {
        val n = listOf(5, 10, 15, 20, 25, 30, 35, 40, 45, 50, 55, 60, 65, 70, 75, 80, 85, 90, 95, 100).random(random)
        val text = when (random.nextInt(4)) {
            0 -> numberWords[n]?.let { "$it percent" } ?: "$n percent"
            1 -> "$n%"
            else -> "$n percent"
        }
        return n to text
    }

    private fun <T> List<T>.pick() = random(random)

    private fun lc(s: String) = if (random.nextInt(3) == 0) s else s.lowercase()

    private fun lights(call: Map<String, Any?>) = ToolCall(LightsTool.NAME, jsonArgs(*call.toList().toTypedArray()))

    fun examples(devices: List<Device>, config: HomeConfig, routines: List<String> = homeRoutines, tvApps: List<String> = homeApps): List<Example> {
        val lights = devices.filter { it.kind == DeviceKind.LIGHT }
        val rooms = lights.mapNotNull { it.room }.distinct()
        val groups = devices.filter { it.kind == DeviceKind.LIGHT_GROUP }
        val scenes = devices.filter { it.kind == DeviceKind.SCENE }
        val hasTv = devices.any { it.kind == DeviceKind.TV }
        val out = ArrayList<Example>()

        // A target: a room, a light or a group, said the way people say it.
        fun target(): Pair<String, String> {
            val r = random.nextInt(10)
            return when {
                r < 5 && rooms.isNotEmpty() -> rooms.pick().let { room -> room to listOf("the ${lc(room)}", "the ${lc(room)} lights", "${lc(room)}", "the lights in the ${lc(room)}").pick() }
                r < 9 || groups.isEmpty() -> lights.pick().name.let { name ->
                    val plain = Regex("(?i)(light|lights|lamp|spots|bulb|globe|strip|sconce|chandelier|lantern|downlights|uplight|spotlight)$").containsMatchIn(name)
                    name to (listOf("the ${lc(name)}", lc(name)) + if (plain) emptyList() else listOf("the ${lc(name)} light")).pick()
                }
                else -> groups.pick().name.let { it to listOf("the ${lc(it)}", "${lc(it)} lights", "the ${lc(it)} lights").pick() }
            }
        }

        // On and off.
        repeat(6) {
            val (t, said) = target()
            val on = random.nextBoolean()
            val phr = if (on) listOf("switch on $said", "$said on please", "could you put $said on", "can I have $said on", "turn $said on", "get $said on for me", "please turn on $said", "$said on", "power up $said", "light up $said")
            else listOf("switch off $said", "$said off please", "kill $said", "could you turn $said off", "shut off $said", "power down $said", "please switch $said off", "can you turn off $said", "$said, off")
            out += Example("lights_onoff", phr.pick(), listOf(lights(mapOf("target" to t, "action" to if (on) "on" else "off"))))
        }
        if (rooms.isNotEmpty()) {
            val room = rooms.pick()
            val on = random.nextBoolean()
            val say = if (on) listOf("lights on in the ${lc(room)}", "some light in the ${lc(room)} please", "light up the ${lc(room)}").pick()
            else listOf("lights out in the ${lc(room)}", "nothing on in the ${lc(room)} please", "darken the ${lc(room)} completely").pick()
            out += Example("lights_onoff", say, listOf(lights(mapOf("target" to room, "action" to if (on) "on" else "off"))))
        }
        // Everything.
        run {
            val on = random.nextInt(3) == 0
            val say = if (on) listOf("all the lights on", "switch every light on", "turn the whole house on", "every light on please").pick()
            else listOf("switch every light off", "all lights off", "lights off everywhere", "turn off every light in the house", "we're heading out, turn all the lights off", "night night, all the lights off please", "kill all the lights").pick()
            out += Example("lights_all", say, listOf(lights(mapOf("target" to "all", "action" to if (on) "on" else "off"))))
        }
        // Brightness.
        repeat(3) {
            val (t, said) = target()
            val (n, text) = pct()
            val say = listOf("$said to $text", "brightness $text for $said", "can you put $said at $text", "set $said brightness to $text", "$said $text please", "change $said to $text", "I'd like $said at $text").pick()
            out += Example("lights_level", say, listOf(lights(mapOf("target" to t, "brightness" to n))))
        }
        run {
            val (t, said) = target()
            val (n, say) = listOf(
                50 to "$said at half brightness", 100 to "$said as bright as it goes", 100 to "max brightness on $said", 50 to "half brightness for $said",
                10 to "$said really low please", 100 to "full power on $said",
            ).pick()
            out += Example("lights_level", say, listOf(lights(mapOf("target" to t, "brightness" to n))))
        }
        // Relative.
        repeat(2) {
            val (t, said) = target()
            val up = random.nextBoolean()
            val (delta, say) = if (up) listOf(20 to "brighten up $said", 10 to "$said slightly brighter", 25 to "turn $said up", 10 to "bump $said up a touch").pick()
            else listOf(-20 to "turn $said down", -10 to "$said a touch dimmer", -25 to "tone down $said", -20 to "lower $said", -30 to "$said is too harsh, bring it down", -10 to "drop $said a little").pick()
            out += Example("lights_relative", say, listOf(lights(mapOf("target" to t, "brightness_change" to delta))))
        }
        // White tone and colour.
        lights.filter { it.can(Capability.COLOR_TEMP) }.takeIf { it.isNotEmpty() }?.let { whites ->
            val l = whites.pick()
            val (white, say) = listOf(
                "warm" to "warm white on the ${lc(l.name)}", "cool" to "make the ${lc(l.name)} a cool white", "daylight" to "${lc(l.name)} to daylight please",
                "neutral" to "neutral white for the ${lc(l.name)}", "warm" to "a warmer tone on the ${lc(l.name)}", "cool" to "the ${lc(l.name)} is too yellow, make it cooler",
            ).pick()
            out += Example("lights_white", say, listOf(lights(mapOf("target" to l.name, "white" to white))))
            if (random.nextInt(3) == 0) {
                val k = listOf(2200, 2700, 3000, 3500, 4000, 5000, 6000).pick()
                out += Example("lights_white", "set the ${lc(l.name)} to $k kelvin", listOf(lights(mapOf("target" to l.name, "kelvin" to k))))
            }
        }
        lights.filter { it.can(Capability.COLOR) }.takeIf { it.isNotEmpty() }?.let { colours ->
            val l = colours.pick()
            val c = listOf("red", "green", "blue", "purple", "orange", "pink", "yellow", "cyan", "teal", "magenta").pick()
            val say = listOf("turn the ${lc(l.name)} $c", "${lc(l.name)} in $c please", "can the ${lc(l.name)} go $c", "change the ${lc(l.name)} colour to $c").pick()
            out += Example("lights_color", say, listOf(lights(mapOf("target" to l.name, "color" to c))))
        }
        // Two things at once.
        if (rooms.size >= 2) {
            val (a, b) = rooms.shuffled(random).take(2)
            val on = random.nextBoolean()
            val word = if (on) "on" else "off"
            out += Example(
                "lights_two", listOf("turn the ${lc(a)} and the ${lc(b)} $word", "${lc(a)} and ${lc(b)} lights $word", "switch $word the ${lc(a)} and ${lc(b)}").pick(),
                listOf(lights(mapOf("target" to a, "action" to word)), lights(mapOf("target" to b, "action" to word))),
            )
        }
        // Indirect.
        if (rooms.isNotEmpty()) {
            val room = rooms.pick()
            val (call, say) = listOf(
                mapOf("target" to room, "action" to "on") to "it's pitch black in the ${lc(room)}",
                mapOf("target" to room, "action" to "on") to "I'm walking into the ${lc(room)}, I need some light",
                mapOf("target" to room, "action" to "off") to "I've finished in the ${lc(room)}",
                mapOf("target" to room, "brightness_change" to -20) to "the ${lc(room)} is dazzling me",
                mapOf("target" to room, "brightness_change" to 20) to "it's a bit gloomy in the ${lc(room)}",
                mapOf("target" to room, "brightness" to 20) to "just a soft glow in the ${lc(room)} please",
            ).pick()
            out += Example("lights_indirect", say, listOf(lights(call)))
        }
        // Here, when the tablet knows its room.
        config.defaultRoom?.let { here ->
            val on = random.nextBoolean()
            out += Example(
                "lights_here", if (on) listOf("lights on", "switch the lights on", "turn the light on in here").pick() else listOf("lights off", "turn the lights off in here", "switch the light off").pick(),
                listOf(lights(mapOf("target" to "here", "action" to if (on) "on" else "off"))),
            )
        }
        // Scenes.
        if (scenes.isNotEmpty()) {
            repeat(2) {
                val s = scenes.pick().name
                val say = listOf("start the ${lc(s)} scene", "${lc(s)} mode please", "switch to ${lc(s)}", "set the lights for ${lc(s)}", "run ${lc(s)}", "could you put on the ${lc(s)} scene", "time for ${lc(s)}").pick()
                out += Example("scene", say, listOf(ToolCall(SceneTool.NAME, jsonArgs("scene" to s))))
            }
        }
        // TV.
        if (hasTv) {
            repeat(3) {
                val (action, say, amount) = listOf(
                    Triple("pause", "pause the telly", null), Triple("pause", "hold on, pause the show", null), Triple("play", "carry on playing", null),
                    Triple("play", "press play", null), Triple("next", "next episode please", null), Triple("previous", "go to the previous one", null),
                    Triple("rewind", "rewind a bit", null), Triple("fast_forward", "fast forward", null), Triple("stop", "stop playback", null),
                    Triple("mute", "mute the television", null), Triple("mute", "silence the tv", null), Triple("home", "go to the tv home screen", null),
                    Triple("back", "press back on the remote", null), Triple("select", "press ok", null), Triple("up", "move up on the tv", null),
                    Triple("down", "scroll down on the tv", null), Triple("left", "go left", null), Triple("right", "go right on the tv", null),
                    Triple("menu", "open the tv menu", null), Triple("channel_up", "channel up", null), Triple("channel_down", "next channel down", null),
                    Triple("volume_up", "louder please", null), Triple("volume_up", "tv volume up", null), Triple("volume_down", "quieter please", null),
                    Triple("volume_down", "lower the tv volume", null), Triple("volume_up", "turn the tv up by five", 5), Triple("volume_down", "volume down two notches", 2),
                    Triple("set_volume", "tv volume to 20 percent", 20), Triple("set_volume", "set the volume to forty", 40), Triple("on", "switch the tv on", null),
                    Triple("off", "turn the television off", null), Triple("off", "switch off the telly", null), Triple("on", "can you turn on the tv", null),
                ).pick()
                out += Example("tv", say, listOf(ToolCall(TvTool.NAME, jsonArgs("action" to action, "amount" to amount))))
            }
            out += tvApps(tvApps)
        } else if (random.nextInt(3) == 0) {
            out += Example("no_tv", listOf("pause the tv", "turn the telly on", "tv volume up").pick(), emptyList(), "There's no TV set up, so I can't do that.")
        }
        // Timers.
        run {
            val (seconds, say) = listOf(
                60 to "start a one minute timer", 120 to "two minute timer", 180 to "countdown three minutes", 240 to "timer four minutes",
                420 to "seven minute timer please", 900 to "fifteen minutes on the clock", 1200 to "start a 20 minute timer", 1800 to "half an hour timer",
                2700 to "time 45 minutes", 3600 to "a one hour timer", 7200 to "two hour countdown", 30 to "thirty second timer", 90 to "timer for ninety seconds",
                480 to "count down 8 minutes", 720 to "twelve minute timer",
            ).pick()
            out += Example("timer", say, listOf(ToolCall(TimerTool.NAME, jsonArgs("action" to "start", "seconds" to seconds))))
            if (random.nextInt(3) == 0) {
                val label = timerLabels.pick()
                val m = listOf(3, 5, 8, 10, 12, 20, 25).pick()
                out += Example("timer", "$m minute ${label} timer", listOf(ToolCall(TimerTool.NAME, jsonArgs("action" to "start", "seconds" to m * 60, "label" to label))))
            }
            if (random.nextInt(3) == 0) out += Example("timer", listOf("stop the timer", "kill the timer", "never mind the timer, cancel it").pick(), listOf(ToolCall(TimerTool.NAME, jsonArgs("action" to "cancel"))))
            if (random.nextInt(3) == 0) out += Example("timer", listOf("how long is left on the timer", "how much time is left", "is the timer still going").pick(), listOf(ToolCall(TimerTool.NAME, jsonArgs("action" to "status"))))
        }
        // Information.
        run {
            val (call, say) = listOf(
                ToolCall(TimeTool.NAME, jsonArgs("what" to "time")) to "what's the time",
                ToolCall(TimeTool.NAME, jsonArgs("what" to "time")) to "tell me the time please",
                ToolCall(TimeTool.NAME, jsonArgs("what" to "date")) to "what day is it today",
                ToolCall(TimeTool.NAME, jsonArgs("what" to "date")) to "which date is it",
                ToolCall(WeatherTool.NAME, jsonArgs()) to "how's the weather looking",
                ToolCall(WeatherTool.NAME, jsonArgs()) to "is it cold outside",
                ToolCall(WeatherTool.NAME, jsonArgs("day" to "tomorrow")) to "forecast for tomorrow please",
                ToolCall(WeatherTool.NAME, jsonArgs("day" to "tomorrow")) to "is it going to be sunny tomorrow",
                cities.pick().let { ToolCall(WeatherTool.NAME, jsonArgs("location" to it)) to "how's the weather in $it" },
                cities.pick().let { ToolCall(WeatherTool.NAME, jsonArgs("day" to "tomorrow", "location" to it)) to "weather in $it tomorrow" },
                ToolCall(NewsTool.NAME, jsonArgs()) to "any news today",
                ToolCall(NewsTool.NAME, jsonArgs()) to "give me the latest headlines",
                ToolCall(NewsTool.NAME, jsonArgs("count" to 3)) to "top three headlines please",
                ToolCall(StatusTool.NAME, jsonArgs()) to "is anything switched on",
                ToolCall(StatusTool.NAME, jsonArgs()) to "what's on in the house right now",
            ).pick()
            out += Example("info", say, listOf(call))
            if (lights.isNotEmpty() && random.nextBoolean()) {
                val l = lights.pick().name
                out += Example("status", listOf("is the ${lc(l)} on", "did I leave the ${lc(l)} on", "is the ${lc(l)} still on").pick(), listOf(ToolCall(StatusTool.NAME, jsonArgs("target" to l))))
            }
        }
        // Nothing to do: questions, chat, things the home does not have, and "leave it".
        run {
            val (q, a) = KNOWLEDGE.pick()
            out += Example("knowledge", q, emptyList(), a)
            val (say, answer) = (listOf(
                "how are you today" to "I'm fine, thanks. How can I help?", "thank you" to "You're welcome.",
                "that's great, thanks" to "Glad to help.",
                "what's your name" to "I'm your home assistant.", "who made you" to "I'm a private home assistant running on this tablet.",
                "can you hear me" to "Yes, I can hear you.", "hello" to "Hello! What can I do for you?",
            ) + if (routines.none { it.equals("Good morning", true) }) listOf("good morning" to "Good morning!") else emptyList()).pick()
            out += Example("chat", say, emptyList(), answer)
            listOf("never mind", "forget it", "I wasn't talking to you", "sorry, not you", "cancel that, nothing").pick().let {
                out += Example("dismiss", it, emptyList(), "Okay.", compact = CompactFormat.NOTHING)
            }
            val missing = (roomPool - rooms.toSet()).pick()
            out += Example(
                "missing_room", listOf("turn on the ${lc(missing)} lights", "switch off the ${lc(missing)}", "dim the ${lc(missing)}", "set the ${lc(missing)} to 30 percent",
                    "lights on in the ${lc(missing)} please", "can you brighten the ${lc(missing)}", "${lc(missing)} lights to half please", "kill the lights in the ${lc(missing)}").pick(),
                emptyList(), "There are no lights in the ${missing.lowercase()} that I know of.",
                compact = CompactFormat.ask("I don't know any lights in the ${missing.lowercase()}. Which room do you mean?"),
            )
            val (thing, verb) = listOf("heating" to "turn up the heating", "dishwasher" to "start the dishwasher", "blinds" to "close the blinds", "kettle" to "put the kettle on",
                "washing machine" to "start the washing machine", "back door" to "lock the back door", "garage door" to "open the garage door", "vacuum" to "start the vacuum",
                "thermostat" to "set the thermostat to 21 degrees", "air conditioning" to "switch on the air conditioning", "doorbell" to "who rang the doorbell", "sprinklers" to "turn on the sprinklers").pick()
            out += Example("unsupported", verb, emptyList(), "I can't control the $thing. I can do the lights, scenes, the TV, timers, the time, the weather and the news.")
            val (t, said) = target()
            out += Example("dont", listOf("don't turn off $said", "leave $said as it is", "no, keep $said the way it is", "I'll do $said myself, thanks", "don't touch $said").pick(), emptyList(), "Okay, I'll leave it.")
            out += Example("no_context", listOf("switch that off", "make it warmer", "set it to 20 percent", "turn that one up", "do the same again", "and that one too").pick(), emptyList(), "Which light do you mean?")
            // Two lights sharing a word: ask rather than guess.
            val heads = lights.groupBy { it.name.split(' ').last().lowercase() }.filter { it.key !in GENERIC_HEADS && it.value.size >= 2 && it.value.none { d -> d.name.equals(it.key, true) } }
            heads.entries.randomOrNull(random)?.let { (head, same) ->
                val question = "Which one: " + same.joinToString(" or ") { "the ${it.name}" } + "?"
                // Several wordings: the plainest ones equal evaluation templates and are dropped.
                repeat(2) {
                    out += Example("ambiguous", listOf(
                        "turn on the $head", "switch the $head off", "dim the $head", "could you switch on the $head for me", "I'd like the $head on",
                        "can I get the $head off now", "make the $head a bit brighter", "the $head, turn it off please", "put the $head on to 30 percent",
                        "I want the $head warmer", "can you sort out the $head, switch it on",
                    ).pick(), emptyList(), question)
                }
            }
            ignoredAudio.pick().let { out += Example("noise", it, emptyList(), "Sorry, I didn't catch that.") }
        }
        out += hardNegatives(lights, rooms, scenes, hasTv, ::target)
        out += missingNames(lights, scenes)
        out += statusQuestions(lights, rooms, hasTv)
        out += alarms()
        out += reminders()
        out += lists()
        out += routineRequests(routines)
        out += corrections(lights, rooms)
        // Follow-ups, with the earlier exchange as the app passes it.
        if (lights.isNotEmpty()) {
            val l = lights.pick().name
            val earlier = LlmExchange("switch on the ${lc(l)}", "$l on.")
            val (call, say) = listOf(
                mapOf("target" to l, "action" to "off") to listOf("actually, off again", "now switch it off", "ok turn it off again").pick(),
                mapOf("target" to l, "brightness_change" to 20) to listOf("bit brighter", "more", "a little more light").pick(),
                mapOf("target" to l, "brightness_change" to -20) to listOf("too bright, lower it", "a bit less").pick(),
                mapOf("target" to l, "brightness" to 50) to listOf("set it to half", "make it fifty percent").pick(),
            ).pick()
            out += Example("followup", say, listOf(lights(call)), history = listOf(earlier))
            if (rooms.size >= 2) {
                val (a, b) = rooms.shuffled(random).take(2)
                val word = if (random.nextBoolean()) "on" else "off"
                out += Example(
                    "followup", listOf("same for the ${lc(b)}", "do the ${lc(b)} as well", "now the ${lc(b)}", "${lc(b)} as well please").pick(),
                    listOf(lights(mapOf("target" to b, "action" to word))), history = listOf(LlmExchange("turn the ${lc(a)} $word", "$a $word.")),
                )
            }
        }
        if (hasTv && random.nextInt(3) == 0) {
            out += Example("followup", listOf("back on please", "switch it back on").pick(), listOf(ToolCall(TvTool.NAME, jsonArgs("action" to "on"))), history = listOf(LlmExchange("turn the tv off", "TV off.")))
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
        val people = listOf("Sam", "Mum", "Dad", "Alex", "Jo", "love", "kids", "Grandma", "Ben", "darling")
        fun none(kind: String, say: String) = Example(kind, say, emptyList(), "Okay, I'll leave it.", compact = CompactFormat.NOTHING)
        repeat(2) {
            val (_, said) = target()
            out += none("negation", listOf(
                "don't turn on $said", "don't switch off $said", "please don't touch $said", "no need to turn $said off", "leave $said alone",
                "don't bother with $said", "you don't need to dim $said", "don't change $said, it's fine", "no, don't switch $said on",
                "keep $said as it is", "I'll do $said myself", "I'll sort $said out myself, thanks", "never mind $said, I'll get it",
            ).pick())
        }
        run {
            val (_, said) = target()
            out += none("reported", listOf(
                "my sister said she turned off $said", "he told me $said was left on all night", "the electrician said $said needs a new bulb",
                "she asked me whether I'd switched $said off", "mum said not to bother with $said", "they said $said was too bright at the party",
                "my son keeps turning $said on and off", "I told him to switch off $said", "she said she'd dim $said later",
            ).pick())
        }
        run {
            val (_, said) = target()
            val who = people.pick()
            out += none("someone_else", listOf(
                "$who, can you turn off $said", "$who could you switch $said on", "$who, put $said on would you", "hey $who, turn $said off when you go up",
                "$who, don't forget to switch off $said", "can you get $said, $who", "$who, did you turn $said on",
            ).pick())
        }
        run {
            val (_, said) = target()
            out += none("description", listOf(
                "$said was a birthday present", "we put $said in last year", "I love how $said looks in the evening", "$said came from a market in Lisbon",
                "I painted the wall behind $said", "$said is my favourite", "the bulb in $said is quite old", "I cleaned $said this morning",
            ).pick())
        }
        run {
            val (_, said) = target()
            out += none("hypothetical", listOf(
                "I might want $said on later, not now", "maybe tomorrow we'll try $said in red", "if it gets dark I'll turn $said on myself",
                "later on I'll probably switch $said off", "I was thinking about getting a dimmer for $said", "what if we moved $said to the hall",
            ).pick())
        }
        if (scenes.isNotEmpty() && random.nextBoolean()) {
            val sc = lc(scenes.pick().name)
            out += none("negation", listOf("don't start the $sc scene", "not $sc yet, wait a bit", "we used the $sc scene last night", "no $sc tonight thanks").pick())
        }
        if (hasTv && random.nextBoolean()) {
            out += none("negation", listOf("don't turn the tv off, I'm still watching", "leave the telly on", "the kids watched tv all afternoon", "Sam, turn the tv down please", "no, don't pause it").pick())
        }
        if (random.nextBoolean()) {
            out += none("negation", listOf("don't set an alarm tomorrow, it's Saturday", "no need for a timer", "don't put milk on the list, we have some", "I don't need a reminder for that").pick())
        }
        return out
    }

    /**
     * Opening the home's TV apps by the name in its "TV apps:" line; an app it does not have is a question,
     * and a mention that asks for nothing changes nothing.
     */
    private fun tvApps(installed: List<String>): List<Example> {
        val out = ArrayList<Example>()
        val installedKeys = installed.map { it.lowercase() }.toSet()
        repeat(if (installed.isEmpty()) 0 else 2) {
            val app = installed.pick()
            val a = lc(app)
            out += Example("tv_app", listOf(
                "open $a on the tv", "open $a", "start $a", "launch $a", "put $a on the telly", "put $a on", "I want to watch $a", "switch the tv to $a",
                "$a on the tv please", "can you open $a", "go to $a", "fire up $a", "let's watch something on $a", "bring up $a on the television",
                "$a please", "could you put $a on for the kids", "load $a",
            ).pick(), listOf(ToolCall(TvAppTool.NAME, jsonArgs("app" to app))))
        }
        apps.filter { it.lowercase() !in installedKeys && installedKeys.none { k -> k.startsWith(it.lowercase()) || it.lowercase().startsWith(k) } }.randomOrNull(random)?.let { app ->
            if (installed.isNotEmpty() && random.nextBoolean()) out += Example(
                "missing_app", listOf("open ${lc(app)}", "put ${lc(app)} on the tv", "start ${lc(app)} on the telly", "launch ${lc(app)}").pick(), emptyList(),
                "${app} isn't on the TV.", compact = CompactFormat.ask("I don't see $app on the TV. Which app do you mean?"),
            )
        }
        if (installed.isNotEmpty() && random.nextBoolean()) {
            val a = lc(installed.pick())
            out += Example("mention", listOf(
                "I watched $a all weekend", "$a has a new series out", "my friend recommended a show on $a", "we should cancel $a", "is $a worth paying for",
                "the kids were on $a until late", "$a put their prices up again", "I don't like the new $a menu",
            ).pick(), emptyList(), "Okay.", compact = CompactFormat.NOTHING)
        }
        return out
    }

    /** A light or scene this home does not have: ask, never pick another one. */
    private fun missingNames(lights: List<Device>, scenes: List<Device>): List<Example> {
        val out = ArrayList<Example>()
        val have = lights.map { it.name.lowercase() }.toSet()
        val missing = (lightHeads.map { "${lightPrefixes.filter { p -> p.isNotEmpty() }.pick()} $it" } + listOf("Lava Lamp", "Fairy Lights", "Neon Sign", "Salt Lamp"))
            .filter { it.lowercase() !in have && it.lowercase() !in reserved && lights.none { d -> d.name.lowercase().endsWith(it.lowercase().substringAfterLast(' ')) } }
        if (missing.isNotEmpty() && lights.isNotEmpty()) {
            val m = missing.pick()
            out += Example(
                "missing_light", listOf("turn on the ${lc(m)}", "switch the ${lc(m)} off", "dim the ${lc(m)}", "${lc(m)} to 40 percent", "make the ${lc(m)} warm white").pick(),
                emptyList(), "I don't know a light called ${m.lowercase()}.", compact = CompactFormat.ask("I don't know a light called the ${m.lowercase()}. Which light do you mean?"),
            )
        }
        val sceneNames = scenes.map { it.name.lowercase() }.toSet()
        listOf("Disco", "Halloween", "Christmas", "Spa Night", "Candlelight", "Barbecue", "Board Games").filter { it.lowercase() !in sceneNames }.randomOrNull(random)?.let { sc ->
            if (random.nextBoolean()) out += Example(
                "missing_scene", listOf("start the ${lc(sc)} scene", "${lc(sc)} mode please", "switch to the ${lc(sc)} scene").pick(),
                emptyList(), "There's no ${sc.lowercase()} scene.", compact = CompactFormat.ask("There's no ${sc.lowercase()} scene. Which scene do you mean?"),
            )
        }
        return out
    }

    /** Questions about the state are a lookup, not an action. */
    private fun statusQuestions(lights: List<Device>, rooms: List<String>, hasTv: Boolean): List<Example> {
        val out = ArrayList<Example>()
        if (rooms.isNotEmpty() && random.nextBoolean()) {
            val r = rooms.pick()
            out += Example("status", listOf("are the ${lc(r)} lights on", "is anything on in the ${lc(r)}", "did someone leave the ${lc(r)} lights on", "are the lights off in the ${lc(r)}").pick(),
                listOf(ToolCall(StatusTool.NAME, jsonArgs("target" to r))))
        }
        if (lights.isNotEmpty() && random.nextInt(3) == 0) {
            val l = lights.pick().name
            out += Example("status", listOf("is the ${lc(l)} off", "how bright is the ${lc(l)}", "is the ${lc(l)} still on or did I switch it off").pick(), listOf(ToolCall(StatusTool.NAME, jsonArgs("target" to l))))
        }
        if (hasTv && random.nextInt(3) == 0) {
            out += Example("status", listOf("is the tv on", "is the telly still on", "what's on the tv right now").pick(), listOf(ToolCall(StatusTool.NAME, jsonArgs("target" to "TV"))))
        }
        if (random.nextInt(3) == 0) {
            out += Example("status", listOf("are all the lights off", "which lights are on", "is everything off downstairs and up", "did I leave anything on").pick(), listOf(ToolCall(StatusTool.NAME, jsonArgs())))
        }
        return out
    }

    /** Clock times as people say them; each is read by [dev.privateassistant.core.ClockWords.parseTime]. */
    private val clockTimes = listOf(
        "7", "6:30", "6:45 am", "7:15", "8", "5:30 am", "9 am", "7 am", "half past six", "quarter past seven", "quarter to eight", "six thirty",
        "seven", "ten past six", "6 in the morning", "noon", "9:30 pm", "10 pm", "8:20", "5:45", "half past seven", "eleven", "7:05", "4 pm",
    )
    private val reminderTimes = listOf("5", "6 pm", "9:30 am", "17:00", "half past four", "8 tonight", "noon", "3", "quarter to six", "7:30 pm", "10 am", "2:15")
    private val durations = listOf("20 minutes", "an hour", "half an hour", "10 minutes", "two hours", "45 minutes", "an hour and a half", "5 minutes", "15 minutes", "three hours", "90 minutes")
    private val days = listOf("tomorrow", "friday", "monday", "saturday", "sunday", "wednesday", "thursday", "tuesday")
    private val reminderTexts = listOf(
        "call mum", "take the bins out", "water the plants", "pick up the kids", "check the oven", "feed the cat", "take my pills", "move the car",
        "book the dentist", "email Sarah", "put the washing out", "ring the garage", "pay the window cleaner", "defrost the chicken", "charge my phone",
    )

    /** Alarms on this tablet: only the arguments the user said, the time as said. */
    private fun alarms(): List<Example> {
        val out = ArrayList<Example>()
        fun alarm(vararg args: Pair<String, Any?>) = ToolCall(AlarmTool.NAME, jsonArgs(*args))
        val t = clockTimes.pick()
        val r = random.nextInt(10)
        out += when {
            r < 4 -> Example("alarm", listOf("wake me up at $t", "set an alarm for $t", "alarm at $t please", "I need to be up at $t", "can you wake me at $t", "set my alarm for $t").pick(), listOf(alarm("action" to "set", "time" to t)))
            r < 6 -> days.pick().let { d -> Example("alarm", listOf("set an alarm for $t $d", "wake me at $t on $d", "$d morning alarm at $t", "alarm $d at $t").pick(), listOf(alarm("action" to "set", "time" to t, "day" to d))) }
            r < 8 -> listOf("weekdays" to "every weekday", "daily" to "every day", "weekends" to "at weekends", "monday" to "every monday", "weekdays" to "on weekdays").pick().let { (rep, said) ->
                Example("alarm", listOf("wake me at $t $said", "set an alarm for $t $said", "$said alarm at $t").pick(), listOf(alarm("action" to "set", "time" to t, "repeat" to rep)))
            }
            else -> listOf("gym", "work", "flight", "school", "medicine").pick().let { l -> Example("alarm", listOf("set a $l alarm for $t", "$l alarm at $t").pick(), listOf(alarm("action" to "set", "time" to t, "label" to l))) }
        }
        if (random.nextInt(3) == 0) out += listOf(
            Example("alarm", listOf("cancel my $t alarm", "delete the $t alarm", "I don't need the $t alarm any more").pick(), listOf(alarm("action" to "cancel", "time" to t))),
            Example("alarm", listOf("cancel the alarm", "turn off my alarm for tomorrow", "get rid of my alarm").pick(), listOf(alarm("action" to "cancel"))),
            Example("alarm", listOf("cancel all my alarms", "delete every alarm", "clear all the alarms").pick(), listOf(alarm("action" to "cancel_all"))),
            Example("alarm", listOf("what alarms do I have", "when is my alarm", "have I got an alarm set").pick(), listOf(alarm("action" to "list"))),
            Example("alarm", listOf("stop the alarm", "stop ringing", "turn that alarm off, I'm up", "ok stop").pick(), listOf(alarm("action" to "stop"))),
            Example("alarm", listOf("snooze", "snooze it", "snooze the alarm").pick(), listOf(alarm("action" to "snooze"))),
            listOf(5, 10, 15).pick().let { m -> Example("alarm", listOf("snooze for $m minutes", "snooze $m minutes").pick(), listOf(alarm("action" to "snooze", "minutes" to m))) },
        ).pick()
        return out
    }

    /** Reminders: "text" as said, and either a clock time (optionally a day) or a delay. */
    private fun reminders(): List<Example> {
        val out = ArrayList<Example>()
        fun rem(vararg args: Pair<String, Any?>) = ToolCall(ReminderTool.NAME, jsonArgs(*args))
        val text = reminderTexts.pick()
        val r = random.nextInt(10)
        out += when {
            r < 4 -> reminderTimes.pick().let { t -> Example("reminder", listOf("remind me to $text at $t", "at $t remind me to $text", "set a reminder to $text at $t", "can you remind me at $t to $text").pick(), listOf(rem("action" to "add", "text" to text, "time" to t))) }
            r < 7 -> durations.pick().let { d -> Example("reminder", listOf("remind me to $text in $d", "in $d remind me to $text", "remind me in $d to $text").pick(), listOf(rem("action" to "add", "text" to text, "in" to d))) }
            else -> reminderTimes.pick().let { t -> days.pick().let { d -> Example("reminder", listOf("remind me $d at $t to $text", "remind me to $text $d at $t", "set a reminder for $d at $t to $text").pick(), listOf(rem("action" to "add", "text" to text, "time" to t, "day" to d))) } }
        }
        if (random.nextInt(3) == 0) out += listOf(
            Example("reminder", listOf("what reminders do I have", "read my reminders", "have I got any reminders").pick(), listOf(rem("action" to "list"))),
            text.split(' ').last().let { about -> Example("reminder", listOf("cancel the reminder about $about", "delete my $about reminder").pick(), listOf(rem("action" to "cancel", "about" to about))) },
            Example("reminder", "forget the reminder to $text", listOf(rem("action" to "cancel", "about" to text))),
            Example("reminder", listOf("cancel all my reminders", "clear every reminder", "delete all reminders").pick(), listOf(rem("action" to "cancel_all"))),
        ).pick()
        return out
    }

    private val shoppingItems = listOf("milk", "eggs and bread", "bananas", "washing up liquid", "coffee", "toilet roll", "butter and cheese", "apples", "dog food", "tomatoes and onions", "olive oil", "nappies", "rice")
    private val todoItems = listOf("call the plumber", "fix the gate", "renew the passport", "clean the gutters", "book the MOT", "sort the garage", "change the smoke alarm battery")

    /** The shopping and to-do lists; `list` only when the user named one. */
    private fun lists(): List<Example> {
        val out = ArrayList<Example>()
        fun list(vararg args: Pair<String, Any?>) = ToolCall(ListTool.NAME, jsonArgs(*args))
        val item = shoppingItems.pick()
        val task = todoItems.pick()
        out += listOf(
            Example("lists", listOf("add $item to the shopping list", "put $item on the shopping list", "$item on the shopping list please").pick(), listOf(list("action" to "add", "list" to "shopping", "items" to item))),
            Example("lists", listOf("put $item on the list", "add $item to the list", "we need $item, add it to the list").pick(), listOf(list("action" to "add", "items" to item))),
            Example("lists", listOf("add $task to my to-do list", "put $task on the to do list", "to-do list: $task").pick(), listOf(list("action" to "add", "list" to "todo", "items" to task))),
        ).pick()
        if (random.nextInt(2) == 0) out += listOf(
            Example("lists", listOf("take $item off the shopping list", "remove $item from the shopping list").pick(), listOf(list("action" to "remove", "list" to "shopping", "items" to item))),
            Example("lists", listOf("cross $task off my to-do list", "$task is done, take it off the to do list").pick(), listOf(list("action" to "remove", "list" to "todo", "items" to task))),
            Example("lists", listOf("what's on the shopping list", "read me the shopping list", "what do we need from the shops").pick(), listOf(list("action" to "read", "list" to "shopping"))),
            Example("lists", listOf("what's on my to-do list", "read my to do list").pick(), listOf(list("action" to "read", "list" to "todo"))),
            Example("lists", listOf("clear the shopping list", "empty the shopping list").pick(), listOf(list("action" to "clear", "list" to "shopping"))),
        ).pick()
        return out
    }

    /** The household's routines, by the name in the prompt. */
    private fun routineRequests(routines: List<String>): List<Example> {
        if (routines.isEmpty()) return emptyList()
        val name = routines.pick()
        val n = lc(name)
        val say = when (name.lowercase()) {
            "goodnight" -> listOf("goodnight", "good night", "run the goodnight routine", "night night, do the goodnight routine")
            "good morning" -> listOf("run the good morning routine", "start the morning routine", "good morning routine please")
            else -> listOf("run the $n routine", "start $n", "$n routine please", "do the $n routine", "time for $n, run the routine")
        }.pick()
        return listOf(Example("routine", say, listOf(ToolCall(RunRoutineTool.NAME, jsonArgs("name" to name)))))
    }

    /** "No, the bedroom" and "undo that" after a light command, with the earlier exchange as the app passes it. */
    private fun corrections(lights: List<Device>, rooms: List<String>): List<Example> {
        val out = ArrayList<Example>()
        if (rooms.size >= 2) {
            val (a, b) = rooms.shuffled(random).take(2)
            val word = if (random.nextBoolean()) "on" else "off"
            out += Example(
                "correction", listOf("no, the ${lc(b)}", "sorry, I meant the ${lc(b)}", "not that one, the ${lc(b)}", "no I said the ${lc(b)}").pick(),
                listOf(lights(mapOf("target" to b, "action" to word))), history = listOf(LlmExchange("turn the ${lc(a)} $word", "$a $word.")),
            )
        }
        if (lights.isNotEmpty() && random.nextBoolean()) {
            val l = lights.pick().name
            val on = random.nextBoolean()
            out += Example(
                "correction", listOf("undo that", "put it back", "no, switch it back", "change it back").pick(),
                listOf(lights(mapOf("target" to l, "action" to if (on) "off" else "on"))),
                history = listOf(LlmExchange("switch ${if (on) "on" else "off"} the ${lc(l)}", "$l ${if (on) "on" else "off"}.")),
            )
        }
        return out
    }

    /** "The lights" means the room or every light, never a choice between two lights whose names end in "Lights". */
    private val GENERIC_HEADS = setOf("lights", "light")

    private val ignoredAudio = listOf("um", "uh huh", "hmm", "blah blah", "the the", "ok so", "yeah")

    /** General questions answered from the model's knowledge, so it keeps answering rather than acting. */
    private val KNOWLEDGE = listOf(
        "what's the capital of Canada" to "The capital of Canada is Ottawa.",
        "how far away is the moon" to "The moon is about 384,000 kilometres away.",
        "how many legs does a spider have" to "A spider has eight legs.",
        "who painted the Sistine Chapel ceiling" to "Michelangelo painted the Sistine Chapel ceiling.",
        "what's the tallest mountain in the world" to "Mount Everest is the tallest, at about 8,849 metres.",
        "how many minutes are in a day" to "There are 1,440 minutes in a day.",
        "what's 12 times 12" to "12 times 12 is 144.",
        "how do you spell necessary" to "Necessary is spelled N E C E S S A R Y.",
        "what's the chemical symbol for gold" to "The chemical symbol for gold is Au.",
        "who was the first person on the moon" to "Neil Armstrong was the first person on the moon, in 1969.",
        "what's the longest river in Africa" to "The Nile is the longest river in Africa.",
        "how many teaspoons in a tablespoon" to "There are three teaspoons in a tablespoon.",
        "what temperature should I cook chicken to" to "Chicken should reach 75 degrees Celsius inside.",
        "how long should I boil an egg" to "About seven minutes for a firm yolk, or five or six for a soft one.",
        "give me a fun fact" to "Octopuses have three hearts.",
        "what's a good name for a cat" to "How about Pepper or Miso?",
        "how many players are on a football team" to "A football team has eleven players on the pitch.",
        "what's the square root of 81" to "The square root of 81 is 9.",
        "what does photosynthesis mean" to "It's how plants turn sunlight, water and carbon dioxide into sugar and oxygen.",
        "who wrote Romeo and Juliet" to "William Shakespeare wrote Romeo and Juliet.",
        "how many continents are there" to "There are seven continents.",
        "what language do they speak in Brazil" to "They speak Portuguese in Brazil.",
        "convert 10 miles to kilometres" to "10 miles is about 16 kilometres.",
        "what's the freezing point of water in Fahrenheit" to "Water freezes at 32 degrees Fahrenheit.",
        "tell me something interesting" to "Honey never goes off; edible honey has been found in ancient Egyptian tombs.",
        "what rhymes with orange" to "Almost nothing rhymes with orange, though door hinge comes close.",
        "how do I get red wine out of a carpet" to "Blot it, then dab with cold water and a little washing-up liquid; don't rub.",
        "what's the speed of light" to "About 300,000 kilometres per second.",
        "which planet is closest to the sun" to "Mercury is the closest planet to the sun.",
        "what's the biggest ocean" to "The Pacific is the biggest ocean.",
    )

    // ---- rendering -----------------------------------------------------------

    /** Runs the real tools on a copy of [devices] to get the results the model would be handed. */
    private class Sandbox(devices: List<Device>, config: HomeConfig, private val routines: List<String> = emptyList()) : AutoCloseable {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        private val drivers = devices.groupBy { it.id.substringBefore(':') }.map { (id, list) -> Driver(id, list) }
        val home = Home(scope, config).also { h -> drivers.forEach(h::addDriver) }
        private var registry: ToolRegistry? = null
        private val routineEngine = RoutineEngine(scope) { call -> registry?.invoke(call) ?: ToolResult(false, "Not ready.") }
        private val agenda = Agenda(scope, TimerManager(scope))

        // The same tools, in the same order, as the evaluation's (assistant/.../eval/EvalRunner.kt).
        val tools = ToolRegistry(
            listOf(
                LightsTool(home), SceneTool(home), TvTool(home), TvAppTool(home), StatusTool(home), TimerTool(TimerManager(scope)),
                TimeTool { LocalDateTime.of(2026, 3, 14, 18, 25) },
                WeatherTool(home, WeatherProvider(HttpFetcher { "" })), NewsTool(home, NewsProvider(HttpFetcher { "" })),
                RunRoutineTool(routineEngine) { routines.map { Routine(id = it.lowercase().replace(' ', '-'), name = it) } },
                AlarmTool(agenda), ReminderTool(agenda), ListTool(ListBook()),
            ),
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
    }

    /**
     * The target of an example with no calls in the compact format: its own [Example.compact], else by kind.
     * Questions, chat and things no tool does go to the chat model; nothing-to-do is `none`; unclear is `ask`.
     */
    fun compactNoCall(example: Example): String = example.compact ?: when (example.kind) {
        "knowledge", "chat", "unsupported", "no_tv" -> CompactFormat.CHAT
        "dont", "noise" -> CompactFormat.NOTHING
        "no_context", "ambiguous" -> CompactFormat.ask(example.answer ?: "Which one do you mean?")
        else -> error("No compact answer for an example of kind ${example.kind} with no calls")
    }

    /** One example in the compact format, or null when its calls cannot be written as lines that parse back. */
    fun renderCompact(example: Example, devices: List<Device>, config: HomeConfig, routines: List<String> = homeRoutines, sandbox: Any? = null, tvApps: List<String> = homeApps): JsonObject? {
        val time = LocalDateTime.of(2026, random.nextInt(1, 13), random.nextInt(1, 29), random.nextInt(0, 24), random.nextInt(0, 60))
        val box = sandbox as? Sandbox ?: Sandbox(devices, config, routines)
        try {
            val specs = box.tools.specs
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
        } finally {
            if (sandbox == null) box.close()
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
                    add(buildJsonObject { put("role", "assistant"); put("content", example.answer ?: "Okay.") })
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
        val failed = results.filter { !it.second.ok }
        if (failed.isNotEmpty()) return "Sorry, " + failed.first().second.message.replaceFirstChar { it.lowercase() }
        return results.joinToString(" ") { it.second.message }
    }

    companion object {
        /**
         * Writes a development set in the evaluation's own formats: one generated home ([HomeFile]) and up
         * to [count] distinct requests on it as evaluation templates. Used to tune prompts without looking
         * at the blind set, and with a seed different from the training data's.
         */
        fun generateDev(count: Int, seed: Int, dir: File, heldOut: List<Regex>): Int {
            val random = Random(seed)
            val gen = TrainingData(random)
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
         */
        fun generate(count: Int, seed: Int, out: File, heldOut: List<Regex>, compact: Boolean = false): Map<String, Int> {
            val random = Random(seed)
            val gen = TrainingData(random)
            val kinds = HashMap<String, Int>()
            var dropped = 0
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
            if (compact) kinds["(dropped: no compact line parses back)"] = unwritable
            return kinds
        }
    }
}
