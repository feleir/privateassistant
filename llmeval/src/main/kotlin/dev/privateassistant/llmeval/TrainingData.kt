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
    /**
     * TV apps a home may have installed besides the catalog's ([TvAppCatalog], which the app knows by name and
     * opens even when the household has no list); each home's own list goes in the prompt's "TV apps:" line.
     */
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
        // As the app does: the catalog's names for apps the TV has, the TV's own label for others; a third of
        // the homes with a TV have no list yet (the household has not added any), so there is no "TV apps:" line.
        homeApps = if (devices.any { it.kind == DeviceKind.TV } && random.nextInt(3) > 0) {
            (catalogApps.shuffled(random).take(random.nextInt(2, 10)) + otherApps.shuffled(random).take(random.nextInt(0, 4))).shuffled(random)
        } else emptyList()
        // Data v5: lights named like the TV, as in the owner's home (a Casambi group and room "TV", the lights in
        // the TV area, and a scene "TV"). Only [tvNamedLights] speaks of them, so no other example says "the tv" for a light.
        if (devices.any { it.kind == DeviceKind.TV } && random.nextInt(4) == 0) {
            val name = listOf("TV", "TV", "TV", "Telly").pick()
            val caps = setOf(Capability.ON_OFF, Capability.DIM)
            val units = (1..random.nextInt(1, 4)).map { i ->
                val on = random.nextBoolean()
                Device("gen:tvlight:$i", "$name Light $i", DeviceKind.LIGHT, caps, DeviceState(on = on, level = if (on) 0.5f else 0f), room = name)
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
    private val otherApps = apps.filter { TvAppCatalog.byName(it) == null }

    /** TV apps of the home made by the last [home] call (empty without a TV, or when it has no list yet). */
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
                r < 5 && rooms.isNotEmpty() -> rooms.pick().let { room -> room to listOf("the ${lc(room)}", "the ${lc(room)} lights", "${lc(room)}", "the lights in the ${lc(room)}").pick() }
                r < 9 || groups.isEmpty() -> lights.pick().name.let { name ->
                    val plain = Regex("(?i)(light|lights|lamp|spots|bulb|globe|strip|sconce|chandelier|lantern|downlights|uplight|spotlight)$").containsMatchIn(name)
                    name to (listOf("the ${lc(name)}", lc(name)) + if (plain) emptyList() else listOf("the ${lc(name)} light")).pick()
                }
                else -> groups.pick().name.let { g -> g to (if (g.endsWith("Lights")) listOf("the ${lc(g)}", lc(g)) else listOf("the ${lc(g)}", "${lc(g)} lights", "the ${lc(g)} lights")).pick() }
            }
        }

        // On and off.
        repeat(6) {
            val (t, said) = target()
            val on = random.nextBoolean()
            val phr = if (on) listOf(
                "switch on $said", "$said on please", "could you put $said on", "can I have $said on", "turn $said on", "get $said on for me", "please turn on $said",
                "$said on", "power up $said", "light up $said", "flick $said on", "pop $said on", "bring $said on", "I need $said on", "would you mind turning on $said",
                "go ahead and switch on $said", "$said, on please", "put on $said", "switch $said on for me", "let's have $said on", "can we have $said on",
                "$said on now", "on with $said", "throw $said on", "could you light $said", "turn on $said for me please", "I'd like $said switched on",
                "can you get $said on", "$said needs to be on", "make $said come on", "hit $said",
            ) else listOf(
                "switch off $said", "$said off please", "kill $said", "could you turn $said off", "shut off $said", "power down $said", "please switch $said off",
                "can you turn off $said", "$said, off", "flick $said off", "pop $said off", "shut $said off", "cut $said", "turn off $said please",
                "would you turn $said off", "$said can go off", "put $said off", "switch $said off for me", "get $said off", "$said off now", "turn $said off now",
                "lose $said", "can we have $said off", "I'd like $said switched off", "off with $said", "make $said go off", "knock $said off",
                "$said needs to be off", "could you shut $said off for me",
            )
            out += Example("lights_onoff", phr.pick(), listOf(lights(mapOf("target" to t, "action" to if (on) "on" else "off"))))
        }
        if (rooms.isNotEmpty()) {
            val room = rooms.pick()
            val on = random.nextBoolean()
            val r = lc(room)
            val say = if (on) listOf("lights on in the $r", "some light in the $r please", "light up the $r", "the $r lights on please", "can I get some light in the $r", "get the $r lit").pick()
            else listOf("lights out in the $r", "nothing on in the $r please", "darken the $r completely", "all off in the $r", "switch everything off in the $r", "make the $r dark", "no lights in the $r please").pick()
            out += Example("lights_onoff", say, listOf(lights(mapOf("target" to room, "action" to if (on) "on" else "off"))))
        }
        // Everything.
        run {
            val on = random.nextInt(3) == 0
            val say = if (on) listOf("all the lights on", "switch every light on", "turn the whole house on", "every light on please", "light up the whole place", "turn every lamp on", "switch on all of the lights", "all lights on please").pick()
            else listOf(
                "switch every light off", "all lights off", "lights off everywhere", "turn off every light in the house", "we're heading out, turn all the lights off",
                "night night, all the lights off please", "kill all the lights", "every single light off", "switch off all lights", "shut all the lights off",
                "lights off throughout the house", "all of the lights off please", "turn off the lot", "every lamp off please", "the whole house off please",
            ).pick()
            out += Example("lights_all", say, listOf(lights(mapOf("target" to "all", "action" to if (on) "on" else "off"))))
            if (random.nextInt(4) == 0) {
                val (n, say2) = listOf(100 to "all the lights to full", 50 to "every light at half", 30 to "all lights to 30 percent", 20 to "dim every light to 20 percent", 100 to "everything as bright as it goes").pick()
                out += Example("lights_all", say2, listOf(lights(mapOf("target" to "all", "brightness" to n))))
            }
        }
        // Brightness.
        repeat(3) {
            val (t, said) = target()
            val (n, text) = pct()
            val say = listOf(
                "$said to $text", "brightness $text for $said", "can you put $said at $text", "set $said brightness to $text", "$said $text please", "change $said to $text",
                "I'd like $said at $text", "$said at $text", "put $said on $text", "$said to $text brightness", "make $said $text", "turn $said to $text",
                "adjust $said to $text", "dim $said to $text", "bring $said down to $text", "bring $said up to $text", "brighten $said to $text",
                "$text on $said", "could you set $said at $text", "take $said to $text", "$said, $text", "set the brightness of $said to $text",
            ).pick()
            out += Example("lights_level", say, listOf(lights(mapOf("target" to t, "brightness" to n))))
        }
        run {
            val (t, said) = target()
            val (n, say) = listOf(
                50 to "$said at half brightness", 100 to "$said as bright as it goes", 100 to "max brightness on $said", 50 to "half brightness for $said",
                10 to "$said really low please", 100 to "full power on $said", 100 to "$said at full", 100 to "$said all the way up", 25 to "$said at a quarter",
                75 to "three quarters on $said", 50 to "halfway for $said", 100 to "crank $said right up", 5 to "$said as low as it goes", 50 to "$said to half",
            ).pick()
            out += Example("lights_level", say, listOf(lights(mapOf("target" to t, "brightness" to n))))
        }
        // Relative: dimming and brightening verbs, about 25 (10 for "a little"), as the tool describes.
        repeat(4) {
            val (t, said) = target()
            val up = random.nextBoolean()
            val (delta, say) = if (up) listOf(
                25 to "brighten up $said", 10 to "$said slightly brighter", 25 to "turn $said up", 10 to "bump $said up a touch", 25 to "brighten $said",
                25 to "make $said brighter", 25 to "$said brighter please", 25 to "can you brighten $said", 25 to "more light from $said", 25 to "raise $said",
                25 to "boost $said", 25 to "$said isn't bright enough", 25 to "turn the brightness up on $said", 25 to "lighten $said", 25 to "$said needs to be brighter",
                25 to "bring $said up", 10 to "$said a little brighter", 10 to "brighten $said slightly", 10 to "a touch more on $said", 25 to "increase $said",
                25 to "$said up a notch", 25 to "give $said a bit more", 25 to "pump $said up", 10 to "just a smidge brighter on $said",
            ).pick() else listOf(
                -25 to "turn $said down", -10 to "$said a touch dimmer", -25 to "tone down $said", -25 to "lower $said", -25 to "$said is too harsh, bring it down",
                -10 to "drop $said a little", -25 to "dim $said", -25 to "dim $said please", -25 to "could you dim $said", -25 to "dim down $said", -25 to "dim $said down",
                -25 to "make $said dimmer", -25 to "$said dimmer please", -25 to "$said darker", -25 to "make $said darker", -25 to "darken $said a bit", -25 to "soften $said",
                -25 to "$said needs to be dimmer", -25 to "lower the brightness of $said", -25 to "reduce $said", -25 to "turn the brightness down on $said",
                -25 to "take $said down a notch", -25 to "less light from $said", -25 to "bring $said down", -25 to "tone $said down", -10 to "dim $said slightly",
                -10 to "$said just a little dimmer", -10 to "a tiny bit darker on $said", -10 to "dim $said a touch", -25 to "can you dim $said for me",
                -25 to "dim $said a bit", -25 to "knock $said down a bit", -25 to "$said down please", -25 to "go dimmer on $said", -25 to "turn down $said",
            ).pick()
            out += Example("lights_relative", say, listOf(lights(mapOf("target" to t, "brightness_change" to delta))))
        }
        // White tone and colour.
        lights.filter { it.can(Capability.COLOR_TEMP) }.takeIf { it.isNotEmpty() }?.let { whites ->
            val l = whites.pick()
            val n = lc(l.name)
            val (white, say) = listOf(
                "warm" to "warm white on the $n", "cool" to "make the $n a cool white", "daylight" to "$n to daylight please",
                "neutral" to "neutral white for the $n", "warm" to "a warmer tone on the $n", "cool" to "the $n is too yellow, make it cooler",
                "warm" to "warmer light on the $n", "warm" to "make the $n cosier", "warm" to "a softer white for the $n", "warm" to "the $n is too blue",
                "cool" to "whiter light on the $n", "daylight" to "make the $n look like daylight", "cool" to "crisp white on the $n", "neutral" to "the $n to a natural white",
                "cool" to "the $n is too orange", "warm" to "set the $n to warm white", "cool" to "cooler light from the $n please", "daylight" to "daylight white on the $n",
                "warm" to "can the $n be a warm colour", "neutral" to "plain white on the $n",
            ).pick()
            out += Example("lights_white", say, listOf(lights(mapOf("target" to l.name, "white" to white))))
            if (random.nextInt(3) == 0) {
                val k = listOf(2200, 2700, 3000, 3500, 4000, 5000, 6000).pick()
                out += Example("lights_white", listOf("set the $n to $k kelvin", "$n at $k kelvin", "colour temperature $k on the $n", "make the $n $k k").pick(), listOf(lights(mapOf("target" to l.name, "kelvin" to k))))
            }
            l.room?.takeIf { random.nextInt(3) == 0 }?.let { room ->
                val (w, say2) = listOf("warm" to "warmer light in the ${lc(room)}", "warm" to "warm white lights in the ${lc(room)}", "cool" to "cool white light in the ${lc(room)} please", "daylight" to "daylight lighting in the ${lc(room)}").pick()
                out += Example("lights_white", say2, listOf(lights(mapOf("target" to room, "white" to w))))
            }
        }
        lights.filter { it.can(Capability.COLOR) }.takeIf { it.isNotEmpty() }?.let { colours ->
            val l = colours.pick()
            val n = lc(l.name)
            val c = listOf("red", "green", "blue", "purple", "orange", "pink", "yellow", "cyan", "teal", "magenta").pick()
            val say = listOf(
                "turn the $n $c", "$n in $c please", "can the $n go $c", "change the $n colour to $c", "make the $n $c", "$n $c please", "set the $n to $c",
                "I want the $n in $c", "$c on the $n", "switch the $n to $c", "colour the $n $c", "give the $n a $c glow", "can you make the $n $c",
            ).pick()
            out += Example("lights_color", say, listOf(lights(mapOf("target" to l.name, "color" to c))))
        }
        // Two things at once, the same or different actions.
        if (rooms.size >= 2) {
            val (a, b) = rooms.shuffled(random).take(2)
            val on = random.nextBoolean()
            val word = if (on) "on" else "off"
            out += Example(
                "lights_two", listOf(
                    "turn the ${lc(a)} and the ${lc(b)} $word", "${lc(a)} and ${lc(b)} lights $word", "switch $word the ${lc(a)} and ${lc(b)}",
                    "${lc(a)} and ${lc(b)} $word please", "both the ${lc(a)} and the ${lc(b)} $word", "can you put the ${lc(a)} and ${lc(b)} $word",
                ).pick(),
                listOf(lights(mapOf("target" to a, "action" to word)), lights(mapOf("target" to b, "action" to word))),
            )
            if (random.nextBoolean()) {
                val other = if (on) "off" else "on"
                out += Example(
                    "lights_two", listOf("${lc(a)} $word and ${lc(b)} $other", "turn the ${lc(a)} $word and the ${lc(b)} $other", "switch the ${lc(a)} $word, and the ${lc(b)} $other please").pick(),
                    listOf(lights(mapOf("target" to a, "action" to word)), lights(mapOf("target" to b, "action" to other))),
                )
            }
        }
        // Indirect: complaints and what the user is doing. Too dark means on or brighter, too bright means
        // dimmer (never off), leaving a room means off, as the app's instructions say.
        repeat(if (rooms.isEmpty()) 0 else 3) {
            val room = rooms.pick()
            val r = lc(room)
            val (call, say) = listOf(
                mapOf("action" to "on") to "it's pitch black in the $r",
                mapOf("action" to "on") to "I'm walking into the $r, I need some light",
                mapOf("action" to "on") to "I can't see a thing in the $r",
                mapOf("action" to "on") to "it's dark as anything in the $r",
                mapOf("action" to "on") to "the $r is pitch dark",
                mapOf("action" to "on") to "there's no light at all in the $r",
                mapOf("action" to "on") to "heading into the $r now, light please",
                mapOf("action" to "on") to "I'm in the $r and it's dark",
                mapOf("action" to "on") to "I need to see what I'm doing in the $r",
                mapOf("action" to "on") to "I'm going into the $r",
                mapOf("action" to "off") to "I've finished in the $r",
                mapOf("action" to "off") to "I'm done in the $r",
                mapOf("action" to "off") to "nobody's in the $r any more",
                mapOf("action" to "off") to "we've left the $r",
                mapOf("action" to "off") to "the $r is empty now",
                mapOf("action" to "off") to "leaving the $r now",
                mapOf("action" to "off") to "finished with the $r for tonight",
                mapOf("action" to "off") to "no one is using the $r",
                mapOf("action" to "off") to "the $r can go dark now",
                mapOf("brightness_change" to -25) to "the $r is dazzling me",
                mapOf("brightness_change" to -25) to "the $r is way too bright",
                mapOf("brightness_change" to -25) to "the light in the $r hurts my eyes",
                mapOf("brightness_change" to -25) to "there's too much glare in the $r",
                mapOf("brightness_change" to -25) to "it's like an operating theatre in the $r",
                mapOf("brightness_change" to -25) to "the $r is blinding",
                mapOf("brightness_change" to -25) to "too much light in the $r",
                mapOf("brightness_change" to -25) to "it's very bright in the $r",
                mapOf("brightness_change" to 25) to "it's a bit gloomy in the $r",
                mapOf("brightness_change" to 25) to "it's a bit dark in the $r",
                mapOf("brightness_change" to 25) to "the $r is too dim",
                mapOf("brightness_change" to 25) to "not enough light in the $r",
                mapOf("brightness_change" to 25) to "the $r could be brighter",
                mapOf("brightness_change" to 25) to "the $r feels dingy",
                mapOf("brightness_change" to 25) to "I'm squinting in the $r",
                mapOf("brightness_change" to 25) to "the $r is still too dark",
                mapOf("brightness" to 20) to "just a soft glow in the $r please",
                mapOf("brightness" to 20) to "only a little light in the $r",
            ).pick()
            out += Example("lights_indirect", say, listOf(lights(mapOf("target" to room) + call)))
        }
        // Here, when the tablet knows its room.
        config.defaultRoom?.let {
            val (call, say) = listOf(
                mapOf("action" to "on") to listOf("lights on", "switch the lights on", "turn the light on in here", "light in here please", "can I have the light on in here", "it's dark in here", "I can't see in here").pick(),
                mapOf("action" to "off") to listOf("lights off", "turn the lights off in here", "switch the light off", "light off in here please", "I'm leaving this room, lights off").pick(),
                mapOf("brightness_change" to -25) to listOf("it's too bright in here", "dim it in here", "dimmer in here please", "the light in here is too harsh").pick(),
                mapOf("brightness_change" to 25) to listOf("it's gloomy in here", "brighter in here please", "more light in here", "it's a bit dim in here").pick(),
            ).pick()
            out += Example("lights_here", say, listOf(lights(mapOf("target" to "here") + call)))
        }
        // Scenes.
        if (scenes.isNotEmpty()) {
            repeat(3) {
                val s = scenes.pick().name
                val n = lc(s)
                val say = listOf(
                    "start the $n scene", "$n mode please", "switch to $n", "set the lights for $n", "run $n", "could you put on the $n scene", "time for $n",
                    "activate $n", "$n scene please", "put on $n", "go to $n", "change to $n", "start $n", "let's do $n", "$n lighting please", "can we have $n",
                    "give me $n", "use the $n scene", "turn on the $n scene", "switch the lights to $n", "I'd like $n", "set up $n", "the $n scene",
                    "put the $n lights on", "set the mood for $n", "change the lights to $n", "can you do the $n scene", "$n please",
                ).pick()
                out += Example("scene", say, listOf(ToolCall(SceneTool.NAME, jsonArgs("scene" to s))))
            }
        }
        // TV.
        if (hasTv) {
            repeat(4) {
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
                    // Other wordings, and complaints about the sound.
                    Triple("pause", "pause it", null), Triple("pause", "pause the film", null), Triple("pause", "freeze it there", null), Triple("pause", "wait, pause",
                        null), Triple("pause", "pause what's on", null), Triple("pause", "pause the programme", null), Triple("pause", "hit pause", null),
                    Triple("play", "resume", null), Triple("play", "resume the show", null), Triple("play", "keep playing", null), Triple("play", "unpause", null),
                    Triple("play", "continue the film", null), Triple("play", "play it again from where it was", null), Triple("play", "start playing again", null),
                    Triple("volume_up", "make it louder", null), Triple("volume_up", "I can't hear the tv", null), Triple("volume_up", "raise the volume", null),
                    Triple("volume_up", "increase the volume", null), Triple("volume_up", "turn the telly up", null), Triple("volume_up", "the tv is too quiet", null),
                    Triple("volume_up", "bit louder on the tv", null), Triple("volume_up", "pump up the volume", null), Triple("volume_up", "volume up by three", 3),
                    Triple("volume_down", "make it quieter", null), Triple("volume_down", "the tv is too loud", null), Triple("volume_down", "decrease the volume", null),
                    Triple("volume_down", "turn the telly down", null), Triple("volume_down", "it's way too loud", null), Triple("volume_down", "bring the volume down", null),
                    Triple("volume_down", "volume down a bit", null), Triple("volume_down", "the telly is deafening", null), Triple("volume_down", "turn it down by four", 4),
                    Triple("mute", "mute it", null), Triple("mute", "mute the sound", null), Triple("mute", "sound off on the tv", null), Triple("mute", "kill the sound", null),
                    Triple("off", "tv off", null), Triple("off", "shut the tv off", null), Triple("off", "power off the television", null), Triple("off", "I'm done watching, turn the tv off", null),
                    Triple("off", "kill the telly", null), Triple("on", "tv on", null), Triple("on", "switch the telly on", null), Triple("on", "power on the television", null),
                    Triple("on", "fire up the tv", null), Triple("on", "turn the tv on please", null),
                    Triple("next", "skip to the next episode", null), Triple("next", "play the next episode", null), Triple("next", "skip this episode", null),
                    Triple("previous", "previous episode", null), Triple("previous", "go back one episode", null), Triple("fast_forward", "skip ahead", null),
                    Triple("fast_forward", "skip forward a bit", null), Triple("rewind", "jump back a bit", null), Triple("rewind", "rewind a little", null),
                    Triple("stop", "stop the film", null), Triple("stop", "stop the show", null), Triple("back", "go back on the tv", null), Triple("back", "press back", null),
                    Triple("home", "take me to the home screen", null), Triple("home", "tv home", null), Triple("select", "press enter on the remote", null),
                    Triple("select", "select that", null), Triple("up", "up on the remote", null), Triple("down", "down one on the tv", null),
                    Triple("left", "move left on the tv", null), Triple("right", "one to the right", null), Triple("menu", "show the menu on the tv", null),
                    Triple("channel_up", "next channel", null), Triple("channel_up", "change the channel", null), Triple("channel_down", "previous channel", null),
                    Triple("set_volume", "put the volume on 30", 30), Triple("set_volume", "tv volume at 15", 15), Triple("set_volume", "set the tv volume to 50 percent", 50),
                    // Data v3: unmute is its own action (mute on a muted TV no longer toggles), and more playback words.
                    Triple("unmute", "unmute the tv", null), Triple("unmute", "unmute", null), Triple("unmute", "unmute it", null), Triple("unmute", "turn the sound back on", null),
                    Triple("unmute", "sound back on", null), Triple("unmute", "take it off mute", null), Triple("unmute", "take the telly off mute", null),
                    Triple("unmute", "unmute the television", null), Triple("unmute", "bring the sound back", null), Triple("unmute", "sound on please", null),
                    Triple("unmute", "can I have the sound back", null), Triple("unmute", "unmute the telly please", null), Triple("unmute", "put the sound back on the tv", null),
                    Triple("mute", "mute", null), Triple("mute", "mute the telly please", null), Triple("mute", "put the tv on mute", null),
                    Triple("play", "continue", null), Triple("play", "carry on watching", null), Triple("play", "continue watching", null), Triple("play", "resume playing", null),
                    Triple("play", "unpause the tv", null), Triple("play", "play the film again", null),
                    Triple("pause", "hold it", null), Triple("pause", "hold it there", null), Triple("pause", "pause the tv", null), Triple("pause", "pause the show please", null),
                    Triple("stop", "stop the tv", null), Triple("stop", "stop the programme", null), Triple("stop", "stop playing", null),
                ).pick()
                out += Example("tv", say, listOf(ToolCall(TvTool.NAME, jsonArgs("action" to action, "amount" to amount))))
            }
            out += tvApps(tvApps)
        } else if (random.nextInt(3) == 0) {
            out += Example("no_tv", listOf("pause the tv", "turn the telly on", "tv volume up", "open netflix on the tv", "mute the television", "switch the tv off").pick(), emptyList(), "There's no TV set up, so I can't do that.")
        }
        // Timers.
        run {
            val (seconds, say) = listOf(
                60 to "start a one minute timer", 120 to "two minute timer", 180 to "countdown three minutes", 240 to "timer four minutes",
                420 to "seven minute timer please", 900 to "fifteen minutes on the clock", 1200 to "start a 20 minute timer", 1800 to "half an hour timer",
                2700 to "time 45 minutes", 3600 to "a one hour timer", 7200 to "two hour countdown", 30 to "thirty second timer", 90 to "timer for ninety seconds",
                480 to "count down 8 minutes", 720 to "twelve minute timer",
                150 to "timer for two and a half minutes", 90 to "a minute and a half timer", 330 to "five and a half minute timer", 4500 to "timer for an hour and a quarter",
                600 to "give me a ten minute timer", 300 to "time me for five minutes", 1500 to "I need a timer for 25 minutes", 360 to "put the timer on for six minutes",
                45 to "45 second countdown", 2400 to "set the timer to forty minutes", 5400 to "an hour and a half on the timer", 210 to "three and a half minutes on the timer",
                660 to "eleven minutes timer please", 3000 to "50 minute countdown please", 100 to "timer for one minute forty", 75 to "a minute fifteen timer",
                1080 to "eighteen minutes, start a timer", 840 to "fourteen minute timer", 20 to "twenty second timer", 10800 to "three hour timer",
            ).pick()
            out += Example("timer", say, listOf(ToolCall(TimerTool.NAME, jsonArgs("action" to "start", "seconds" to seconds))))
            if (random.nextInt(2) == 0) {
                val label = timerLabels.pick()
                val m = listOf(3, 5, 8, 10, 12, 20, 25, 4, 6, 15, 40).pick()
                out += Example("timer", listOf(
                    "$m minute $label timer", "$m minutes for the $label", "timer for the $label, $m minutes", "set a $label timer for $m minutes",
                    "the $label needs $m minutes, set a timer", "start a $m minute timer for the $label", "$label timer, $m minutes",
                ).pick(), listOf(ToolCall(TimerTool.NAME, jsonArgs("action" to "start", "seconds" to m * 60, "label" to label))))
            }
            if (random.nextInt(3) == 0) out += Example("timer", listOf(
                "stop the timer", "kill the timer", "never mind the timer, cancel it", "cancel my timer", "stop the countdown", "turn the timer off", "get rid of the timer",
                "scrap the timer", "I don't need the timer any more, cancel it",
            ).pick(), listOf(ToolCall(TimerTool.NAME, jsonArgs("action" to "cancel"))))
            if (random.nextInt(3) == 0) out += Example("timer", listOf(
                "how long is left on the timer", "how much time is left", "is the timer still going", "how's the timer doing", "check the timer",
                "time remaining on the timer?", "when will the timer go off", "how many minutes are left", "what's the timer at",
            ).pick(), listOf(ToolCall(TimerTool.NAME, jsonArgs("action" to "status"))))
        }
        // Information.
        repeat(2) {
            val (call, say) = listOf(
                ToolCall(TimeTool.NAME, jsonArgs("what" to "time")) to "what's the time",
                ToolCall(TimeTool.NAME, jsonArgs("what" to "time")) to "tell me the time please",
                ToolCall(TimeTool.NAME, jsonArgs("what" to "time")) to "have you got the time",
                ToolCall(TimeTool.NAME, jsonArgs("what" to "time")) to "what time do you make it",
                ToolCall(TimeTool.NAME, jsonArgs("what" to "time")) to "how late is it",
                ToolCall(TimeTool.NAME, jsonArgs("what" to "time")) to "time check please",
                ToolCall(TimeTool.NAME, jsonArgs("what" to "date")) to "what day is it today",
                ToolCall(TimeTool.NAME, jsonArgs("what" to "date")) to "which date is it",
                ToolCall(TimeTool.NAME, jsonArgs("what" to "date")) to "what's today's date",
                ToolCall(TimeTool.NAME, jsonArgs("what" to "date")) to "remind me what day it is",
                ToolCall(WeatherTool.NAME, jsonArgs()) to "how's the weather looking",
                ToolCall(WeatherTool.NAME, jsonArgs()) to "is it cold outside",
                ToolCall(WeatherTool.NAME, jsonArgs()) to "will I need an umbrella",
                ToolCall(WeatherTool.NAME, jsonArgs()) to "what's it like outside",
                ToolCall(WeatherTool.NAME, jsonArgs()) to "is it raining out there",
                ToolCall(WeatherTool.NAME, jsonArgs()) to "how warm is it outside",
                ToolCall(WeatherTool.NAME, jsonArgs()) to "should I take a jacket",
                ToolCall(WeatherTool.NAME, jsonArgs("day" to "tomorrow")) to "forecast for tomorrow please",
                ToolCall(WeatherTool.NAME, jsonArgs("day" to "tomorrow")) to "is it going to be sunny tomorrow",
                ToolCall(WeatherTool.NAME, jsonArgs("day" to "tomorrow")) to "will it rain tomorrow",
                ToolCall(WeatherTool.NAME, jsonArgs("day" to "tomorrow")) to "what's the weather doing tomorrow",
                cities.pick().let { ToolCall(WeatherTool.NAME, jsonArgs("location" to it)) to "how's the weather in $it" },
                cities.pick().let { ToolCall(WeatherTool.NAME, jsonArgs("location" to it)) to "is it raining in $it" },
                cities.pick().let { ToolCall(WeatherTool.NAME, jsonArgs("day" to "tomorrow", "location" to it)) to "weather in $it tomorrow" },
                ToolCall(NewsTool.NAME, jsonArgs()) to "any news today",
                ToolCall(NewsTool.NAME, jsonArgs()) to "give me the latest headlines",
                ToolCall(NewsTool.NAME, jsonArgs()) to "what's happening in the world",
                ToolCall(NewsTool.NAME, jsonArgs()) to "read me the news",
                ToolCall(NewsTool.NAME, jsonArgs()) to "catch me up on the news",
                ToolCall(NewsTool.NAME, jsonArgs("count" to 3)) to "top three headlines please",
                ToolCall(NewsTool.NAME, jsonArgs("count" to 5)) to "give me five headlines",
                ToolCall(StatusTool.NAME, jsonArgs()) to "is anything switched on",
                ToolCall(StatusTool.NAME, jsonArgs()) to "what's on in the house right now",
                ToolCall(StatusTool.NAME, jsonArgs()) to "any lights left on",
                ToolCall(StatusTool.NAME, jsonArgs()) to "what's switched on at the moment",
                ToolCall(StatusTool.NAME, jsonArgs()) to "give me a rundown of the lights",
                ToolCall(StatusTool.NAME, jsonArgs()) to "is the house all dark",
            ).pick()
            out += Example("info", say, listOf(call))
        }
        if (lights.isNotEmpty() && random.nextBoolean()) {
            val light = lights.pick().name
            val l = lc(light)
            out += Example("status", listOf(
                "is the $l on", "did I leave the $l on", "is the $l still on", "is the $l switched on", "have I left the $l on", "check the $l for me",
                "what's the $l doing", "is the $l lit", "tell me if the $l is on",
                "why is the $l on", "who left the $l on", "how long has the $l been on", "is the $l on or off", "is the $l still lit",
            ).pick(), listOf(ToolCall(StatusTool.NAME, jsonArgs("target" to light))))
        }
        // Nothing to do: questions, chat, things the home does not have, and "leave it".
        run {
            val (q, a) = KNOWLEDGE.pick()
            out += Example("knowledge", q, emptyList(), a)
            val (say, answer) = (listOf(
                "how are you today" to "I'm fine, thanks. How can I help?",
                "what's your name" to "I'm your home assistant.", "who made you" to "I'm a private home assistant running on this tablet.",
                "can you hear me" to "Yes, I can hear you.", "hello" to "Hello! What can I do for you?",
                "tell me a joke" to "Why did the bulb fail its exam? It wasn't very bright.", "what can you do" to "I can do the lights, the TV, timers, alarms, reminders and lists.",
                "I'm bored" to "How about a film or a walk?", "are you listening" to "Yes, I'm here.", "I had a long day" to "Sorry to hear that. Time to relax.",
            ) + if (routines.none { it.equals("Good morning", true) }) listOf("good morning" to "Good morning!") else emptyList()).pick()
            out += Example("chat", say, emptyList(), answer)
            listOf("never mind", "forget it", "I wasn't talking to you", "sorry, not you", "cancel that, nothing", "nothing, sorry", "oh, ignore me", "wrong button, nothing", "don't worry about it", "scratch that").pick().let {
                out += Example("dismiss", it, emptyList(), "Okay.", compact = CompactFormat.NOTHING)
            }
            val missing = (roomPool - rooms.toSet()).pick()
            out += Example(
                "missing_room", listOf("turn on the ${lc(missing)} lights", "switch off the ${lc(missing)}", "dim the ${lc(missing)}", "set the ${lc(missing)} to 30 percent",
                    "lights on in the ${lc(missing)} please", "can you brighten the ${lc(missing)}", "${lc(missing)} lights to half please", "kill the lights in the ${lc(missing)}", "it's dark in the ${lc(missing)}", "make the ${lc(missing)} dimmer", "the ${lc(missing)} lights off please").pick(),
                emptyList(), "There are no lights in the ${missing.lowercase()} that I know of.",
                compact = CompactFormat.ask("I don't know any lights in the ${missing.lowercase()}. Which room do you mean?"),
            )
            val (thing, verb) = listOf("heating" to "turn up the heating", "dishwasher" to "start the dishwasher", "blinds" to "close the blinds", "kettle" to "put the kettle on",
                "washing machine" to "start the washing machine", "back door" to "lock the back door", "garage door" to "open the garage door", "vacuum" to "start the vacuum",
                "thermostat" to "set the thermostat to 21 degrees", "air conditioning" to "switch on the air conditioning", "doorbell" to "who rang the doorbell", "sprinklers" to "turn on the sprinklers").pick()
            // Data v5: said back (ask) rather than looked up (chat, until v4); a number in it is never the TV's volume.
            val cannot = "I can't control the $thing. I can do the lights, scenes, the TV, timers, the time, the weather and the news."
            out += Example("unsupported", verb, emptyList(), cannot, compact = CompactFormat.ask(cannot))
            val (t, said) = target()
            out += Example("dont", listOf("don't turn off $said", "leave $said as it is", "no, keep $said the way it is", "I'll do $said myself, thanks", "don't touch $said").pick(), emptyList(), "Okay, I'll leave it.")
            out += Example("no_context", listOf(
                "switch that off", "make it warmer", "set it to 20 percent", "turn that one up", "do the same again", "and that one too", "a bit brighter",
                "dimmer please", "make it brighter", "bit darker", "that one off", "now make it red", "a bit more", "less, please", "switch them on",
                "the other one", "turn the other one off", "and them too", "do them as well", "switch it back on", "turn them down", "that one, brighter",
            ).pick(), emptyList(), "Which light do you mean?")
            // "Undo" with nothing done before: the app has nothing to put back.
            if (random.nextInt(3) == 0) out += Example(
                "no_context", listOf("undo that", "put it back how it was", "change it back", "revert that", "reverse that").pick(), emptyList(), "There's nothing I can undo.",
                compact = CompactFormat.ask("There's nothing I can undo."),
            )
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
        out += routineRequests(routines, scenes)
        out += corrections(lights, rooms)
        // Data v3 (docs/MODEL-PLAN.md, "FunctionGemma data v3").
        out += otherLights(lights, rooms, allRooms)
        out += doNothingV3(lights, groups, scenes, hasTv)
        // Data v5 (docs/MODEL-PLAN.md, "FunctionGemma data v5 (pending)").
        out += tvNamedLights(devices)
        out += foodSafety()
        out += dataV5(lights, rooms, allRooms, routines, hasTv)
        out += kitchen()
        out += generalQuestions()
        // Data v4 (docs/MODEL-PLAN.md, "FunctionGemma data v4").
        out += acknowledgements(lights, rooms, hasTv)
        // Follow-ups, with the earlier exchange as the app passes it.
        if (lights.isNotEmpty()) repeat(2) {
            val light = lights.pick()
            val l = light.name
            val earlier = listOf(
                LlmExchange("switch on the ${lc(l)}", "$l on."), LlmExchange("turn the ${lc(l)} on", "$l on."), LlmExchange("${lc(l)} to 60 percent", "$l at 60 percent."),
            ).pick()
            val options = mutableListOf(
                mapOf("action" to "off") to listOf("actually, off again", "now switch it off", "ok turn it off again", "turn it off", "off again please", "and now off", "switch it off now").pick(),
                mapOf("brightness_change" to 25) to listOf("bit brighter", "more", "a little more light", "brighter", "brighter still", "turn it up", "up a bit more", "more please", "can it be brighter").pick(),
                mapOf("brightness_change" to -25) to listOf("too bright, lower it", "a bit less", "dimmer", "dim it", "darker", "too much, bring it down", "that's too bright", "tone it down", "less bright please", "dim it a bit").pick(),
                mapOf("brightness" to 50) to listOf("set it to half", "make it fifty percent", "half will do", "put it at half").pick(),
                mapOf("brightness" to 100) to listOf("all the way up", "full brightness on it", "max it out").pick(),
            )
            if (light.can(Capability.COLOR_TEMP)) options += listOf("warm" to "make it warmer", "warm" to "warmer", "cool" to "cooler please", "cool" to "a whiter light").pick().let { (w, say) -> mapOf("white" to w) to say }
            if (light.can(Capability.COLOR)) options += listOf("red", "blue", "green", "purple").pick().let { c -> mapOf("color" to c) to listOf("now make it $c", "$c please", "turn it $c").pick() }
            val (call, say) = options.pick()
            out += Example("followup", say, listOf(lights(mapOf("target" to l) + call)), history = listOf(earlier))
        }
        if (rooms.size >= 2) {
            val (a, b) = rooms.shuffled(random).take(2)
            val word = if (random.nextBoolean()) "on" else "off"
            out += Example(
                "followup", listOf("same for the ${lc(b)}", "do the ${lc(b)} as well", "now the ${lc(b)}", "${lc(b)} as well please", "and the ${lc(b)}", "the ${lc(b)} too", "same in the ${lc(b)}", "and then the ${lc(b)}").pick(),
                listOf(lights(mapOf("target" to b, "action" to word))), history = listOf(LlmExchange("turn the ${lc(a)} $word", "$a $word.")),
            )
        }
        // A new request after a light or TV command is its own request, not about the light.
        if (lights.isNotEmpty()) {
            val l = lights.pick().name
            val earlier = listOf(LlmExchange("switch on the ${lc(l)}", "$l on."), LlmExchange("dim the ${lc(l)}", "$l dimmed."), LlmExchange("${lc(l)} off", "$l off.")).pick()
            val (calls, say, compact) = listOf(
                Triple(listOf(ToolCall(TimeTool.NAME, jsonArgs("what" to "time"))), listOf("and what time is it", "what's the time now", "thanks, what time is it").pick(), null),
                Triple(listOf(ToolCall(WeatherTool.NAME, jsonArgs())), listOf("thanks, how's the weather", "and is it raining outside").pick(), null),
                Triple(listOf(ToolCall(TimerTool.NAME, jsonArgs("action" to "start", "seconds" to 600))), listOf("now set a ten minute timer", "also a timer for ten minutes").pick(), null),
                Triple(listOf(ToolCall(ListTool.NAME, jsonArgs("action" to "add", "items" to "milk"))), listOf("and add milk to the list", "also put milk on the list").pick(), null),
                Triple(emptyList(), listOf("thanks", "lovely, thank you", "perfect").pick(), CompactFormat.REPLY),
                Triple(emptyList(), KNOWLEDGE.pick().first, CompactFormat.CHAT),
            ).pick()
            val kind = when {
                calls.isNotEmpty() -> "followup"
                compact == CompactFormat.REPLY -> "thanks"
                else -> "chat"
            }
            out += Example(kind, say, calls, answer = if (calls.isEmpty()) "Okay." else null, history = listOf(earlier), compact = compact)
        }
        if (hasTv && random.nextInt(2) == 0) {
            val (history, call, say) = listOf(
                Triple(LlmExchange("turn the tv off", "TV off."), "on", listOf("back on please", "switch it back on", "actually, turn it on again").pick()),
                Triple(LlmExchange("pause the tv", "Paused."), "play", listOf("ok carry on", "play it again", "resume it", "unpause").pick()),
                Triple(LlmExchange("tv volume up", "Volume up."), "volume_up", listOf("more", "louder still", "a bit more").pick()),
                Triple(LlmExchange("turn the tv down", "Volume down."), "volume_down", listOf("more", "still too loud", "quieter still").pick()),
                Triple(LlmExchange("mute the tv", "Muted."), "unmute", listOf("unmute it", "ok, sound back on", "unmute again", "turn the sound back on", "take it off mute now").pick()),
                Triple(LlmExchange("pause the tv", "Paused."), "play", listOf("continue", "carry on", "keep going", "ok play").pick()),
            ).pick()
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
        val people = listOf("Sam", "Mum", "Dad", "Alex", "Jo", "love", "kids", "Grandma", "Ben", "darling")
        fun none(kind: String, say: String) = Example(kind, say, emptyList(), "Okay, I'll leave it.", compact = CompactFormat.NOTHING)
        repeat(2) {
            val (_, said) = target()
            out += none("negation", listOf(
                "don't turn on $said", "don't switch off $said", "please don't touch $said", "no need to turn $said off", "leave $said alone",
                "don't bother with $said", "you don't need to dim $said", "don't change $said, it's fine", "no, don't switch $said on",
                "keep $said as it is", "I'll do $said myself", "I'll sort $said out myself, thanks", "never mind $said, I'll get it",
                "don't dim $said", "no, don't brighten $said", "please don't make $said any darker", "stop, don't change $said", "$said is fine as it is",
                "leave $said on", "keep $said off", "don't you dare turn off $said", "no need to touch $said tonight",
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
                "$who, could you dim $said", "$who, make $said brighter would you", "hey $who, $said is too bright, sort it out",
            ).pick())
        }
        // Remarks about light in general: no request in them (a complaint about now is one, see "lights_indirect").
        if (rooms.isNotEmpty() && random.nextBoolean()) {
            val r = lc(rooms.pick())
            out += none("description", listOf(
                "the $r gets dark really early in winter", "the $r was too bright when we moved in", "the $r always feels gloomy in November",
                "we never use the $r in the evening", "the $r has the best light in the morning", "I want to repaint the $r", "the $r used to be so dark",
            ).pick())
        }
        if (random.nextInt(3) == 0) {
            out += none("description", listOf(
                "my alarm went off really early today", "the shopping list was huge last week", "I hate the sound of my alarm", "I keep forgetting my reminders",
                "the timer on the oven is broken", "we did the big shop yesterday", "I set my alarm on my phone already",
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
            out += none("negation", listOf("don't turn the tv off, I'm still watching", "leave the telly on", "the kids watched tv all afternoon", "Sam, turn the tv down please", "no, don't pause it", "don't mute it, I'm listening", "leave the sound off for now", "don't unmute it yet").pick())
        }
        if (random.nextBoolean()) {
            out += none("negation", listOf("don't set an alarm tomorrow, it's Saturday", "no need for a timer", "don't put milk on the list, we have some", "I don't need a reminder for that").pick())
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
        fun wording(a: String) = listOf(
            "open $a on the tv", "open $a", "start $a", "launch $a", "put $a on the telly", "put $a on", "I want to watch $a", "switch the tv to $a",
            "$a on the tv please", "can you open $a", "go to $a", "fire up $a", "let's watch something on $a", "bring up $a on the television",
            "$a please", "could you put $a on for the kids", "load $a", "open up $a for me", "can we get $a on", "switch over to $a", "I fancy some $a",
            "start up $a on the telly", "take me to $a", "get $a going", "pull up $a", "change the tv over to $a", "jump into $a", "$a on the big screen",
            "open the $a app", "start the $a app on the tv", "let's have $a on", "I'd like $a on the tv",
        ).pick()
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
                "missing_app", listOf("open ${lc(app)}", "put ${lc(app)} on the tv", "start ${lc(app)} on the telly", "launch ${lc(app)}", "can you open ${lc(app)}", "I want to watch ${lc(app)}", "fire up ${lc(app)}").pick(), emptyList(),
                "${app} isn't on the TV.", compact = CompactFormat.ask("I don't see $app on the TV. Which app do you mean?"),
            )
        }
        if (random.nextBoolean()) {
            val a = lc(installed.ifEmpty { catalogApps }.pick())
            out += Example("mention", listOf(
                "I watched $a all weekend", "$a has a new series out", "my friend recommended a show on $a", "we should cancel $a", "is $a worth paying for",
                "the kids were on $a until late", "$a put their prices up again", "I don't like the new $a menu", "$a was down last night",
                "I forgot my $a password", "there's nothing good on $a any more",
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
                "missing_light", listOf("turn on the ${lc(m)}", "switch the ${lc(m)} off", "dim the ${lc(m)}", "${lc(m)} to 40 percent", "make the ${lc(m)} warm white", "can you brighten the ${lc(m)}", "the ${lc(m)} on please", "kill the ${lc(m)}", "dim the ${lc(m)} a bit", "switch on the ${lc(m)} for me").pick(),
                emptyList(), "I don't know a light called ${m.lowercase()}.", compact = CompactFormat.ask("I don't know a light called the ${m.lowercase()}. Which light do you mean?"),
            )
        }
        val sceneNames = scenes.map { it.name.lowercase() }.toSet()
        listOf("Disco", "Halloween", "Christmas", "Spa Night", "Candlelight", "Barbecue", "Board Games").filter { it.lowercase() !in sceneNames }.randomOrNull(random)?.let { sc ->
            if (random.nextBoolean()) out += Example(
                "missing_scene", listOf("start the ${lc(sc)} scene", "${lc(sc)} mode please", "switch to the ${lc(sc)} scene", "activate the ${lc(sc)} scene", "put the ${lc(sc)} scene on", "can we have the ${lc(sc)} scene").pick(),
                emptyList(), "There's no ${sc.lowercase()} scene.", compact = CompactFormat.ask("There's no ${sc.lowercase()} scene. Which scene do you mean?"),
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
            out += Example("status", listOf(
                "are the $r lights on", "is anything on in the $r", "did someone leave the $r lights on", "are the lights off in the $r", "is there a light on in the $r",
                "have I left the $r lights on", "is the $r dark", "are the $r lights still on", "what's on in the $r", "check the $r lights",
            ).pick(), listOf(ToolCall(StatusTool.NAME, jsonArgs("target" to room))))
        }
        if (lights.isNotEmpty() && random.nextInt(3) == 0) {
            val l = lights.pick().name
            out += Example("status", listOf(
                "is the ${lc(l)} off", "how bright is the ${lc(l)}", "is the ${lc(l)} still on or did I switch it off", "what brightness is the ${lc(l)} at", "is the ${lc(l)} off yet",
            ).pick(), listOf(ToolCall(StatusTool.NAME, jsonArgs("target" to l))))
        }
        if (hasTv && random.nextInt(3) == 0) {
            out += Example("status", listOf("is the tv on", "is the telly still on", "what's on the tv right now", "did someone leave the tv on", "is the television off").pick(), listOf(ToolCall(StatusTool.NAME, jsonArgs("target" to "TV"))))
        }
        if (random.nextInt(3) == 0) {
            out += Example("status", listOf(
                "are all the lights off", "which lights are on", "is everything off downstairs and up", "did I leave anything on", "are any lights on",
                "is everything off", "what's still on", "tell me what's on", "have I left any lights on", "is the house all off",
            ).pick(), listOf(ToolCall(StatusTool.NAME, jsonArgs())))
        }
        return out
    }

    /** Clock times as people say them; each is read by [dev.privateassistant.core.ClockWords.parseTime]. */
    private val clockTimes = listOf(
        "7", "6:30", "6:45 am", "7:15", "8", "5:30 am", "9 am", "7 am", "half past six", "quarter past seven", "quarter to eight", "six thirty",
        "seven", "ten past six", "6 in the morning", "noon", "9:30 pm", "10 pm", "8:20", "5:45", "half past seven", "eleven", "7:05", "4 pm",
        "6:15 am", "8:30", "seven fifteen", "five past seven", "twenty to seven", "6", "8 am", "9", "quarter past six", "half past eight",
    )
    private val reminderTimes = listOf("5", "6 pm", "9:30 am", "17:00", "half past four", "8 tonight", "noon", "3", "quarter to six", "7:30 pm", "10 am", "2:15", "4", "11 am", "1 pm", "half past two", "6:45 pm")
    private val durations = listOf("20 minutes", "an hour", "half an hour", "10 minutes", "two hours", "45 minutes", "an hour and a half", "5 minutes", "15 minutes", "three hours", "90 minutes", "25 minutes", "40 minutes")
    private val days = listOf("tomorrow", "friday", "monday", "saturday", "sunday", "wednesday", "thursday", "tuesday")
    private val reminderTexts = listOf(
        "call mum", "take the bins out", "water the plants", "pick up the kids", "check the oven", "feed the cat", "take my pills", "move the car",
        "book the dentist", "email Sarah", "put the washing out", "ring the garage", "pay the window cleaner", "defrost the chicken", "charge my phone",
        "walk the dog", "send the birthday card", "phone the bank", "buy stamps", "renew the car tax", "collect the parcel", "text Dad", "cancel the gym",
    )

    /** Alarms on this tablet: only the arguments the user said, the time as said; a question about them is a lookup. */
    private fun alarms(): List<Example> {
        val out = ArrayList<Example>()
        fun alarm(vararg args: Pair<String, Any?>) = ToolCall(AlarmTool.NAME, jsonArgs(*args))
        val t = clockTimes.pick()
        val r = random.nextInt(10)
        out += when {
            r < 4 -> Example("alarm", listOf(
                "wake me up at $t", "set an alarm for $t", "alarm at $t please", "I need to be up at $t", "can you wake me at $t", "set my alarm for $t",
                "get me up at $t", "I want to wake up at $t", "alarm for $t", "put an alarm on for $t", "can you set an alarm at $t", "make an alarm for $t",
                "set the alarm to $t", "I have to get up at $t", "please wake me at $t", "set me an alarm for $t", "new alarm at $t", "add an alarm for $t",
                "create an alarm for $t", "$t alarm please", "I need an alarm at $t", "could you wake me up at $t",
            ).pick(), listOf(alarm("action" to "set", "time" to t)))
            r < 6 -> days.pick().let { d -> Example("alarm", listOf(
                "set an alarm for $t $d", "wake me at $t on $d", "$d morning alarm at $t", "alarm $d at $t", "wake me $d at $t", "on $d wake me up at $t",
                "set an alarm on $d for $t", "I need to be up at $t on $d", "alarm for $d at $t", "$d at $t, set an alarm", "get me up at $t on $d",
            ).pick(), listOf(alarm("action" to "set", "time" to t, "day" to d))) }
            r < 8 -> listOf("weekdays" to "every weekday", "daily" to "every day", "weekends" to "at weekends", "monday" to "every monday", "weekdays" to "on weekdays", "daily" to "every morning").pick().let { (rep, said) ->
                Example("alarm", listOf("wake me at $t $said", "set an alarm for $t $said", "$said alarm at $t", "an alarm at $t $said", "repeating alarm at $t $said", "I need to be up at $t $said").pick(), listOf(alarm("action" to "set", "time" to t, "repeat" to rep)))
            }
            else -> listOf("gym", "work", "flight", "school", "medicine", "train", "taxi").pick().let { l -> Example("alarm", listOf("set a $l alarm for $t", "$l alarm at $t", "alarm for $l at $t", "an alarm for my $l at $t").pick(), listOf(alarm("action" to "set", "time" to t, "label" to l))) }
        }
        val more = listOf(
            Example("alarm", listOf("cancel my $t alarm", "delete the $t alarm", "I don't need the $t alarm any more", "remove the $t alarm", "scrap the $t alarm", "switch off my alarm for $t", "take away the alarm at $t", "I won't need the $t alarm").pick(), listOf(alarm("action" to "cancel", "time" to t))),
            Example("alarm", listOf("cancel the alarm", "turn off my alarm for tomorrow", "get rid of my alarm", "delete my alarm", "remove my alarm", "scrap my alarm", "disable my alarm", "unset the alarm").pick(), listOf(alarm("action" to "cancel"))),
            Example("alarm", listOf("cancel all my alarms", "delete every alarm", "clear all the alarms", "remove all alarms", "wipe all my alarms", "get rid of every alarm", "turn off all alarms", "no more alarms, delete them all").pick(), listOf(alarm("action" to "cancel_all"))),
            // Questions about alarms read them out; they never set one.
            Example("alarm", listOf(
                "what alarms do I have", "when is my alarm", "have I got an alarm set", "what time is my alarm for", "when's my alarm", "when does my alarm go off",
                "what time does my alarm go off tomorrow", "is my alarm set", "is there an alarm set", "do I have an alarm tomorrow", "have I set an alarm",
                "did I set an alarm for the morning", "what time am I getting up tomorrow", "what alarms are set", "list my alarms", "tell me my alarms",
                "check my alarms", "any alarms set", "how many alarms do I have", "read out my alarms", "what's my alarm set to", "is my $t alarm still on",
                "is there an alarm for $t", "do I have an alarm at $t", "what time have I got to get up", "is the alarm on for the morning",
            ).pick(), listOf(alarm("action" to "list"))),
            Example("alarm", listOf(
                "stop the alarm", "stop ringing", "turn that alarm off, I'm up", "ok stop", "stop that noise", "shut that alarm up", "make it stop", "silence the alarm",
                "turn the ringing off", "enough, stop", "make that noise stop", "stop the ringing", "end the alarm", "dismiss the alarm", "alarm off, I'm up",
                "that's enough ringing", "quiet please, I'm up", "stop the timer ringing", "turn off the alarm sound",
            ).pick(), listOf(alarm("action" to "stop"))),
            Example("alarm", listOf("snooze", "snooze it", "snooze the alarm", "snooze please", "hit snooze", "snooze that", "let me sleep a bit longer", "just a few more minutes", "snooze it again").pick(), listOf(alarm("action" to "snooze"))),
            listOf(5, 10, 15, 20).pick().let { m -> Example("alarm", listOf("snooze for $m minutes", "snooze $m minutes", "snooze it for another $m minutes", "another $m minutes please", "snooze the alarm for $m").pick(), listOf(alarm("action" to "snooze", "minutes" to m))) },
        )
        out += more.shuffled(random).take(if (random.nextInt(3) == 0) 2 else 1)
        return out
    }

    /** Reminders: "text" as said, and either a clock time (optionally a day) or a delay; a question about them is a lookup. */
    private fun reminders(): List<Example> {
        val out = ArrayList<Example>()
        fun rem(vararg args: Pair<String, Any?>) = ToolCall(ReminderTool.NAME, jsonArgs(*args))
        val text = reminderTexts.pick()
        val r = random.nextInt(10)
        out += when {
            r < 4 -> reminderTimes.pick().let { t -> Example("reminder", listOf(
                "remind me to $text at $t", "at $t remind me to $text", "set a reminder to $text at $t", "can you remind me at $t to $text",
                "don't let me forget to $text at $t", "remind me at $t that I need to $text", "make a reminder to $text at $t", "add a reminder to $text at $t",
                "I need a reminder at $t to $text", "please remind me to $text at $t", "reminder at $t: $text", "give me a reminder at $t to $text",
            ).pick(), listOf(rem("action" to "add", "text" to text, "time" to t))) }
            r < 7 -> durations.pick().let { d -> Example("reminder", listOf(
                "remind me to $text in $d", "in $d remind me to $text", "remind me in $d to $text", "nudge me to $text in $d", "I need a reminder to $text in $d",
                "can you remind me in $d to $text", "in $d, remind me that I have to $text", "set a reminder for $d from now to $text", "don't let me forget to $text in $d",
            ).pick(), listOf(rem("action" to "add", "text" to text, "in" to d))) }
            else -> reminderTimes.pick().let { t -> days.pick().let { d -> Example("reminder", listOf(
                "remind me $d at $t to $text", "remind me to $text $d at $t", "set a reminder for $d at $t to $text", "please remind me to $text $d at $t",
                "on $d at $t remind me to $text", "can you remind me about $text $d at $t", "$d at $t, remind me to $text",
            ).pick(), listOf(rem("action" to "add", "text" to text, "time" to t, "day" to d))) } }
        }
        // A telling word of the reminder ("bins", "dentist"), not a filler such as "out".
        val about = text.split(' ').filter { it.length > 3 }.lastOrNull() ?: text
        val more = listOf(
            // Questions about reminders read them out; they never add one.
            Example("reminder", listOf(
                "what reminders do I have", "read my reminders", "have I got any reminders", "do I have any reminders", "what are my reminders",
                "what do I need to remember", "what did I ask you to remind me about", "list my reminders", "tell me my reminders", "are there any reminders set",
                "check my reminders", "what reminders are coming up", "read out my reminders", "is there a reminder about $about", "did I set a reminder to $text",
                "anything I need to remember", "what have I got to remember tomorrow", "have I set any reminders",
            ).pick(), listOf(rem("action" to "list"))),
            Example("reminder", listOf("cancel the reminder about $about", "delete my $about reminder", "remove the reminder about $about", "delete the $about reminder", "I don't need the reminder about $about any more", "scrap the $about reminder").pick(), listOf(rem("action" to "cancel", "about" to about))),
            Example("reminder", listOf("forget the reminder to $text", "cancel the reminder to $text", "scrap the reminder to $text").pick(), listOf(rem("action" to "cancel", "about" to text))),
            Example("reminder", listOf("cancel all my reminders", "clear every reminder", "delete all reminders", "wipe all reminders", "remove every reminder", "get rid of all my reminders").pick(), listOf(rem("action" to "cancel_all"))),
        )
        out += more.shuffled(random).take(if (random.nextInt(3) == 0) 2 else 1)
        return out
    }

    private val shoppingItems = listOf(
        "milk", "eggs and bread", "bananas", "washing up liquid", "coffee", "toilet roll", "butter and cheese", "apples", "dog food", "tomatoes and onions", "olive oil", "nappies", "rice",
        "cheese", "yoghurt", "pasta", "teabags", "orange juice", "batteries", "bin bags", "sugar", "carrots", "chicken", "cereal", "flour", "lemons", "crisps",
    )
    private val todoItems = listOf(
        "call the plumber", "fix the gate", "renew the passport", "clean the gutters", "book the MOT", "sort the garage", "change the smoke alarm battery",
        "paint the fence", "file the taxes", "back up the laptop", "clear out the loft", "mend the bike", "return the library books",
    )
    /** Other words for the two lists the tool has; any other list is a question ([ListTool] has only these two). */
    private val shoppingWords = listOf("grocery list", "groceries list", "groceries", "food shopping", "supermarket list", "shop list", "food list")
    private val todoWords = listOf("tasks", "task list", "jobs list", "chores list", "list of jobs", "things to do list", "todo")
    private val otherLists = listOf("packing", "Christmas", "wish", "gift", "birthday", "holiday", "reading", "bucket", "party", "camping", "guest")

    /** The shopping and to-do lists; `list` only when the user named one (the default is shopping). */
    private fun lists(): List<Example> {
        val out = ArrayList<Example>()
        fun list(vararg args: Pair<String, Any?>) = ToolCall(ListTool.NAME, jsonArgs(*args))
        val item = shoppingItems.pick()
        val task = todoItems.pick()
        val shop = shoppingWords.pick()
        val todo = todoWords.pick()
        val adds = listOf(
            Example("lists", listOf(
                "add $item to the shopping list", "put $item on the shopping list", "$item on the shopping list please", "stick $item on the shopping list",
                "pop $item on the shopping list", "shopping list: $item", "note $item on the shopping list", "add $item to my shopping list",
                "can you put $item on the shopping list", "$item needs to go on the shopping list",
            ).pick(), listOf(list("action" to "add", "list" to "shopping", "items" to item))),
            Example("lists", listOf(
                "put $item on the list", "add $item to the list", "we need $item, add it to the list", "I need to buy $item", "we need to buy $item",
                "we've run out of $item, put it on the list", "can you add $item", "add $item please", "$item, add it to the list", "we're out of $item, add it",
                "put $item down on the list", "can you add $item to my list",
            ).pick(), listOf(list("action" to "add", "items" to item))),
            Example("lists", listOf("add $item to the $shop", "put $item on my $shop", "$item on the $shop", "add $item to the $shop please", "stick $item on the $shop").pick(), listOf(list("action" to "add", "list" to "shopping", "items" to item))),
            Example("lists", listOf("add $task to my to-do list", "put $task on the to do list", "to-do list: $task", "add $task to my to do list please", "new to-do: $task", "my to do list needs $task").pick(), listOf(list("action" to "add", "list" to "todo", "items" to task))),
            Example("lists", listOf("add $task to my $todo", "put $task on the $todo", "$task, add it to my $todo").pick(), listOf(list("action" to "add", "list" to "todo", "items" to task))),
        )
        out += adds.pick()
        val more = listOf(
            Example("lists", listOf("take $item off the shopping list", "remove $item from the shopping list", "scratch $item off the shopping list", "delete $item from the shopping list", "cross $item off the shopping list").pick(), listOf(list("action" to "remove", "list" to "shopping", "items" to item))),
            Example("lists", listOf("take $item off the list", "we got $item, take it off the list", "remove $item from the list", "cross off $item").pick(), listOf(list("action" to "remove", "items" to item))),
            Example("lists", listOf("cross $task off my to-do list", "$task is done, take it off the to do list", "remove $task from my to do list").pick(), listOf(list("action" to "remove", "list" to "todo", "items" to task))),
            Example("lists", listOf("tick off $task", "I've done $task, cross it off", "mark $task as done").pick(), listOf(list("action" to "remove", "items" to task))),
            // Questions about a list read it; they never add to it.
            Example("lists", listOf(
                "what's on the shopping list", "read me the shopping list", "what do we need from the shops", "tell me what's on my shopping list",
                "read the shopping list out", "go through the shopping list", "what's on the $shop", "anything on the shopping list",
            ).pick(), listOf(list("action" to "read", "list" to "shopping"))),
            Example("lists", listOf("what's on the list", "read out the list", "what do I need to buy", "check the list", "what's on my list", "tell me the list", "what have we got on the list").pick(), listOf(list("action" to "read"))),
            Example("lists", listOf("what's on my to-do list", "read my to do list", "what's left on the to-do list", "read out my to-do list", "anything on my to do list", "what tasks do I have", "what's on my $todo").pick(), listOf(list("action" to "read", "list" to "todo"))),
            Example("lists", listOf(
                "clear the shopping list", "empty the shopping list", "wipe the shopping list", "erase everything on the shopping list", "delete everything on the shopping list",
                "start a fresh shopping list", "reset the shopping list", "scrap the whole shopping list", "clear out the $shop",
            ).pick(), listOf(list("action" to "clear", "list" to "shopping"))),
            Example("lists", listOf("clear the list", "wipe the list", "empty the list", "start the list again").pick(), listOf(list("action" to "clear"))),
            Example("lists", listOf("empty my to-do list", "clear out the to do list", "wipe my to-do list", "clear my $todo").pick(), listOf(list("action" to "clear", "list" to "todo"))),
        )
        out += more.shuffled(random).take(if (random.nextBoolean()) 2 else 1)
        if (random.nextInt(3) == 0) {
            val other = lc(otherLists.pick())
            out += Example(
                "missing_list", listOf("add $item to the $other list", "put $item on my $other list", "what's on the $other list", "$item on the $other list please").pick(), emptyList(),
                "I only keep a shopping list and a to-do list.", compact = CompactFormat.ask("I only keep a shopping list and a to-do list. Which one do you mean?"),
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
            val alias = when (name.lowercase()) {
                "lights at sunset" -> listOf("sunset lights", "the sunset lights", "sunset routine", "lights at sunset", "the sunset lighting").takeIf { sceneKeys.none { "sunset" in it } }
                "wake-up light" -> listOf("wake up light", "wakeup light", "the wake-up light", "wake up lights", "wake-up routine").takeIf { sceneKeys.none { "wake" in it } }
                "good morning" -> listOf("morning routine", "the good morning routine", "good morning one").takeIf { sceneKeys.none { "morning" in it } }
                "goodnight" -> listOf("the goodnight routine", "night routine", "good night routine", "bedtime routine").takeIf { sceneKeys.none { "night" in it || "bed" in it } }
                else -> null
            }
            val said = if (alias != null && random.nextBoolean()) alias.pick() else n
            val say = listOf(
                "run $said", "run the $said routine", "start the $said routine", "start $said", "do $said", "do the $said routine", "kick off $said",
                "trigger $said", "trigger the $said routine", "activate the $said routine", "launch $said", "begin $said", "fire up the $said routine",
                "can you run $said", "please run $said", "$said routine", "$said routine please", "let's do $said", "time for $said, run the routine",
                "set off the $said routine", "play the $said routine", "$said now please", "I'd like the $said routine", "could you start $said for me",
                "go ahead with $said", "run $said please", "put $said on",
            ).pick().replace("the the ", "the ").replace("routine routine", "routine")
            out += Example("routine", say, run(name))
        }
        val night = routines.firstOrNull { it.equals("Goodnight", true) }
        val nightScene = scenes.firstOrNull { it.name.lowercase() in setOf("good night", "bedtime") }?.name
        if (random.nextBoolean()) {
            val say = listOf(
                "I'm off to bed", "I'm going to bed", "heading to bed now", "time for bed", "bedtime", "we're going to bed", "night all", "nighty night",
                "nite nite", "I'm turning in", "we're turning in for the night", "sleep time", "I'm going to sleep", "off to sleep now", "that's me for the night",
                "time to sleep", "night night house", "sweet dreams", "good night everyone", "good night house", "goodnight assistant", "we're off to bed now",
                "I'm heading up to bed", "bed time for me",
            ).pick()
            out += when {
                night != null -> Example("routine", say, run(night))
                nightScene != null -> Example("scene", say, listOf(ToolCall(SceneTool.NAME, jsonArgs("scene" to nightScene))))
                else -> Example("chat", say, emptyList(), "Good night!")
            }
        }
        val morning = routines.firstOrNull { it.equals("Good morning", true) }
        val morningScene = scenes.firstOrNull { it.name.lowercase() in setOf("morning", "wake up") }?.name
        if (random.nextInt(3) == 0) {
            val say = listOf(
                "morning!", "good morning everyone", "good morning house", "rise and shine", "time to get up", "start my morning", "let's start the day",
                "morning, house", "top of the morning", "it's morning, let's go", "good morning to you", "morning all",
            ).pick()
            out += when {
                morning != null -> Example("routine", say, run(morning))
                morningScene != null -> Example("scene", say, listOf(ToolCall(SceneTool.NAME, jsonArgs("scene" to morningScene))))
                else -> Example("chat", say, emptyList(), "Good morning!")
            }
        }
        // A routine the home does not have: ask, never run another one.
        if (random.nextInt(4) == 0) {
            val missing = (ownRoutines + listOf("Holiday Lights", "Party Mode", "Dinner Time", "Wind Down")).filter { m -> routines.none { it.equals(m, true) } && !clashes(m) }.randomOrNull(random)
            if (missing != null) out += Example(
                "missing_routine", listOf("run the ${lc(missing)} routine", "start the ${lc(missing)} routine", "do the ${lc(missing)} routine please").pick(), emptyList(),
                "I don't have a routine called ${missing.lowercase()}.", compact = CompactFormat.ask("I don't have a routine called ${missing.lowercase()}. Which routine do you mean?"),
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
                "correction", listOf(
                    "no, the ${lc(b)}", "sorry, I meant the ${lc(b)}", "not that one, the ${lc(b)}", "no I said the ${lc(b)}", "wrong room, the ${lc(b)}",
                    "I meant the ${lc(b)} not the ${lc(a)}", "not the ${lc(a)}, the ${lc(b)}", "the ${lc(b)}, not the ${lc(a)}", "no no, the ${lc(b)}",
                ).pick(),
                listOf(lights(mapOf("target" to b, "action" to word))), history = listOf(LlmExchange("turn the ${lc(a)} $word", "$a $word.")),
            )
        }
        val undo = listOf(
            "undo that", "put it back", "no, switch it back", "change it back", "undo", "undo it", "revert that", "reverse that", "take that back",
            "go back to how it was", "put it back the way it was", "oops, change it back", "that was wrong, undo it", "switch it back", "back the way it was please",
            "undo the last one", "can you undo that", "please undo", "revert it", "no, put that back",
        )
        if (lights.isNotEmpty()) {
            val l = lights.pick().name
            val on = random.nextBoolean()
            out += Example(
                "correction", undo.pick(),
                listOf(lights(mapOf("target" to l, "action" to if (on) "off" else "on"))),
                history = listOf(LlmExchange("switch ${if (on) "on" else "off"} the ${lc(l)}", "$l ${if (on) "on" else "off"}.")),
            )
        }
        if (lights.isNotEmpty() && random.nextBoolean()) {
            val (t, said) = listOf(lights.pick().name.let { it to lc(it) }).plus(rooms.map { it to "the ${lc(it)}" }).pick()
            val dim = random.nextBoolean()
            out += Example(
                "correction", undo.pick(),
                listOf(lights(mapOf("target" to t, "brightness_change" to if (dim) 25 else -25))),
                history = listOf(if (dim) LlmExchange("dim $said", "$t dimmed.") else LlmExchange("brighten $said", "$t brighter.")),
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
                history = listOf(LlmExchange("turn the ${lc(a)} and the ${lc(b)} $word", "$a $word. $b $word.")),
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
                val said = spokenRooms(earlierRooms)
                val reply = earlierRooms.joinToString(" ") { "$it $word." }
                out += Example(
                    "other_lights", listOf(
                        "now all the other rooms", "and the rest of the house", "the other rooms too", "everywhere else as well", "and all the other lights",
                        "same for the other rooms", "the rest of the lights too", "now do the other rooms", "and everything else", "all the others as well",
                        "the other lights too please", "and the rest", "do the rest of the house too", "now every other room", "the remaining rooms as well",
                        "and the other rooms please", "same everywhere else",
                    ).pick(),
                    each(others, mapOf("action" to word)), history = listOf(LlmExchange("turn $said $word", reply)),
                )
            }
        }
        // "The rest of the room" after one light, when the room is evident.
        val named = lights.filter { l -> l.room != null && l.name.startsWith(l.room!! + " ") }
        if (random.nextBoolean()) {
            val light = (if (named.isNotEmpty() && random.nextBoolean()) named.pick() else lights.pick())
            val room = light.room!!
            val roomSaid = random.nextBoolean()
            val evident = roomSaid || light.name.startsWith("$room ")
            val word = if (random.nextBoolean()) "on" else "off"
            val earlier = if (roomSaid) LlmExchange("turn the ${lc(light.name)} in the ${lc(room)} $word", "${light.name} $word.")
            else LlmExchange("turn the ${lc(light.name)} $word", "${light.name} $word.")
            val say = if (evident && random.nextBoolean()) listOf(
                "and the rest of the ${lc(room)}", "the other ${lc(room)} lights too", "now the rest of the ${lc(room)}", "all the other lights in the ${lc(room)}",
                "the rest of the ${lc(room)} as well please",
            ).pick() else listOf("and the other ones in there", "the rest of the room too", "the others in there as well", "now the rest of that room", "and the other lights in that room").pick()
            out += if (evident) Example("other_lights", say, listOf(lights(mapOf("target" to room, "action" to word))), history = listOf(earlier))
            else Example("other_lights", say, emptyList(), "Which room do you mean?", history = listOf(earlier), compact = CompactFormat.ask("Which room do you mean?"))
        }
        // Relative to the tablet's room, or to nothing: the model cannot tell which lights are meant.
        if (random.nextInt(3) == 0) {
            out += Example("other_lights", listOf(
                "turn off the other lights", "switch off the lights in the other rooms", "everything off except in here", "all the other lights off",
                "turn on the other lights", "lights off everywhere but here", "the other rooms off please", "switch off all the lights except this room",
                "the rest of the lights off", "turn the other lights on too",
            ).pick(), emptyList(), "Which lights do you mean?", compact = CompactFormat.ask("Which lights do you mean?"))
        }
        return out
    }

    /** Rooms as said in a list: "the kitchen", "the kitchen and the hall", "the kitchen, the hall and the den". */
    private fun spokenRooms(rooms: List<String>): String {
        val the = random.nextInt(4) > 0
        val words = rooms.mapIndexed { i, r -> if (the || i == 0) "the ${lc(r)}" else lc(r) }
        return if (words.size == 1) words[0] else words.dropLast(1).joinToString(", ") + " and " + words.last()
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
        val k = spokenRooms(kept)
        val (n, nText) = pct()
        val (call, say) = when (random.nextInt(20)) {
            in 0..8 -> mapOf("action" to "off") to listOf(
                "turn off everything except $k", "all the lights off apart from $k", "switch off every light but $k",
                "lights off everywhere except $k", "everything off except $k", "turn off all the lights except in $k",
                "kill every light except $k", "switch everything off but leave $k on", "all off apart from $k",
                "every room off except $k", "turn the lights off in every room but $k", "lights out everywhere apart from $k",
                "off everywhere except $k please", "shut off all the lights other than $k", "everything but $k off",
                "all the lights off except for $k", "leave $k on and turn everything else off", "switch off the rest of the house, not $k",
                "can you turn off all the lights apart from $k", "I'd like everything off except $k", "turn off every room except $k please",
                "except for $k, switch all the lights off", "apart from $k, lights off everywhere", "all off but $k",
                "please switch off everything other than $k", "everything off, but not $k",
            ).pick()
            in 9..13 -> mapOf("action" to "on") to listOf(
                "turn on every light except $k", "all the lights on apart from $k", "switch on everything but $k",
                "lights on everywhere except $k", "every room on except $k", "light up the house except for $k",
                "all lights on but not in $k", "everything on except $k please", "put the lights on everywhere but $k",
                "switch on the rest of the house, not $k", "leave $k off and put everything else on", "except for $k, turn all the lights on",
                "can you switch on all the lights apart from $k", "every light on other than $k", "apart from $k, lights on everywhere",
            ).pick()
            in 14..15 -> mapOf("brightness_change" to -25) to listOf(
                "dim everything except $k", "dim all the lights apart from $k", "turn the lights down everywhere but $k",
                "dim every room except $k", "make everything dimmer except $k", "lower the lights everywhere apart from $k",
            ).pick()
            16 -> mapOf("brightness_change" to 25) to listOf(
                "brighten everything except $k", "turn the lights up everywhere but $k", "make every room brighter apart from $k",
                "brighter everywhere except $k",
            ).pick()
            else -> mapOf("brightness" to n) to listOf(
                "set everything except $k to $nText", "all the lights to $nText apart from $k", "every room at $nText except $k",
                "put the lights at $nText everywhere but $k", "except for $k, set all the lights to $nText",
            ).pick()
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
        fun none(kind: String, say: String) = Example(kind, say, emptyList(), "Okay.", compact = CompactFormat.NOTHING)
        fun ask(kind: String, say: String, question: String) = Example(kind, say, emptyList(), question, compact = CompactFormat.ask(question))
        fun alarm(action: String) = listOf(ToolCall(AlarmTool.NAME, jsonArgs("action" to action)))

        // Routine words that ask for no routine.
        repeat(if (random.nextBoolean()) 2 else 1) {
            out += when (random.nextInt(20)) {
                in 0..9 -> none("routine_words", listOf(
                    "I got up at six this morning", "the kids were up really early today", "I'm not a morning person", "tomorrow is a new day",
                    "every day is a new day", "it's a new day tomorrow, I'll sort it then", "I went to bed far too late last night",
                    "we never get up before nine at the weekend", "I slept really badly", "what a lovely morning it was", "the mornings are so dark now",
                    "I'll be up early tomorrow", "I was up at five with the baby", "she's already gone to bed", "the kids' bedtime is at eight",
                    "I need an early night tonight", "I can't believe it's morning already", "the sunset was amazing yesterday",
                    "I always wake up before my alarm", "he's still in bed", "I'll go to bed in a bit", "we had a really late night",
                    "my husband gets up at five for work", "getting up is the hardest part of the day", "Sam goes to bed at nine on school nights",
                    "the wake-up light woke me too early", "I love a slow morning", "it was a long night", "she said good morning to the dog",
                    "I'm up early on Thursdays", "the baby was up all night", "I'll have a lie in tomorrow", "morning already, wow",
                    "a whole new day ahead", "another day, another dollar", "it's nearly bedtime for the kids", "I'm going to bed late tonight",
                    "the sunsets are so early in winter", "we watched the sunset from the garden", "nobody here is a morning person",
                ).pick())
                in 10..13 -> Example("routine_words", listOf(
                    "what time have I got to be up tomorrow", "when do I need to get up", "what time am I up tomorrow", "how early do I have to get up tomorrow",
                    "when do I have to be up on Monday", "what time do I need to be awake", "do I have to get up early tomorrow", "what time am I waking up",
                    "when am I getting up in the morning", "how early is my wake up tomorrow",
                ).pick(), alarm("list"))
                in 14..16 -> Example("routine_words", listOf(
                    "alright, I'm up", "fine, I'm up now", "okay okay, I'm awake", "I'm up, I'm up", "yes I'm awake now", "I'm awake, that's enough",
                    "right, I'm up now", "okay, I'm getting up", "I'm up, you can stop",
                ).pick(), alarm("stop"))
                else -> Example("routine_words", listOf(
                    "how much sleep does a teenager need", "why do I always wake up at four", "is it better to get up early", "what time does the sun come up",
                    "what's a good bedtime for a five year old", "when is sunset on Saturday", "how do I become a morning person", "what's the best time to go to bed",
                ).pick(), emptyList(), "Let me look that up.", compact = CompactFormat.CHAT)
            }
        }

        // Long "everything except" lists in big homes: one or two rooms kept, four to six calls.
        if (allRooms.size >= 5 && rooms.size >= 2) repeat(2) {
            exceptRooms(rooms, allRooms, keep = if (random.nextInt(3) == 0) 2 else 1)?.takeIf { it.calls.size >= 4 }?.let { out += it.copy(kind = "lights_except_long") }
        }

        // Only the tools' own actions and arguments.
        val routine = routines.firstOrNull { it.equals("Goodnight", true) || it.equals("Good morning", true) } ?: routines.firstOrNull()
        val label = timerLabels.pick()
        val m = listOf(5, 10, 15, 20, 25, 30, 8, 12).pick()
        val mins = if (random.nextBoolean()) "$m minutes" else "${numberWords[m] ?: m} minutes"
        out += when (random.nextInt(if (routine != null) 13 else 11)) {
            0, 1 -> Example("schema_only", listOf(
                "the timer's going off, stop it", "silence the timer", "shut the timer up", "stop the $label timer", "end the timer", "switch the timer off",
                "the timer can stop now", "cancel the $label timer", "that timer, stop it", "turn off the $label timer", "kill the $label timer",
            ).pick(), listOf(ToolCall(TimerTool.NAME, jsonArgs("action" to "cancel"))))
            2 -> Example("schema_only", listOf(
                "how long's left on the $label timer", "how's the $label timer doing", "how long until the $label is done", "check the $label timer",
                "is the $label timer still running",
            ).pick(), listOf(ToolCall(TimerTool.NAME, jsonArgs("action" to "status"))))
            3, 4 -> Example("schema_only", listOf(
                "reset the timer to $mins", "change the timer to $mins", "make the timer $mins instead", "restart the timer for $mins",
                "scrap that timer and do $mins", "actually make it a $m minute timer instead",
            ).pick(), listOf(ToolCall(TimerTool.NAME, jsonArgs("action" to "cancel")), ToolCall(TimerTool.NAME, jsonArgs("action" to "start", "seconds" to m * 60))))
            5 -> ask("schema_only", listOf("pause the timer", "hold the timer", "pause the $label timer", "can you pause the countdown", "freeze the timer").pick(),
                "I can't pause a timer. Shall I cancel it?")
            6 -> ask("schema_only", listOf("add five minutes to the timer", "put another $mins on the timer", "give the $label timer $mins more", "extend the timer by $mins").pick(),
                "I can't change a running timer. Shall I start a new one?")
            7 -> Example("schema_only", listOf(
                "what reminders have I got for tomorrow", "any reminders for Friday", "do I have reminders this afternoon", "what am I being reminded about today",
                "read my reminders for tomorrow",
            ).pick(), listOf(ToolCall(ReminderTool.NAME, jsonArgs("action" to "list"))))
            8 -> ask("schema_only", listOf("move the dentist reminder to five", "change my reminder to tomorrow", "push the bins reminder back an hour", "make the reminder later",
                "move my reminder to the afternoon").pick(), "I can't move a reminder. Shall I cancel it and set a new one?")
            9 -> ask("schema_only", listOf("snooze the reminder", "remind me again later", "snooze that reminder for ten minutes", "put the reminder off for a bit").pick(),
                "I can't snooze a reminder. What should I remind you about, and when?")
            10 -> Example("schema_only", listOf(
                "what alarms do I have on Monday", "is there an alarm for tomorrow morning", "which alarms are on at the weekend", "have I got an alarm for Saturday",
            ).pick(), alarm("list"))
            else -> {
                val name = routine!!
                val r = lc(name)
                ask("schema_only", listOf(
                    "run $r at ten tonight", "do the $r routine tomorrow", "schedule $r for seven", "start $r in an hour", "set $r to run at eleven",
                    "run the $r routine later", "can you do $r at half nine",
                ).pick().replace("routine routine", "routine"), "I can only run a routine now. Shall I run $name now?")
            }
        }

        // A number for a device the home does not have.
        run {
            val (thing, say) = listOf(
                "heating" to "set the heating to 21", "heating" to "heating up to 22 degrees please", "heating" to "put the heating on twenty",
                "heating" to "turn the heating down to 18", "heating" to "make it 70 degrees in here", "heating" to "warm the house up to 72",
                "thermostat" to "put the thermostat on twenty", "thermostat" to "thermostat to 19 please", "thermostat" to "turn the thermostat up to 23",
                "thermostat" to "set the thermostat to sixty five", "thermostat" to "thermostat down two degrees",
                "oven" to "set the oven to 180", "oven" to "preheat the oven to two hundred", "oven" to "oven to 220 degrees",
                "air conditioning" to "set the air con to 19", "air conditioning" to "aircon down to 18 please",
                "fan" to "fan speed to three", "fan" to "put the fan on number two",
                "hot water" to "set the hot water to 60", "radio" to "turn the radio up to eight",
            ).pick()
            out += ask("device_number", say, "I can't control the $thing. I can do the lights, scenes, the TV, timers, the time, the weather and the news.")
        }

        // Remarks and refused or reported wishes: nothing.
        val people = listOf("my wife", "my husband", "the kids", "Sam", "my daughter", "my son", "Dad", "Mum", "Grandma", "my partner", "Alex", "my flatmate")
        val colours = listOf("red", "blue", "green", "purple", "pink", "orange", "yellow")
        repeat(if (rooms.isNotEmpty()) 2 else 1) {
            val who = people.pick()
            val c = colours.pick()
            val room = rooms.randomOrNull(random)?.let(::lc)
            val light = lights.randomOrNull(random)?.name?.let(::lc)
            val things = ArrayList<String>()
            if (room != null) things += listOf(
                "the $room gets so dark in the evenings", "it's always dark in the $room by four", "it was really dark in the $room last night",
                "the $room is so bright first thing in the morning", "the sun makes the $room really bright after lunch", "why is the $room always so dim",
                "it's dark in the $room most of the day", "the $room has been gloomy all week", "the $room was bright as anything this afternoon",
                "how come the $room is so dark these days", "the $room is lovely and bright in summer", "it gets so gloomy in the $room in winter",
                "the lights in the $room were on all night", "someone left the $room lights on all day", "$who wants the $room lights $c but I said no",
                "$who would like the $room brighter but it's fine", "$who keeps asking for the $room to be dimmer", "the $room lights were so bright at the party",
                "I wouldn't turn the $room off yet, Sam's still in there", "$who likes the $room really dim", "$who says the $room is too dark for reading",
            )
            if (light != null) things += listOf(
                "$who wants the $light $c but I said no", "$who likes the $light $c", "$who keeps asking for the $light to be $c",
                "the $light was on all night", "why is the $light so dim lately", "the $light is so bright, it's lovely", "the $light looks dark in the photos",
                "$who wanted the $light off but I'm still reading", "I wouldn't switch off the $light, I'm using it", "the $light was $c at the party",
                "$who thinks the $light should be warmer", "$who turned the $light $c for a laugh", "the $light has been really dim since we moved it",
                "$who asked me to dim the $light but I'm leaving it", "we had the $light on all weekend",
            )
            if (hasTv) things += listOf(
                "the tv was on all night again", "I wouldn't turn the tv off, the match is nearly over", "$who wants the tv on but it's bedtime",
                "$who wants the tv louder but I said no", "$who likes the tv really loud", "the telly was on all afternoon", "why is the tv always so loud on the adverts",
                "the kids want the tv on before school but no", "I wouldn't turn the telly up, the baby's asleep", "$who left the tv on standby all week",
            )
            things += listOf(
                "the heating was on all night", "the dishwasher's so noisy", "$who wants the fan on but it's freezing", "the oven was left on all afternoon",
                "$who wants the heating up but I said no", "the hoover is so loud", "the fridge has been humming all day",
            )
            out += none("remark_v5", things.pick())
        }
        return out
    }

    /**
     * A light group and room named like the TV, with the TV in the same home (the owner's: "TV" is the lights in
     * the TV area, a scene and the TV). Said with a light or room word ("the TV lights", "the lights in the TV room")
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
            val say = if (on) listOf(
                "turn on the $n lights", "switch the $n lights on", "$n lights on please", "the $n lights on", "put the $n lights on", "lights on in the $n room",
                "switch on the lights in the $n area", "can you turn the $n lights on", "$n light on", "light up the $n area",
                "could you switch on the $n lights for me", "turn the $n room lights on",
            ).pick() else listOf(
                "turn off the $n lights", "turn the $n lights off", "$n lights off", "switch off the lights in the $n room", "kill the $n lights",
                "switch the $n lights off please", "the $n lights off", "lights off in the $n area", "can you turn off the $n lights", "$n light off",
                "turn the lights off in the $n room", "shut the $n lights off", "power down the $n lights", "the $n room lights off please",
            ).pick()
            out += Example("tv_named_lights", say, listOf(lights(mapOf("target" to g, "action" to if (on) "on" else "off"))))
        }
        run {
            val n = w()
            val (call, say) = listOf(
                mapOf("brightness_change" to -25) to "dim the $n lights", mapOf("brightness_change" to -25) to "turn the $n lights down",
                mapOf("brightness_change" to -25) to "the $n lights are too bright", mapOf("brightness_change" to 25) to "brighten the $n lights",
                mapOf("brightness_change" to 25) to "turn the $n lights up", mapOf("brightness_change" to 10) to "the $n lights a little brighter",
                mapOf("brightness" to 30) to "set the $n lights to 30 percent", mapOf("brightness" to 50) to "$n lights to half",
                mapOf("brightness" to 20) to "dim the lights in the $n room to 20 percent", mapOf("brightness" to 100) to "the $n lights to full",
            ).pick()
            out += Example("tv_named_lights", say, listOf(lights(mapOf("target" to g) + call)))
        }
        // The TV itself, in the same home.
        run {
            val (action, say) = listOf(
                "off" to "turn off the tv", "off" to "switch the tv off", "off" to "tv off please", "off" to "turn the telly off", "off" to "power off the television",
                "on" to "turn on the tv", "on" to "switch the tv on", "on" to "tv on please", "on" to "put the telly on", "pause" to "pause the tv",
                "volume_down" to "turn the tv down",
            ).pick()
            out += Example("tv_named_lights", say, listOf(ToolCall(TvTool.NAME, jsonArgs("action" to action))))
        }
        scene?.let { s ->
            val n = if (random.nextInt(4) == 0) s.name else s.name.lowercase()
            val say = listOf(
                "$n scene", "put on the $n scene", "activate the $n scene", "switch to the $n scene", "$n scene please", "the $n scene on",
                "start the $n scene", "$n mode", "set the lights to the $n scene", "can we have the $n scene",
            ).pick()
            out += Example("tv_named_lights", say, listOf(ToolCall(SceneTool.NAME, jsonArgs("scene" to s.name))))
        }
        if (random.nextInt(3) == 0) {
            val n = w()
            out += Example("tv_named_lights", listOf(
                "don't turn off the $n lights", "leave the $n lights as they are", "the $n lights are fine", "my son turned the $n lights off",
            ).pick(), emptyList(), "Okay, I'll leave them.", compact = CompactFormat.NOTHING)
        }
        return out
    }

    /**
     * Do-nothing and unclear requests, in a share closer to real use: remarks and chit-chat that ask for nothing,
     * kitchen talk, half-sentences, and requests missing the one thing the tool needs (ask).
     */
    private fun doNothingV3(lights: List<Device>, groups: List<Device>, scenes: List<Device>, hasTv: Boolean): List<Example> {
        val out = ArrayList<Example>()
        fun none(kind: String, say: String) = Example(kind, say, emptyList(), "Okay.", compact = CompactFormat.NOTHING)
        fun ask(kind: String, say: String, question: String) = Example(kind, say, emptyList(), question, compact = CompactFormat.ask(question))
        out += none("remark", listOf(
            "what a day it's been", "I'm so tired tonight", "the kids are finally asleep", "it's raining again", "the dog needs a walk later",
            "I think the post has come", "we've got people coming round on Saturday", "the neighbours are having a party", "I can't find my keys anywhere",
            "the heating's been funny all week", "my phone's nearly dead", "this song is great", "that film was brilliant", "I've got a dentist appointment tomorrow",
            "the car needs washing", "the cat's sitting on the windowsill again", "it's freezing out there today", "Sam's working late tonight",
            "I need a holiday", "the garden looks lovely", "we should paint the hallway", "the bins go out on Thursday", "I've just got back from work",
            "the light bulbs we bought were the wrong size", "the TV remote is down the side of the sofa", "the clocks go back this weekend",
            "I love the lights at this time of year", "it gets dark so early now", "the timer on my phone went off", "my alarm didn't go off this morning",
            "I'm watching the football later", "the wifi's slow today", "we're out tonight", "the house is so quiet", "just talking to myself",
            "oh, that's interesting", "right then", "well that's that", "I was miles away", "that's a good idea",
        ).pick())
        out += none("kitchen_remark", listOf(
            "I've put the eggs on to boil", "the pasta's nearly done", "this recipe is all in cups", "I always overcook the rice", "the chicken smells amazing",
            "I'm making a cake for the party", "we're having steak tonight", "the oven takes ages to heat up", "my gran's recipe uses gas marks",
            "I'll weigh the flour myself", "I hate measuring in cups", "the scales need a new battery", "the soup needs more salt", "I burnt the toast again",
            "dinner's ready", "the kettle's just boiled", "the bread didn't rise", "the potatoes are on", "I've made too much rice",
            "the salmon was lovely last night", "the recipe says two hundred degrees", "the cookbook is in grams", "I'm trying a new curry recipe",
            "the fridge is nearly empty", "something smells good", "the oven's already on", "I've done the washing up",
        ).pick())
        if (random.nextBoolean()) out += none("fragment", listOf(
            "so I was", "and then the", "wait what", "hang on", "oh no", "where was I", "hmm let me think", "okay so um", "what was I going to say",
            "erm", "right so", "no that's not", "and the", "I think maybe", "let me see", "oh",
        ).pick())
        // Cut off before the one thing the tool needs.
        out += when (random.nextInt(8)) {
            0, 1 -> ask("cutoff", listOf("turn on the", "can you switch off the", "dim the", "turn the", "switch on the uh", "make the", "set the brightness to",
                "could you turn off the um", "brighten the", "lights in the").pick(), "Which light do you mean?")
            2 -> ask("cutoff", listOf("set a timer for", "start a timer for um", "timer for", "can you set a timer for the").pick(), "How long should the timer be?")
            3 -> ask("cutoff", listOf("set an alarm for", "wake me up at", "alarm for um", "can you set an alarm at").pick(), "What time should the alarm be for?")
            4 -> ask("cutoff", listOf("remind me to", "set a reminder to", "remind me at", "can you remind me").pick(), "What should I remind you about?")
            5 -> ask("cutoff", listOf("add to the shopping list", "put on the list", "add to my list", "can you add").pick(), "What should I add?")
            6 -> if (hasTv) ask("cutoff", listOf("set the volume to", "turn the volume to", "tv volume to um", "put the volume on").pick(), "What volume would you like?")
            else ask("cutoff", listOf("turn on the", "switch off the").pick(), "Which light do you mean?")
            else -> if (scenes.isNotEmpty()) ask("cutoff", listOf("start the scene", "switch to the", "put on the scene", "activate the").pick(), "Which scene do you mean?")
            else ask("cutoff", listOf("dim the", "turn off the").pick(), "Which light do you mean?")
        }
        // A request missing its one argument.
        out += when (random.nextInt(7)) {
            0 -> ask("vague", listOf("set a timer", "start a timer please", "can you set a timer", "I need a timer", "timer please", "put a timer on").pick(), "How long should the timer be?")
            1 -> ask("vague", listOf("set an alarm", "I need an alarm", "can you set an alarm please", "set me an alarm", "make an alarm").pick(), "What time should the alarm be for?")
            2 -> ask("vague", listOf("remind me later", "remind me about something", "set a reminder", "I need a reminder", "can you remind me later on", "remind me in a bit").pick(), "What should I remind you about?")
            3 -> if (hasTv) ask("vague", listOf("open the app", "put an app on", "open something on the tv", "start an app on the telly", "launch the app").pick(), "Which app do you mean?")
            else ask("vague", listOf("set a timer", "I need a timer").pick(), "How long should the timer be?")
            4 -> ask("vague", listOf("make it red", "change the colour", "set a colour", "make it blue please", "a different colour please").pick(), "Which light do you mean?")
            5 -> ask("vague", listOf("set the brightness", "put it at 40 percent", "brightness to half", "change the brightness", "make it 30 percent").pick(), "Which light do you mean?")
            else -> if (scenes.isNotEmpty()) ask("vague", listOf("put a scene on", "change the scene", "start a scene", "switch scenes", "can I have a scene").pick(), "Which scene do you mean?")
            else ask("vague", listOf("set an alarm", "set me an alarm").pick(), "What time should the alarm be for?")
        }
        // Two lights that begin with the same word, said by that word: ask, never pick one.
        // Not a room's or a group's first word: "the kitchen light" is the Kitchen.
        val taken = (lights.mapNotNull { it.room } + groups.map { it.name }).map { it.substringBefore(' ').lowercase() }.toSet()
        val prefixes = lights.groupBy { it.name.substringBefore(' ').lowercase() }
            .filter { (p, same) -> same.size >= 2 && same.all { ' ' in it.name } && lights.none { it.name.equals(p, true) } && p !in GENERIC_HEADS && p !in taken }
        prefixes.entries.randomOrNull(random)?.takeIf { random.nextBoolean() }?.let { (p, same) ->
            val question = "Which one: " + same.joinToString(" or ") { "the ${it.name}" } + "?"
            out += ask("ambiguous", listOf(
                "turn on the $p light", "switch off the $p one", "dim the $p light", "the $p light off please", "brighten the $p lamp", "can you turn the $p one on",
            ).pick(), question)
        }
        return out
    }

    private class SaidUnit(val key: String, val one: String, val many: List<String>)

    private val volume = listOf(
        SaidUnit("teaspoon", "teaspoon", listOf("teaspoons", "tsp")), SaidUnit("tablespoon", "tablespoon", listOf("tablespoons", "tbsp")),
        SaidUnit("cup", "cup", listOf("cups")), SaidUnit("fluid_ounce", "fluid ounce", listOf("fluid ounces", "fl oz")),
        SaidUnit("millilitre", "millilitre", listOf("millilitres", "milliliters", "ml")), SaidUnit("litre", "litre", listOf("litres", "liters")),
    )
    private val weight = listOf(
        SaidUnit("gram", "gram", listOf("grams", "g")), SaidUnit("kilogram", "kilo", listOf("kilograms", "kilos", "kg")),
        SaidUnit("ounce", "ounce", listOf("ounces", "oz")), SaidUnit("pound", "pound", listOf("pounds", "lb")),
    )
    private val amounts = mapOf(
        "teaspoon" to listOf("1", "2", "3", "1/2", "1/4", "1.5"), "tablespoon" to listOf("1", "2", "3", "4", "1/2", "1.5"),
        "cup" to listOf("1", "2", "3", "1/2", "1/4", "3/4", "1.5", "4"), "fluid_ounce" to listOf("1", "4", "8", "12"),
        "millilitre" to listOf("50", "100", "200", "250", "300", "500", "750"), "litre" to listOf("1", "2", "1/2", "1.5"),
        "gram" to listOf("25", "50", "100", "125", "200", "250", "300", "450", "500"), "kilogram" to listOf("1", "2", "1/2", "1.5"),
        "ounce" to listOf("1", "2", "4", "8", "12", "16"), "pound" to listOf("1", "2", "3", "1/2", "1.5"),
    )

    /** An amount of a unit as people say it ("a cup", "half a cup", "2 tbsp", "one and a half pounds"), for a call's `amount`. */
    private fun spokenAmount(amount: String, unit: SaidUnit): String = when (amount) {
        "1" -> listOf("a ${unit.one}", "one ${unit.one}", "1 ${unit.one}").pick().replace("a ounce", "an ounce")
        "1/2" -> listOf("half a ${unit.one}", "a half ${unit.one}").pick()
        "1/4" -> listOf("a quarter of a ${unit.one}", "a quarter ${unit.one}").pick()
        "3/4" -> "three quarters of a ${unit.one}"
        "1.5" -> listOf("one and a half ${unit.many.first()}", "1.5 ${unit.many.pick()}", "a ${unit.one} and a half").pick().replace("a ounce", "an ounce")
        "2.5" -> "two and a half ${unit.many.first()}"
        else -> "${if (amount.length == 1 && random.nextBoolean()) numberWord(amount.toInt()) else amount} ${unit.many.pick()}"
    }

    private fun numberWord(n: Int) = listOf("zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine")[n]

    private val ingredientWords = mapOf(
        "flour" to listOf("flour", "plain flour", "all-purpose flour"), "sugar" to listOf("sugar", "caster sugar", "granulated sugar"),
        "butter" to listOf("butter", "unsalted butter"), "rice" to listOf("rice", "white rice", "uncooked rice"), "milk" to listOf("milk", "whole milk"),
    )
    private val unknownIngredients = listOf("oats", "honey", "cocoa", "almonds", "brown sugar", "icing sugar", "cornflour", "porridge oats", "raisins", "yoghurt", "peanut butter", "lentils")

    /** The two kitchen tools ([dev.privateassistant.core.ConvertUnitsTool], [dev.privateassistant.core.CookingTimeTool]), and what they cannot do. */
    private fun kitchen(): List<Example> {
        val out = ArrayList<Example>()
        fun conv(amount: String, from: String, to: String, ingredient: String? = null) =
            listOf(ToolCall(ConvertUnitsTool.NAME, jsonArgs("amount" to amount, "from" to from, "to" to to, "ingredient" to ingredient)))
        fun phrase(a: String, t: String) = listOf(
            "how many $t in $a", "how many $t is $a", "convert $a to $t", "what's $a in $t", "$a in $t", "$a is how many $t",
            "how much is $a in $t", "can you convert $a into $t", "what is $a in $t please", "I need $a, how many $t is that",
            "my recipe says $a, what's that in $t", "$a to $t", "turn $a into $t", "how many $t make $a",
        ).pick()
        // Volume and weight, the same kind: no ingredient.
        repeat(2) {
            val group = if (random.nextBoolean()) volume else weight
            val (from, to) = group.shuffled(random).take(2)
            val amount = amounts.getValue(from.key).pick()
            out += Example("convert_units", phrase(spokenAmount(amount, from), to.many.first()), conv(amount, from.key, to.key))
        }
        // Between weight and volume: only for the tool's ingredients.
        run {
            val ing = Ingredients.keys.pick()
            val said = ingredientWords.getValue(ing).pick()
            val toWeight = random.nextBoolean()
            val from = if (toWeight) volume.filter { it.key in setOf("cup", "tablespoon", "millilitre", "teaspoon") }.pick() else weight.filter { it.key != "kilogram" }.pick()
            val to = if (toWeight) weight.filter { it.key in setOf("gram", "ounce") }.pick() else volume.filter { it.key in setOf("cup", "tablespoon") }.pick()
            val amount = amounts.getValue(from.key).pick()
            val a = spokenAmount(amount, from)
            val weigh = toWeight && amount == "1" && random.nextInt(4) == 0
            val unitTo = if (weigh) weight.first() else to
            val say = if (weigh) listOf("how much does a ${from.one} of $said weigh", "what does a ${from.one} of $said weigh in grams").pick()
            else phrase("$a of $said", to.many.first())
            out += Example("convert_units", say, conv(amount, from.key, unitTo.key, ing))
        }
        // Oven temperatures and gas marks.
        run {
            val r = random.nextInt(6)
            val c = listOf("140", "150", "160", "170", "180", "190", "200", "210", "220", "230", "240").pick()
            val f = listOf("275", "300", "325", "350", "375", "400", "425", "450", "475").pick()
            val g = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9").pick()
            val cWord = listOf("C", "celsius", "degrees C", "degrees celsius", "centigrade", "degrees").pick()
            val fWord = listOf("F", "fahrenheit", "degrees F", "degrees fahrenheit").pick()
            val (call, say) = when (r) {
                0 -> conv(c, "celsius", "fahrenheit") to listOf("$c $cWord in fahrenheit", "what's $c $cWord in fahrenheit", "convert $c $cWord to F", "$c $cWord is what in fahrenheit", "what is $c celsius in fahrenheit", "the recipe says $c $cWord, what's that in fahrenheit", "what's $c in fahrenheit").pick()
                1 -> conv(f, "fahrenheit", "celsius") to listOf("$f $fWord in celsius", "what's $f $fWord in celsius", "convert $f $fWord to C", "$f $fWord is what in celsius", "my recipe says $f $fWord, what's that in C", "what's $f in celsius", "how hot is $f fahrenheit in celsius").pick()
                2 -> conv(g, "gas_mark", "celsius") to listOf("gas mark $g in celsius", "what's gas mark $g in C", "how hot is gas mark $g", "gas mark $g in degrees", "convert gas mark $g to celsius", "what temperature is gas mark $g").pick()
                3 -> conv(g, "gas_mark", "fahrenheit") to listOf("gas mark $g in fahrenheit", "what's gas mark $g in F", "convert gas mark $g to fahrenheit").pick()
                4 -> conv(c, "celsius", "gas_mark") to listOf("what gas mark is $c $cWord", "$c $cWord in gas mark", "convert $c celsius to gas mark", "which gas mark is $c degrees C").pick()
                else -> conv(f, "fahrenheit", "gas_mark") to listOf("what gas mark is $f $fWord", "$f fahrenheit in gas mark", "convert $f F to a gas mark").pick()
            }
            out += Example("convert_units", say, call)
        }
        // No unit asked for: leave `to` out, and the tool answers in the household's own units (its Units setting).
        if (random.nextBoolean()) {
            val (amount, from, say) = when (random.nextInt(4)) {
                0 -> listOf("325", "350", "375", "400", "425").pick().let { f -> Triple(f, "fahrenheit", listOf("convert $f fahrenheit", "what's $f F", "$f degrees fahrenheit is what", "my recipe says $f F, what's that", "what is $f fahrenheit for my oven").pick()) }
                1 -> listOf("160", "180", "200", "220").pick().let { c -> Triple(c, "celsius", listOf("convert $c celsius", "what's $c C", "my recipe says $c degrees C, what's that", "$c celsius is what").pick()) }
                2 -> listOf("3", "4", "5", "6", "7").pick().let { g -> Triple(g, "gas_mark", listOf("what's gas mark $g", "convert gas mark $g", "gas mark $g is what", "my recipe says gas mark $g, what's that").pick()) }
                else -> (volume + weight).filter { it.key != "millilitre" && it.key != "gram" }.pick().let { u ->
                    val amt = amounts.getValue(u.key).pick()
                    val a = spokenAmount(amt, u)
                    Triple(amt, u.key, listOf("convert $a", "what's $a", "how much is $a", "my recipe says $a, what's that", "can you convert $a for me", "$a, what's that").pick())
                }
            }
            out += Example("convert_units", say, listOf(ToolCall(ConvertUnitsTool.NAME, jsonArgs("amount" to amount, "from" to from))))
        }
        // Weight to volume with no ingredient said: ask which, then the follow-up answers it.
        if (random.nextInt(4) == 0) {
            val question = "Which ingredient: flour, sugar, butter, rice or milk?"
            val say = listOf("how many grams in a cup", "how many cups is 200 grams", "what's a cup in grams", "how much does a cup weigh", "convert 100 grams to cups").pick()
            val call = when (say) {
                "how many grams in a cup", "what's a cup in grams", "how much does a cup weigh" -> Triple("1", "cup", "gram")
                "how many cups is 200 grams" -> Triple("200", "gram", "cup")
                else -> Triple("100", "gram", "cup")
            }
            if (random.nextBoolean()) out += Example("kitchen_ask", say, emptyList(), question, compact = CompactFormat.ask(question))
            else {
                val ing = Ingredients.keys.pick()
                val said = ingredientWords.getValue(ing).pick()
                out += Example("kitchen_followup", listOf(said, "$said please", "it's $said", "for $said", "$said, sorry").pick(), conv(call.first, call.second, call.third, ing), history = listOf(LlmExchange(say, question)))
            }
        }
        // An ingredient the table lacks: the tool cannot answer, so say so (spoken as written).
        if (random.nextInt(4) == 0) {
            val ing = unknownIngredients.pick()
            out += Example("kitchen_missing", listOf("how many grams in a cup of $ing", "convert 100 grams of $ing to cups", "what does a cup of $ing weigh", "how many cups is 200 grams of $ing").pick(), emptyList(),
                MISSING_INGREDIENT, compact = CompactFormat.ask(MISSING_INGREDIENT))
        }
        // Cooking times.
        repeat(if (random.nextBoolean()) 2 else 1) {
            val (food, style, said) = cookingFoods.pick()
            val say = listOf(
                "how long do I cook $said", "how long does $said take", "how long to cook $said", "cooking time for $said", "how long should I cook $said for",
                "how many minutes for $said", "how long for $said", "what's the cooking time for $said", "how long do you cook $said for", "how long does it take to cook $said",
                "time for $said?", "how long do I need for $said", "how long will $said take",
            ).pick()
            out += Example("cooking_time", say, listOf(ToolCall(CookingTimeTool.NAME, jsonArgs("food" to food, "style" to style))))
        }
        if (random.nextInt(3) == 0) {
            val (food, style, say) = listOf(
                Triple("egg", null, "how long to boil an egg"), Triple("egg", "soft", "how long for a soft-boiled egg"), Triple("egg", "hard", "how long do I boil eggs for hard boiled"),
                Triple("egg", "soft", "I want a runny egg, how long"), Triple("egg", "medium", "how long for a jammy egg"), Triple("pasta", null, "how long do I boil spaghetti"),
                Triple("rice", "brown", "how long does brown rice take to cook"), Triple("potatoes", "roast", "how long do roast potatoes take"), Triple("potatoes", "baked", "how long to bake a potato"),
                Triple("steak", "medium", "how long do I cook a medium rare steak"), Triple("steak", "rare", "how long for a rare steak"), Triple("steak", "well_done", "how long for a well done steak"),
                Triple("broccoli", "steamed", "how long do I steam broccoli"), Triple("salmon", null, "how long does salmon take in the oven"), Triple("whole_chicken", null, "how long to roast a whole chicken"),
                Triple("chicken_breast", null, "how long do chicken breasts take in the oven"), Triple("pasta", "fresh", "how long does fresh pasta take"), Triple("corn", null, "how long do I boil corn on the cob"),
                Triple("poached_egg", null, "how long to poach an egg"), Triple("couscous", null, "how long does couscous need"),
            ).pick()
            out += Example("cooking_time", say, listOf(ToolCall(CookingTimeTool.NAME, jsonArgs("food" to food, "style" to style))))
        }
        // A food the table lacks: say so (spoken as written), never pick another food.
        if (random.nextInt(4) == 0) {
            val food = listOf("a turkey", "lasagne", "a pork chop", "lamb", "sausages", "a joint of beef", "duck", "meatballs", "a pizza", "prawns", "tofu", "a cheesecake", "bacon", "a ham").pick()
            out += Example("kitchen_missing", listOf("how long do I cook $food", "how long does $food take", "cooking time for $food", "how long to cook $food").pick(), emptyList(),
                MISSING_FOOD, compact = CompactFormat.ask(MISSING_FOOD))
        }
        return out
    }

    /** Foods for [CookingTimeTool]: the table's key, a style when the words say one, and how people say it. */
    private val cookingFoods: List<Triple<String, String?, String>> = listOf(
        Triple("egg", null, "an egg"), Triple("egg", null, "boiled eggs"), Triple("egg", "soft", "a soft-boiled egg"), Triple("egg", "soft", "a soft boiled egg"),
        Triple("egg", "hard", "a hard-boiled egg"), Triple("egg", "hard", "hard boiled eggs"), Triple("egg", "medium", "a medium boiled egg"), Triple("egg", "soft", "a runny egg"),
        Triple("poached_egg", null, "a poached egg"), Triple("poached_egg", null, "poached eggs"),
        Triple("pasta", null, "pasta"), Triple("pasta", null, "spaghetti"), Triple("pasta", null, "penne"), Triple("pasta", null, "fusilli"), Triple("pasta", null, "macaroni"),
        Triple("pasta", "fresh", "fresh pasta"), Triple("pasta", "dried", "dried pasta"), Triple("pasta", "dried", "dry pasta"),
        Triple("rice", null, "rice"), Triple("rice", "white", "white rice"), Triple("rice", "brown", "brown rice"), Triple("rice", null, "basmati rice"),
        Triple("potatoes", null, "potatoes"), Triple("potatoes", "boiled", "boiled potatoes"), Triple("potatoes", "roast", "roast potatoes"), Triple("potatoes", "baked", "a baked potato"),
        Triple("potatoes", "baked", "a jacket potato"), Triple("potatoes", null, "new potatoes"),
        Triple("broccoli", null, "broccoli"), Triple("broccoli", "steamed", "steamed broccoli"), Triple("carrots", null, "carrots"), Triple("carrots", null, "sliced carrots"),
        Triple("green_beans", null, "green beans"), Triple("green_beans", null, "runner beans"), Triple("peas", null, "frozen peas"), Triple("peas", null, "peas"),
        Triple("corn", null, "corn on the cob"), Triple("corn", null, "sweetcorn"),
        Triple("chicken_breast", null, "a chicken breast"), Triple("chicken_breast", null, "chicken breasts"), Triple("whole_chicken", null, "a whole chicken"), Triple("whole_chicken", null, "a roast chicken"),
        Triple("salmon", null, "salmon"), Triple("salmon", null, "a salmon fillet"), Triple("steak", null, "a steak"), Triple("steak", "rare", "a rare steak"), Triple("steak", "medium", "a medium steak"),
        Triple("steak", "well_done", "a well done steak"), Triple("quinoa", null, "quinoa"), Triple("couscous", null, "couscous"), Triple("porridge", null, "porridge"), Triple("porridge", null, "oats"),
        Triple("lentils", null, "red lentils"), Triple("lentils", null, "lentils"),
    )

    // ---- data v5: food safety ------------------------------------------------------

    /**
     * Data v5: [FoodSafetyTool] (`food_safety`), which no model knows yet. The food is the table's key whatever it is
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
            val candidates = safetyFoods.filter { (key, _) ->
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
            val plural = f.endsWith("s") && !f.endsWith("ss")
            val does = if (plural) "do" else "does"
            val isAre = if (plural) "are" else "is"
            val thatHas = if (plural) "that have" else "that's"
            val itHas = if (plural) "they've" else "it's"
            val itIs = if (plural) "they're" else "it's"
            val cooked = key.startsWith("cooked_") || key in setOf("leftovers", "soup", "casserole", "pizza", "ham")
            val say = when (about) {
                "temperature" -> if (cooked) listOf(
                    "is it safe to reheat $f", "can I reheat $f", "how hot should I reheat $f", "what temperature should I reheat $f to",
                    "how do I reheat $f safely", "can you reheat $f", "what temperature should reheated $f reach", "how hot does reheated $f need to be",
                    "is it ok to warm up $f again", "what's the safe temperature for reheating $f",
                ).pick() else (listOf(
                    "what temperature should $f be cooked to", "what's the safe temperature for $f", "how hot $does $f need to be inside",
                    "what internal temperature should $f reach", "safe internal temperature for $f", "what should the thermometer say for $f",
                    "how do I know when $f $isAre cooked through", "what temperature do I cook $f to", "how hot should $f be in the middle",
                    "what's the minimum temperature for $f", "what temperature makes $f safe to eat", "how do I know $f $isAre safe to eat",
                ) + if (key in setOf("chicken", "pork", "ground_meat", "ground_poultry", "sausages", "turkey")) listOf(
                    "is it safe to eat $f that $isAre a bit pink", "can I eat $f if $itIs still pink", "$isAre pink $f safe", "is it ok if $f $isAre pink in the middle",
                ) else emptyList()).pick()
                "fridge" -> (listOf(
                    "how long $does $f keep in the fridge", "how long $isAre $f good for in the fridge", "how many days $does $f last in the fridge",
                    "how long can I keep $f in the fridge", "how long will $f last in the fridge", "$isAre $f still ok after three days in the fridge",
                    "$isAre $f still good after a week in the fridge", "how long can $f stay in the fridge", "when $does $f go off in the fridge",
                    "how long $isAre $f safe in the fridge", "is it safe to eat $f $thatHas been in the fridge for four days", "how long $does $f last in the refrigerator",
                ) + if (key != "bread" && key != "butter") listOf("how long $does $f keep", "how long $does $f last", "how long $isAre $f good for") else emptyList()).pick()
                "freezer" -> listOf(
                    "how long can I freeze $f", "how long $does $f keep in the freezer", "how long $isAre frozen $f good for", "can I freeze $f",
                    "how long will $f last in the freezer", "$isAre $f still ok after six months in the freezer", "how long can $f stay frozen",
                    "is it safe to eat $f $thatHas been frozen for a year", "how long can I keep $f in the freezer", "is it ok to freeze $f",
                ).pick()
                "left_out" -> listOf(
                    "can I leave $f out overnight", "how long can $f sit out", "is it safe to eat $f left out overnight", "how long can $f be left out of the fridge",
                    "$isAre $f ok after being left out all night", "how long can $f stay at room temperature", "can $f be left out",
                    "$isAre $f safe if $itHas been out for a few hours", "how long can I leave $f on the counter", "$does $f need to go in the fridge straight away",
                ).pick()
                else -> listOf(
                    "food safety tips for $f", "how do I handle $f safely", "food safety advice for $f", "tell me how to keep $f safe",
                    "what do I need to know about $f and food safety", "is there any food safety advice for $f",
                ).pick()
            }
            out += Example("food_safety", say, call(key, about))
        }
        // Everyday wordings, several of which were `chat` until v5.
        if (random.nextInt(3) == 0) {
            val (food, about, say) = listOf(
                Triple("chicken", "temperature", "how do I know when chicken is cooked"), Triple("cooked_rice", "freezer", "can I freeze cooked rice"),
                Triple("cooked_rice", "temperature", "is it safe to reheat rice"), Triple("cooked_rice", "left_out", "is it ok to eat rice that was left out overnight"),
                Triple("chicken", "temperature", "is chicken safe if it's a little pink in the middle"), Triple("pork", "temperature", "can pork be a bit pink"),
                Triple("ground_meat", "temperature", "can I eat a burger medium rare"), Triple("leftovers", "fridge", "how long do leftovers last"),
                Triple("leftovers", "freezer", "how long can I keep leftovers frozen"), Triple("eggs", "fridge", "do eggs go off in the fridge"),
                Triple("milk", "fridge", "how long is milk good for once it's opened"), Triple("ground_meat", "fridge", "I bought mince on Monday, is it still ok in the fridge"),
                Triple("chicken", "freezer", "is chicken that's been in the freezer for a year safe"), Triple("turkey", "temperature", "what temperature should the turkey be when it's done"),
                Triple("soup", "temperature", "how do I reheat soup safely"), Triple("cooked_chicken", "fridge", "how long will a roast chicken keep in the fridge once it's cooked"),
                Triple("hard_boiled_eggs", "fridge", "how long do boiled eggs keep"), Triple("fish", "temperature", "how do I know when fish is cooked"),
                Triple("salmon", "fridge", "fresh salmon, how long in the fridge"), Triple("beef", "temperature", "what temperature is a steak safe at"),
                Triple("casserole", "fridge", "how long will the lasagne keep in the fridge"), Triple("pizza", "left_out", "is pizza left out overnight safe to eat"),
                Triple("stuffing", "temperature", "how hot does the stuffing need to get"), Triple("prawns", "temperature", "how can I tell if prawns are cooked"),
                Triple("mussels", "temperature", "how do I know if mussels are cooked"), Triple("leftovers", "temperature", "how do I reheat leftovers safely"),
                Triple("ground_meat", "freezer", "how long can mince stay in the freezer"), Triple("cooked_rice", "fridge", "is three day old rice ok to eat"),
            ).pick()
            out += Example("food_safety", say, call(food, about))
        }
        // A food the table lacks: say so (spoken as written), never pick another food.
        if (random.nextInt(4) == 0) {
            out += Example("kitchen_missing", listOf(
                "how long does hummus keep in the fridge", "can I freeze cucumber", "how long do strawberries last in the fridge", "what temperature should tofu be cooked to",
                "how long does an opened bottle of wine keep", "how long do bananas last", "can I freeze mayonnaise", "how long does jam keep once opened",
                "how long does orange juice keep in the fridge", "is it safe to eat sushi from yesterday", "how long does cake keep", "can I freeze avocados",
                "how long do apples keep in the fridge", "how long does honey last", "how long does ketchup keep once it's open", "can I freeze lettuce",
            ).pick(), emptyList(), MISSING_SAFETY, compact = CompactFormat.ask(MISSING_SAFETY))
        }
        // Talk about the fridge and freezer that asks for nothing.
        if (random.nextInt(4) == 0) {
            out += Example("kitchen_remark", listOf(
                "the leftovers are in the fridge", "I've frozen the rest of the soup", "the milk's gone off", "the freezer's full again", "I'm defrosting the chicken for tomorrow",
                "the eggs are in the fridge door", "we threw the old rice away", "the meat thermometer's in the drawer", "the fridge is making a funny noise",
                "I've put the leftovers in a tub", "there's a lasagne in the freezer", "I always forget to defrost the mince",
            ).pick(), emptyList(), "Okay.", compact = CompactFormat.NOTHING)
        }
        return out
    }

    /** Foods for [FoodSafetyTool]: the table's key and how people say it. */
    private val safetyFoods: List<Pair<String, List<String>>> = listOf(
        "chicken" to listOf("chicken", "raw chicken", "chicken breasts", "chicken thighs", "chicken wings", "a chicken breast"),
        "whole_chicken" to listOf("a whole chicken", "a whole raw chicken"),
        "turkey" to listOf("turkey", "a turkey", "turkey breast", "the turkey"),
        "duck" to listOf("duck", "duck breast", "a duck", "goose"),
        "ground_poultry" to listOf("chicken mince", "turkey mince", "minced turkey", "ground turkey", "ground chicken", "turkey burgers"),
        "stuffing" to listOf("stuffing", "the stuffing in the turkey", "stuffing inside a chicken"),
        "ground_meat" to listOf("mince", "minced beef", "beef mince", "ground beef", "burgers", "a burger", "meatballs", "pork mince", "lamb mince", "hamburgers"),
        "sausages" to listOf("sausages", "pork sausages", "raw sausages", "a sausage"),
        "game" to listOf("rabbit", "venison"),
        "beef" to listOf("steak", "a steak", "beef", "roast beef", "a beef joint", "a joint of beef", "beef steaks"),
        "lamb" to listOf("lamb", "lamb chops", "a leg of lamb", "lamb steaks"),
        "pork" to listOf("pork", "pork chops", "a pork chop", "pork loin", "roast pork", "a pork joint", "pork tenderloin"),
        "raw_ham" to listOf("gammon", "a gammon joint", "raw ham", "uncooked ham"),
        "ham" to listOf("cooked ham", "sliced ham", "ham", "a cooked ham"),
        "bacon" to listOf("bacon", "a pack of bacon", "opened bacon"),
        "deli_meat" to listOf("deli meat", "sliced turkey from the deli", "lunch meat", "cold cuts", "sliced chicken from the deli"),
        "fish" to listOf("fish", "cod", "haddock", "white fish", "fish fillets", "a cod fillet", "sea bass", "tilapia"),
        "salmon" to listOf("salmon", "a salmon fillet", "tuna steaks", "mackerel", "trout"),
        "prawns" to listOf("prawns", "raw prawns", "shrimp", "king prawns", "scallops", "crab", "lobster"),
        "mussels" to listOf("mussels", "clams", "oysters"),
        "eggs" to listOf("eggs", "an egg", "raw eggs", "fresh eggs"),
        "hard_boiled_eggs" to listOf("hard boiled eggs", "boiled eggs", "a hard-boiled egg"),
        "egg_dishes" to listOf("quiche", "a quiche", "frittata", "an omelette", "egg dishes", "scrambled eggs"),
        "leftovers" to listOf("leftovers", "leftover food", "last night's leftovers", "the leftovers", "takeaway", "a takeaway", "cooked food"),
        "cooked_chicken" to listOf("cooked chicken", "leftover chicken", "roast chicken leftovers", "a rotisserie chicken", "leftover turkey"),
        "cooked_rice" to listOf("cooked rice", "rice", "leftover rice", "fried rice"),
        "cooked_pasta" to listOf("cooked pasta", "leftover pasta", "leftover spaghetti"),
        "cooked_fish" to listOf("cooked fish", "leftover fish", "cooked salmon"),
        "cooked_vegetables" to listOf("cooked vegetables", "cooked veg", "leftover potatoes", "mashed potato", "roast potatoes", "leftover veg"),
        "soup" to listOf("soup", "homemade soup", "stew", "a stew", "leftover soup", "chicken soup"),
        "casserole" to listOf("casserole", "a casserole", "lasagne", "a lasagne", "shepherd's pie", "cottage pie", "a pasta bake"),
        "pizza" to listOf("pizza", "leftover pizza", "pizza slices"),
        "milk" to listOf("milk", "opened milk", "a pint of milk", "an open carton of milk"),
        "butter" to listOf("butter"),
        "hard_cheese" to listOf("cheddar", "cheese", "parmesan", "a block of cheese"),
        "soft_cheese" to listOf("brie", "camembert", "goat's cheese", "soft cheese"),
        "yogurt" to listOf("yogurt", "yoghurt", "an opened yogurt"),
        "bread" to listOf("bread", "a loaf of bread", "sliced bread"),
    )

    private val MISSING_SAFETY = "I don't have food safety advice for that. I know meat, poultry, fish, eggs, leftovers, dairy and bread."

    /**
     * General questions go to `chat` (in the app, the Wikipedia lookup), including ones that use a tool's words
     * ("how long is a marathon", "what's 20 pounds in euros", "how do LED bulbs work") and recipes.
     */
    private fun generalQuestions(): List<Example> {
        val out = ArrayList<Example>()
        out += Example("general", GENERAL.pick(), emptyList(), "Let me look that up.", compact = CompactFormat.CHAT)
        if (random.nextBoolean()) out += Example("general", GENERAL_TOOL_WORDS.pick(), emptyList(), "Let me look that up.", compact = CompactFormat.CHAT)
        if (random.nextBoolean()) out += Example("recipe", listOf(
            "how do I make pancakes", "what can I make with chicken and rice", "how do you make a white sauce", "give me a recipe for banana bread",
            "what goes well with salmon", "how do I make gravy", "what's in a carbonara", "how do you make scrambled eggs fluffy",
            "what's a good vegetarian dinner", "how do I make a sponge cake", "what spices go in a curry", "how do I make pizza dough",
            "what can I use instead of eggs in baking", "how do I stop pasta sticking", "what's the difference between baking soda and baking powder",
            "how do you make shortbread", "what wine goes with steak",
        ).pick(), emptyList(), "Let me look that up.", compact = CompactFormat.CHAT)
        return out
    }

    private val GENERAL = listOf(
        "who invented the telephone", "what's the capital of Australia", "how deep is the Pacific Ocean", "what causes thunder", "why is the sky blue",
        "how many bones are in the human body", "who discovered penicillin", "what's the largest animal in the world", "how do bees make honey",
        "who wrote Pride and Prejudice", "what year did the Titanic sink", "how far is Mars from Earth", "who was Cleopatra", "what is the Pythagorean theorem",
        "how many countries are in Europe", "when was the Eiffel Tower built", "how tall is Mount Kilimanjaro", "what's the population of Japan",
        "who painted the Mona Lisa", "what is a black hole", "how do vaccines work", "when did the Second World War end", "what's the smallest country in the world",
        "how many strings does a violin have", "who was the first woman to win a Nobel prize", "what language is spoken in Argentina", "what is the speed of sound",
        "how old is the universe", "who built Stonehenge", "what is DNA", "where do penguins live", "what's the longest river in the world", "why do cats purr",
        "what is the hottest planet", "how many hearts does an octopus have", "who composed the Moonlight Sonata", "what is inflation", "how does a rainbow form",
        "what's the biggest desert", "who invented the bicycle", "what is the tallest building in the world", "why do leaves change colour", "what is a leap year",
        "how many teeth does an adult have", "who was Albert Einstein", "what is the currency of Japan", "how do airplanes fly", "what's a haiku",
    )

    /** General questions that use words of the home's tools; still `chat`, never a tool. */
    private val GENERAL_TOOL_WORDS = listOf(
        "who invented the light bulb", "how do LED bulbs work", "how does a dimmer switch work", "what's the difference between LED and halogen bulbs",
        "how many lumens is a sixty watt bulb", "when was television invented", "who invented the alarm clock", "how long is a marathon", "how long do cats live",
        "how long does it take to fly to New York", "how long is the Great Wall of China", "what's 20 pounds in euros", "how much is 50 pounds in dollars",
        "how many miles is ten kilometres", "how many feet in a metre", "what's the weather like on Mars", "why does it rain so much in Scotland",
        "how many calories are in an egg", "how much protein is in chicken", "is rice gluten free", "where does pasta come from", "how many cups of coffee a day is too many",
        "how many grams of sugar a day is healthy", "how heavy is an elephant", "what time zone is Tokyo in", "how many time zones are there",
        "what is a scene in a play", "who owns YouTube", "what is Netflix", "how do I set an alarm on an iphone", "how do I turn off the timer on my oven",
        "what's a good reminder app", "how do I make a to do list app", "what is a light year", "how hot is the sun", "what temperature does water boil at",
        "how cold is the north pole", "what's the record temperature in London", "how many degrees is a right angle", "who was the first person to cook pasta",
        "how long did the Hundred Years War last", "when were smart speakers invented", "what does a sous chef do", "how many tablespoons of coffee per cup is best",
    )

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
            Example("thanks", say, emptyList(), "You're welcome.", history = history, compact = CompactFormat.REPLY)
        fun thanks(): String {
            val core = THANKS.pick()
            return when (random.nextInt(6)) {
                0 -> "${ACK_OPENERS.pick()}, $core"
                1 -> "$core, ${ACK_CLOSERS.pick()}"
                else -> core
            }
        }
        out += reply(thanks())
        // After something the assistant did or said.
        val earlier = buildList {
            lights.randomOrNull(random)?.let { l -> add(LlmExchange("turn on the ${lc(l.name)}", "${l.name} on.")); add(LlmExchange("dim the ${lc(l.name)}", "${l.name} dimmed.")) }
            rooms.randomOrNull(random)?.let { r -> add(LlmExchange("${lc(r)} lights off", "$r off.")) }
            if (hasTv) { add(LlmExchange("pause the tv", "Paused.")); add(LlmExchange("turn the volume down", "Volume down.")) }
            add(LlmExchange("set a timer for ten minutes", "Timer set for 10 minutes."))
            add(LlmExchange("what time is it", "It's 6:25 PM."))
            add(LlmExchange("add milk to the shopping list", "Added milk to your shopping list."))
            add(LlmExchange("how long do I boil an egg", "About 9 minutes for a medium egg."))
            add(LlmExchange("200 C in fahrenheit", "200 degrees Celsius is about 392 degrees Fahrenheit."))
            add(LlmExchange("what's the weather like", "It's 12 degrees and cloudy."))
            add(LlmExchange("wake me at 7", "Alarm set for 7:00 tomorrow."))
            add(LlmExchange("remind me to call mum at 6", "I'll remind you to call mum at 6:00 PM."))
        }
        if (random.nextInt(4) < 3) out += reply(thanks(), listOf(earlier.pick()))
        // "No thanks" turns something down: nothing to do.
        if (random.nextInt(4) == 0) out += Example(
            "dismiss", listOf("no thanks", "no thank you", "no, thanks", "nothing else, thanks", "I'm fine, thanks", "no I'm good thanks", "not right now, thanks", "no thanks, I'm fine").pick(),
            emptyList(), "Okay.", compact = CompactFormat.NOTHING,
        )
        // Thanks, then a request: the request.
        if (random.nextInt(3) == 0) {
            val opener = listOf("thanks", "thank you", "cheers", "great, thanks", "lovely", "perfect, thanks", "ta").pick()
            val (calls, rest) = when (random.nextInt(4)) {
                0 -> rooms.randomOrNull(random)?.let { r -> listOf(lights(mapOf("target" to r, "action" to "off"))) to listOf("now turn off the ${lc(r)}", "and the ${lc(r)} off too", "can you switch off the ${lc(r)} as well").pick() }
                1 -> listOf(ToolCall(TimerTool.NAME, jsonArgs("action" to "start", "seconds" to 300))) to listOf("now set a timer for five minutes", "and a five minute timer please").pick()
                2 -> listOf(ToolCall(WeatherTool.NAME, jsonArgs("day" to "tomorrow"))) to listOf("what's the weather tomorrow", "and is it going to rain tomorrow").pick()
                else -> listOf(ToolCall(ListTool.NAME, jsonArgs("action" to "add", "items" to "bread"))) to listOf("can you add bread to the list too", "put bread on the shopping list as well").pick()
            } ?: (listOf(ToolCall(TimeTool.NAME, jsonArgs("what" to "time"))) to "what's the time")
            out += Example("thanks_request", "$opener, $rest", calls)
        }
        return out
    }

    private val THANKS = listOf(
        "thanks", "thank you", "cheers", "ta", "thanks a lot", "thank you very much", "thanks very much", "thank you so much", "thanks so much",
        "many thanks", "much appreciated", "cheers for that", "thanks for that", "thank you for that", "thanks a bunch", "cheers mate", "ta very much",
        "great, thanks", "great thanks", "lovely, thank you", "lovely, thanks", "perfect, thanks", "perfect, thank you", "brilliant, thanks",
        "awesome, thanks", "nice one", "nice one, thanks", "that's great, thanks", "that's lovely, thank you", "that's perfect", "that's brilliant",
        "perfect", "lovely", "great", "brilliant", "excellent", "fantastic, thank you", "super, thanks", "great stuff, thanks", "good stuff",
        "ok thanks", "okay, thank you", "alright, cheers", "thanks, that's all", "thanks, that's everything", "that's all, thanks",
        "that'll do, thanks", "that's great", "thanks, that's perfect", "wonderful, thank you", "appreciate it", "I appreciate it, thanks",
        "thank you kindly", "you're a star", "good job, thanks", "well done", "nicely done", "thanks, you're a star", "spot on, thanks",
    )
    private val ACK_OPENERS = listOf("oh", "ok", "okay", "right", "great", "lovely", "ah", "perfect", "brilliant", "yes")
    private val ACK_CLOSERS = listOf("that's all", "that's great", "that's perfect", "that's everything", "that'll do", "very kind", "much appreciated")

    private val MISSING_INGREDIENT = "I only know what a cup weighs for flour, sugar, butter, rice and milk."
    private val MISSING_FOOD = "I don't have a cooking time for that. I know eggs, pasta, rice, potatoes, vegetables, chicken, salmon, steak and grains."

    // ---- end of data v3 --------------------------------------------------------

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

        // The same tools, in the same order, as the evaluation's (assistant/.../eval/EvalRunner.kt), then the kitchen
        // tools as the app adds them (AppGraph); the evaluation has none of those, and none of its cases needs them.
        val tools = ToolRegistry(
            listOf(
                LightsTool(home), SceneTool(home), TvTool(home), TvAppTool(home), StatusTool(home), TimerTool(TimerManager(scope)),
                // 12-hour, as the data was made before the Clock setting (core/ClockFormat.kt); the tablet says what Settings chose.
                TimeTool({ ClockFormat(ClockStyle.H12) }) { LocalDateTime.of(2026, 3, 14, 18, 25) },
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
