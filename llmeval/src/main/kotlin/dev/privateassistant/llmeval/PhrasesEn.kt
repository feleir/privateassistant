package dev.privateassistant.llmeval

import dev.privateassistant.assistant.CompactFormat
import dev.privateassistant.assistant.LlmExchange
import dev.privateassistant.core.Device
import dev.privateassistant.core.ListTool
import dev.privateassistant.core.NewsTool
import dev.privateassistant.core.StatusTool
import dev.privateassistant.core.TimeTool
import dev.privateassistant.core.TimerTool
import dev.privateassistant.core.ToolCall
import dev.privateassistant.core.WeatherTool
import dev.privateassistant.core.jsonArgs

/**
 * The English phrase set of [TrainingData]: every name, wording and spoken answer of the generated data, in the
 * order the generator draws them (docs/I18N-PLAN.md, phase 0.7). The generator decides what is asked and what the
 * model should do; this file says how an English speaker asks it. Each member is documented in [Phrases].
 *
 * The data is byte-identical to the generator's before the split for the same seed: a list here is built the way it
 * was built there, so every random draw (a [pick], a [lc] inside a list) comes in the same order. Changing a list here
 * changes the data, as it did before.
 */
class PhrasesEn(draw: Draw) : Phrases(draw) {

    // ---- names --------------------------------------------------------------

    override val roomPool = listOf(
        "Kitchen", "Living Room", "Lounge", "Dining Room", "Bedroom", "Master Bedroom", "Guest Room", "Kids Room", "Nursery",
        "Office", "Study", "Hall", "Hallway", "Landing", "Bathroom", "Ensuite", "Utility", "Laundry", "Porch", "Conservatory",
        "Playroom", "Den", "Library", "Attic", "Basement", "Cellar", "Garage", "Workshop", "Patio", "Garden", "Balcony",
        "Front Room", "Back Room", "Family Room", "Music Room", "Gym", "Pantry", "Sun Room", "Loft", "Annex", "Stairs",
        "Emma's Room", "Leo's Room", "Mia's Bedroom", "Guest Suite", "Hobby Room", "Sewing Room", "Games Room", "Cinema Room",
    )
    override val lightHeads = listOf(
        "Ceiling", "Pendant", "Spots", "Downlights", "Lamp", "Floor Lamp", "Table Lamp", "Desk Lamp", "Strip", "LED Strip",
        "Wall Light", "Sconce", "Chandelier", "Lantern", "Uplight", "Spotlight", "Bulb", "Globe", "Track Lights", "Cove Lights",
        "Mirror Light", "Bedside Lamp", "Reading Light", "Plinth Lights", "Night Light", "Shelf Light", "Arc Lamp", "Cabinet Lights",
    )
    override val lightPrefixes = listOf("", "", "Big", "Small", "Left", "Right", "Corner", "Window", "Island", "Bar", "Piano", "Sofa", "Bookcase", "Stair", "Bay", "Hob", "Sink", "Vanity", "Bunk")
    override val groupNames = listOf("Downstairs", "Upstairs", "Ground Floor", "First Floor", "Outside", "Garden Lights", "Ambient", "Accent Lights", "Main Lights", "Evening Lights", "Front of House", "Back of House", "Kids Lights", "Living Areas")
    override val sceneNames = listOf(
        "Movie Time", "Cinema", "Dinner Party", "Breakfast Time", "Bedtime", "Wake Up", "Romantic", "Reading", "Focus", "Party",
        "Cosy Evening", "Chill", "Good Night", "Morning", "Homework", "Gaming", "Sunset", "Bright", "Nightlight", "Away", "Concentrate", "Energise",
    )
    override val apps = listOf(
        "Netflix", "YouTube", "Prime Video", "Disney Plus", "Spotify", "Plex", "Kodi", "BBC iPlayer", "Apple TV", "Twitch", "ITVX", "Paramount Plus",
        "Crunchyroll", "Hulu", "Peacock", "Channel 4", "My5", "Pluto TV", "Tubi", "Vimeo", "YouTube Music", "Amazon Music", "Deezer", "Tidal",
        "Apple Music", "Jellyfin", "Emby", "VLC", "Mubi", "BritBox", "Rakuten TV", "Sky Go", "Discovery Plus", "DAZN", "Red Bull TV", "TED",
        "YouTube Kids", "Steam Link", "Moonlight", "Xbox Cloud Gaming", "Plex Music", "SoundCloud", "Curiosity Stream", "Shudder", "Viki",
    )
    override val cities = listOf("London", "Berlin", "Madrid", "Rome", "New York", "Tokyo", "Dublin", "Edinburgh", "Lisbon", "Oslo", "Vienna", "Chicago", "Sydney", "Toronto", "Prague", "Athens", "Manchester", "Bristol", "Leeds", "Cardiff")
    override val timerLabels = listOf("pasta", "rice", "pizza", "tea", "laundry", "cake", "bread", "potatoes", "nap", "homework", "workout", "chicken")
    override val builtInRoutines = listOf("Goodnight", "Good morning", "Lights at sunset", "Wake-up light")
    override val ownRoutines = listOf("Leaving Home", "Coming Home", "School Run", "Bath Time", "Story Time", "Lazy Sunday", "Date Night", "Workout", "Holiday Mode", "Quiet Time", "Tidy Up", "Lunch Break")
    override val nightRoutine = "Goodnight"
    override val morningRoutine = "Good morning"
    override val reserved = setOf("kitchen island", "kitchen ceiling", "floor lamp", "sofa spots", "dining pendant", "bedside lamp", "wardrobe", "movie night", "dinner", "relax")
    override val tvGroupNames = listOf("TV", "TV", "TV", "Telly")
    override fun tvLightName(group: String, i: Int) = "$group Light $i"
    override fun roomLightName(room: String, head: String) = "$room $head"
    override fun lightName(prefix: String, head: String) = listOf(prefix, head).filter { it.isNotEmpty() }.joinToString(" ")
    override fun isNamedAfterRoom(name: String, room: String) = name.startsWith("$room ")
    override fun head(name: String) = name.substringAfterLast(' ')
    override fun modifier(name: String) = name.substringBefore(' ')

    private val numberWords = mapOf(10 to "ten", 20 to "twenty", 25 to "twenty five", 30 to "thirty", 40 to "forty", 50 to "fifty", 60 to "sixty", 70 to "seventy", 75 to "seventy five", 80 to "eighty", 90 to "ninety", 100 to "a hundred")

    override fun percent(n: Int) = when (random.nextInt(4)) {
        0 -> numberWords[n]?.let { "$it percent" } ?: "$n percent"
        1 -> "$n%"
        else -> "$n percent"
    }

    override fun minutes(m: Int) = if (random.nextBoolean()) "$m minutes" else "${numberWords[m] ?: m} minutes"

    // ---- spoken answers -----------------------------------------------------

    override val okay = "Okay."
    override val leaveIt = "Okay, I'll leave it."
    override val leaveThem = "Okay, I'll leave them."
    override val lookUp = "Let me look that up."
    override val welcome = "You're welcome."
    override val didntCatch = "Sorry, I didn't catch that."
    override val whichLight = "Which light do you mean?"
    override val whichLights = "Which lights do you mean?"
    override val whichRoom = "Which room do you mean?"
    override val whichScene = "Which scene do you mean?"
    override val whichApp = "Which app do you mean?"
    override val whichOneVague = "Which one do you mean?"
    override val nothingToUndo = "There's nothing I can undo."
    override val noTvAnswer = "There's no TV set up, so I can't do that."
    override val goodNight = "Good night!"
    override val goodMorning = "Good morning!"
    override fun whichOne(names: List<String>) = "Which one: " + names.joinToString(" or ") { "the $it" } + "?"
    override fun cannotControl(thing: String) = "I can't control the $thing. I can do the lights, scenes, the TV, timers, the time, the weather and the news."
    override fun sorry(message: String) = "Sorry, " + message.replaceFirstChar { it.lowercase() }

    // ---- lights ---------------------------------------------------------------

    override fun roomTarget(room: String) = listOf("the ${lc(room)}", "the ${lc(room)} lights", "${lc(room)}", "the lights in the ${lc(room)}")

    override fun lightTarget(name: String): List<String> {
        val plain = Regex("(?i)(light|lights|lamp|spots|bulb|globe|strip|sconce|chandelier|lantern|downlights|uplight|spotlight)$").containsMatchIn(name)
        return listOf("the ${lc(name)}", lc(name)) + if (plain) emptyList() else listOf("the ${lc(name)} light")
    }

    override fun groupTarget(group: String) =
        if (group.endsWith("Lights")) listOf("the ${lc(group)}", lc(group)) else listOf("the ${lc(group)}", "${lc(group)} lights", "the ${lc(group)} lights")

    override fun turnOn(said: String) = listOf(
        "switch on $said", "$said on please", "could you put $said on", "can I have $said on", "turn $said on", "get $said on for me", "please turn on $said",
        "$said on", "power up $said", "light up $said", "flick $said on", "pop $said on", "bring $said on", "I need $said on", "would you mind turning on $said",
        "go ahead and switch on $said", "$said, on please", "put on $said", "switch $said on for me", "let's have $said on", "can we have $said on",
        "$said on now", "on with $said", "throw $said on", "could you light $said", "turn on $said for me please", "I'd like $said switched on",
        "can you get $said on", "$said needs to be on", "make $said come on", "hit $said",
    )

    override fun turnOff(said: String) = listOf(
        "switch off $said", "$said off please", "kill $said", "could you turn $said off", "shut off $said", "power down $said", "please switch $said off",
        "can you turn off $said", "$said, off", "flick $said off", "pop $said off", "shut $said off", "cut $said", "turn off $said please",
        "would you turn $said off", "$said can go off", "put $said off", "switch $said off for me", "get $said off", "$said off now", "turn $said off now",
        "lose $said", "can we have $said off", "I'd like $said switched off", "off with $said", "make $said go off", "knock $said off",
        "$said needs to be off", "could you shut $said off for me",
    )

    override fun roomOn(r: String) = listOf("lights on in the $r", "some light in the $r please", "light up the $r", "the $r lights on please", "can I get some light in the $r", "get the $r lit")
    override fun roomOff(r: String) = listOf("lights out in the $r", "nothing on in the $r please", "darken the $r completely", "all off in the $r", "switch everything off in the $r", "make the $r dark", "no lights in the $r please")

    override val allOn = listOf("all the lights on", "switch every light on", "turn the whole house on", "every light on please", "light up the whole place", "turn every lamp on", "switch on all of the lights", "all lights on please")
    override val allOff = listOf(
        "switch every light off", "all lights off", "lights off everywhere", "turn off every light in the house", "we're heading out, turn all the lights off",
        "night night, all the lights off please", "kill all the lights", "every single light off", "switch off all lights", "shut all the lights off",
        "lights off throughout the house", "all of the lights off please", "turn off the lot", "every lamp off please", "the whole house off please",
    )
    override val allLevels = listOf(100 to "all the lights to full", 50 to "every light at half", 30 to "all lights to 30 percent", 20 to "dim every light to 20 percent", 100 to "everything as bright as it goes")

    override fun setLevel(said: String, text: String) = listOf(
        "$said to $text", "brightness $text for $said", "can you put $said at $text", "set $said brightness to $text", "$said $text please", "change $said to $text",
        "I'd like $said at $text", "$said at $text", "put $said on $text", "$said to $text brightness", "make $said $text", "turn $said to $text",
        "adjust $said to $text", "dim $said to $text", "bring $said down to $text", "bring $said up to $text", "brighten $said to $text",
        "$text on $said", "could you set $said at $text", "take $said to $text", "$said, $text", "set the brightness of $said to $text",
    )

    override fun levelWords(said: String) = listOf(
        50 to "$said at half brightness", 100 to "$said as bright as it goes", 100 to "max brightness on $said", 50 to "half brightness for $said",
        10 to "$said really low please", 100 to "full power on $said", 100 to "$said at full", 100 to "$said all the way up", 25 to "$said at a quarter",
        75 to "three quarters on $said", 50 to "halfway for $said", 100 to "crank $said right up", 5 to "$said as low as it goes", 50 to "$said to half",
    )

    override fun brighter(said: String) = listOf(
        25 to "brighten up $said", 10 to "$said slightly brighter", 25 to "turn $said up", 10 to "bump $said up a touch", 25 to "brighten $said",
        25 to "make $said brighter", 25 to "$said brighter please", 25 to "can you brighten $said", 25 to "more light from $said", 25 to "raise $said",
        25 to "boost $said", 25 to "$said isn't bright enough", 25 to "turn the brightness up on $said", 25 to "lighten $said", 25 to "$said needs to be brighter",
        25 to "bring $said up", 10 to "$said a little brighter", 10 to "brighten $said slightly", 10 to "a touch more on $said", 25 to "increase $said",
        25 to "$said up a notch", 25 to "give $said a bit more", 25 to "pump $said up", 10 to "just a smidge brighter on $said",
    )

