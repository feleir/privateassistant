package dev.privateassistant.assistant

import dev.privateassistant.core.Colors
import dev.privateassistant.core.Device
import dev.privateassistant.core.DeviceKind
import dev.privateassistant.core.EntityResolver
import dev.privateassistant.core.HomeConfig
import dev.privateassistant.core.LightsTool
import dev.privateassistant.core.NewsTool
import dev.privateassistant.core.RoutineDirectory
import dev.privateassistant.core.SceneTool
import dev.privateassistant.core.StatusTool
import dev.privateassistant.core.TimeTool
import dev.privateassistant.core.TimerTool
import dev.privateassistant.core.ToolCall
import dev.privateassistant.core.TvAppTool
import dev.privateassistant.core.TvTool
import dev.privateassistant.core.WeatherTool
import dev.privateassistant.core.jsonArgs

/**
 * Deterministic parser for the commands people actually say to a light switch.
 *
 * It answers in microseconds and never guesses: anything it does not fully
 * understand, or whose target it cannot find among the real devices, returns
 * null so the language model can take over.
 */
class FastPath(private val config: HomeConfig = HomeConfig()) {
    private val resolver = EntityResolver(config)

    fun parse(utterance: String, devices: List<Device>): ToolCall? {
        val text = clean(utterance)
        if (text.isEmpty()) return null
        // What was heard is tried as it is first. Only if that means nothing is the command word
        // repaired ("twitch the bedroom lights on"), so a correct sentence is never rewritten.
        return parseClean(text, devices) ?: repair(text)?.let { parseClean(it, devices) }
            // Last, so a routine phrase never shadows a light, scene or TV command (core/Routines.kt).
            ?: RoutineDirectory.callForPhrase(utterance)
    }

    private fun parseClean(text: String, devices: List<Device>): ToolCall? {
        return timer(text)
            ?: tv(text, devices)
            ?: info(text, devices)
            ?: lights(text, devices)
            ?: scene(text, devices)
    }

    // ---- lights -----------------------------------------------------------

    private fun lights(text: String, devices: List<Device>): ToolCall? {
        fun call(target: String, vararg args: Pair<String, Any?>): ToolCall? {
            val t = target.trim()
            if (resolver.isTvPhrase(t)) return null
            // A bare "off" or "red" is too little to act on every light in the house.
            if (EntityResolver.normalize(t).isEmpty() && LIGHT_WORDS.none { it in text.split(' ') }) return null
            resolver.resolveLights(t, devices) ?: return null
            return ToolCall(LightsTool.NAME, jsonArgs("target" to t.ifEmpty { "all" }, *args))
        }

        // "turn on the kitchen", "switch the kitchen lights off", "kitchen off", "lights out"
        ON_OFF_FIRST.matchEntire(text)?.let { m -> return call(m.groupValues[2], "action" to m.groupValues[1]) }
        ON_OFF_LAST.matchEntire(text)?.let { m -> return call(m.groupValues[1], "action" to onOff(m.groupValues[2])) }
        if (text == "lights out" || text == "kill the lights") {
            return call("all", "action" to "off")
        }
        TOGGLE.matchEntire(text)?.let { m -> return call(m.groupValues[1], "action" to "toggle") }

        // "set the kitchen to 40 percent", "dim the hall to 20", "kitchen at 50 percent", "brightness 30"
        LEVEL.matchEntire(text)?.let { m -> return call(m.groupValues[1], "brightness" to m.groupValues[2].toInt().coerceIn(0, 100)) }
        LEVEL_LEADING.matchEntire(text)?.let { m -> return call(m.groupValues[2], "brightness" to m.groupValues[1].toInt().coerceIn(0, 100)) }
        LEVEL_WORD.matchEntire(text)?.let { m ->
            val pct = when (m.groupValues[2]) {
                "full", "max", "maximum", "full brightness" -> 100
                "half" -> 50
                else -> 10
            }
            return call(m.groupValues[1], "brightness" to pct)
        }

        // "dim the kitchen", "brighten the hall a bit", "make the bedroom brighter", "kitchen brighter"
        DIM.matchEntire(text)?.let { m -> return call(m.groupValues[2], "brightness_change" to delta(m.groupValues[1], m.groupValues[3])) }
        RELATIVE.matchEntire(text)?.let { m -> return call(m.groupValues[1], "brightness_change" to delta(m.groupValues[2], "")) }

        // "make the kitchen warm white", "set the lamp to blue", "kitchen red", "warmer"
        TONE.matchEntire(text)?.let { m ->
            val target = m.groupValues[1]
            val value = m.groupValues[2]
            return when {
                value in Colors.whites -> call(target, "white" to whiteKey(value))
                value in Colors.named -> call(target, "color" to value)
                else -> null
            }
        }
        return null
    }