    override fun dimmer(said: String) = listOf(
        -25 to "turn $said down", -10 to "$said a touch dimmer", -25 to "tone down $said", -25 to "lower $said", -25 to "$said is too harsh, bring it down",
        -10 to "drop $said a little", -25 to "dim $said", -25 to "dim $said please", -25 to "could you dim $said", -25 to "dim down $said", -25 to "dim $said down",
        -25 to "make $said dimmer", -25 to "$said dimmer please", -25 to "$said darker", -25 to "make $said darker", -25 to "darken $said a bit", -25 to "soften $said",
        -25 to "$said needs to be dimmer", -25 to "lower the brightness of $said", -25 to "reduce $said", -25 to "turn the brightness down on $said",
        -25 to "take $said down a notch", -25 to "less light from $said", -25 to "bring $said down", -25 to "tone $said down", -10 to "dim $said slightly",
        -10 to "$said just a little dimmer", -10 to "a tiny bit darker on $said", -10 to "dim $said a touch", -25 to "can you dim $said for me",
        -25 to "dim $said a bit", -25 to "knock $said down a bit", -25 to "$said down please", -25 to "go dimmer on $said", -25 to "turn down $said",
    )

    override fun whiteTones(n: String) = listOf(
        "warm" to "warm white on the $n", "cool" to "make the $n a cool white", "daylight" to "$n to daylight please",
        "neutral" to "neutral white for the $n", "warm" to "a warmer tone on the $n", "cool" to "the $n is too yellow, make it cooler",
        "warm" to "warmer light on the $n", "warm" to "make the $n cosier", "warm" to "a softer white for the $n", "warm" to "the $n is too blue",
        "cool" to "whiter light on the $n", "daylight" to "make the $n look like daylight", "cool" to "crisp white on the $n", "neutral" to "the $n to a natural white",
        "cool" to "the $n is too orange", "warm" to "set the $n to warm white", "cool" to "cooler light from the $n please", "daylight" to "daylight white on the $n",
        "warm" to "can the $n be a warm colour", "neutral" to "plain white on the $n",
    )

    override fun kelvin(n: String, k: Int) = listOf("set the $n to $k kelvin", "$n at $k kelvin", "colour temperature $k on the $n", "make the $n $k k")

    override fun roomWhite(room: String) = listOf("warm" to "warmer light in the ${lc(room)}", "warm" to "warm white lights in the ${lc(room)}", "cool" to "cool white light in the ${lc(room)} please", "daylight" to "daylight lighting in the ${lc(room)}")

    override val colours = listOf("red", "green", "blue", "purple", "orange", "pink", "yellow", "cyan", "teal", "magenta")

    override fun colour(n: String, c: String) = listOf(
        "turn the $n $c", "$n in $c please", "can the $n go $c", "change the $n colour to $c", "make the $n $c", "$n $c please", "set the $n to $c",
        "I want the $n in $c", "$c on the $n", "switch the $n to $c", "colour the $n $c", "give the $n a $c glow", "can you make the $n $c",
    )

    override fun twoRooms(a: String, b: String, word: String) = listOf(
        "turn the ${lc(a)} and the ${lc(b)} $word", "${lc(a)} and ${lc(b)} lights $word", "switch $word the ${lc(a)} and ${lc(b)}",
        "${lc(a)} and ${lc(b)} $word please", "both the ${lc(a)} and the ${lc(b)} $word", "can you put the ${lc(a)} and ${lc(b)} $word",
    )

    override fun twoRoomsMixed(a: String, b: String, word: String, other: String) =
        listOf("${lc(a)} $word and ${lc(b)} $other", "turn the ${lc(a)} $word and the ${lc(b)} $other", "switch the ${lc(a)} $word, and the ${lc(b)} $other please")

    override fun indirect(r: String): List<Pair<Map<String, Any>, String>> = listOf(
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
    )

    override fun here(): List<Pair<Map<String, Any>, String>> = listOf(
        mapOf("action" to "on") to listOf("lights on", "switch the lights on", "turn the light on in here", "light in here please", "can I have the light on in here", "it's dark in here", "I can't see in here").pick(),
        mapOf("action" to "off") to listOf("lights off", "turn the lights off in here", "switch the light off", "light off in here please", "I'm leaving this room, lights off").pick(),
        mapOf("brightness_change" to -25) to listOf("it's too bright in here", "dim it in here", "dimmer in here please", "the light in here is too harsh").pick(),
        mapOf("brightness_change" to 25) to listOf("it's gloomy in here", "brighter in here please", "more light in here", "it's a bit dim in here").pick(),
    )

    override fun scene(n: String) = listOf(
        "start the $n scene", "$n mode please", "switch to $n", "set the lights for $n", "run $n", "could you put on the $n scene", "time for $n",
        "activate $n", "$n scene please", "put on $n", "go to $n", "change to $n", "start $n", "let's do $n", "$n lighting please", "can we have $n",
        "give me $n", "use the $n scene", "turn on the $n scene", "switch the lights to $n", "I'd like $n", "set up $n", "the $n scene",
        "put the $n lights on", "set the mood for $n", "change the lights to $n", "can you do the $n scene", "$n please",
    )

    // ---- TV -------------------------------------------------------------------

    override val tvCommands = listOf(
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
    )

    override val noTv = listOf("pause the tv", "turn the telly on", "tv volume up", "open netflix on the tv", "mute the television", "switch the tv off")

    override fun openApp(a: String) = listOf(
        "open $a on the tv", "open $a", "start $a", "launch $a", "put $a on the telly", "put $a on", "I want to watch $a", "switch the tv to $a",
        "$a on the tv please", "can you open $a", "go to $a", "fire up $a", "let's watch something on $a", "bring up $a on the television",
        "$a please", "could you put $a on for the kids", "load $a", "open up $a for me", "can we get $a on", "switch over to $a", "I fancy some $a",
        "start up $a on the telly", "take me to $a", "get $a going", "pull up $a", "change the tv over to $a", "jump into $a", "$a on the big screen",
        "open the $a app", "start the $a app on the tv", "let's have $a on", "I'd like $a on the tv",
    )

    override fun missingApp(app: String) = listOf("open ${lc(app)}", "put ${lc(app)} on the tv", "start ${lc(app)} on the telly", "launch ${lc(app)}", "can you open ${lc(app)}", "I want to watch ${lc(app)}", "fire up ${lc(app)}")
    override fun appNotOnTv(app: String) = "${app} isn't on the TV."
    override fun askMissingApp(app: String) = "I don't see $app on the TV. Which app do you mean?"

    override fun appMention(a: String) = listOf(
        "I watched $a all weekend", "$a has a new series out", "my friend recommended a show on $a", "we should cancel $a", "is $a worth paying for",
        "the kids were on $a until late", "$a put their prices up again", "I don't like the new $a menu", "$a was down last night",
        "I forgot my $a password", "there's nothing good on $a any more",
    )

    // ---- timers and information ---------------------------------------------

    override val timers = listOf(
        60 to "start a one minute timer", 120 to "two minute timer", 180 to "countdown three minutes", 240 to "timer four minutes",
        420 to "seven minute timer please", 900 to "fifteen minutes on the clock", 1200 to "start a 20 minute timer", 1800 to "half an hour timer",
        2700 to "time 45 minutes", 3600 to "a one hour timer", 7200 to "two hour countdown", 30 to "thirty second timer", 90 to "timer for ninety seconds",
        480 to "count down 8 minutes", 720 to "twelve minute timer",
        150 to "timer for two and a half minutes", 90 to "a minute and a half timer", 330 to "five and a half minute timer", 4500 to "timer for an hour and a quarter",
        600 to "give me a ten minute timer", 300 to "time me for five minutes", 1500 to "I need a timer for 25 minutes", 360 to "put the timer on for six minutes",
        45 to "45 second countdown", 2400 to "set the timer to forty minutes", 5400 to "an hour and a half on the timer", 210 to "three and a half minutes on the timer",
        660 to "eleven minutes timer please", 3000 to "50 minute countdown please", 100 to "timer for one minute forty", 75 to "a minute fifteen timer",
        1080 to "eighteen minutes, start a timer", 840 to "fourteen minute timer", 20 to "twenty second timer", 10800 to "three hour timer",
    )

    override fun labelTimer(m: Int, label: String) = listOf(
        "$m minute $label timer", "$m minutes for the $label", "timer for the $label, $m minutes", "set a $label timer for $m minutes",
        "the $label needs $m minutes, set a timer", "start a $m minute timer for the $label", "$label timer, $m minutes",
    )

    override val cancelTimer = listOf(
        "stop the timer", "kill the timer", "never mind the timer, cancel it", "cancel my timer", "stop the countdown", "turn the timer off", "get rid of the timer",
        "scrap the timer", "I don't need the timer any more, cancel it",
    )

    override val timerStatus = listOf(
        "how long is left on the timer", "how much time is left", "is the timer still going", "how's the timer doing", "check the timer",
        "time remaining on the timer?", "when will the timer go off", "how many minutes are left", "what's the timer at",
    )

    override fun info(): List<Pair<ToolCall, String>> = listOf(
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
    )

    override fun lightStatus(l: String) = listOf(
        "is the $l on", "did I leave the $l on", "is the $l still on", "is the $l switched on", "have I left the $l on", "check the $l for me",
        "what's the $l doing", "is the $l lit", "tell me if the $l is on",
        "why is the $l on", "who left the $l on", "how long has the $l been on", "is the $l on or off", "is the $l still lit",
    )

    // ---- nothing to do ---------------------------------------------------------

    override val knowledge = listOf(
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

    override val chat = listOf(
        "how are you today" to "I'm fine, thanks. How can I help?",
        "what's your name" to "I'm your home assistant.", "who made you" to "I'm a private home assistant running on this tablet.",
        "can you hear me" to "Yes, I can hear you.", "hello" to "Hello! What can I do for you?",
        "tell me a joke" to "Why did the bulb fail its exam? It wasn't very bright.", "what can you do" to "I can do the lights, the TV, timers, alarms, reminders and lists.",
        "I'm bored" to "How about a film or a walk?", "are you listening" to "Yes, I'm here.", "I had a long day" to "Sorry to hear that. Time to relax.",
    )
    override val morningChat = "good morning" to "Good morning!"

    override val dismiss = listOf("never mind", "forget it", "I wasn't talking to you", "sorry, not you", "cancel that, nothing", "nothing, sorry", "oh, ignore me", "wrong button, nothing", "don't worry about it", "scratch that")

    override fun missingRoom(missing: String) = listOf(
        "turn on the ${lc(missing)} lights", "switch off the ${lc(missing)}", "dim the ${lc(missing)}", "set the ${lc(missing)} to 30 percent",
        "lights on in the ${lc(missing)} please", "can you brighten the ${lc(missing)}", "${lc(missing)} lights to half please", "kill the lights in the ${lc(missing)}", "it's dark in the ${lc(missing)}", "make the ${lc(missing)} dimmer", "the ${lc(missing)} lights off please",
    )
    override fun noLightsIn(missing: String) = "There are no lights in the ${missing.lowercase()} that I know of."
    override fun askMissingRoom(missing: String) = "I don't know any lights in the ${missing.lowercase()}. Which room do you mean?"

    override val unsupported = listOf(
        "heating" to "turn up the heating", "dishwasher" to "start the dishwasher", "blinds" to "close the blinds", "kettle" to "put the kettle on",
        "washing machine" to "start the washing machine", "back door" to "lock the back door", "garage door" to "open the garage door", "vacuum" to "start the vacuum",
        "thermostat" to "set the thermostat to 21 degrees", "air conditioning" to "switch on the air conditioning", "doorbell" to "who rang the doorbell", "sprinklers" to "turn on the sprinklers",
    )

    override fun dont(said: String) = listOf("don't turn off $said", "leave $said as it is", "no, keep $said the way it is", "I'll do $said myself, thanks", "don't touch $said")

    override val noContext = listOf(
        "switch that off", "make it warmer", "set it to 20 percent", "turn that one up", "do the same again", "and that one too", "a bit brighter",
        "dimmer please", "make it brighter", "bit darker", "that one off", "now make it red", "a bit more", "less, please", "switch them on",
        "the other one", "turn the other one off", "and them too", "do them as well", "switch it back on", "turn them down", "that one, brighter",
    )

    override val undoNothing = listOf("undo that", "put it back how it was", "change it back", "revert that", "reverse that")

    override val genericHeads = setOf("lights", "light")

    override fun ambiguousHead(head: String) = listOf(
        "turn on the $head", "switch the $head off", "dim the $head", "could you switch on the $head for me", "I'd like the $head on",
        "can I get the $head off now", "make the $head a bit brighter", "the $head, turn it off please", "put the $head on to 30 percent",
        "I want the $head warmer", "can you sort out the $head, switch it on",
    )

    override val ignoredAudio = listOf("um", "uh huh", "hmm", "blah blah", "the the", "ok so", "yeah")

    // ---- follow-ups -------------------------------------------------------------

    override fun lightEarlier(l: String) = listOf(
        LlmExchange("switch on the ${lc(l)}", "$l on."), LlmExchange("turn the ${lc(l)} on", "$l on."), LlmExchange("${lc(l)} to 60 percent", "$l at 60 percent."),
    )

    override fun followups(): MutableList<Pair<Map<String, Any>, String>> = mutableListOf(
        mapOf("action" to "off") to listOf("actually, off again", "now switch it off", "ok turn it off again", "turn it off", "off again please", "and now off", "switch it off now").pick(),
        mapOf("brightness_change" to 25) to listOf("bit brighter", "more", "a little more light", "brighter", "brighter still", "turn it up", "up a bit more", "more please", "can it be brighter").pick(),
        mapOf("brightness_change" to -25) to listOf("too bright, lower it", "a bit less", "dimmer", "dim it", "darker", "too much, bring it down", "that's too bright", "tone it down", "less bright please", "dim it a bit").pick(),
        mapOf("brightness" to 50) to listOf("set it to half", "make it fifty percent", "half will do", "put it at half").pick(),
        mapOf("brightness" to 100) to listOf("all the way up", "full brightness on it", "max it out").pick(),
    )

    override fun followupWhite(): Pair<Map<String, Any>, String> =
        listOf("warm" to "make it warmer", "warm" to "warmer", "cool" to "cooler please", "cool" to "a whiter light").pick().let { (w, say) -> mapOf("white" to w) to say }

    override fun followupColour(): Pair<Map<String, Any>, String> =
        listOf("red", "blue", "green", "purple").pick().let { c -> mapOf("color" to c) to listOf("now make it $c", "$c please", "turn it $c").pick() }

    override fun sameFor(b: String) = listOf("same for the ${lc(b)}", "do the ${lc(b)} as well", "now the ${lc(b)}", "${lc(b)} as well please", "and the ${lc(b)}", "the ${lc(b)} too", "same in the ${lc(b)}", "and then the ${lc(b)}")

    override fun turnRoom(a: String, word: String) = LlmExchange("turn the ${lc(a)} $word", "$a $word.")

    override fun lightEarlierShort(l: String) = listOf(LlmExchange("switch on the ${lc(l)}", "$l on."), LlmExchange("dim the ${lc(l)}", "$l dimmed."), LlmExchange("${lc(l)} off", "$l off."))

    override fun newRequests(): List<Triple<List<ToolCall>, String, String?>> = listOf(
        Triple(listOf(ToolCall(TimeTool.NAME, jsonArgs("what" to "time"))), listOf("and what time is it", "what's the time now", "thanks, what time is it").pick(), null),
        Triple(listOf(ToolCall(WeatherTool.NAME, jsonArgs())), listOf("thanks, how's the weather", "and is it raining outside").pick(), null),
        Triple(listOf(ToolCall(TimerTool.NAME, jsonArgs("action" to "start", "seconds" to 600))), listOf("now set a ten minute timer", "also a timer for ten minutes").pick(), null),
        Triple(listOf(ToolCall(ListTool.NAME, jsonArgs("action" to "add", "items" to "milk"))), listOf("and add milk to the list", "also put milk on the list").pick(), null),
        Triple(emptyList(), listOf("thanks", "lovely, thank you", "perfect").pick(), CompactFormat.REPLY),
        Triple(emptyList(), knowledge.pick().first, CompactFormat.CHAT),
    )

    override fun tvFollowups() = listOf(
        Triple(LlmExchange("turn the tv off", "TV off."), "on", listOf("back on please", "switch it back on", "actually, turn it on again").pick()),
        Triple(LlmExchange("pause the tv", "Paused."), "play", listOf("ok carry on", "play it again", "resume it", "unpause").pick()),
        Triple(LlmExchange("tv volume up", "Volume up."), "volume_up", listOf("more", "louder still", "a bit more").pick()),
        Triple(LlmExchange("turn the tv down", "Volume down."), "volume_down", listOf("more", "still too loud", "quieter still").pick()),
        Triple(LlmExchange("mute the tv", "Muted."), "unmute", listOf("unmute it", "ok, sound back on", "unmute again", "turn the sound back on", "take it off mute now").pick()),
        Triple(LlmExchange("pause the tv", "Paused."), "play", listOf("continue", "carry on", "keep going", "ok play").pick()),
    )

    // ---- hard negatives -----------------------------------------------------------

    override val people = listOf("Sam", "Mum", "Dad", "Alex", "Jo", "love", "kids", "Grandma", "Ben", "darling")

    override fun negation(said: String) = listOf(
        "don't turn on $said", "don't switch off $said", "please don't touch $said", "no need to turn $said off", "leave $said alone",
        "don't bother with $said", "you don't need to dim $said", "don't change $said, it's fine", "no, don't switch $said on",
        "keep $said as it is", "I'll do $said myself", "I'll sort $said out myself, thanks", "never mind $said, I'll get it",
        "don't dim $said", "no, don't brighten $said", "please don't make $said any darker", "stop, don't change $said", "$said is fine as it is",
        "leave $said on", "keep $said off", "don't you dare turn off $said", "no need to touch $said tonight",
    )

    override fun reported(said: String) = listOf(
        "my sister said she turned off $said", "he told me $said was left on all night", "the electrician said $said needs a new bulb",
        "she asked me whether I'd switched $said off", "mum said not to bother with $said", "they said $said was too bright at the party",
        "my son keeps turning $said on and off", "I told him to switch off $said", "she said she'd dim $said later",
    )

    override fun someoneElse(who: String, said: String) = listOf(
        "$who, can you turn off $said", "$who could you switch $said on", "$who, put $said on would you", "hey $who, turn $said off when you go up",
        "$who, don't forget to switch off $said", "can you get $said, $who", "$who, did you turn $said on",
        "$who, could you dim $said", "$who, make $said brighter would you", "hey $who, $said is too bright, sort it out",
    )

    override fun roomDescription(r: String) = listOf(
        "the $r gets dark really early in winter", "the $r was too bright when we moved in", "the $r always feels gloomy in November",
        "we never use the $r in the evening", "the $r has the best light in the morning", "I want to repaint the $r", "the $r used to be so dark",
    )

    override val otherDescription = listOf(
        "my alarm went off really early today", "the shopping list was huge last week", "I hate the sound of my alarm", "I keep forgetting my reminders",
        "the timer on the oven is broken", "we did the big shop yesterday", "I set my alarm on my phone already",
    )

    override fun lightDescription(said: String) = listOf(
        "$said was a birthday present", "we put $said in last year", "I love how $said looks in the evening", "$said came from a market in Lisbon",
        "I painted the wall behind $said", "$said is my favourite", "the bulb in $said is quite old", "I cleaned $said this morning",
    )

    override fun hypothetical(said: String) = listOf(
        "I might want $said on later, not now", "maybe tomorrow we'll try $said in red", "if it gets dark I'll turn $said on myself",
        "later on I'll probably switch $said off", "I was thinking about getting a dimmer for $said", "what if we moved $said to the hall",
    )

    override fun sceneNegation(sc: String) = listOf("don't start the $sc scene", "not $sc yet, wait a bit", "we used the $sc scene last night", "no $sc tonight thanks")
    override val tvNegation = listOf("don't turn the tv off, I'm still watching", "leave the telly on", "the kids watched tv all afternoon", "Sam, turn the tv down please", "no, don't pause it", "don't mute it, I'm listening", "leave the sound off for now", "don't unmute it yet")
    override val otherNegation = listOf("don't set an alarm tomorrow, it's Saturday", "no need for a timer", "don't put milk on the list, we have some", "I don't need a reminder for that")

    // ---- missing names and status -----------------------------------------------

    override val oddLights = listOf("Lava Lamp", "Fairy Lights", "Neon Sign", "Salt Lamp")

    override fun missingLight(m: String) = listOf("turn on the ${lc(m)}", "switch the ${lc(m)} off", "dim the ${lc(m)}", "${lc(m)} to 40 percent", "make the ${lc(m)} warm white", "can you brighten the ${lc(m)}", "the ${lc(m)} on please", "kill the ${lc(m)}", "dim the ${lc(m)} a bit", "switch on the ${lc(m)} for me")
    override fun unknownLight(m: String) = "I don't know a light called ${m.lowercase()}."
    override fun askMissingLight(m: String) = "I don't know a light called the ${m.lowercase()}. Which light do you mean?"

    override val oddScenes = listOf("Disco", "Halloween", "Christmas", "Spa Night", "Candlelight", "Barbecue", "Board Games")

    override fun missingScene(sc: String) = listOf("start the ${lc(sc)} scene", "${lc(sc)} mode please", "switch to the ${lc(sc)} scene", "activate the ${lc(sc)} scene", "put the ${lc(sc)} scene on", "can we have the ${lc(sc)} scene")
    override fun noScene(sc: String) = "There's no ${sc.lowercase()} scene."
    override fun askMissingScene(sc: String) = "There's no ${sc.lowercase()} scene. Which scene do you mean?"

    override fun roomStatus(r: String) = listOf(
        "are the $r lights on", "is anything on in the $r", "did someone leave the $r lights on", "are the lights off in the $r", "is there a light on in the $r",
        "have I left the $r lights on", "is the $r dark", "are the $r lights still on", "what's on in the $r", "check the $r lights",
    )

    override fun lightStatusMore(l: String) = listOf(
        "is the ${lc(l)} off", "how bright is the ${lc(l)}", "is the ${lc(l)} still on or did I switch it off", "what brightness is the ${lc(l)} at", "is the ${lc(l)} off yet",
    )

    override val tvStatus = listOf("is the tv on", "is the telly still on", "what's on the tv right now", "did someone leave the tv on", "is the television off")

    override val allStatus = listOf(
        "are all the lights off", "which lights are on", "is everything off downstairs and up", "did I leave anything on", "are any lights on",
        "is everything off", "what's still on", "tell me what's on", "have I left any lights on", "is the house all off",
    )

    // ---- alarms -------------------------------------------------------------------

    override val clockTimes = listOf(
        "7", "6:30", "6:45 am", "7:15", "8", "5:30 am", "9 am", "7 am", "half past six", "quarter past seven", "quarter to eight", "six thirty",
        "seven", "ten past six", "6 in the morning", "noon", "9:30 pm", "10 pm", "8:20", "5:45", "half past seven", "eleven", "7:05", "4 pm",
        "6:15 am", "8:30", "seven fifteen", "five past seven", "twenty to seven", "6", "8 am", "9", "quarter past six", "half past eight",
    )
    override val days = listOf("tomorrow", "friday", "monday", "saturday", "sunday", "wednesday", "thursday", "tuesday")

    override fun alarmAt(t: String) = listOf(
        "wake me up at $t", "set an alarm for $t", "alarm at $t please", "I need to be up at $t", "can you wake me at $t", "set my alarm for $t",
        "get me up at $t", "I want to wake up at $t", "alarm for $t", "put an alarm on for $t", "can you set an alarm at $t", "make an alarm for $t",
        "set the alarm to $t", "I have to get up at $t", "please wake me at $t", "set me an alarm for $t", "new alarm at $t", "add an alarm for $t",
        "create an alarm for $t", "$t alarm please", "I need an alarm at $t", "could you wake me up at $t",
    )

    override fun alarmOnDay(t: String, d: String) = listOf(
        "set an alarm for $t $d", "wake me at $t on $d", "$d morning alarm at $t", "alarm $d at $t", "wake me $d at $t", "on $d wake me up at $t",
        "set an alarm on $d for $t", "I need to be up at $t on $d", "alarm for $d at $t", "$d at $t, set an alarm", "get me up at $t on $d",
    )

    override val alarmRepeats = listOf("weekdays" to "every weekday", "daily" to "every day", "weekends" to "at weekends", "monday" to "every monday", "weekdays" to "on weekdays", "daily" to "every morning")

    override fun alarmRepeat(t: String, said: String) = listOf("wake me at $t $said", "set an alarm for $t $said", "$said alarm at $t", "an alarm at $t $said", "repeating alarm at $t $said", "I need to be up at $t $said")

    override val alarmLabels = listOf("gym", "work", "flight", "school", "medicine", "train", "taxi")

    override fun alarmLabel(l: String, t: String) = listOf("set a $l alarm for $t", "$l alarm at $t", "alarm for $l at $t", "an alarm for my $l at $t")

    override fun alarmCancelAt(t: String) = listOf("cancel my $t alarm", "delete the $t alarm", "I don't need the $t alarm any more", "remove the $t alarm", "scrap the $t alarm", "switch off my alarm for $t", "take away the alarm at $t", "I won't need the $t alarm")
    override val alarmCancel = listOf("cancel the alarm", "turn off my alarm for tomorrow", "get rid of my alarm", "delete my alarm", "remove my alarm", "scrap my alarm", "disable my alarm", "unset the alarm")
    override val alarmCancelAll = listOf("cancel all my alarms", "delete every alarm", "clear all the alarms", "remove all alarms", "wipe all my alarms", "get rid of every alarm", "turn off all alarms", "no more alarms, delete them all")

    override fun alarmList(t: String) = listOf(
        "what alarms do I have", "when is my alarm", "have I got an alarm set", "what time is my alarm for", "when's my alarm", "when does my alarm go off",
        "what time does my alarm go off tomorrow", "is my alarm set", "is there an alarm set", "do I have an alarm tomorrow", "have I set an alarm",
        "did I set an alarm for the morning", "what time am I getting up tomorrow", "what alarms are set", "list my alarms", "tell me my alarms",
        "check my alarms", "any alarms set", "how many alarms do I have", "read out my alarms", "what's my alarm set to", "is my $t alarm still on",
        "is there an alarm for $t", "do I have an alarm at $t", "what time have I got to get up", "is the alarm on for the morning",
    )

    override val alarmStop = listOf(
        "stop the alarm", "stop ringing", "turn that alarm off, I'm up", "ok stop", "stop that noise", "shut that alarm up", "make it stop", "silence the alarm",
        "turn the ringing off", "enough, stop", "make that noise stop", "stop the ringing", "end the alarm", "dismiss the alarm", "alarm off, I'm up",
        "that's enough ringing", "quiet please, I'm up", "stop the timer ringing", "turn off the alarm sound",
    )

    override val alarmSnooze = listOf("snooze", "snooze it", "snooze the alarm", "snooze please", "hit snooze", "snooze that", "let me sleep a bit longer", "just a few more minutes", "snooze it again")

    override fun alarmSnoozeFor(m: Int) = listOf("snooze for $m minutes", "snooze $m minutes", "snooze it for another $m minutes", "another $m minutes please", "snooze the alarm for $m")

    // ---- reminders ----------------------------------------------------------------

    override val reminderTimes = listOf("5", "6 pm", "9:30 am", "17:00", "half past four", "8 tonight", "noon", "3", "quarter to six", "7:30 pm", "10 am", "2:15", "4", "11 am", "1 pm", "half past two", "6:45 pm")
    override val durations = listOf("20 minutes", "an hour", "half an hour", "10 minutes", "two hours", "45 minutes", "an hour and a half", "5 minutes", "15 minutes", "three hours", "90 minutes", "25 minutes", "40 minutes")
    override val reminderTexts = listOf(
        "call mum", "take the bins out", "water the plants", "pick up the kids", "check the oven", "feed the cat", "take my pills", "move the car",
        "book the dentist", "email Sarah", "put the washing out", "ring the garage", "pay the window cleaner", "defrost the chicken", "charge my phone",
        "walk the dog", "send the birthday card", "phone the bank", "buy stamps", "renew the car tax", "collect the parcel", "text Dad", "cancel the gym",
    )

    override fun remindAt(text: String, t: String) = listOf(
        "remind me to $text at $t", "at $t remind me to $text", "set a reminder to $text at $t", "can you remind me at $t to $text",
        "don't let me forget to $text at $t", "remind me at $t that I need to $text", "make a reminder to $text at $t", "add a reminder to $text at $t",
        "I need a reminder at $t to $text", "please remind me to $text at $t", "reminder at $t: $text", "give me a reminder at $t to $text",
    )

    override fun remindIn(text: String, d: String) = listOf(
        "remind me to $text in $d", "in $d remind me to $text", "remind me in $d to $text", "nudge me to $text in $d", "I need a reminder to $text in $d",
        "can you remind me in $d to $text", "in $d, remind me that I have to $text", "set a reminder for $d from now to $text", "don't let me forget to $text in $d",
    )

    override fun remindOnDay(text: String, t: String, d: String) = listOf(
        "remind me $d at $t to $text", "remind me to $text $d at $t", "set a reminder for $d at $t to $text", "please remind me to $text $d at $t",
        "on $d at $t remind me to $text", "can you remind me about $text $d at $t", "$d at $t, remind me to $text",
    )

    override fun reminderTopic(text: String) = text.split(' ').filter { it.length > 3 }.lastOrNull() ?: text

    override fun reminderList(about: String, text: String) = listOf(
        "what reminders do I have", "read my reminders", "have I got any reminders", "do I have any reminders", "what are my reminders",
        "what do I need to remember", "what did I ask you to remind me about", "list my reminders", "tell me my reminders", "are there any reminders set",
        "check my reminders", "what reminders are coming up", "read out my reminders", "is there a reminder about $about", "did I set a reminder to $text",
        "anything I need to remember", "what have I got to remember tomorrow", "have I set any reminders",
    )

    override fun reminderCancelAbout(about: String) = listOf("cancel the reminder about $about", "delete my $about reminder", "remove the reminder about $about", "delete the $about reminder", "I don't need the reminder about $about any more", "scrap the $about reminder")
    override fun reminderCancelText(text: String) = listOf("forget the reminder to $text", "cancel the reminder to $text", "scrap the reminder to $text")
    override val reminderCancelAll = listOf("cancel all my reminders", "clear every reminder", "delete all reminders", "wipe all reminders", "remove every reminder", "get rid of all my reminders")

    // ---- lists --------------------------------------------------------------------

    override val shoppingItems = listOf(
        "milk", "eggs and bread", "bananas", "washing up liquid", "coffee", "toilet roll", "butter and cheese", "apples", "dog food", "tomatoes and onions", "olive oil", "nappies", "rice",
        "cheese", "yoghurt", "pasta", "teabags", "orange juice", "batteries", "bin bags", "sugar", "carrots", "chicken", "cereal", "flour", "lemons", "crisps",
    )
    override val todoItems = listOf(
        "call the plumber", "fix the gate", "renew the passport", "clean the gutters", "book the MOT", "sort the garage", "change the smoke alarm battery",
        "paint the fence", "file the taxes", "back up the laptop", "clear out the loft", "mend the bike", "return the library books",
    )
    override val shoppingWords = listOf("grocery list", "groceries list", "groceries", "food shopping", "supermarket list", "shop list", "food list")
    override val todoWords = listOf("tasks", "task list", "jobs list", "chores list", "list of jobs", "things to do list", "todo")
    override val otherLists = listOf("packing", "Christmas", "wish", "gift", "birthday", "holiday", "reading", "bucket", "party", "camping", "guest")

    override fun addShopping(item: String) = listOf(
        "add $item to the shopping list", "put $item on the shopping list", "$item on the shopping list please", "stick $item on the shopping list",
        "pop $item on the shopping list", "shopping list: $item", "note $item on the shopping list", "add $item to my shopping list",
        "can you put $item on the shopping list", "$item needs to go on the shopping list",
    )

    override fun addDefault(item: String) = listOf(
        "put $item on the list", "add $item to the list", "we need $item, add it to the list", "I need to buy $item", "we need to buy $item",
        "we've run out of $item, put it on the list", "can you add $item", "add $item please", "$item, add it to the list", "we're out of $item, add it",
        "put $item down on the list", "can you add $item to my list",
    )

    override fun addShop(item: String, shop: String) = listOf("add $item to the $shop", "put $item on my $shop", "$item on the $shop", "add $item to the $shop please", "stick $item on the $shop")
    override fun addTodo(task: String) = listOf("add $task to my to-do list", "put $task on the to do list", "to-do list: $task", "add $task to my to do list please", "new to-do: $task", "my to do list needs $task")
    override fun addTodoWord(task: String, todo: String) = listOf("add $task to my $todo", "put $task on the $todo", "$task, add it to my $todo")
    override fun removeShopping(item: String) = listOf("take $item off the shopping list", "remove $item from the shopping list", "scratch $item off the shopping list", "delete $item from the shopping list", "cross $item off the shopping list")
    override fun removeDefault(item: String) = listOf("take $item off the list", "we got $item, take it off the list", "remove $item from the list", "cross off $item")
    override fun removeTodo(task: String) = listOf("cross $task off my to-do list", "$task is done, take it off the to do list", "remove $task from my to do list")
    override fun tickOff(task: String) = listOf("tick off $task", "I've done $task, cross it off", "mark $task as done")

    override fun readShopping(shop: String) = listOf(
        "what's on the shopping list", "read me the shopping list", "what do we need from the shops", "tell me what's on my shopping list",
        "read the shopping list out", "go through the shopping list", "what's on the $shop", "anything on the shopping list",
    )

    override val readDefault = listOf("what's on the list", "read out the list", "what do I need to buy", "check the list", "what's on my list", "tell me the list", "what have we got on the list")
    override fun readTodo(todo: String) = listOf("what's on my to-do list", "read my to do list", "what's left on the to-do list", "read out my to-do list", "anything on my to do list", "what tasks do I have", "what's on my $todo")

    override fun clearShopping(shop: String) = listOf(
        "clear the shopping list", "empty the shopping list", "wipe the shopping list", "erase everything on the shopping list", "delete everything on the shopping list",
        "start a fresh shopping list", "reset the shopping list", "scrap the whole shopping list", "clear out the $shop",
    )

    override val clearDefault = listOf("clear the list", "wipe the list", "empty the list", "start the list again")
    override fun clearTodo(todo: String) = listOf("empty my to-do list", "clear out the to do list", "wipe my to-do list", "clear my $todo")
    override fun missingList(item: String, other: String) = listOf("add $item to the $other list", "put $item on my $other list", "what's on the $other list", "$item on the $other list please")
    override val onlyTwoLists = "I only keep a shopping list and a to-do list."
    override val askWhichList = "I only keep a shopping list and a to-do list. Which one do you mean?"

    // ---- routines -----------------------------------------------------------------

    override fun routineAliases(name: String, sceneKeys: List<String>) = when (name.lowercase()) {
        "lights at sunset" -> listOf("sunset lights", "the sunset lights", "sunset routine", "lights at sunset", "the sunset lighting").takeIf { sceneKeys.none { "sunset" in it } }
        "wake-up light" -> listOf("wake up light", "wakeup light", "the wake-up light", "wake up lights", "wake-up routine").takeIf { sceneKeys.none { "wake" in it } }
        "good morning" -> listOf("morning routine", "the good morning routine", "good morning one").takeIf { sceneKeys.none { "morning" in it } }
        "goodnight" -> listOf("the goodnight routine", "night routine", "good night routine", "bedtime routine").takeIf { sceneKeys.none { "night" in it || "bed" in it } }
        else -> null
    }

    override fun runRoutine(said: String) = listOf(
        "run $said", "run the $said routine", "start the $said routine", "start $said", "do $said", "do the $said routine", "kick off $said",
        "trigger $said", "trigger the $said routine", "activate the $said routine", "launch $said", "begin $said", "fire up the $said routine",
        "can you run $said", "please run $said", "$said routine", "$said routine please", "let's do $said", "time for $said, run the routine",
        "set off the $said routine", "play the $said routine", "$said now please", "I'd like the $said routine", "could you start $said for me",
        "go ahead with $said", "run $said please", "put $said on",
    ).map { it.replace("the the ", "the ").replace("routine routine", "routine") }

    override val nightScenes = setOf("good night", "bedtime")
    override val morningScenes = setOf("morning", "wake up")

    override val bedtime = listOf(
        "I'm off to bed", "I'm going to bed", "heading to bed now", "time for bed", "bedtime", "we're going to bed", "night all", "nighty night",
        "nite nite", "I'm turning in", "we're turning in for the night", "sleep time", "I'm going to sleep", "off to sleep now", "that's me for the night",
        "time to sleep", "night night house", "sweet dreams", "good night everyone", "good night house", "goodnight assistant", "we're off to bed now",
        "I'm heading up to bed", "bed time for me",
    )

    override val morningGreetings = listOf(
        "morning!", "good morning everyone", "good morning house", "rise and shine", "time to get up", "start my morning", "let's start the day",
        "morning, house", "top of the morning", "it's morning, let's go", "good morning to you", "morning all",
    )

    override val oddRoutines = listOf("Holiday Lights", "Party Mode", "Dinner Time", "Wind Down")
    override fun missingRoutine(m: String) = listOf("run the ${lc(m)} routine", "start the ${lc(m)} routine", "do the ${lc(m)} routine please")
    override fun noRoutine(m: String) = "I don't have a routine called ${m.lowercase()}."
    override fun askMissingRoutine(m: String) = "I don't have a routine called ${m.lowercase()}. Which routine do you mean?"

    // ---- corrections ----------------------------------------------------------------

    override fun correction(a: String, b: String) = listOf(
        "no, the ${lc(b)}", "sorry, I meant the ${lc(b)}", "not that one, the ${lc(b)}", "no I said the ${lc(b)}", "wrong room, the ${lc(b)}",
        "I meant the ${lc(b)} not the ${lc(a)}", "not the ${lc(a)}, the ${lc(b)}", "the ${lc(b)}, not the ${lc(a)}", "no no, the ${lc(b)}",
    )

    override val undo = listOf(
        "undo that", "put it back", "no, switch it back", "change it back", "undo", "undo it", "revert that", "reverse that", "take that back",
        "go back to how it was", "put it back the way it was", "oops, change it back", "that was wrong, undo it", "switch it back", "back the way it was please",
        "undo the last one", "can you undo that", "please undo", "revert it", "no, put that back",
    )

    override fun switched(l: String, word: String) = LlmExchange("switch $word the ${lc(l)}", "$l $word.")
    override fun theRoom(r: String) = "the ${lc(r)}"
    override fun dimmed(said: String, t: String) = LlmExchange("dim $said", "$t dimmed.")
    override fun brightened(said: String, t: String) = LlmExchange("brighten $said", "$t brighter.")
    override fun twoRoomsEarlier(a: String, b: String, word: String) = LlmExchange("turn the ${lc(a)} and the ${lc(b)} $word", "$a $word. $b $word.")

    // ---- data v3: the other lights ------------------------------------------------------

    override val otherRooms = listOf(
        "now all the other rooms", "and the rest of the house", "the other rooms too", "everywhere else as well", "and all the other lights",
        "same for the other rooms", "the rest of the lights too", "now do the other rooms", "and everything else", "all the others as well",
        "the other lights too please", "and the rest", "do the rest of the house too", "now every other room", "the remaining rooms as well",
        "and the other rooms please", "same everywhere else",
    )

    override fun spokenRooms(rooms: List<String>): String {
        val the = random.nextInt(4) > 0
        val words = rooms.mapIndexed { i, r -> if (the || i == 0) "the ${lc(r)}" else lc(r) }
        return if (words.size == 1) words[0] else words.dropLast(1).joinToString(", ") + " and " + words.last()
    }

    override fun roomsEarlier(said: String, word: String, rooms: List<String>) = LlmExchange("turn $said $word", rooms.joinToString(" ") { "$it $word." })
    override fun lightInRoomEarlier(name: String, room: String, word: String) = LlmExchange("turn the ${lc(name)} in the ${lc(room)} $word", "$name $word.")
    override fun lightEarlierWord(name: String, word: String) = LlmExchange("turn the ${lc(name)} $word", "$name $word.")

    override fun restOfRoom(room: String) = listOf(
        "and the rest of the ${lc(room)}", "the other ${lc(room)} lights too", "now the rest of the ${lc(room)}", "all the other lights in the ${lc(room)}",
        "the rest of the ${lc(room)} as well please",
    )

    override val restOfThatRoom = listOf("and the other ones in there", "the rest of the room too", "the others in there as well", "now the rest of that room", "and the other lights in that room")

    override val otherLightsVague = listOf(
        "turn off the other lights", "switch off the lights in the other rooms", "everything off except in here", "all the other lights off",
        "turn on the other lights", "lights off everywhere but here", "the other rooms off please", "switch off all the lights except this room",
        "the rest of the lights off", "turn the other lights on too",
    )

    override fun exceptOff(k: String) = listOf(
        "turn off everything except $k", "all the lights off apart from $k", "switch off every light but $k",
        "lights off everywhere except $k", "everything off except $k", "turn off all the lights except in $k",
        "kill every light except $k", "switch everything off but leave $k on", "all off apart from $k",
        "every room off except $k", "turn the lights off in every room but $k", "lights out everywhere apart from $k",
        "off everywhere except $k please", "shut off all the lights other than $k", "everything but $k off",
        "all the lights off except for $k", "leave $k on and turn everything else off", "switch off the rest of the house, not $k",
        "can you turn off all the lights apart from $k", "I'd like everything off except $k", "turn off every room except $k please",
        "except for $k, switch all the lights off", "apart from $k, lights off everywhere", "all off but $k",
        "please switch off everything other than $k", "everything off, but not $k",
    )

    override fun exceptOn(k: String) = listOf(
        "turn on every light except $k", "all the lights on apart from $k", "switch on everything but $k",
        "lights on everywhere except $k", "every room on except $k", "light up the house except for $k",
        "all lights on but not in $k", "everything on except $k please", "put the lights on everywhere but $k",
        "switch on the rest of the house, not $k", "leave $k off and put everything else on", "except for $k, turn all the lights on",
        "can you switch on all the lights apart from $k", "every light on other than $k", "apart from $k, lights on everywhere",
    )

    override fun exceptDim(k: String) = listOf(
        "dim everything except $k", "dim all the lights apart from $k", "turn the lights down everywhere but $k",
        "dim every room except $k", "make everything dimmer except $k", "lower the lights everywhere apart from $k",
    )

    override fun exceptBrighten(k: String) = listOf(
        "brighten everything except $k", "turn the lights up everywhere but $k", "make every room brighter apart from $k",
        "brighter everywhere except $k",
    )

    override fun exceptLevel(k: String, nText: String) = listOf(
        "set everything except $k to $nText", "all the lights to $nText apart from $k", "every room at $nText except $k",
        "put the lights at $nText everywhere but $k", "except for $k, set all the lights to $nText",
    )

    // ---- data v5 ------------------------------------------------------------------------

    override val routineRemarks = listOf(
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
    )

    override val wakeQuestions = listOf(
        "what time have I got to be up tomorrow", "when do I need to get up", "what time am I up tomorrow", "how early do I have to get up tomorrow",
        "when do I have to be up on Monday", "what time do I need to be awake", "do I have to get up early tomorrow", "what time am I waking up",
        "when am I getting up in the morning", "how early is my wake up tomorrow",
    )

    override val imUp = listOf(
        "alright, I'm up", "fine, I'm up now", "okay okay, I'm awake", "I'm up, I'm up", "yes I'm awake now", "I'm awake, that's enough",
        "right, I'm up now", "okay, I'm getting up", "I'm up, you can stop",
    )

    override val sleepQuestions = listOf(
        "how much sleep does a teenager need", "why do I always wake up at four", "is it better to get up early", "what time does the sun come up",
        "what's a good bedtime for a five year old", "when is sunset on Saturday", "how do I become a morning person", "what's the best time to go to bed",
    )

    override fun stopTimer(label: String) = listOf(
        "the timer's going off, stop it", "silence the timer", "shut the timer up", "stop the $label timer", "end the timer", "switch the timer off",
        "the timer can stop now", "cancel the $label timer", "that timer, stop it", "turn off the $label timer", "kill the $label timer",
    )

    override fun labelTimerStatus(label: String) = listOf(
        "how long's left on the $label timer", "how's the $label timer doing", "how long until the $label is done", "check the $label timer",
        "is the $label timer still running",
    )

    override fun resetTimer(mins: String, m: Int) = listOf(
        "reset the timer to $mins", "change the timer to $mins", "make the timer $mins instead", "restart the timer for $mins",
        "scrap that timer and do $mins", "actually make it a $m minute timer instead",
    )

    override fun pauseTimer(label: String) = listOf("pause the timer", "hold the timer", "pause the $label timer", "can you pause the countdown", "freeze the timer")
    override val cantPauseTimer = "I can't pause a timer. Shall I cancel it?"
    override fun extendTimer(label: String, mins: String) = listOf("add five minutes to the timer", "put another $mins on the timer", "give the $label timer $mins more", "extend the timer by $mins")
    override val cantChangeTimer = "I can't change a running timer. Shall I start a new one?"

    override val remindersWhen = listOf(
        "what reminders have I got for tomorrow", "any reminders for Friday", "do I have reminders this afternoon", "what am I being reminded about today",
        "read my reminders for tomorrow",
    )

    override val moveReminder = listOf("move the dentist reminder to five", "change my reminder to tomorrow", "push the bins reminder back an hour", "make the reminder later",
        "move my reminder to the afternoon")
    override val cantMoveReminder = "I can't move a reminder. Shall I cancel it and set a new one?"
    override val snoozeReminder = listOf("snooze the reminder", "remind me again later", "snooze that reminder for ten minutes", "put the reminder off for a bit")
    override val cantSnoozeReminder = "I can't snooze a reminder. What should I remind you about, and when?"

    override val alarmsWhen = listOf(
        "what alarms do I have on Monday", "is there an alarm for tomorrow morning", "which alarms are on at the weekend", "have I got an alarm for Saturday",
    )

    override fun routineLater(r: String) = listOf(
        "run $r at ten tonight", "do the $r routine tomorrow", "schedule $r for seven", "start $r in an hour", "set $r to run at eleven",
        "run the $r routine later", "can you do $r at half nine",
    ).map { it.replace("routine routine", "routine") }

    override fun onlyNow(name: String) = "I can only run a routine now. Shall I run $name now?"

    override val deviceNumbers = listOf(
        "heating" to "set the heating to 21", "heating" to "heating up to 22 degrees please", "heating" to "put the heating on twenty",
        "heating" to "turn the heating down to 18", "heating" to "make it 70 degrees in here", "heating" to "warm the house up to 72",
        "thermostat" to "put the thermostat on twenty", "thermostat" to "thermostat to 19 please", "thermostat" to "turn the thermostat up to 23",
        "thermostat" to "set the thermostat to sixty five", "thermostat" to "thermostat down two degrees",
        "oven" to "set the oven to 180", "oven" to "preheat the oven to two hundred", "oven" to "oven to 220 degrees",
        "air conditioning" to "set the air con to 19", "air conditioning" to "aircon down to 18 please",
        "fan" to "fan speed to three", "fan" to "put the fan on number two",
        "hot water" to "set the hot water to 60", "radio" to "turn the radio up to eight",
    )

    override val remarkPeople = listOf("my wife", "my husband", "the kids", "Sam", "my daughter", "my son", "Dad", "Mum", "Grandma", "my partner", "Alex", "my flatmate")
    override val remarkColours = listOf("red", "blue", "green", "purple", "pink", "orange", "yellow")

    override fun roomRemarks(room: String, who: String, c: String) = listOf(
        "the $room gets so dark in the evenings", "it's always dark in the $room by four", "it was really dark in the $room last night",
        "the $room is so bright first thing in the morning", "the sun makes the $room really bright after lunch", "why is the $room always so dim",
        "it's dark in the $room most of the day", "the $room has been gloomy all week", "the $room was bright as anything this afternoon",
        "how come the $room is so dark these days", "the $room is lovely and bright in summer", "it gets so gloomy in the $room in winter",
        "the lights in the $room were on all night", "someone left the $room lights on all day", "$who wants the $room lights $c but I said no",
        "$who would like the $room brighter but it's fine", "$who keeps asking for the $room to be dimmer", "the $room lights were so bright at the party",
        "I wouldn't turn the $room off yet, Sam's still in there", "$who likes the $room really dim", "$who says the $room is too dark for reading",
    )

    override fun lightRemarks(light: String, who: String, c: String) = listOf(
        "$who wants the $light $c but I said no", "$who likes the $light $c", "$who keeps asking for the $light to be $c",
        "the $light was on all night", "why is the $light so dim lately", "the $light is so bright, it's lovely", "the $light looks dark in the photos",
        "$who wanted the $light off but I'm still reading", "I wouldn't switch off the $light, I'm using it", "the $light was $c at the party",
        "$who thinks the $light should be warmer", "$who turned the $light $c for a laugh", "the $light has been really dim since we moved it",
        "$who asked me to dim the $light but I'm leaving it", "we had the $light on all weekend",
    )

    override fun tvRemarks(who: String) = listOf(
        "the tv was on all night again", "I wouldn't turn the tv off, the match is nearly over", "$who wants the tv on but it's bedtime",
        "$who wants the tv louder but I said no", "$who likes the tv really loud", "the telly was on all afternoon", "why is the tv always so loud on the adverts",
        "the kids want the tv on before school but no", "I wouldn't turn the telly up, the baby's asleep", "$who left the tv on standby all week",
    )

    override fun deviceRemarks(who: String) = listOf(
        "the heating was on all night", "the dishwasher's so noisy", "$who wants the fan on but it's freezing", "the oven was left on all afternoon",
        "$who wants the heating up but I said no", "the hoover is so loud", "the fridge has been humming all day",
    )

    // ---- data v5: lights named like the TV ----------------------------------------------

    override fun tvLightsOn(n: String) = listOf(
        "turn on the $n lights", "switch the $n lights on", "$n lights on please", "the $n lights on", "put the $n lights on", "lights on in the $n room",
        "switch on the lights in the $n area", "can you turn the $n lights on", "$n light on", "light up the $n area",
        "could you switch on the $n lights for me", "turn the $n room lights on",
    )

    override fun tvLightsOff(n: String) = listOf(
        "turn off the $n lights", "turn the $n lights off", "$n lights off", "switch off the lights in the $n room", "kill the $n lights",
        "switch the $n lights off please", "the $n lights off", "lights off in the $n area", "can you turn off the $n lights", "$n light off",
        "turn the lights off in the $n room", "shut the $n lights off", "power down the $n lights", "the $n room lights off please",
    )

    override fun tvLightsLevel(n: String): List<Pair<Map<String, Any>, String>> = listOf(
        mapOf("brightness_change" to -25) to "dim the $n lights", mapOf("brightness_change" to -25) to "turn the $n lights down",
        mapOf("brightness_change" to -25) to "the $n lights are too bright", mapOf("brightness_change" to 25) to "brighten the $n lights",
        mapOf("brightness_change" to 25) to "turn the $n lights up", mapOf("brightness_change" to 10) to "the $n lights a little brighter",
        mapOf("brightness" to 30) to "set the $n lights to 30 percent", mapOf("brightness" to 50) to "$n lights to half",
        mapOf("brightness" to 20) to "dim the lights in the $n room to 20 percent", mapOf("brightness" to 100) to "the $n lights to full",
    )

    override val tvItself = listOf(
        "off" to "turn off the tv", "off" to "switch the tv off", "off" to "tv off please", "off" to "turn the telly off", "off" to "power off the television",
        "on" to "turn on the tv", "on" to "switch the tv on", "on" to "tv on please", "on" to "put the telly on", "pause" to "pause the tv",
        "volume_down" to "turn the tv down",
    )

    override fun tvScene(n: String) = listOf(
        "$n scene", "put on the $n scene", "activate the $n scene", "switch to the $n scene", "$n scene please", "the $n scene on",
        "start the $n scene", "$n mode", "set the lights to the $n scene", "can we have the $n scene",
    )

    override fun tvLightsLeave(n: String) = listOf(
        "don't turn off the $n lights", "leave the $n lights as they are", "the $n lights are fine", "my son turned the $n lights off",
    )

    // ---- data v6 ------------------------------------------------------------------------------------------

    override val greetingWordScenes = listOf(
        "Film Night", "Game Night", "Quiz Night", "Late Night", "Night Owl", "Starry Night", "Friday Night", "Midnight Feast",
        "Bedside Reading", "Sleepover", "Sleepy Time", "Morning Coffee", "Morning Light", "Early Morning", "Sunday Morning",
        "Lazy Morning", "Morning Yoga", "Sunrise", "Daylight", "Bright Day",
    )

    override val bedtimeMore = listOf(
        "night night", "night night everyone", "put the house to bed", "put the house to sleep", "we're going to bed now",
        "I'm going to sleep now", "we're going to sleep", "I'm off to sleep", "calling it a night", "I'm calling it a night",
        "time to call it a night", "lights out, I'm going to bed", "I'm hitting the hay", "we're heading up to bed",
        "going up to bed now", "bed for me", "that's bedtime", "time for bed everyone", "goodnight house", "night, house",
        "night night, house", "okay, bedtime", "we're all off to bed", "I'm going to bed, good night",
    )

    override val morningMore = listOf(
        "morning, house", "good morning, house", "morning house", "morning everyone", "good morning all", "wakey wakey",
        "rise and shine everyone", "hello, good morning", "morning morning", "let's get the day going", "start the day",
        "good morning, let's start the day", "it's a new morning", "morning, let's go",
    )

    override val tvAlone = listOf(
        "off" to "switch the tv off", "off" to "turn the tv off", "off" to "tv off", "off" to "turn off the tv please",
        "off" to "can you switch off the tv", "off" to "the tv off please", "off" to "switch the telly off", "off" to "turn the television off",
        "off" to "power down the tv", "off" to "shut the tv off", "off" to "kill the tv", "off" to "I'm done, tv off",
        "on" to "switch the tv on", "on" to "turn the tv on please", "on" to "tv on", "on" to "put the tv on",
        "on" to "can you turn on the telly", "on" to "switch on the television",
        "mute" to "mute the tv", "volume_up" to "turn the tv up", "volume_down" to "turn the tv down a bit",
        "pause" to "pause the tv", "play" to "play the tv again",
    )

    override fun comparisons(light: String, other: String?, room: String?, room2: String?) = buildList {
        add("the $light is way brighter than the old one"); add("the $light is so much brighter than the old bulb")
        add("the new $light is brighter than the last one"); add("the $light seems dimmer than it used to be")
        add("the $light looks warmer than before"); add("the $light isn't as bright as the old one")
        add("the $light is a lot whiter than I expected"); add("the $light is brighter than it was last week")
        add("the $light looks more yellow than the old one"); add("wow, the $light is much brighter than before")
        if (other != null) {
            add("the $light is brighter than the $other"); add("the $other is dimmer than the $light")
            add("the $light looks warmer than the $other"); add("the $light is nowhere near as bright as the $other")
            add("the $other is much whiter than the $light")
        }
        if (room != null) {
            add("the $room is brighter than it used to be"); add("the $room feels darker than before")
            add("the $room is much brighter since we changed the bulbs"); add("the $room lights are brighter than the old ones")
            if (room2 != null) {
                add("the $room is brighter than the $room2"); add("the $room is darker than the $room2")
                add("the $room lights are warmer than the ones in the $room2")
            }
        }
    }

    override val tvComparisons = listOf(
        "the new tv is so much brighter than the old one", "this tv is louder than the old one", "the tv is brighter than our last one",
        "the telly is quieter than it used to be",
    )

    // ---- data v3: do nothing, cut off, vague --------------------------------------------

    override val remarks = listOf(
        "what a day it's been", "I'm so tired tonight", "the kids are finally asleep", "it's raining again", "the dog needs a walk later",
        "I think the post has come", "we've got people coming round on Saturday", "the neighbours are having a party", "I can't find my keys anywhere",
        "the heating's been funny all week", "my phone's nearly dead", "this song is great", "that film was brilliant", "I've got a dentist appointment tomorrow",
        "the car needs washing", "the cat's sitting on the windowsill again", "it's freezing out there today", "Sam's working late tonight",
        "I need a holiday", "the garden looks lovely", "we should paint the hallway", "the bins go out on Thursday", "I've just got back from work",
        "the light bulbs we bought were the wrong size", "the TV remote is down the side of the sofa", "the clocks go back this weekend",
        "I love the lights at this time of year", "it gets dark so early now", "the timer on my phone went off", "my alarm didn't go off this morning",
        "I'm watching the football later", "the wifi's slow today", "we're out tonight", "the house is so quiet", "just talking to myself",
        "oh, that's interesting", "right then", "well that's that", "I was miles away", "that's a good idea",
    )

    override val kitchenRemarks = listOf(
        "I've put the eggs on to boil", "the pasta's nearly done", "this recipe is all in cups", "I always overcook the rice", "the chicken smells amazing",
        "I'm making a cake for the party", "we're having steak tonight", "the oven takes ages to heat up", "my gran's recipe uses gas marks",
        "I'll weigh the flour myself", "I hate measuring in cups", "the scales need a new battery", "the soup needs more salt", "I burnt the toast again",
        "dinner's ready", "the kettle's just boiled", "the bread didn't rise", "the potatoes are on", "I've made too much rice",
        "the salmon was lovely last night", "the recipe says two hundred degrees", "the cookbook is in grams", "I'm trying a new curry recipe",
        "the fridge is nearly empty", "something smells good", "the oven's already on", "I've done the washing up",
    )

    override val fragments = listOf(
        "so I was", "and then the", "wait what", "hang on", "oh no", "where was I", "hmm let me think", "okay so um", "what was I going to say",
        "erm", "right so", "no that's not", "and the", "I think maybe", "let me see", "oh",
    )

    override val howLongTimer = "How long should the timer be?"
    override val whatTimeAlarm = "What time should the alarm be for?"
    override val whatRemind = "What should I remind you about?"
    override val whatAdd = "What should I add?"
    override val whatVolume = "What volume would you like?"

    override val cutLight = listOf("turn on the", "can you switch off the", "dim the", "turn the", "switch on the uh", "make the", "set the brightness to",
        "could you turn off the um", "brighten the", "lights in the")
    override val cutTimer = listOf("set a timer for", "start a timer for um", "timer for", "can you set a timer for the")
    override val cutAlarm = listOf("set an alarm for", "wake me up at", "alarm for um", "can you set an alarm at")
    override val cutReminder = listOf("remind me to", "set a reminder to", "remind me at", "can you remind me")
    override val cutList = listOf("add to the shopping list", "put on the list", "add to my list", "can you add")
    override val cutVolume = listOf("set the volume to", "turn the volume to", "tv volume to um", "put the volume on")
    override val cutLightNoTv = listOf("turn on the", "switch off the")
    override val cutScene = listOf("start the scene", "switch to the", "put on the scene", "activate the")
    override val cutLightNoScene = listOf("dim the", "turn off the")

    override val vagueTimer = listOf("set a timer", "start a timer please", "can you set a timer", "I need a timer", "timer please", "put a timer on")
    override val vagueAlarm = listOf("set an alarm", "I need an alarm", "can you set an alarm please", "set me an alarm", "make an alarm")
    override val vagueReminder = listOf("remind me later", "remind me about something", "set a reminder", "I need a reminder", "can you remind me later on", "remind me in a bit")
    override val vagueApp = listOf("open the app", "put an app on", "open something on the tv", "start an app on the telly", "launch the app")
    override val vagueTimerNoTv = listOf("set a timer", "I need a timer")
    override val vagueColour = listOf("make it red", "change the colour", "set a colour", "make it blue please", "a different colour please")
    override val vagueLevel = listOf("set the brightness", "put it at 40 percent", "brightness to half", "change the brightness", "make it 30 percent")
    override val vagueScene = listOf("put a scene on", "change the scene", "start a scene", "switch scenes", "can I have a scene")
    override val vagueAlarmNoScene = listOf("set an alarm", "set me an alarm")

    override fun ambiguousPrefix(p: String) = listOf(
        "turn on the $p light", "switch off the $p one", "dim the $p light", "the $p light off please", "brighten the $p lamp", "can you turn the $p one on",
    )

    // ---- kitchen -------------------------------------------------------------------------

    override val volumeUnits = listOf(
        SaidUnit("teaspoon", "teaspoon", listOf("teaspoons", "tsp")), SaidUnit("tablespoon", "tablespoon", listOf("tablespoons", "tbsp")),
        SaidUnit("cup", "cup", listOf("cups")), SaidUnit("fluid_ounce", "fluid ounce", listOf("fluid ounces", "fl oz")),
        SaidUnit("millilitre", "millilitre", listOf("millilitres", "milliliters", "ml")), SaidUnit("litre", "litre", listOf("litres", "liters")),
    )
    override val weightUnits = listOf(
        SaidUnit("gram", "gram", listOf("grams", "g")), SaidUnit("kilogram", "kilo", listOf("kilograms", "kilos", "kg")),
        SaidUnit("ounce", "ounce", listOf("ounces", "oz")), SaidUnit("pound", "pound", listOf("pounds", "lb")),
    )

    override fun amount(amount: String, unit: SaidUnit): String = when (amount) {
        "1" -> listOf("a ${unit.one}", "one ${unit.one}", "1 ${unit.one}").pick().replace("a ounce", "an ounce")
        "1/2" -> listOf("half a ${unit.one}", "a half ${unit.one}").pick()
        "1/4" -> listOf("a quarter of a ${unit.one}", "a quarter ${unit.one}").pick()
        "3/4" -> "three quarters of a ${unit.one}"
        "1.5" -> listOf("one and a half ${unit.many.first()}", "1.5 ${unit.many.pick()}", "a ${unit.one} and a half").pick().replace("a ounce", "an ounce")
        "2.5" -> "two and a half ${unit.many.first()}"
        else -> "${if (amount.length == 1 && random.nextBoolean()) numberWord(amount.toInt()) else amount} ${unit.many.pick()}"
    }

    private fun numberWord(n: Int) = listOf("zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine")[n]

    override fun convert(a: String, t: String) = listOf(
        "how many $t in $a", "how many $t is $a", "convert $a to $t", "what's $a in $t", "$a in $t", "$a is how many $t",
        "how much is $a in $t", "can you convert $a into $t", "what is $a in $t please", "I need $a, how many $t is that",
        "my recipe says $a, what's that in $t", "$a to $t", "turn $a into $t", "how many $t make $a",
    )

    override fun amountOf(a: String, said: String) = "$a of $said"

    override val ingredientWords = mapOf(
        "flour" to listOf("flour", "plain flour", "all-purpose flour"), "sugar" to listOf("sugar", "caster sugar", "granulated sugar"),
        "butter" to listOf("butter", "unsalted butter"), "rice" to listOf("rice", "white rice", "uncooked rice"), "milk" to listOf("milk", "whole milk"),
    )

    override fun weigh(one: String, said: String) = listOf("how much does a $one of $said weigh", "what does a $one of $said weigh in grams")

    override val celsiusWords = listOf("C", "celsius", "degrees C", "degrees celsius", "centigrade", "degrees")
    override val fahrenheitWords = listOf("F", "fahrenheit", "degrees F", "degrees fahrenheit")

    override fun celsiusToFahrenheit(c: String, cWord: String) = listOf("$c $cWord in fahrenheit", "what's $c $cWord in fahrenheit", "convert $c $cWord to F", "$c $cWord is what in fahrenheit", "what is $c celsius in fahrenheit", "the recipe says $c $cWord, what's that in fahrenheit", "what's $c in fahrenheit")
    override fun fahrenheitToCelsius(f: String, fWord: String) = listOf("$f $fWord in celsius", "what's $f $fWord in celsius", "convert $f $fWord to C", "$f $fWord is what in celsius", "my recipe says $f $fWord, what's that in C", "what's $f in celsius", "how hot is $f fahrenheit in celsius")
    override fun gasMarkToCelsius(g: String) = listOf("gas mark $g in celsius", "what's gas mark $g in C", "how hot is gas mark $g", "gas mark $g in degrees", "convert gas mark $g to celsius", "what temperature is gas mark $g")
    override fun gasMarkToFahrenheit(g: String) = listOf("gas mark $g in fahrenheit", "what's gas mark $g in F", "convert gas mark $g to fahrenheit")
    override fun celsiusToGasMark(c: String, cWord: String) = listOf("what gas mark is $c $cWord", "$c $cWord in gas mark", "convert $c celsius to gas mark", "which gas mark is $c degrees C")
    override fun fahrenheitToGasMark(f: String, fWord: String) = listOf("what gas mark is $f $fWord", "$f fahrenheit in gas mark", "convert $f F to a gas mark")

    override fun bareFahrenheit(f: String) = listOf("convert $f fahrenheit", "what's $f F", "$f degrees fahrenheit is what", "my recipe says $f F, what's that", "what is $f fahrenheit for my oven")
    override fun bareCelsius(c: String) = listOf("convert $c celsius", "what's $c C", "my recipe says $c degrees C, what's that", "$c celsius is what")
    override fun bareGasMark(g: String) = listOf("what's gas mark $g", "convert gas mark $g", "gas mark $g is what", "my recipe says gas mark $g, what's that")
    override fun bareAmount(a: String) = listOf("convert $a", "what's $a", "how much is $a", "my recipe says $a, what's that", "can you convert $a for me", "$a, what's that")

    override val whichIngredient = "Which ingredient: flour, sugar, butter, rice or milk?"

    override val weightVolumeAsks = listOf(
        "how many grams in a cup" to Triple("1", "cup", "gram"), "how many cups is 200 grams" to Triple("200", "gram", "cup"),
        "what's a cup in grams" to Triple("1", "cup", "gram"), "how much does a cup weigh" to Triple("1", "cup", "gram"),
        "convert 100 grams to cups" to Triple("100", "gram", "cup"),
    )

    override fun ingredientAnswer(said: String) = listOf(said, "$said please", "it's $said", "for $said", "$said, sorry")

    override val unknownIngredients = listOf("oats", "honey", "cocoa", "almonds", "brown sugar", "icing sugar", "cornflour", "porridge oats", "raisins", "yoghurt", "peanut butter", "lentils")
    override fun missingIngredient(ing: String) = listOf("how many grams in a cup of $ing", "convert 100 grams of $ing to cups", "what does a cup of $ing weigh", "how many cups is 200 grams of $ing")
    override val missingIngredientAnswer = "I only know what a cup weighs for flour, sugar, butter, rice and milk."

    override val cookingFoods: List<Triple<String, String?, String>> = listOf(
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

    override fun cookingTime(said: String) = listOf(
        "how long do I cook $said", "how long does $said take", "how long to cook $said", "cooking time for $said", "how long should I cook $said for",
        "how many minutes for $said", "how long for $said", "what's the cooking time for $said", "how long do you cook $said for", "how long does it take to cook $said",
        "time for $said?", "how long do I need for $said", "how long will $said take",
    )

    override val cookingQuestions = listOf(
        Triple("egg", null, "how long to boil an egg"), Triple("egg", "soft", "how long for a soft-boiled egg"), Triple("egg", "hard", "how long do I boil eggs for hard boiled"),
        Triple("egg", "soft", "I want a runny egg, how long"), Triple("egg", "medium", "how long for a jammy egg"), Triple("pasta", null, "how long do I boil spaghetti"),
        Triple("rice", "brown", "how long does brown rice take to cook"), Triple("potatoes", "roast", "how long do roast potatoes take"), Triple("potatoes", "baked", "how long to bake a potato"),
        Triple("steak", "medium", "how long do I cook a medium rare steak"), Triple("steak", "rare", "how long for a rare steak"), Triple("steak", "well_done", "how long for a well done steak"),
        Triple("broccoli", "steamed", "how long do I steam broccoli"), Triple("salmon", null, "how long does salmon take in the oven"), Triple("whole_chicken", null, "how long to roast a whole chicken"),
        Triple("chicken_breast", null, "how long do chicken breasts take in the oven"), Triple("pasta", "fresh", "how long does fresh pasta take"), Triple("corn", null, "how long do I boil corn on the cob"),
        Triple("poached_egg", null, "how long to poach an egg"), Triple("couscous", null, "how long does couscous need"),
    )

    override val unknownFoods = listOf("a turkey", "lasagne", "a pork chop", "lamb", "sausages", "a joint of beef", "duck", "meatballs", "a pizza", "prawns", "tofu", "a cheesecake", "bacon", "a ham")
    override fun missingFood(food: String) = listOf("how long do I cook $food", "how long does $food take", "cooking time for $food", "how long to cook $food")
    override val missingFoodAnswer = "I don't have a cooking time for that. I know eggs, pasta, rice, potatoes, vegetables, chicken, salmon, steak and grains."

    // ---- data v5: food safety ---------------------------------------------------------------

    override val safetyFoods: List<Pair<String, List<String>>> = listOf(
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

    override fun foodSafety(f: String, about: String?, cooked: Boolean, canBePink: Boolean, keptInTheFridge: Boolean): List<String> {
        val plural = f.endsWith("s") && !f.endsWith("ss")
        val does = if (plural) "do" else "does"
        val isAre = if (plural) "are" else "is"
        val thatHas = if (plural) "that have" else "that's"
        val itHas = if (plural) "they've" else "it's"
        val itIs = if (plural) "they're" else "it's"
        return when (about) {
            "temperature" -> if (cooked) listOf(
                "is it safe to reheat $f", "can I reheat $f", "how hot should I reheat $f", "what temperature should I reheat $f to",
                "how do I reheat $f safely", "can you reheat $f", "what temperature should reheated $f reach", "how hot does reheated $f need to be",
                "is it ok to warm up $f again", "what's the safe temperature for reheating $f",
            ) else (listOf(
                "what temperature should $f be cooked to", "what's the safe temperature for $f", "how hot $does $f need to be inside",
                "what internal temperature should $f reach", "safe internal temperature for $f", "what should the thermometer say for $f",
                "how do I know when $f $isAre cooked through", "what temperature do I cook $f to", "how hot should $f be in the middle",
                "what's the minimum temperature for $f", "what temperature makes $f safe to eat", "how do I know $f $isAre safe to eat",
            ) + if (canBePink) listOf(
                "is it safe to eat $f that $isAre a bit pink", "can I eat $f if $itIs still pink", "$isAre pink $f safe", "is it ok if $f $isAre pink in the middle",
            ) else emptyList())
            "fridge" -> (listOf(
                "how long $does $f keep in the fridge", "how long $isAre $f good for in the fridge", "how many days $does $f last in the fridge",
                "how long can I keep $f in the fridge", "how long will $f last in the fridge", "$isAre $f still ok after three days in the fridge",
                "$isAre $f still good after a week in the fridge", "how long can $f stay in the fridge", "when $does $f go off in the fridge",
                "how long $isAre $f safe in the fridge", "is it safe to eat $f $thatHas been in the fridge for four days", "how long $does $f last in the refrigerator",
            ) + if (keptInTheFridge) listOf("how long $does $f keep", "how long $does $f last", "how long $isAre $f good for") else emptyList())
            "freezer" -> listOf(
                "how long can I freeze $f", "how long $does $f keep in the freezer", "how long $isAre frozen $f good for", "can I freeze $f",
                "how long will $f last in the freezer", "$isAre $f still ok after six months in the freezer", "how long can $f stay frozen",
                "is it safe to eat $f $thatHas been frozen for a year", "how long can I keep $f in the freezer", "is it ok to freeze $f",
            )
            "left_out" -> listOf(
                "can I leave $f out overnight", "how long can $f sit out", "is it safe to eat $f left out overnight", "how long can $f be left out of the fridge",
                "$isAre $f ok after being left out all night", "how long can $f stay at room temperature", "can $f be left out",
                "$isAre $f safe if $itHas been out for a few hours", "how long can I leave $f on the counter", "$does $f need to go in the fridge straight away",
            )
            else -> listOf(
                "food safety tips for $f", "how do I handle $f safely", "food safety advice for $f", "tell me how to keep $f safe",
                "what do I need to know about $f and food safety", "is there any food safety advice for $f",
            )
        }
    }

    override val everydaySafety = listOf(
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
    )

    override val unknownSafety = listOf(
        "how long does hummus keep in the fridge", "can I freeze cucumber", "how long do strawberries last in the fridge", "what temperature should tofu be cooked to",
        "how long does an opened bottle of wine keep", "how long do bananas last", "can I freeze mayonnaise", "how long does jam keep once opened",
        "how long does orange juice keep in the fridge", "is it safe to eat sushi from yesterday", "how long does cake keep", "can I freeze avocados",
        "how long do apples keep in the fridge", "how long does honey last", "how long does ketchup keep once it's open", "can I freeze lettuce",
    )

    override val missingSafety = "I don't have food safety advice for that. I know meat, poultry, fish, eggs, leftovers, dairy and bread."

    override val fridgeRemarks = listOf(
        "the leftovers are in the fridge", "I've frozen the rest of the soup", "the milk's gone off", "the freezer's full again", "I'm defrosting the chicken for tomorrow",
        "the eggs are in the fridge door", "we threw the old rice away", "the meat thermometer's in the drawer", "the fridge is making a funny noise",
        "I've put the leftovers in a tub", "there's a lasagne in the freezer", "I always forget to defrost the mince",
    )

    // ---- general questions -------------------------------------------------------------------

    override val general = listOf(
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

    override val generalToolWords = listOf(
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

    override val recipes = listOf(
        "how do I make pancakes", "what can I make with chicken and rice", "how do you make a white sauce", "give me a recipe for banana bread",
        "what goes well with salmon", "how do I make gravy", "what's in a carbonara", "how do you make scrambled eggs fluffy",
        "what's a good vegetarian dinner", "how do I make a sponge cake", "what spices go in a curry", "how do I make pizza dough",
        "what can I use instead of eggs in baking", "how do I stop pasta sticking", "what's the difference between baking soda and baking powder",
        "how do you make shortbread", "what wine goes with steak",
    )

    // ---- data v4: acknowledgements -----------------------------------------------------------

    private val thanksWords = listOf(
        "thanks", "thank you", "cheers", "ta", "thanks a lot", "thank you very much", "thanks very much", "thank you so much", "thanks so much",
        "many thanks", "much appreciated", "cheers for that", "thanks for that", "thank you for that", "thanks a bunch", "cheers mate", "ta very much",
        "great, thanks", "great thanks", "lovely, thank you", "lovely, thanks", "perfect, thanks", "perfect, thank you", "brilliant, thanks",
        "awesome, thanks", "nice one", "nice one, thanks", "that's great, thanks", "that's lovely, thank you", "that's perfect", "that's brilliant",
        "perfect", "lovely", "great", "brilliant", "excellent", "fantastic, thank you", "super, thanks", "great stuff, thanks", "good stuff",
        "ok thanks", "okay, thank you", "alright, cheers", "thanks, that's all", "thanks, that's everything", "that's all, thanks",
        "that'll do, thanks", "that's great", "thanks, that's perfect", "wonderful, thank you", "appreciate it", "I appreciate it, thanks",
        "thank you kindly", "you're a star", "good job, thanks", "well done", "nicely done", "thanks, you're a star", "spot on, thanks",
    )
    private val ackOpeners = listOf("oh", "ok", "okay", "right", "great", "lovely", "ah", "perfect", "brilliant", "yes")
    private val ackClosers = listOf("that's all", "that's great", "that's perfect", "that's everything", "that'll do", "very kind", "much appreciated")

    override fun thanks(): String {
        val core = thanksWords.pick()
        return when (random.nextInt(6)) {
            0 -> "${ackOpeners.pick()}, $core"
            1 -> "$core, ${ackClosers.pick()}"
            else -> core
        }
    }

    override fun ackEarlier(lights: List<Device>, rooms: List<String>, hasTv: Boolean) = buildList {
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

    override val noThanks = listOf("no thanks", "no thank you", "no, thanks", "nothing else, thanks", "I'm fine, thanks", "no I'm good thanks", "not right now, thanks", "no thanks, I'm fine")
    override val thanksOpeners = listOf("thanks", "thank you", "cheers", "great, thanks", "lovely", "perfect, thanks", "ta")
    override fun thenRoomOff(r: String) = listOf("now turn off the ${lc(r)}", "and the ${lc(r)} off too", "can you switch off the ${lc(r)} as well")
    override val thenTimer = listOf("now set a timer for five minutes", "and a five minute timer please")
    override val thenWeather = listOf("what's the weather tomorrow", "and is it going to rain tomorrow")
    override val thenBread = listOf("can you add bread to the list too", "put bread on the shopping list as well")
    override val timeQuestion = "what's the time"
    override fun thanksThen(opener: String, rest: String) = "$opener, $rest"

    // ---- data v7: search on the TV, what's on it ----------------------------------------------------

    override val tvQueries = listOf(
        "the bear", "the crown", "stranger things", "bluey", "the office", "breaking bad", "planet earth", "cat videos", "cooking videos",
        "football highlights", "the last of us", "squid game", "bake off", "match of the day", "yoga for beginners", "true crime",
        "studio ghibli", "the lion king", "frozen", "dune", "succession", "the simpsons", "top gear", "nature documentaries",
        "how to fix a tap", "lego videos", "dinosaur films", "bridgerton", "doctor who", "line of duty", "paw patrol", "sherlock",
        "the mandalorian", "severance", "ted lasso", "attack on titan", "harry potter", "star wars", "christmas films", "horror films",
        "a comedy", "something funny", "tom hanks", "david attenborough", "piano music", "rain sounds", "the traitors", "slow horses",
        "gardening", "wildlife programmes", "f1 highlights", "the boys", "cartoons for kids", "mr bean", "the great british menu",
        "news from today", "keanu reeves films", "space documentaries", "jazz", "baking videos", "the night manager", "the expanse",
    )
    override fun searchWholeTv(q: String) = listOf(
        "search the tv for $q", "search the telly for $q", "search for $q on the tv", "look for $q on the tv", "find $q on the telly",
        "can you search the tv for $q", "search for $q", "look up $q on the tv", "find $q for me", "search $q on the tv",
        "could you find $q on the television", "find films with $q", "find me something with $q", "search the television for $q please",
        "look for $q", "do a search for $q on the tv", "type $q into the tv search", "search on the tv for $q",
    )
    override fun searchInApp(app: String, q: String) = listOf(
        "search $app for $q", "look up $q on $app", "find $q on $app", "search for $q on $app", "can you search $app for $q",
        "look for $q in $app", "open $app and search for $q", "find $q in $app please", "search $q on $app", "is $q on $app, search for it",
        "search in $app for $q", "look $q up on $app", "go to $app and look for $q", "could you look for $q on $app", "$app, search for $q",
    )
    override val searchNoWords = listOf("search the tv", "search on the tv", "do a search on the telly", "open the search on the tv", "search for something on the tv", "I want to search the tv")
    override fun searchAppNoWords(app: String) = listOf("search $app", "search on $app", "do a search in $app", "open the search in $app")
    override val tvSearchWhat = "What should I search for on the TV?"
    override fun searchMissingApp(app: String, q: String) = listOf("search $app for $q", "find $q on $app", "look up $q on $app")
    override val tvStatusQuestions = listOf(
        "what's on the tv", "what's on telly", "what's on the telly right now", "what's playing", "what's playing on the tv", "what is the tv showing",
        "what's the tv showing", "what am I watching", "what are we watching", "which app is on the tv", "what app is open", "is anything playing",
        "is the tv on", "is the telly still on", "did someone leave the tv on", "is the television off", "what's the telly doing", "what's on right now on the tv",
        "is the tv paused", "what's on tv", "what is playing right now", "tell me what's on the tv", "what's showing on the television", "which app is the tv on",
        "is something playing on the tv", "what are the kids watching", "what's the tv on", "is the tv still playing",
        "can you tell me what's on the tv", "what's on the box", "what's on the television at the moment", "what's showing right now",
        "which channel is the tv on", "what film is this", "what show is this", "what's this programme", "what's the telly playing",
        "is the telly on or off", "what is on the tv at the moment", "what's on telly now", "what app is the telly on",
        "is netflix still playing", "has the tv been left on", "what's happening on the tv", "what is everyone watching",
    )
    override fun searchEarlier(q: String, app: String?) =
        if (app == null) LlmExchange(searchWholeTv(q).first(), "Searching the TV for $q.")
        else LlmExchange("search ${app.lowercase()} for $q", listOf("Searching $app for $q.", "Opening $app and searching for $q.").pick())
    override val afterSearchKeys = listOf(
        "select" to "play it", "select" to "play that one", "select" to "open the first one", "select" to "select it", "select" to "pick that one",
        "select" to "that one", "select" to "ok, play it", "select" to "choose the first one", "select" to "press ok", "select" to "open it",
        "down" to "go down one", "down" to "down one", "down" to "move down", "up" to "go up one", "right" to "the next one along",
        "right" to "move right", "left" to "go left one", "back" to "go back", "back" to "back", "home" to "go to the home screen",
    )
    override fun searchInstead(app: String) = listOf("search $app instead", "try $app instead", "search $app for it instead", "now look on $app", "do the same on $app")
    override fun searchAgain(q: String) = listOf("now search for $q", "search for $q instead", "and $q?", "try $q", "now look for $q")
    override fun statusEarlier(app: String) = LlmExchange(listOf("what's on the tv", "what's playing", "what's the tv showing").pick(), "The TV is on, showing $app.")
    override val afterStatusKeys = listOf(
        "pause" to "pause it", "volume_up" to "turn it up", "volume_down" to "turn it down", "off" to "turn it off", "mute" to "mute it",
        "pause" to "pause that", "off" to "switch it off then", "stop" to "stop it", "next" to "skip to the next one",
    )
    override val listNearMisses = listOf(
        "shopping" to "what's on the shopping list", "shopping" to "what's on my shopping list", null to "what's on the list", "todo" to "what's on my to do list",
        "todo" to "what's on the to-do list today", "shopping" to "what's on the shopping list this week", null to "what's on my list",
    )
    override fun openAppNearMisses(app: String) = listOf("put $app on", "play $app", "$app please", "can I have $app on", "put on $app", "$app on the tv", "let's watch $app")
    override fun webSearches(q: String) = listOf("search the web for $q", "google $q", "look up $q online", "search online for $q", "search the internet for $q")
    override val houseSearches = listOf(
        "find my phone", "search my emails for the invoice", "where are my keys", "look for the remote", "search the house for the cat",
        "find my glasses", "search my messages for the address", "find the tv remote", "look for my wallet",
    )
    override fun searchRemarks(q: String, app: String) = listOf(
        "I searched $app for $q yesterday", "we watched $q last night", "$q is on $app now", "the search on the tv is so slow",
        "searching on the telly takes ages", "I can never find anything on $app", "$q was brilliant", "the kids keep watching $q",
    )
    override fun refusedTone(target: String, who: String) = listOf(
        "$who would like $target a warmer white but it's fine as it is", "$who wanted $target cooler but I said no", "$who would prefer $target a softer white, but leave it",
        "$who wants $target in daylight white but not tonight", "$who asked for $target warm white but I'm leaving it", "$who would like $target purple but no",
        "$who wanted $target a cooler white but it's fine", "$who keeps asking for $target to be warmer but it's fine as it is",
        "$who would like $target a bit warmer but I said not tonight", "$who wants $target blue but we're not doing that",
        "$who would like $target more yellow but it's fine as it is", "$who wanted $target a cold white but I'm not changing it",
    )
    override val undoAlone = listOf(
        "undo", "undo please", "undo it", "undo the last thing", "can you undo that", "take that back", "undo the last change", "reverse it",
        "put it back", "undo what you did", "cancel that last change", "go back to how it was",
    )

    // ---- data v8: what to watch, streaming search phrasings -----------------------------------------

    override val watchTitles = listOf(
        "the bear", "the crown", "stranger things", "breaking bad", "dune", "severance", "ted lasso", "bluey", "succession",
        "the last of us", "squid game", "bridgerton", "the mandalorian", "slow horses", "the boys", "the expanse", "oppenheimer",
        "barbie", "interstellar", "inception", "parasite", "spirited away", "the matrix", "lord of the rings", "shogun", "fallout",
        "andor", "the white lotus", "only murders in the building", "yellowstone", "peaky blinders", "fleabag", "dark", "chernobyl",
        "paddington", "encanto", "inside out", "moana", "top gun", "gladiator", "the godfather", "goodfellas", "fargo",
        "better call saul", "true detective", "the sopranos", "the wire", "mad men", "game of thrones", "house of the dragon",
        "reacher", "the night agent", "silo", "for all mankind", "wednesday", "beef", "baby reindeer", "the penguin", "doctor who",
        "sherlock", "line of duty", "planet earth", "the lion king", "frozen", "harry potter", "star wars", "the office",
    )

    override fun watchWhereToWatch(title: String) = listOf(
        "where can I watch $title", "where is $title streaming", "where can I stream $title", "what app has $title",
        "which app has $title", "where's $title streaming", "which streaming service has $title", "where can we watch $title",
        "is $title streaming anywhere", "what streaming service is $title on", "check where $title is streaming",
        "see where I can watch $title", "where do I watch $title", "find where $title is streaming", "what's $title streaming on",
        "can I stream $title anywhere", "where can I find $title to watch",
    )

    override fun watchIsOnApp(app: String, title: String) = listOf(
        "is $title on $app", "is $title streaming on $app", "can I watch $title on $app", "can we watch $title on $app",
        "find $title on $app", "does $app have $title", "is $title available on $app", "check if $title is on $app",
        "see if $title is on $app", "is $title still on $app", "can you check $app for $title", "do they have $title on $app",
    )

    override val youtubeQueries = listOf(
        "cat videos", "cooking videos", "football highlights", "yoga for beginners", "how to fix a tap", "lego videos",
        "piano music", "rain sounds", "gardening", "f1 highlights", "baking videos", "space documentaries", "planet earth",
        "wildlife documentaries", "jazz", "nature documentaries", "guitar lessons", "sourdough bread",
    )

    override val watchPopular = listOf(
        "what's popular to watch", "what's trending to watch", "show me popular movies", "top shows right now",
        "popular series on streaming", "what's popular right now to watch", "what films are popular at the moment",
        "what's trending on streaming", "popular films to watch", "show me the top movies", "most popular shows right now",
        "what's hot to watch", "top films on streaming", "popular tv shows right now", "what are the top shows at the moment",
        "show me what's popular to watch", "what movies are trending", "what series are popular right now",
        "show me trending shows", "what's at the top of streaming right now", "popular movies to watch tonight",
    )

    override val watchNew = listOf(
        "what's new on streaming", "what's new to watch", "any new releases", "what movies came out recently",
        "new releases to watch", "what new shows are out", "anything new to watch", "what's just come out on streaming",
        "new films on streaming", "show me new releases", "what new series came out", "any new films out to watch",
        "what's recently added on streaming", "new movies out right now", "what new movies are streaming",
        "any new shows to watch", "what's new to stream", "show me what just came out to watch", "latest streaming releases",
    )

    override fun watchNewOnApp(app: String) = listOf(
        "what's new on $app", "anything new on $app", "new releases on $app", "new shows on $app", "new movies on $app",
        "any new films on $app", "what just came out on $app", "show me what's new on $app", "what's recently added on $app",
        "new series on $app", "is there anything new on $app", "what's just landed on $app", "any new releases on $app",
        "what new stuff is on $app", "latest releases on $app",
    )

    override val watchBoth = listOf(
        "what should I watch", "what to watch tonight", "recommend something to watch", "give me something good to watch",
        "what's good to watch", "what should we watch tonight", "suggest something to watch", "pick something to watch",
        "any recommendations for what to watch", "I don't know what to watch", "help me find something to watch",
        "what's good to watch tonight", "suggest a film or show to watch", "give me ideas for what to watch",
        "what can we watch tonight", "find me something good to watch", "recommend a movie or show",
        "what's worth watching tonight", "recommend a film to watch", "got any ideas for what to watch",
    )

    override fun watchPopularOnApp(app: String) = listOf(
        "what's popular on $app", "what's trending on $app", "top shows on $app", "popular movies on $app",
        "most popular on $app", "show me popular shows on $app",
    )

    override fun watchBothOnApp(app: String) = listOf(
        "what should I watch on $app", "what's good to watch on $app", "recommend something on $app",
        "what's worth watching on $app", "suggest something to watch on $app", "what's good on $app tonight",
    )

    override val watchNewsNearMisses = listOf(
        "what's new in the news", "what's the latest news", "anything new in the news", "what's new today in the news",
        "any new headlines today", "what's trending in the news", "give me the new headlines",
    )

    override fun watchRemarksNearMisses(app: String, title: String) = listOf(
        "I watched a great new series on $app last night", "we watched a brilliant film on $app yesterday",
        "what's the new password for $app", "my friend recommended a great show on $app",
        "there's a new season of $title coming next year", "I saw the trailer for the new $title film",
        "we never know what to watch on Fridays", "I watched $title twice already", "$app keeps putting out new shows",
        "did you hear what's new with Sam", "the kids are arguing about what to watch",
        "I'm going to watch $title on my laptop later", "I don't like the new $app layout",
    )

    override val watchChatNearMisses = listOf(
        "recommend a good book to read", "what's a good podcast about history", "where can I buy fresh sourdough bread",
        "what's the most popular song in the world", "what's a good restaurant in London", "where can I find cheap flights",
        "what's new in astronomy", "recommend a board game for families", "what's the best novel of the year",
        "where can I learn Spanish online", "what's the most popular sport in the world",
    )
}