    private fun onOff(word: String) = if (word == "on") "on" else "off"

    private fun delta(verb: String, amount: String): Int {
        val size = when {
            "lot" in amount || "much" in amount || "way" in amount -> 40
            "bit" in amount || "little" in amount || "slightly" in amount -> 10
            else -> 25
        }
        return if (verb.startsWith("dim") || verb in setOf("darker", "lower", "darken")) -size else size
    }

    private fun whiteKey(value: String) = when (Colors.whites.getValue(value)) {
        in 0..3200 -> "warm"
        in 3201..4400 -> "neutral"
        in 4401..5700 -> "cool"
        else -> "daylight"
    }

    // ---- scenes -----------------------------------------------------------

    private fun scene(text: String, devices: List<Device>): ToolCall? {
        val scenes = devices.filter { it.kind == DeviceKind.SCENE }
        if (scenes.isEmpty()) return null
        val name = SCENE.matchEntire(text)?.groupValues?.get(1)
            ?: SCENE_SUFFIX.matchEntire(text)?.groupValues?.get(1)
            // A bare scene name ("movie time") is a command only on an exact match.
            ?: text.takeIf { t -> scenes.any { EntityResolver.normalize(it.name, emptySet()) == t } }
            ?: return null
        val scene = resolver.resolveScene(name, devices) ?: return null
        return ToolCall(SceneTool.NAME, jsonArgs("scene" to scene.name))
    }

    // ---- tv ---------------------------------------------------------------

    private fun tv(text: String, devices: List<Device>): ToolCall? {
        if (devices.none { it.kind == DeviceKind.TV }) return null
        fun action(name: String, amount: Int? = null) = ToolCall(TvTool.NAME, jsonArgs("action" to name, "amount" to amount))

        TV_POWER_FIRST.matchEntire(text)?.let { return action(it.groupValues[1]) }
        TV_POWER_LAST.matchEntire(text)?.let { return action(it.groupValues[1]) }
        TV_VOLUME_SET.matchEntire(text)?.let { return action("set_volume", it.groupValues[1].toInt().coerceIn(0, 100)) }
        TV_VOLUME.matchEntire(text)?.let { m ->
            val up = m.groupValues[1] in setOf("up", "louder", "higher")
            return action(if (up) "volume_up" else "volume_down", m.groupValues[2].toIntOrNull())
        }
        TV_VOLUME_VERB.matchEntire(text)?.let { m ->
            val up = m.groupValues[1] in setOf("raise", "increase", "turn up")
            return action(if (up) "volume_up" else "volume_down", null)
        }
        TV_OPEN.matchEntire(text)?.let { m ->
            val app = m.groupValues[1].trim()
            // "open the front door" is not a TV request: the app must be known or the TV named.
            val meantForTv = app in TvAppTool.KNOWN_APPS || m.groupValues[2].isNotEmpty()
            if (app.isNotEmpty() && meantForTv && resolver.resolveLights(app, devices) == null) {
                return ToolCall(TvAppTool.NAME, jsonArgs("app" to app))
            }
        }
        val stripped = text.removeSuffix(" on the tv").removeSuffix(" the tv").removeSuffix(" tv").removePrefix("tv ")
        TV_WORDS[stripped]?.let { return action(it) }
        return null
    }

    // ---- timers, time, weather, news ---------------------------------------

    private fun timer(text: String): ToolCall? {
        if (TIMER_CANCEL.matches(text)) return ToolCall(TimerTool.NAME, jsonArgs("action" to "cancel"))
        if (TIMER_STATUS.matches(text)) return ToolCall(TimerTool.NAME, jsonArgs("action" to "status"))
        val m = TIMER.matchEntire(text) ?: TIMER_LABELLED.matchEntire(text) ?: TIMER_DUR_FIRST.matchEntire(text) ?: return null
        val duration = m.groups["dur"]?.value ?: return null
        val seconds = parseDuration(duration) ?: return null
        val label = runCatching { m.groups["label"]?.value }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() }
        return ToolCall(TimerTool.NAME, jsonArgs("action" to "start", "seconds" to seconds, "label" to label))
    }

    private fun info(text: String, devices: List<Device>): ToolCall? = when {
        TIME.matches(text) -> ToolCall(TimeTool.NAME, jsonArgs("what" to "time"))
        DATE.matches(text) -> ToolCall(TimeTool.NAME, jsonArgs("what" to "date"))
        WEATHER.matches(text) -> {
            val m = WEATHER.matchEntire(text)!!
            val place = m.groups["place"]?.value?.trim()?.takeIf { it.isNotEmpty() && it !in setOf("today", "tomorrow", "outside", "now") }
            ToolCall(WeatherTool.NAME, jsonArgs("day" to if ("tomorrow" in text) "tomorrow" else "today", "location" to place))
        }
        NEWS.matches(text) -> ToolCall(NewsTool.NAME, jsonArgs())
        STATUS.matches(text) -> {
            val target = STATUS.matchEntire(text)!!.groups["t"]?.value?.trim()?.takeIf { it.isNotEmpty() }
            if (target != null && !resolver.isTvPhrase(target) && resolver.resolveLights(target, devices) == null) null
            else ToolCall(StatusTool.NAME, jsonArgs("target" to target))
        }
        else -> null
    }

    companion object {
        /** Ways the speech recogniser was measured to mishear the first word of a command. */
        private val MISHEARD = listOf(
            Regex("^(?:twitch|twish|swish|which|f which|witch|stitch) ") to "switch ",
            Regex("^(?:didnt|dimmed|deem|dem|damn|din|then) (?=the |a |all |my )") to "dim ",
            Regex("^(?:run|tone|torn|tern|burn|learn|churn|ton) (?=on |off |the |all |my )") to "turn ",
            Regex("^(?:sat|sit|said|sect) (?=the |a |all |my )") to "set ",
            Regex("^(on|off) (?=the |all |my )") to "turn $1 ",
            Regex("^(?:paws|pours|pos|pause it|pulse|cause)$") to "pause",
            Regex("^(?:plus|whats|what|watts|was) the weather") to "whats the weather",
        )

        /** Returns the text with a misheard command word corrected, or null when nothing applies. */
        fun repair(text: String): String? {
            for ((pattern, replacement) in MISHEARD) {
                if (pattern.containsMatchIn(text)) return pattern.replaceFirst(text, replacement).takeIf { it != text }
            }
            return null
        }

        private val LIGHT_WORDS = setOf("light", "lights", "lamp", "lamps", "brightness", "everything", "all")
        private const val VERB = "(?:turn|switch|put|power)"
        private const val SET = "(?:set|put|turn|make|dim|change|bring)"
        private val ON_OFF_FIRST = Regex("$VERB (on|off) ?(.*)")
        private val ON_OFF_LAST = Regex("(?:$VERB )?(.*?) ?(on|off|out)")
        private val TOGGLE = Regex("toggle ?(.*)")
        private val LEVEL = Regex("(?:$SET )?(.*?) ?(?:brightness )?(?:to|at) (\\d{1,3}) ?(?:percent|%)?(?: brightness)?")
        private val LEVEL_LEADING = Regex("(?:brightness|lights?) (\\d{1,3}) ?(?:percent|%)?()")
        private val LEVEL_WORD = Regex("(?:$SET )?(.*?) ?(?:to|at|on) (full|max|maximum|full brightness|half|minimum|low)(?: brightness)?")
        private val DIM = Regex("(dim|brighten|darken)(?: up| down)? ?(.*?) ?((?:a (?:little )?bit|a little|slightly|a lot|much|way)?)")
        private val RELATIVE = Regex("(?:make |turn |set )?(.*?) ?(?:a (?:little |bit )?)?(?:bit )?(brighter|dimmer|darker|lower|higher)")
        private val TONE_VALUES = (Colors.whites.keys + Colors.named.keys).sortedByDescending { it.length }.joinToString("|")
        private val TONE = Regex("(?:$SET )?(.*?) ?(?:to |in )?($TONE_VALUES)")

        private val SCENE = Regex("(?:activate|start|run|set|turn on|switch on|enable)(?: the)? (?:scene )?(.+?)(?: scene| mode)?")
        private val SCENE_SUFFIX = Regex("(.+) (?:scene|mode)")

        private const val TV = "(?:the )?(?:tv|television|telly|mi box|tv box)"
        private val TV_POWER_FIRST = Regex("$VERB (on|off) $TV")
        private val TV_POWER_LAST = Regex("(?:$VERB )?$TV (on|off)")
        private val TV_VOLUME_SET = Regex("(?:set )?(?:the )?(?:$TV )?volume (?:to|at) (\\d{1,3}) ?(?:percent|%)?")
        private val TV_VOLUME = Regex("(?:turn )?(?:the )?(?:$TV )?volume (up|down|louder|quieter|higher|lower)(?: (?:by )?(\\d{1,2}))?")
        private val TV_VOLUME_VERB = Regex("(raise|increase|turn up|lower|decrease|turn down|reduce) (?:the )?(?:$TV )?volume")
        private val TV_OPEN = Regex("(?:open|launch|start|watch|put on) (.+?)( on $TV)?")
        private val TV_WORDS = mapOf(
            "pause" to "pause", "pause it" to "pause", "play" to "play", "resume" to "play", "continue" to "play",
            "stop" to "stop", "next" to "next", "skip" to "next", "next episode" to "next", "previous" to "previous",
            "go back" to "back", "back" to "back", "go home" to "home", "home screen" to "home", "mute" to "mute",
            "unmute" to "mute", "rewind" to "rewind", "fast forward" to "fast_forward", "louder" to "volume_up",
            "quieter" to "volume_down", "select" to "select", "ok" to "select", "up" to "up", "down" to "down",
            "left" to "left", "right" to "right", "menu" to "menu",
        )

        private const val DUR = "(?<dur>\\d+ (?:hours?|minutes?|mins?|seconds?|secs?)(?: (?:and )?\\d+ (?:hours?|minutes?|mins?|seconds?|secs?))*|(?:a|an|half an?) (?:hour|minute)|an hour and a half)"
        private val TIMER = Regex("(?:set|start|create)? ?(?:a |an )?(?:timer|countdown) (?:for |of )?$DUR(?: (?:for|called|named) (?:the )?(?<label>.+))?")
        private val TIMER_DUR_FIRST = Regex("(?:set|start|create)? ?(?:a |an )?$DUR timer")
        private val TIMER_LABELLED = Regex("(?:set|start|create) (?:a |an |the )?(?<label>[a-z ]+?) timer for $DUR")
        private val TIMER_CANCEL = Regex("(?:cancel|stop|clear|delete|remove) (?:the |my |all )?(?:timers?|countdown)")
        private val TIMER_STATUS = Regex("(?:how (?:much|long)(?: time)?(?: is)? left(?: on (?:the|my) timer)?|timer status|how long on the timer)")

        private val TIME = Regex("(?:what(?: is|s)? ?(?:the )?time(?: is it)?(?: now)?|what time is it(?: now)?|tell me the time|time)")
        private val DATE = Regex("(?:what(?: is|s)? ?(?:the |todays? )?(?:date|day)(?: is it)?(?: today)?|what day is it(?: today)?)")
        private val WEATHER = Regex("(?:what(?: is|s)? ?(?:the )?|how(?: is|s) the |tell me the )?(?:weather|forecast)(?: forecast)?(?: like)?(?: (?:in|for|at) (?<place>(?!tomorrow|today).+?))?(?: (?:today|tomorrow|outside|now|for today|for tomorrow))?|(?:will|is) it(?: going to)? rain(?:ing)?(?: today| tomorrow)?|do i need an umbrella(?: today| tomorrow)?")
        private val NEWS = Regex("(?:what(?: is|s)? (?:the |in the )?(?:news|headlines)|(?:read|tell|give) (?:me )?(?:the )?(?:news|headlines)|news|headlines|any news)")
        private val STATUS = Regex("(?:(?:is|are) (?<t>.+?) (?:lights? )?(?:on|off)|(?:which|what) lights are on|whats on)")

        /** Lowercases, strips punctuation and politeness, and turns number words into digits. */
        fun clean(utterance: String): String {
            var t = utterance.lowercase().replace("%", " percent").replace("'", "").replace(Regex("[^a-z0-9 ]"), " ")
            t = Numbers.wordsToDigits(t.replace(Regex("\\s+"), " ").trim())
            var changed = true
            while (changed) {
                changed = false
                for (p in PREFIXES) if (t.startsWith("$p ")) {
                    t = t.removePrefix("$p ")
                    changed = true
                }
                for (s in SUFFIXES) if (t.endsWith(" $s")) {
                    t = t.removeSuffix(" $s")
                    changed = true
                }
            }
            return t.trim()
        }

        private val PREFIXES = listOf("please", "can you", "could you", "would you", "will you", "hey", "ok", "okay", "i want you to", "i want to", "id like you to", "go ahead and", "just")
        private val SUFFIXES = listOf("please", "for me", "thanks", "thank you", "now")

        fun parseDuration(text: String): Long? {
            when (text) {
                "an hour and a half" -> return 5400
                "half an hour", "half a hour" -> return 1800
                "an hour", "a hour" -> return 3600
                "a minute" -> return 60
            }
            var total = 0L
            var found = false
            for (m in Regex("(\\d+) (hour|minute|min|second|sec)s?").findAll(text)) {
                val n = m.groupValues[1].toLong()
                total += when (m.groupValues[2]) {
                    "hour" -> n * 3600
                    "minute", "min" -> n * 60
                    else -> n
                }
                found = true
            }
            return total.takeIf { found && it > 0 }
        }
    }
}
